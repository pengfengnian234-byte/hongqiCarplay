package com.shilapi.xcertplay.airplay

import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.PSKTlsClient
import org.bouncycastle.tls.TlsClientProtocol
import org.bouncycastle.tls.TlsUtils
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.LinkedHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * CarPlay 视频代理网关，对齐参照实现 wb4 + vb4 + eb4 三件套。
 *
 * 手机通过 RTSP /command setProxyParameters 告知车机："我是 HTTP(S) 代理，地址/端口/可选 PSK"。
 * 车机在 127.0.0.1 随机端口开一个 HLS 网关（eb4），把播放列表里的手机侧 URL 改写成
 * `http://127.0.0.1:<port>/<uuid>/<id>`，ExoPlayer 请求网关时，网关通过隧道客户端（vb4）
 * 到手机代理取流：直连 http 代理 → absolute-URI 请求；https 代理或 https 源站 → CONNECT 隧道；
 * 代理本身是 TLS-PSK 时先用 PSK 握手。
 */
internal class VideoProxyGateway(
    val params: ProxyParams,
    private val onDebugLog: (String) -> Unit,
) : Closeable {

    /** 参照实现 wb4：经 vt2.n 校验后的代理参数。 */
    class ProxyParams(
        val peer: InetAddress,
        val port: Int,
        val https: Boolean,
        val authorization: String?,
        val pskIdentity: ByteArray,
        val psk: ByteArray,
    ) {
        /** 参照实现 wb4.java:26-31：关闭时把 pskIdentity 与 psk 整段清零，不留 TLS-PSK 明文。 */
        fun clear() {
            pskIdentity.fill(0)
            psk.fill(0)
        }
    }

    /** 一条到手机代理的连接：PSK 代理时持有 TLS 协议层，否则裸 socket。 */
    private class ProxyConnection(val socket: Socket, val tls: TlsClientProtocol?) : Closeable {
        val input: InputStream get() = tls?.getInputStream() ?: socket.getInputStream()
        val output: OutputStream get() = tls?.getOutputStream() ?: socket.getOutputStream()
        override fun close() {
            runCatching { tls?.close() }
            runCatching { socket.close() }
        }
    }

    /** 参照实现 sb4：上游响应。 */
    private class UpstreamResponse(
        val uri: URI,
        val status: Int,
        val headers: Map<String, String>,
        val body: InputStream,
        val closeHook: Closeable,
    ) : Closeable {
        override fun close() = closeHook.close()
    }

    private class Stage { var name: String = "proxy-connect" }

    private val closed = AtomicBoolean(false)
    private val openSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val server: ServerSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val pathPrefix: String = java.util.UUID.randomUUID().toString()
    private val uriToId = LinkedHashMap<URI, String>()
    private val idToUri = HashMap<String, URI>()
    private var idCounter = 0L
    private val executor = ThreadPoolExecutor(4, 4, 0L, TimeUnit.SECONDS, ArrayBlockingQueue(12)) { r ->
        Thread(r, "video-hls-worker").apply { isDaemon = true }
    }

    init {
        Thread({ acceptLoop() }, "video-hls-accept").apply {
            isDaemon = true
            start()
        }
        onDebugLog("video HLS gateway listening port=${server.localPort}")
    }

    val localPort: Int get() = server.localPort

    /** 参照实现 eb4.a(URI)：把手机侧 URL 改写成本地网关 URL，同一 URI 复用短 id，LRU 8192。 */
    @Synchronized
    fun urlFor(uri: URI): String {
        if (closed.get()) throw IllegalStateException("Video gateway closed")
        var id = uriToId.remove(uri)
        if (id == null) {
            idCounter++
            id = idCounter.toString(36)
        }
        uriToId[uri] = id
        idToUri[id] = uri
        while (uriToId.size > 8192) {
            val eldest = uriToId.entries.iterator().next()
            idToUri.remove(eldest.value)
            uriToId.remove(eldest.key)
        }
        return "http://127.0.0.1:$localPort/$pathPrefix/$id"
    }

    /** 当 [setProxyParameters] 再次到达或会话结束时关闭（参照实现 kb4.Y 替换语义）。 */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        openSockets.forEach { runCatching { it.close() } }
        openSockets.clear()
        executor.shutdownNow()
        // 参照实现 eb4.java:85-105：关监听 → 关连接 → 停线程池 → 清两张映射表 → 清零 PSK → 记关闭日志
        synchronized(this) {
            uriToId.clear()
            idToUri.clear()
        }
        params.clear()
        onDebugLog("video HLS gateway closed")
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val socket = try {
                server.accept()
            } catch (_: Exception) {
                return
            }
            openSockets.add(socket)
            if (executor.isShutdown) {
                runCatching { socket.close() }
                return
            }
            runCatching { executor.execute { serve(socket) } }
                .onFailure { runCatching { socket.close() } }
        }
    }

    /** 参照实现 og3 case 6：本地 HTTP 请求处理。只接受 GET/HEAD，路径必须匹配前缀+短 id，透传 Range。 */
    private fun serve(socket: Socket) {
        var responded = false
        try {
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            // 参照实现 og3.java:195：读到流尾由 ft2.s 抛 EOFException，落到下面的 catch（记日志、回 502、关连接）。
            val requestLine = readLine(input)
            val parts = requestLine.split(' ')
            if (parts.size != 3 || parts[0] !in setOf("GET", "HEAD")) {
                respond(socket, "405 Error"); responded = true; return
            }
            val method = parts[0]
            val path = parts[1]
            val prefix = "/$pathPrefix/"
            val id = path.removePrefix(prefix)
            val uri = if (path.startsWith(prefix) && !id.contains('/') && !id.contains('?')) {
                synchronized(this) { idToUri[id] }
            } else {
                null
            }
            if (uri == null) {
                respond(socket, "404 Error"); responded = true; return
            }
            var range: String? = null
            var headerBytes = 0
            while (true) {
                val line = readLine(input)
                headerBytes += line.length + 2
                if (headerBytes > 32_768) throw IOException("Local HTTP headers too large")
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0 && line.substring(0, idx).trim().equals("Range", ignoreCase = true)) {
                    range = line.substring(idx + 1).trim()
                }
            }
            upstream(uri, method, range).use { up ->
                val out = socket.getOutputStream()
                val contentType = up.headers["content-type"] ?: ""
                val isPlaylist = up.status == 200 && method == "GET" && range == null && contentType.contains("mpegurl", true)
                val body = BufferedInputStream(up.body)
                if (isPlaylist) {
                    // 参照实现 og3 L279-304：播放列表整体读入（≤2MB），逐行改写子 URI 后回给播放器。
                    val raw = readFully(body, 2_097_152)
                    val rewritten = rewritePlaylist(String(raw, Charsets.UTF_8), up.uri)
                    val bytes = rewritten.toByteArray(Charsets.UTF_8)
                    out.write(("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: application/vnd.apple.mpegurl\r\n" +
                        "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    out.write(bytes)
                    onDebugLog("video HLS playlist rewritten bytes=${bytes.size}")
                } else {
                    val sb = StringBuilder("HTTP/1.1 ${up.status} Upstream\r\nConnection: close\r\n")
                    for (name in listOf("content-type", "content-range", "accept-ranges", "content-encoding")) {
                        up.headers[name]?.let { sb.append("$name: $it\r\n") }
                    }
                    if (!up.headers["transfer-encoding"].equals("chunked", true)) {
                        up.headers["content-length"]?.toLongOrNull()?.let { sb.append("Content-Length: $it\r\n") }
                    }
                    sb.append("\r\n")
                    out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                    if (method != "HEAD") copy(body, out)
                }
                out.flush()
                responded = true
            }
        } catch (error: Exception) {
            if (!closed.get()) onDebugLog("video HLS request failed error=${error.javaClass.simpleName}")
            if (!responded && !closed.get()) {
                runCatching { respond(socket, "502 Error") }
            }
        } finally {
            runCatching { socket.close() }
            openSockets.remove(socket)
        }
    }

    private fun respond(socket: Socket, status: String) {
        val out = socket.getOutputStream()
        out.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    /** 参照实现 ds2.n：非注释、非空行解析为绝对 URI 后改写。 */
    private fun rewritePlaylist(text: String, base: URI): String {
        val sb = StringBuilder()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) {
                sb.append(rawLine).append("\r\n")
                continue
            }
            val resolved = runCatching { base.resolve(line) }.getOrNull()
            sb.append(if (resolved != null) urlFor(resolved) else line).append("\r\n")
        }
        return sb.toString()
    }

    /** 参照实现 vb4.a(URI, method, range)：最多 6 次重定向，返回上游响应。 */
    private fun upstream(uri0: URI, method: String, range: String?): UpstreamResponse {
        if (closed.get()) throw IOException("Video proxy closed")
        var uri = uri0
        var redirects = 0
        while (true) {
            val conn = openProxyConnection()
            openSockets.add(conn.socket)
            val stage = Stage()
            try {
                val raw = request(conn, uri, method, range, stage)
                if (raw.status in REDIRECT_STATUSES && redirects < 6) {
                    val location = raw.headers["location"] ?: throw IOException("redirect without location")
                    raw.close()
                    openSockets.remove(conn.socket)
                    uri = uri.resolve(location)
                    redirects++
                    continue
                }
                return raw
            } catch (error: Throwable) {
                runCatching { conn.close() }
                openSockets.remove(conn.socket)
                onDebugLog("video proxy request failed stage=${stage.name} error=${error.javaClass.simpleName}")
                throw error
            }
        }
    }

    /** 连接手机代理；参照实现 vb4 L74-95：8s 连接超时、15s 读超时，TLS-PSK 代理先握手。 */
    private fun openProxyConnection(): ProxyConnection {
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.soTimeout = 15_000
        socket.connect(InetSocketAddress(params.peer, params.port), 8_000)
        if (!params.https) return ProxyConnection(socket, null)
        val client = object : PSKTlsClient(BcTlsCrypto(SecureRandom()), params.pskIdentity, params.psk) {
            override fun getSupportedCipherSuites(): IntArray = TlsUtils.getSupportedCipherSuites(
                crypto,
                intArrayOf(
                    CipherSuite.TLS_ECDHE_PSK_WITH_CHACHA20_POLY1305_SHA256,
                    CipherSuite.TLS_ECDHE_PSK_WITH_AES_128_GCM_SHA256,
                    CipherSuite.TLS_ECDHE_PSK_WITH_AES_128_CBC_SHA256,
                    CipherSuite.TLS_PSK_WITH_AES_128_GCM_SHA256,
                    CipherSuite.TLS_PSK_WITH_AES_128_CBC_SHA256,
                ),
            )
        }
        val protocol = TlsClientProtocol(socket.getInputStream(), socket.getOutputStream())
        protocol.connect(client)
        return ProxyConnection(socket, protocol)
    }

    /** 参照实现 vb4 L120-242：CONNECT（隧道时）→ 源站 TLS（https 时）→ HTTP 请求 → 解析响应。 */
    private fun request(conn: ProxyConnection, uri: URI, method: String, range: String?, stage: Stage): UpstreamResponse {
        val host = uri.host ?: throw IOException("missing host")
        val port = if (uri.port > 0) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
        val authority = "$host:$port"
        val tunnel = params.https || uri.scheme.equals("https", true)
        if (tunnel) {
            // 参照实现 vb4 L130-150：CONNECT 只带 Host 与可选 Proxy-Authorization，不转发其它头。
            stage.name = "proxy-CONNECT"
            val connect = StringBuilder("CONNECT $authority HTTP/1.1\r\nHost: $authority\r\n")
            params.authorization?.let { connect.append("Proxy-Authorization: $it\r\n") }
            connect.append("\r\n")
            conn.output.write(connect.toString().toByteArray(Charsets.ISO_8859_1))
            conn.output.flush()
            // 参照实现 vb4.java:146：CONNECT 应答同样走 ft2.r（状态码 100..599、头部累计上限 32768），流尾抛 EOFException。
            val connectHead = readResponseHead(conn.input)
            if (connectHead.status != 200) throw IOException("Proxy CONNECT status=${connectHead.status}")
        }
        var originIn: InputStream = conn.input
        var originOut: OutputStream = conn.output
        var originTls: SSLSocket? = null
        if (uri.scheme.equals("https", true)) {
            // 参照实现 vb4 L161-172：源站 TLS，强制 HTTPS 端点识别。
            stage.name = "origin-tls"
            val factory = SSLContext.getInstance("TLS").apply { init(null, null, SecureRandom()) }.socketFactory
            val ssl = factory.createSocket(conn.socket, host, port, true) as SSLSocket
            val p = ssl.sslParameters
            p.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = p
            ssl.soTimeout = 15_000
            ssl.startHandshake()
            originTls = ssl
            originIn = ssl.inputStream
            originOut = ssl.outputStream
        }
        // 隧道用 origin-form；普通 http 代理用 absolute-URI（去 fragment）。
        val target = if (tunnel) {
            (uri.rawPath.ifEmpty { "/" }) + (uri.rawQuery?.let { "?$it" } ?: "")
        } else {
            uri.toASCIIString().substringBefore('#')
        }
        stage.name = "origin-http"
        val sb = StringBuilder("$method $target HTTP/1.1\r\nHost: $authority\r\nConnection: close\r\nAccept-Encoding: identity\r\n")
        if (!tunnel) params.authorization?.let { sb.append("Proxy-Authorization: $it\r\n") }
        if (range != null) {
            require(range.length <= 256 && RANGE_PATTERN.matches(range)) { "invalid Range" }
            sb.append("Range: $range\r\n")
        }
        sb.append("\r\n")
        originOut.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        originOut.flush()
        val oIn = BufferedInputStream(originIn)
        // 参照实现 vb4.java:220 的 ft2.r → ft2.s：状态码 100..599、头部累计上限 32768，流尾抛 EOFException
        // （此前 v2 不校验状态码范围、头循环没有总量上限）。
        val head = readResponseHead(oIn)
        val status = head.status
        val headers = head.headers
        val contentLength = headers["content-length"]?.toLongOrNull()?.takeIf { it >= 0 }
        val chunked = headers["transfer-encoding"].equals("chunked", true)
        val body: InputStream = when {
            method == "HEAD" || status == 204 || status == 304 -> EmptyInputStream
            chunked -> ChunkedInputStream(oIn)
            contentLength != null -> LengthLimitedInputStream(oIn, contentLength)
            else -> oIn
        }
        return UpstreamResponse(uri, status, headers, body) { runCatching { originTls?.close() } }
    }

    companion object {
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val RANGE_PATTERN = Regex("bytes=[0-9,-]+")
        private const val HTTP_LINE_MAX_BYTES = 8192
        /** 参照实现 ft2.r：状态码 100 ≤ code < 600；头部累计长度上限 32768。 */
        internal const val HTTP_STATUS_MIN = 100
        internal const val HTTP_STATUS_MAX = 599
        internal const val UPSTREAM_HEAD_MAX_BYTES = 32768

        /** 参照实现 vt2.n：校验 setProxyParameters 参数；任一不满足返回 null（调用方回 400）。 */
        fun parseParams(map: Map<*, *>, peer: InetAddress): ProxyParams? {
            val proxyUrl = map["proxyUrl"] as? String ?: return null
            val uri = runCatching { URI(proxyUrl) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme !in setOf("http", "https") || uri.userInfo != null) return null
            val host = uri.host ?: return null
            val bare = host.removePrefix("[").removeSuffix("]")
            val resolved: InetAddress = if (bare.contains(':')) {
                runCatching { InetAddress.getByName(bare.substringBefore('%')) }.getOrNull() ?: return null
            } else {
                if (!Regex("[0-9.]+").matches(bare)) return null
                runCatching { InetAddress.getByName(bare) }.getOrNull() ?: return null
            }
            if (!resolved.address.contentEquals(peer.address)) return null
            val portNumber = map["proxyPort"] as? Number ?: return null
            val portLong = portNumber.toLong()
            if (portLong < 1 || portLong >= 65536 || portNumber.toDouble() != portLong.toDouble()) return null
            val authorization = map["proxyAuthorization"] as? String
            if (authorization != null && (authorization.length > 4096 || authorization.contains('\r') || authorization.contains('\n'))) {
                return null
            }
            val identity = (map["proxyPskIdentity"] as? ByteArray)?.copyOf() ?: ByteArray(0)
            val psk = (map["proxyPsk"] as? ByteArray)?.copyOf() ?: ByteArray(0)
            val https = scheme == "https"
            if (https && (identity.isEmpty() || identity.size > 512 || psk.size < 16 || psk.size > 64)) return null
            if (peer is Inet6Address && peer.isLinkLocalAddress && peer.scopeId == 0) return null
            return ProxyParams(peer, portLong.toInt(), https, authorization, identity, psk)
        }

        /** 参照实现 qb4：ft2.r 的解析结果（状态码 + 小写头名 → 值）。 */
        internal data class UpstreamResponseHead(val status: Int, val headers: Map<String, String> = emptyMap())

        /**
         * 参照实现 ft2.r()（ft2.java:316-337，ft2，字节码 1424-1586）：
         * - 状态行第 2 段转整数，不在 `100 ≤ code < 600` 视为无效；
         * - 头部累计长度（状态行 + 每行 + 2）超过 32768 即 `HTTP headers too large`，判断在空行判断之前；
         * - 头名转小写（不裁空白）、值 trim，`indexOf(':') <= 0` 视为无效头。
         * 三种失败参照实现都经 `s92.n(msg)` 抛 `IOException(msg)`（ft2，字节码 1568/1575/1582；工具输出显示成记日志，`return null` 不可达）；这里同样抛 IOException，文案相同。
         */
        internal fun readResponseHead(input: InputStream): UpstreamResponseHead {
            val statusLine = readLine(input)
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            if (status == null || status !in HTTP_STATUS_MIN..HTTP_STATUS_MAX) {
                throw IOException("Invalid HTTP status")
            }
            var length = statusLine.length
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLine(input)
                length += line.length + 2
                if (length > UPSTREAM_HEAD_MAX_BYTES) throw IOException("HTTP headers too large")
                if (line.isEmpty()) return UpstreamResponseHead(status, headers)
                val idx = line.indexOf(':')
                if (idx <= 0) throw IOException("Invalid HTTP header")
                headers[line.substring(0, idx).lowercase()] = line.substring(idx + 1).trim()
            }
        }

        /**
         * 参照实现 ft2.s：
         * - 单行超过 8192 字节即抛 IOException("HTTP line too long")；
         * - 读到流尾（即使一个字节都没读到）抛 EOFException("Truncated HTTP headers")，没有「返回 null 表示结束」的语义；
         * - `\r` 与其它字节一样进缓冲，只在遇到 `\n` 时由 cp3.h0(s, "\r") 去掉行尾的这一个 `\r`（行内与连续的 `\r` 保留）。
         */
        internal fun readLine(input: InputStream): String {
            val buf = ByteArrayOutputStream()
            while (buf.size() <= HTTP_LINE_MAX_BYTES) {
                val b = input.read()
                if (b < 0) throw EOFException("Truncated HTTP headers")
                if (b == '\n'.code) return buf.toString("ISO-8859-1").removeSuffix("\r")
                buf.write(b)
            }
            throw IOException("HTTP line too long")
        }

        private fun readFully(input: InputStream, limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > limit) throw IOException("HLS playlist too large")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun copy(input: InputStream, out: OutputStream) {
            val buf = ByteArray(32_768)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }

        private object EmptyInputStream : InputStream() {
            override fun read(): Int = -1
        }

        private class LengthLimitedInputStream(private val input: InputStream, private var remaining: Long) : InputStream() {
            override fun read(): Int {
                if (remaining <= 0) return -1
                val b = input.read()
                if (b >= 0) remaining--
                return b
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
                if (n > 0) remaining -= n
                return n
            }
        }

        private class ChunkedInputStream(private val input: InputStream) : InputStream() {
            private var remaining = 0L
            private var eof = false
            private fun startChunk(): Boolean {
                if (eof) return false
                remaining = readLine(input).substringBefore(';').trim().toLongOrNull(16)
                    ?: throw IOException("bad chunk size")
                if (remaining == 0L) {
                    eof = true
                    while (readLine(input).isNotEmpty()) { /* trailers */ }
                    return false
                }
                return true
            }
            override fun read(): Int {
                while (remaining <= 0 && !eof) { if (!startChunk()) return -1 }
                val b = input.read()
                if (b < 0) throw IOException("unexpected EOF in chunk")
                remaining--
                if (remaining == 0L) readLine(input)
                return b
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                while (remaining <= 0 && !eof) { if (!startChunk()) return -1 }
                val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
                if (n < 0) throw IOException("unexpected EOF in chunk")
                remaining -= n
                if (remaining == 0L) readLine(input)
                return n
            }
        }
    }
}
