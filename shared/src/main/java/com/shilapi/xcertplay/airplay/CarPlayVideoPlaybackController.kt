package com.shilapi.xcertplay.airplay

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.Closeable
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Handles AirPlay CarPlay video playback negotiation (`featuresEx`, `BB493F61` / `A6B27562`
 * stream SETUP/TEARDOWN, `X-Apple-StreamID` `POST /command`, and Media3 `ExoPlayer` lifecycle
 * claiming/releasing the main CarPlay Surface). Matches reference implementation `rc` / `mb4` / `eh` behavior.
 */
internal class CarPlayVideoPlaybackController(
    private val contextProvider: () -> Context?,
    private val claimMainSurface: () -> Surface?,
    private val releaseMainSurface: () -> Unit,
    private val sendStreamCommand: (streamId: Long, body: ByteArray) -> Boolean,
    private val onDebugLog: (String) -> Unit,
    /** 共享通道形态下主动发 APTransport 帧的出口（AirPlaySession 交给事件写队列）。 */
    private val sendSharedApTransport: (ByteArray) -> Boolean = { false },
    /** 单测缝：播放器来源，null 表示宿主拿不到 Context、建不出播放器；不传 = 建 ExoPlayer。 */
    playerFactory: (() -> UrlPlayer?)? = null,
    /** 单测缝：播放线程（参照实现 rc.E / rc.F）；不传 = HandlerThread。 */
    executor: PlaybackExecutor? = null,
    /** 参照实现 rc.java:415：等播放线程执行完的上限（毫秒）。 */
    private val playbackOpTimeoutMs: Long = 5_000L,
) : Closeable {

    private val playerFactory: () -> UrlPlayer? = playerFactory ?: { createExoPlayer() }
    private val executor: PlaybackExecutor = executor ?: HandlerPlaybackExecutor()
    private val closed = AtomicBoolean(false)
    private val activeStreams = ConcurrentHashMap<Long, StreamSession>()
    /**
     * （参照实现 rc.I / J / K，rc.java:93-95）播放队列，与播放器的多条目列表按下标一一对应；
     * 增删只在播放线程上做。条目 id 取 uuid，缺 uuid 时取地址（gc，字节码 983-1013）。
     */
    private val urlQueue = UrlVideoQueue()
    /** 参照实现 mb4.j0：经 setProperty 与对端 response / notification 写入的属性表。 */
    private val properties = LinkedHashMap<String, Any?>()
    /** 参照实现 mb4.java:420-429：URL 只认 Content-Location 与 Offline-HLS-Content-Location；后三个键是 v2 既有的兼容项。 */
    private val URL_KEYS = listOf("Content-Location", "Offline-HLS-Content-Location", "url", "uri", "assetURL")
    /** 参照实现 mb4.g0 / h0：专用流上收到过 RCS 命令 → 返回键走 RTSP /command。 */
    @Volatile private var rtspStreamId: Long? = null
    @Volatile private var dedicatedGroupId: Long? = null
    /** 返回键分支的单测缝：播放是否活跃（参照实现 u6.java:448 先找 mb4.d() 为真的控制器）。 */
    internal var playbackActiveForBackEvent: () -> Boolean = { isPlaybackActive() }
    /** 当前交给 ExoPlayer 的 URL（日志用，对齐参照实现 qc.Q 的 item=）。 */
    @Volatile private var currentItemUrl: String? = null
    /** 参照实现 mb4.Y：已接受的 APTransport groupId（SETUP 时记录，后续帧按此认领）。 */
    @Volatile private var acceptedGroupId: Long? = null
    @Volatile private var observedGroupId: Long? = null
    /** 参照实现 mb4.Y：共享模式下给手机的本地 streamID（SETUP 应答里的那个）。 */
    @Volatile private var sharedLocalStreamId: Long? = null
    @Volatile private var sharedSendMessageAsIs = false
    /** 参照实现 kb4.Y：当前视频代理网关，setProxyParameters 到达时由 AirPlaySession 注入。 */
    @Volatile private var proxyGateway: VideoProxyGateway? = null

    fun setProxyGateway(gateway: VideoProxyGateway?) {
        proxyGateway = gateway
    }
    /** 参照实现 e7.N0：共享模式 streamConnectionID 本地随机源（0 时取 1）。 */
    private val sharedConnIdCounter = java.security.SecureRandom()

    /** 参照实现 rc.H：当前播放器；insert / seek / setRate 时懒建，没有它这三条命令回 -1。只在播放线程上建与释放。 */
    @Volatile private var player: UrlPlayer? = null
    @Volatile private var mainSurfaceClaimed = false
    @Volatile private var lastKnownPositionSec = 0.0
    @Volatile private var lastKnownDurationSec = 0.0
    // （参照实现 kc，字节码 122-169）rate 只在播放态且未播完时取 playbackParameters.speed，否则 0
    @Volatile private var lastKnownPlaybackRate = 0.0
    // （参照实现 kc.java:42-82）playbackInfo 的 readyToPlay 与两个时间范围所依赖的播放器状态快照
    @Volatile private var lastKnownBufferedSec = 0.0
    @Volatile private var lastKnownPlaybackActive = false
    @Volatile private var lastKnownPlaybackReady = false
    @Volatile private var lastKnownDynamic = false
    @Volatile private var currentStreamId: Long? = null

    private data class CommandHandling(
        val response: ByteArray?,
        val decodeFailed: Boolean,
        /** 没有内层应答时 rply 带的传输状态码（参照实现 lb4.a）。 */
        val transportStatus: Int = 0,
    )

    private inner class StreamSession(
        val streamId: Long,
        val uuid: String,
        val servers: List<ServerSocket>,
    ) : Closeable {
        @Volatile var clientSocket: Socket? = null
        override fun close() {
            safeClose(clientSocket)
            servers.forEach { safeClose(it) }
        }
    }

    fun isVideoPlaybackUuid(uuid: String?): Boolean {
        val norm = uuid?.uppercase() ?: return false
        return norm == UUID_VIDEO_TRANSPORT || norm == UUID_VIDEO_SETTINGS
    }

    fun onSetupStream(session: AirPlaySession, stream: Map<String, Any?>): Map<String, Any?>? {
        if (closed.get()) return null
        val uuid = (stream["clientTypeUUID"] as? String)?.uppercase() ?: return null
        if (!isVideoPlaybackUuid(uuid)) return null

        // 参照实现 e7.java:2109-2116：未协商开启视频播放 → 拒绝
        if (!session.isVideoPlaybackEnabled()) {
            onDebugLog("AirPlay video playback SETUP rejected: feature is disabled or was not negotiated uuid=$uuid")
            return null
        }
        if (uuid == UUID_VIDEO_SETTINGS) {
            // 参照实现 e7（字节码 8146-8330）：A6B27562 是控制通道（RCS），仅校验 controlType=1 并注册 mb4，
            // 不读 wantsDedicatedSocket/seed，不建监听 socket；只有 BB493F61 视频流才走 eh 专用监听。
            val controlType = (stream["controlType"] as? Number)?.toLong()
            if (controlType != 1L) {
                onDebugLog("AirPlay video playback control SETUP rejected: expected controlType=1 actual=$controlType")
                return null
            }
            val sendMessageAsIs = when (val v = stream["sendMessageAsIs"]) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                else -> false
            }
            val localStreamId = session.nextVideoDataStreamId()
            val localConnId = sharedConnIdCounter.nextLong().let { if (it == 0L) 1L else it }
            sharedSendMessageAsIs = sendMessageAsIs
            onDebugLog(
                "AirPlay video playback control SETUP accepted uuid=A6B27562-B43A-4F2D-B75F-82391E250194 " +
                    "channelID=${stream["channelID"] ?: "missing"} streamID=$localStreamId",
            )
            return linkedMapOf<String, Any?>(
                "type" to STREAM_TYPE_DATA,
                "streamID" to unsignedPlistInteger(localStreamId),
                "streamConnectionID" to unsignedPlistInteger(localConnId),
            )
        }
        val wantsDedicated = when (val v = stream["wantsDedicatedSocket"]) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            else -> false
        }
        if (!wantsDedicated) {
            // 参照实现 e7.s：共享模式不建监听，命令经控制/事件通道的 APTransport
            // 帧到达（drainApTransport → onApTransportFrame）。streamID 取会话计数器 M0（e7.java:2354，
            // 与 lane 共用、不跳 1），streamConnectionID 用本地随机数，应答不带 dataPort。
            val localStreamId = session.nextVideoDataStreamId()
            val localConnId = sharedConnIdCounter.nextLong().let { if (it == 0L) 1L else it }
            sharedLocalStreamId = localStreamId
            val sendMessageAsIs = when (val v = stream["sendMessageAsIs"]) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                else -> false
            }
            sharedSendMessageAsIs = sendMessageAsIs
            onDebugLog(
                "AirPlay CarPlayVideoSettings SETUP shared channelID=${stream["channelID"] ?: "missing"} " +
                    "streamID=$localStreamId streamConnectionID=$localConnId sendMessageAsIs=$sendMessageAsIs",
            )
            return linkedMapOf<String, Any?>(
                "type" to STREAM_TYPE_DATA,
                "streamID" to unsignedPlistInteger(localStreamId),
                "streamConnectionID" to unsignedPlistInteger(localConnId),
            )
        }
        val dataStreamSeed = stream["seed"] as? String
        if (dataStreamSeed.isNullOrBlank()) {
            onDebugLog("AirPlay CarPlayVideoSettings SETUP rejected: dedicated socket has no valid seed")
            return null
        }
        val sharedSecret = session.sharedSecret
        if (sharedSecret == null) {
            onDebugLog("CarPlayVideoSettings SETUP rejected: AirPlay shared secret unavailable")
            return null
        }
        val sendMessageAsIs = when (val v = stream["sendMessageAsIs"]) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            else -> false
        }

        // 参照实现 e7.java:2354、:2404、:2433：专用流 streamID 同样取会话计数器 M0（:2354 在 wantsDedicatedSocket 分叉前取值），
        // 不用请求里的 streamConnectionID；应答只有 type / streamID / dataPort。
        val rawStreamId = session.nextVideoDataStreamId()
        // 参照实现 e7.java:2406-2416 + eh.java:38/92-97：选主/次监听地址
        val (primaryAddress, secondaryAddress) = dedicatedBindAddresses(
            session.isWireless, session.localAddress, session.remoteAddress,
        )
        val server = bindListener(primaryAddress, 0)
            ?: run {
                onDebugLog("AirPlay CarPlayVideoSettings dedicated listener failed error=bind")
                return null
            }
        val port = server.localPort
        val servers = ArrayList<ServerSocket>(2).apply { add(server) }
        // 参照实现 eh.java:98-112：第二栈绑定同端口；失败只记日志，不中断
        if (secondaryAddress != null) {
            try {
                bindListener(secondaryAddress, port)?.let { secondary ->
                    servers.add(secondary)
                    onDebugLog("APTransport video secondary listener bound=${secondary.localSocketAddress}")
                }
            } catch (error: Exception) {
                onDebugLog("APTransport video secondary bind failed address=$secondaryAddress port=$port: ${error.message}")
            }
        }
        val entry = StreamSession(rawStreamId, uuid, servers)
        activeStreams.put(rawStreamId, entry)?.close()

        for (listener in servers) {
            Thread(
                { acceptLoop(entry, listener, rawStreamId, uuid, dataStreamSeed, sharedSecret, sendMessageAsIs) },
                "airplay-video-datastream",
            ).apply {
                isDaemon = true
                start()
            }
        }

        onDebugLog("AirPlay CarPlayVideoSettings SETUP uuid=$uuid streamID=$rawStreamId port=$port")
        return linkedMapOf<String, Any?>(
            "type" to STREAM_TYPE_DATA,
            "streamID" to unsignedPlistInteger(rawStreamId),
            "dataPort" to port,
        )
    }

    /** 参照实现 eh.a(inetAddress, port)：setReuseAddress(true) 后 bind，异常时关闭并拋出。 */
    private fun bindListener(address: InetAddress, port: Int): ServerSocket? {
        val server = ServerSocket()
        try {
            server.reuseAddress = true
            server.bind(InetSocketAddress(address, port))
            return server
        } catch (error: Exception) {
            safeClose(server)
            return null
        }
    }

    private fun acceptLoop(
        entry: StreamSession,
        server: ServerSocket,
        rawStreamId: Long,
        uuid: String,
        dataStreamSeed: String?,
        sharedSecret: ByteArray?,
        sendMessageAsIs: Boolean,
    ) {
        var accepted: Socket? = null
        var closeReason: String? = null
        try {
            val client = server.accept()
            accepted = client
            entry.clientSocket = client
            if (!closed.get()) {
                onDebugLog("CarPlay video playback channel accepted uuid=$uuid port=${server.localPort}")
                val seed = dataStreamSeed ?: error("CarPlayVideoSettings seed unavailable")
                val salt = "DataStream-Salt$seed".toByteArray(Charsets.US_ASCII)
                val readKey = AirPlayCrypto.hkdfSha512(
                    sharedSecret ?: error("CarPlayVideoSettings shared secret unavailable"),
                    salt,
                    DATASTREAM_OUTPUT_KEY.toByteArray(Charsets.US_ASCII),
                )
                val writeKey = AirPlayCrypto.hkdfSha512(
                    sharedSecret ?: error("CarPlayVideoSettings shared secret unavailable"),
                    salt,
                    DATASTREAM_INPUT_KEY.toByteArray(Charsets.US_ASCII),
                )
                val cipher = ControlCipher(readKey, writeKey)
                val buf = ByteArray(16 * 1024)
                val input = client.getInputStream()
                val output = client.getOutputStream()
                var encrypted = ByteArray(0)
                var transport = ByteArray(0)
                while (!closed.get()) {
                    val n = input.read(buf)
                    if (n < 0) {
                        // 参照实现 u6.java:278-297：对端 EOF → k0.g(null)，关闭日志里 reason=peer EOF
                        closeReason = "peer EOF"
                        break
                    }
                    if (n == 0) continue
                    encrypted += buf.copyOf(n)
                    if (encrypted.size > MAX_ENCRYPTED_BUFFER_BYTES) {
                        error("CarPlayVideoSettings encrypted frame exceeded limit")
                    }
                    val decrypted = cipher.decrypt(encrypted)
                    encrypted = decrypted.rest
                    if (decrypted.data.isNotEmpty()) transport += decrypted.data
                    if (transport.size > MAX_DATASTREAM_BUFFER_BYTES) {
                        error("CarPlayVideoSettings APTransport buffer exceeded limit")
                    }
                    while (ApTransport.startsWithHeader(transport) && ApTransport.hasHeader(transport)) {
                        val (frame, rest) = ApTransport.decode(transport)
                        transport = rest
                        val reply = if (frame.messageType != ApTransport.COMM) {
                            if (frame.type == ApTransport.SYNC) {
                                ApTransport.encode(ApTransport.RPLY, frame.groupId, 0, frame.replyToken, -4, ByteArray(0))
                            } else {
                                null
                            }
                        } else {
                            // 参照实现 mb4.g0 / h0：这条专用流承担 RCS（RTSP 传输），返回键走它的 RTSP /command
                            rtspStreamId = rawStreamId
                            dedicatedGroupId = frame.groupId
                            transportReply(frame, handleCommandResult(rawStreamId, frame.payload, sendMessageAsIs))
                        }
                        if (reply != null && !closed.get()) {
                            output.write(cipher.encrypt(reply))
                            output.flush()
                        }
                    }
                    if (transport.isNotEmpty() && !ApTransport.startsWithHeader(transport) && transport.size > 65536) {
                        error("Invalid CarPlayVideoSettings APTransport header")
                    }
                }
            }
        } catch (error: Exception) {
            // 参照实现 u6.java:298-331：读或解码异常 → k0.g(th)，关闭日志的 reason 取异常消息
            closeReason = error.message ?: error.javaClass.simpleName
            if (!closed.get() && activeStreams[rawStreamId] === entry) {
                onDebugLog("CarPlayVideoSettings datastream failed: ${error.javaClass.simpleName}")
            }
        } finally {
            // 参照实现 dh.g + mb4.close()：专用流断开 → 记关闭日志、复位视频设置状态、
            // 停掉这条流承担的本地播放。本端 teardown / close 主动关 socket 时流已出表或已置 closed，不走这里。
            if (closeReason != null && accepted != null && !closed.get() &&
                activeStreams[rawStreamId] === entry &&
                (entry.clientSocket == null || entry.clientSocket === accepted)
            ) {
                onDedicatedStreamClosed(rawStreamId, closeReason)
            }
            safeClose(accepted)
            activeStreams.remove(rawStreamId, entry)
            safeClose(server)
        }
    }

    /**
     * 参照实现 d7.java:127-143（dh.g）：`AirPlay CarPlayVideoSettings dedicated stream closed streamID=<id> reason=<msg>`；
     * mb4.java:584-607（mb4.close()）：清这条专用流的传输记录（g0 / h0）与共享通道的认领记录（f0），
     * 播放由这条流承担时停本地播放（rc.q()）。
     */
    private fun onDedicatedStreamClosed(rawStreamId: Long, reason: String) {
        onDebugLog("AirPlay CarPlayVideoSettings dedicated stream closed streamID=$rawStreamId reason=$reason")
        rtspStreamId = null
        dedicatedGroupId = null
        acceptedGroupId = null
        observedGroupId = null
        if (currentStreamId == rawStreamId) {
            // 先摘掉这条流的 streamID（返回键等路径不再拿它去发），再停本地播放；releasePlaybackResources 里还会再清一次
            currentStreamId = null
            stopPlayback("dedicated stream closed")
        }
    }

    fun onTeardownStream(uuid: String?, streamId: Long?): Boolean {
        val norm = uuid?.uppercase()
        if (norm == UUID_VIDEO_TRANSPORT) {
            activeStreams.values.filter { it.uuid == UUID_VIDEO_TRANSPORT }.forEach {
                activeStreams.remove(it.streamId, it)
                it.close()
            }
            return true
        }
        if (norm == UUID_VIDEO_SETTINGS) {
            if (streamId != null) {
                activeStreams.remove(streamId)?.close()
            } else {
                activeStreams.values.filter { it.uuid == UUID_VIDEO_SETTINGS }.forEach {
                    activeStreams.remove(it.streamId, it)
                    it.close()
                }
            }
            stopPlayback("RTSP TEARDOWN A6B27562")
            return true
        }
        if (streamId != null) {
            val removed = activeStreams.remove(streamId)
            if (removed != null) {
                removed.close()
                if (activeStreams.isEmpty()) {
                    stopPlayback("RTSP TEARDOWN streamID=$streamId")
                }
                return true
            }
        }
        return false
    }

    /**
     * 参照实现 mb4.f(fh, z71, false)：APTransport 帧认领入口。只认 messageType=comm 的帧，
     * groupId 必须等于 SETUP 时记录的 groupId（或上次认领成功的 groupId）；负载解出后
     * 交给 handleCommand，应答按参照实现 p() 封装，沿用入帧的 groupId/replyToken：
     *   sync → rply 帧（status=内层 status），asyn → asyn 帧（status 固定 0）
     * 返回 true 表示已认领（无论是否产生应答）。
     * sync 包没有内层应答时也回只带传输状态码的空 rply（参照实现 mb4.f()）。
     */
    fun onApTransportFrame(frame: ApTransport.Frame): ByteArray? {
        if (closed.get() || frame.messageType != ApTransport.COMM || frame.payload.isEmpty()) return null
        if (acceptedGroupId != null && frame.groupId != acceptedGroupId && frame.groupId != observedGroupId) return null
        observedGroupId = frame.groupId
        // 参照实现 mb4.Y vs h0：groupId 只用于认领，命令处理和后续通知用 SETUP 时给手机的本地 streamID。
        val handled = handleCommandResult(
            sharedLocalStreamId ?: frame.groupId,
            frame.payload,
            sharedSendMessageAsIs,
        )
        if (handled.decodeFailed) {
            onDebugLog("CarPlayVideoSettings command decode failed type=${frame.typeName()}")
        }
        if (handled.response != null) {
            acceptedGroupId = frame.groupId
        }
        return transportReply(frame, handled)
    }

    /**
     * （参照实现 mb4.f()，mb4.java:748-766）只有「异步包且无内层应答」才不回；同步包不论有没有
     * 内层应答都回 rply，没有内层应答时只带传输状态码（解码失败 -50、越界 -50、未知类型 -4，成功 0）。
     */
    private fun transportReply(frame: ApTransport.Frame, handled: CommandHandling): ByteArray? {
        if (handled.decodeFailed) {
            return if (frame.type == ApTransport.SYNC) {
                ApTransport.encode(ApTransport.RPLY, frame.groupId, 0, frame.replyToken, -50, ByteArray(0))
            } else {
                null
            }
        }
        val response = handled.response
        return when {
            frame.type == ApTransport.SYNC -> ApTransport.encode(
                ApTransport.RPLY,
                frame.groupId,
                0,
                frame.replyToken,
                if (response == null) handled.transportStatus else 0,
                response ?: ByteArray(0),
            )
            response != null ->
                ApTransport.encode(ApTransport.ASYN, frame.groupId, ApTransport.COMM, frame.replyToken, 0, response)
            else -> null
        }
    }

    fun handleCommand(streamId: Long, bodyBytes: ByteArray, sendMessageAsIs: Boolean = false): ByteArray? =
        handleCommandResult(streamId, bodyBytes, sendMessageAsIs).response

    private fun handleCommandResult(
        streamId: Long,
        bodyBytes: ByteArray,
        sendMessageAsIs: Boolean = false,
    ): CommandHandling {
        val opackRoot = OpackCodec.decodeDictionary(bodyBytes)
        val map = LinkedHashMap<String, Any?>()
        if (opackRoot != null) {
            val opackData = opackRoot["data"]
            when (opackData) {
                is Map<*, *> -> {
                    for ((k, v) in opackData) map[k.toString()] = v
                    opackRoot["messageType"]?.let { map["__opackMessageType"] = it }
                }
                is ByteArray -> {
                    // OPACK envelope carrying bplist payload inside "data" (reference implementation mb4.a lines 125-128)
                    val inner = runCatching { BplistCodec.decode(opackData) as? Map<*, *> }.getOrNull()
                        ?: return CommandHandling(null, true)
                    unwrapBplistTreeInto(inner, map)
                }
                else -> {
                    for ((k, v) in opackRoot) map[k] = v
                }
            }
        } else {
            val root = try {
                BplistCodec.decode(bodyBytes) as? Map<*, *>
            } catch (e: Exception) {
                onDebugLog("CarPlayVideoSettings bplist decode failed: ${e.javaClass.simpleName}")
                return CommandHandling(null, true)
            } ?: return CommandHandling(null, true)
            unwrapBplistTreeInto(root, map)
        }

        val type = map["type"] as? String ?: ""
        val kind = map["kind"] as? String
        val messageId = map["messageID"] as? Number
        val params = (map["params"] as? Map<*, *>)?.let { p ->
            LinkedHashMap<String, Any?>(p.size).apply {
                for ((k, v) in p) this[k.toString()] = v
            }
        } ?: emptyMap()
        var transportStatus = 0

        // （参照实现 mb4.java:228-251）对端的 response / notification 不进类型分派，
        // 带 property 与 value 就写入属性表；状态 0、没有内层应答。
        if (kind == "response" || kind == "notification") {
            val property = map["property"] as? String
            if (property != null && map.containsKey("value")) {
                synchronized(properties) { properties[property] = map["value"] }
                onDebugLog("CarPlayVideoSettings peer property=$property value=${map["value"]}")
            }
            return CommandHandling(null, false, 0)
        }

        onDebugLog("CarPlayVideoSettings rx streamID=$streamId type=$type kind=${kind ?: "direct"}")
        val responseMap: Map<String, Any?>? = when (type) {
            "insertPlayQueueItem" -> {
                // 参照实现 lx1.u（lx1，字节码 2396-2754）：会话已关回 -1；url 不合法回 -50；起始位置必须 >= 0 否则回 -50；
                // 然后在播放线程上同步入队（gc case 0），返回值就是应答状态。
                val url = extractUrl(map) ?: extractUrl(params)
                val startPosition = extractStartPosition(map, params)
                var insertStatus = 0
                if (closed.get()) {
                    onDebugLog("CarPlayVideoSettings insert rejected: video session closed")
                    insertStatus = -1
                } else if (url.isNullOrBlank() || !validateVideoUrl(url)) {
                    onDebugLog("CarPlayVideoSettings insert rejected url=${url?.take(48)} (scheme/host/userinfo)")
                    insertStatus = -50
                } else if (startPosition < 0.0 || startPosition.isNaN() || startPosition.isInfinite()) {
                    onDebugLog("CarPlayVideoSettings insert rejected: invalid start position $startPosition")
                    insertStatus = -50
                } else {
                    // 参照实现 mb4.java:414-471：条目按 item.uuid 识别，itemAfter 也是 uuid（mb4.g()）；
                    // 命令层的 metadata（title / artist / album）进媒体项；缺 uuid 的条目按地址识别。
                    insertStatus = insertUrlItem(
                        uuid = extractUuid(map["item"]),
                        url = url,
                        startPositionSec = startPosition,
                        metadata = map["metadata"] as? Map<*, *>,
                        itemAfter = extractUuid(map["itemAfter"]),
                        streamId = streamId,
                    )
                }
                transportStatus = insertStatus
                if (kind == "request" && messageId != null) {
                    if (insertStatus == 0) okResponse(messageId, emptyMap()) else errorResponse(messageId, insertStatus)
                } else {
                    null
                }
            }
            "removePlayQueueItem" -> {
                // （参照实现 mb4.java:260-266 + v6.java:376-399）按 item.uuid 删除；
                // uuid 缺失 = 全清；找不到 -43。同样在播放线程上同步执行并回状态。
                val uuid = extractUuid(map["item"])
                onDebugLog("CarPlayVideoSettings remove uuid=${uuid ?: "missing/all"}")
                transportStatus = removeQueueItem(uuid)
                if (kind == "request" && messageId != null) {
                    if (transportStatus == 0) okResponse(messageId, emptyMap()) else errorResponse(messageId, transportStatus)
                } else {
                    null
                }
            }
            "setRate" -> {
                // 参照实现 mb4（字节码 921-1053）：rate 缺失→0.0；0 < rate <= 4.0 才执行（nc：0 暂停、>0 设速播放），
                // 应答 status 取执行结果；否则跳过执行，应答 status 沿用默认 -50（sync 请求回 -50，async 不回）
                val rate = (map["rate"] as? Number ?: params["rate"] as? Number)?.toDouble() ?: 0.0
                var status = -50
                if (isSetRateExecutable(rate)) {
                    status = setPlaybackRate(rate)
                } else {
                    onDebugLog("CarPlayVideoSettings setRate skipped rate=$rate (merchant range 0<rate<=4)")
                }
                transportStatus = status
                if (kind == "request" && messageId != null) {
                    if (status == 0) okResponse(messageId, emptyMap()) else errorResponse(messageId, status)
                } else {
                    null
                }
            }
            "seek" -> {
                // 参照实现 mb4（字节码 1750-2088）：seek 字段 time={value,timescale}；value/timescale 缺失或非 Number，
                // 或 timescale<=0，或 seconds<0/非有限 → status -50（不执行）；旧 position 兼容路径同样受校验。
                val timeMap = (map["time"] as? Map<*, *>) ?: (params["time"] as? Map<*, *>)
                var status = 0
                var seekSec: Double? = null
                if (timeMap != null) {
                    val value = (timeMap["value"] as? Number)?.toDouble()
                    val scale = (timeMap["timescale"] as? Number)?.toDouble()
                    if (value == null || scale == null || scale <= 0.0) {
                        status = -50
                    } else {
                        val seconds = value / scale
                        if (seconds.isNaN() || seconds.isInfinite() || seconds < 0.0 || seconds > Double.MAX_VALUE) {
                            status = -50
                        } else {
                            seekSec = seconds
                        }
                    }
                } else {
                    val position = (map["position"] as? Number ?: params["position"] as? Number)?.toDouble()
                    if (position == null || position.isNaN() || position.isInfinite() || position < 0.0) {
                        status = -50
                    } else {
                        seekSec = position
                    }
                }
                if (status == 0) {
                    // （参照实现 rc.l(-1, nc(…, 0))，mb4.java:362-395）执行结果就是应答状态
                    status = seekTo(seekSec ?: 0.0)
                } else {
                    onDebugLog("CarPlayVideoSettings seek rejected: invalid time/position (merchant -50)")
                }
                transportStatus = status
                if (kind == "request" && messageId != null) {
                    if (status == 0) okResponse(messageId, emptyMap()) else errorResponse(messageId, status)
                } else {
                    null
                }
            }
            "stop" -> {
                stopPlayback("command stop")
                if (kind == "request" && messageId != null) okResponse(messageId, emptyMap()) else null
            }
            "playbackInfo" -> {
                if (kind == "request" && messageId != null) {
                    okResponse(messageId, currentPlaybackInfo())
                } else {
                    null
                }
            }
            "property" -> {
                // （参照实现 mb4.java:273-293）缺属性名 k(.., -50)；只认 selectedMediaArray，
                // 其它记 unsupported property 并 k(.., -4)；否则 l(.., {value: 存下的值或空数组})。
                val property = map["property"] as? String
                val code = when {
                    property == null -> -50
                    property != "selectedMediaArray" -> {
                        onDebugLog(
                            "CarPlayVideoSettings unsupported property id=${messageId ?: "missing"} property=$property",
                        )
                        -4
                    }
                    else -> 0
                }
                transportStatus = code
                when {
                    code != 0 -> if (kind == "request" && messageId != null) errorResponse(messageId, code) else null
                    kind == "request" && messageId != null -> {
                        val stored = if (property == null) null else synchronized(properties) { properties[property] }
                        okResponse(messageId, linkedMapOf("value" to (stored ?: emptyList<Any?>())))
                    }
                    else -> null
                }
            }
            "setProperty" -> {
                // （参照实现 mb4.java:476-495）j0[property] = value。参照实现这条只回传输状态
                // （lb4(0, null, 3)，没有属性名 lb4(-50, null, 2)），没有内层应答。
                val property = map["property"] as? String
                if (property == null) {
                    transportStatus = -50
                } else {
                    val value = map["value"]
                    synchronized(properties) { properties[property] = value }
                    onDebugLog("CarPlayVideoSettings setProperty property=$property value=$value")
                }
                null
            }
            "authorizeItem", "streamingKey" -> {
                // （参照实现 mb4.java:166-202）认领但明确拒绝，记 unsupported type，请求回 -4
                transportStatus = -4
                onDebugLog("CarPlayVideoSettings unsupported type=$type")
                if (kind == "request" && messageId != null) errorResponse(messageId, -4) else null
            }
            else -> {
                transportStatus = -4
                onDebugLog("CarPlayVideoSettings unsupported type=$type")
                if (kind == "request" && messageId != null) errorResponse(messageId, -4) else null
            }
        }
        // 参照实现 mb4.p()：内层恒为 bplist；sendMessageAsIs 时外层是 OPACK messageType=2。
        val response = responseMap?.let { map ->
            val innerBplist = BplistCodec.encode(map)
            if (sendMessageAsIs) {
                OpackCodec.encodeDictionary(linkedMapOf("data" to innerBplist, "messageType" to 2L))
            } else {
                BplistCodec.encode(linkedMapOf("params" to linkedMapOf("data" to innerBplist)))
            }
        }
        return CommandHandling(response, false, transportStatus)
    }

    /**
     * （参照实现 lx1，字节码 2433-2633 → gc case 0）网关在位时把手机侧 URL 改写成本地网关 URL
     * 并把改写后的地址再校验一次，然后在播放线程上同步入队，返回值就是应答状态码。
     * 已关闭 / 无播放器 / 线程不活 / 超时 / 异常都是 -1（参照实现 rc.l 的默认值）。
     */
    private fun insertUrlItem(
        uuid: String?,
        url: String,
        startPositionSec: Double,
        metadata: Map<*, *>?,
        itemAfter: String?,
        streamId: Long,
    ): Int {
        val gateway = proxyGateway
        val playUrl: String = if (gateway == null) {
            url
        } else {
            try {
                gateway.urlFor(URI(url))
            } catch (e: IllegalStateException) {
                // 网关自身已关（参照实现 eb4.java:55-59）：按关闭态回 -1，不回退成直连地址
                onDebugLog("CarPlayVideoSettings insert rejected: video gateway closed")
                return -1
            } catch (e: IllegalArgumentException) {
                onDebugLog(
                    "CarPlayVideoSettings insert rejected url=${url.take(48)} (gateway rewrite ${e.javaClass.simpleName})",
                )
                return -50
            }
        }
        onDebugLog("video playback insert transport=${if (gateway == null) "direct" else "phone-proxy"}")
        if (!validateVideoUrl(playUrl)) {
            // 参照实现 lx1（字节码 2529-2633）：最终交给播放器的地址也要过同一套校验
            onDebugLog("CarPlayVideoSettings insert rejected url=${playUrl.take(48)} (scheme/host/userinfo)")
            return -50
        }
        val entry = UrlQueueEntry(
            mediaId = queueEntryId(uuid, playUrl),
            url = playUrl,
            startMs = (startPositionSec * 1000.0).toLong(),
            title = metadata.stringValue("title"),
            artist = metadata.stringValue("artist"),
            album = metadata.stringValue("album"),
        )
        // 参照实现 rc.l(-1, gc0)：等播放线程执行完，把执行体的返回值交给调用方
        return runOnPlaybackThreadResult(-1) {
            if (closed.get()) return@runOnPlaybackThreadResult -1
            val reused = player != null
            val current = player ?: playerFactory()?.also { player = it } ?: return@runOnPlaybackThreadResult -1
            try {
                insertOnPlaybackThread(current, entry, itemAfter, streamId)
            } finally {
                // 这一趟新建的播放器没留住条目（-43 / -50 / 执行异常）就不留空播放器。参照实现 rc.H 建了就留着，
                // 但 v2 把「有播放器」当「播放活跃」（屏蔽触摸），不能留一个什么都不播的。
                if (!reused && urlQueue.size == 0) stopPlayback("insert rejected")
            }
        }
    }

    /**
     * 参照实现 gc case 0 的执行体（gc，字节码 953-1461，播放线程）：
     * 1. itemAfter 非空、不等于自身 id、也不在队列 → -43（:1026-1045，三条 if-nez 都是「为真就跳到 :cond_388」）；
     *    itemAfter 等于自身 id → -50（:1047-1056，在不在队列都一样）；
     * 2. 队列里已有同 id 的条目 → 先从播放器和队列移除（:1058-1079，同 uuid 再插入 = 替换）；
     * 3. itemAfter 为空插到下标 0，否则插到它后面（:1081-1100；走到这里时它一定在队列里，:1098 那条 -43 取不到）；
     * 4. 队列原先为空、或主 Surface 还没认领（参照实现是 !rc.G：v8 初值 1，非空且已认领时清 0，:1299-1314）
     *    → 认领主 Surface、seekTo(下标, 起始位置)、prepare()，否则只入队（:1340-1346）。
     *    播放器的多条目列表用 addMediaItem(下标, 条目) 维护，与 [urlQueue] 按下标对齐。
     */
    private fun insertOnPlaybackThread(
        current: UrlPlayer,
        entry: UrlQueueEntry,
        itemAfter: String?,
        streamId: Long,
    ): Int {
        // gc（字节码 1026-1045）：itemAfter 非空、不是自己、也不在队列 → -43（if-nez 三连，三条都「为真就跳到 :cond_388」）
        if (itemAfter != null && itemAfter != entry.mediaId && urlQueue.indexOf(itemAfter) < 0) return -43
        // gc（字节码 1047-1056）：no1.c(itemAfter, id) 为真 → -50
        if (itemAfter == entry.mediaId) return -50
        val existing = urlQueue.indexOf(entry.mediaId)
        if (existing >= 0) {
            current.removeMediaItem(existing)
            urlQueue.removeAt(existing)
        }
        val index = if (itemAfter == null) 0 else urlQueue.indexOf(itemAfter) + 1
        if (index < 0) return -43
        val start = urlQueue.size == 0 || !mainSurfaceClaimed
        currentItemUrl = entry.url
        current.addMediaItem(index, entry)
        urlQueue.add(index, entry)
        if (start) {
            claimMainSurfaceFor(current)
            current.seekTo(index, entry.startMs)
            current.prepare()
            // v2 既有行为：起播即播。参照实现 insert 不动 playWhenReady，等手机 setRate>0 才动。
            current.setPlayWhenReady(true)
        }
        currentStreamId = streamId
        onDebugLog("CarPlay video inserted id=${entry.mediaId} index=$index url=${entry.url} queued=${urlQueue.size}")
        return 0
    }

    /** 参照实现 v6.java:376-399（经 rc.l(-1, …) 在播放线程上执行）：uuid 空 = 全清；找不到 -43；删到队列空就停播释放。 */
    private fun removeQueueItem(uuid: String?): Int = runOnPlaybackThreadResult(-1) {
        if (closed.get()) return@runOnPlaybackThreadResult -1
        if (uuid == null) {
            // 参照实现 rc.r("remove-all")：整表清掉并释放
            stopPlayback("removePlayQueueItem")
            return@runOnPlaybackThreadResult 0
        }
        val index = urlQueue.indexOf(uuid)
        if (index < 0) return@runOnPlaybackThreadResult -43
        player?.removeMediaItem(index)
        urlQueue.removeAt(index)
        if (urlQueue.size == 0) stopPlayback("removePlayQueueItem")
        0
    }

    /** 单测用：队列里条目的 id（uuid，缺 uuid 时是地址）顺序。 */
    internal fun queueUuidsForTest(): List<String> = urlQueue.ids()

    /** 参照实现 rc.a(t11)（rc.java:106-138）：未认领时才认领。v2 宿主约定拿不到有效 Surface 会自行撤销，所以认领成功才置标志。 */
    private fun claimMainSurfaceFor(current: UrlPlayer) {
        if (mainSurfaceClaimed) return
        if (current.claimMainSurface()) {
            mainSurfaceClaimed = true
            onDebugLog("CarPlay video playback claimed main Surface for $currentItemUrl")
        }
    }

    /** 参照实现 rc.n()（rc.java:471-498）：在播放线程上建 ExoPlayer 并挂 qc 的监听；宿主拿不到 Context 回 null。 */
    private fun createExoPlayer(): UrlPlayer? {
        val ctx = contextProvider() ?: return null
        val created = ExoPlayer.Builder(ctx).build()
        created.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        // 监听回调跑在建播放器的线程上，也就是播放线程
        created.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        // 参照实现 qc.java:30-55：ENDED 直接释放播放器并恢复 Surface，不发通知
                        stopPlayback("ENDED")
                    }
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    // 参照实现 qc.java:37-55：记日志后 rc.g() 释放播放器并恢复镜像主 Surface。
                    // 参照实现 qc.java:40-46：item= 取播放器当前 MediaItem 的完整 URI（与其它日志一样不截断），取不到为 none
                    val message = "CarPlay URL video playback failed code=${error.errorCode} " +
                        "item=${playerErrorItem(
                            created.currentMediaItem?.localConfiguration?.uri?.toString(),
                            currentItemUrl)}"
                    onDebugLog(message)
                    Log.e(TAG, message, error)
                    stopPlayback("ERROR")
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    // 参照实现 qc.java:16-27（qc.B）：自动切到下一条时，这一条带起始位置才 seek 过去
                    val seekMs = autoTransitionSeekMs(reason, mediaItem?.mediaId?.let { urlQueue.startMsOf(it) })
                        ?: return
                    created.seekTo(created.currentMediaItemIndex, seekMs)
                }
            },
        )
        return ExoUrlPlayer(created)
    }

    /**
     * （参照实现 nc，字节码 45-104，经 rc.l(-1, nc) 在播放线程上执行并回状态）
     * rate == 0 暂停；大于 0 时队列非空且主 Surface 未认领就再认领一次（nc，字节码 71-82 → rc.a），然后设速、播放。
     * 已关闭 / 无播放器 / 线程不活 / 超时 / 异常回 -1。
     */
    private fun setPlaybackRate(rate: Double): Int = runOnPlaybackThreadResult(-1) {
        if (closed.get()) return@runOnPlaybackThreadResult -1
        val current = player ?: return@runOnPlaybackThreadResult -1
        if (rate == 0.0) {
            current.setPlayWhenReady(false)
        } else {
            // 参照实现按「时间轴窗口数 > 0」判，窗口数要 prepare 完成后才有；这里按队列非空判，刚 prepare 时也认领
            if (urlQueue.size > 0) claimMainSurfaceFor(current)
            current.setPlaybackSpeed(rate.toFloat())
            current.setPlayWhenReady(true)
        }
        0
    }

    /** （参照实现 nc，字节码 106-145）seek 到当前条目的位置，在播放线程上执行并回状态。 */
    private fun seekTo(seconds: Double): Int = runOnPlaybackThreadResult(-1) {
        if (closed.get()) return@runOnPlaybackThreadResult -1
        val current = player ?: return@runOnPlaybackThreadResult -1
        lastKnownPositionSec = seconds
        current.seekToCurrentItem((seconds.coerceAtLeast(0.0) * 1000.0).toLong())
        0
    }

    /** [UrlPlayer] 的生产实现：每个方法对应参照实现 k0 / t11 上的一个调用。 */
    private inner class ExoUrlPlayer(override val exoPlayer: ExoPlayer) : UrlPlayer {
        override fun addMediaItem(index: Int, entry: UrlQueueEntry) {
            // 参照实现 t11.r(I, List) = addMediaItems(下标, [条目])
            exoPlayer.addMediaItem(index, toMediaItem(entry))
        }

        override fun removeMediaItem(index: Int) = exoPlayer.removeMediaItem(index) // 参照实现 k0.A0(I)

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) =
            exoPlayer.seekTo(mediaItemIndex, positionMs) // 参照实现 k0.O0(J, I)

        override fun seekToCurrentItem(positionMs: Long) = exoPlayer.seekTo(positionMs) // 参照实现 t11.F1(a0(), …)

        override fun prepare() = exoPlayer.prepare() // 参照实现 t11.b()

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            exoPlayer.playWhenReady = playWhenReady // 参照实现 t11.i(Z)
        }

        override fun setPlaybackSpeed(speed: Float) = exoPlayer.setPlaybackSpeed(speed) // 参照实现 t11.d(uu2)

        override fun claimMainSurface(): Boolean {
            // 必须限定到外层：本类里同名的成员函数会优先于外层构造属性 claimMainSurface
            val surface = this@CarPlayVideoPlaybackController.claimMainSurface() ?: return false
            if (!surface.isValid) return false
            exoPlayer.setVideoSurface(surface)
            return true
        }

        override fun release() {
            runCatching { exoPlayer.stop() }
            runCatching { exoPlayer.clearVideoSurface() }
            runCatching { exoPlayer.release() }
        }
    }

    /**
     * 参照实现 u6.java：返回键 → 向 RCS 传输发送通知 {kind:"notification", type:"videoPlayerBackButtonEvent"}。
     * 无进行中的视频播放时返回 false（交回宿主默认返回处理）。
     */
    fun sendBackButtonEvent(): Boolean {
        if (closed.get()) return false
        if (!playbackActiveForBackEvent()) {
            onDebugLog("CarPlayVideoSettings back event skipped: no active playback")
            return false
        }
        val map = LinkedHashMap<String, Any?>()
        map["kind"] = "notification"
        map["type"] = "videoPlayerBackButtonEvent"
        val opack = OpackCodec.encodeDictionary(map)
        val body = BplistCodec.encode(linkedMapOf("params" to linkedMapOf("data" to opack)))
        // （参照实现 u6.java:448-538）有 RTSP 传输（mb4.g0）走 RTSP；没有 RTSP 但见过
        // APTransport 传输（mb4.f0）就发 asyn/comm 帧；两种都没见过则跳过。
        val rtspId = rtspStreamId
        if (rtspId != null) {
            onDebugLog("CarPlayVideoSettings tx back event transport=rtsp streamID=$rtspId")
            return sendStreamCommand(rtspId, body)
        }
        val group = acceptedGroupId ?: observedGroupId
        if (group != null) {
            val frame = ApTransport.encode(ApTransport.ASYN, group, ApTransport.COMM, 0, 0, body)
            onDebugLog(
                "CarPlayVideoSettings tx back event transport=APTransport " +
                    "group=${java.lang.Long.toUnsignedString(group)}",
            )
            val sent = sendSharedApTransport(frame)
            if (!sent) {
                onDebugLog("CarPlayVideoSettings back event write failed; playback remains active until teardown")
            }
            return sent
        }
        onDebugLog("CarPlayVideoSettings back event skipped: no RCS transport has been observed")
        return false
    }

    /** 参照实现 ScreenMain：本地停止视频（audio-only），不发 TEARDOWN。 */
    fun onScreenMain() {
        if (player == null && !mainSurfaceClaimed) {
            onDebugLog("CarPlayVideoSettings ScreenMain ignored: no active playback")
            return
        }
        stopPlayback("ScreenMain audio-only local stop")
    }

    /** 参照实现 ft2.java:453-461（ft2.y）：含回车或换行即拒绝。 */
    internal fun containsLineBreak(url: String): Boolean = url.indexOf('\r') >= 0 || url.indexOf('\n') >= 0

    /**
     * （参照实现 lx1，字节码 2527-2660）地址用 java.net.URI 严格解析，含空格、制表符、
     * 非法字符的地址直接不合法（裸回车换行另由 ft2.y 拦）；再要求绝对地址、scheme 小写后属 {http, https}、
     * host 非空且非全空白、无 userInfo。不再用 android.net.Uri.parse（它从不抛异常，解析得松）。
     */
    internal fun validateVideoUrl(url: String): Boolean {
        if (containsLineBreak(url)) return false
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            return false
        }
        return isValidHttpUrl(uri)
    }

    fun onVehicleMoving(speedKmh: Int) {
        if (speedKmh > 0 && (player != null || mainSurfaceClaimed)) {
            stopPlayback("vehicle moving safety stop (speed=$speedKmh)")
        }
    }

    internal fun isPlaybackActiveForTest(): Boolean = isPlaybackActive()

    /**
     * 参照实现 hz.D()（hz，字节码 0-60 / 937-957）：!closed && (任一 mb4.d() 流活跃 || 专用 mb4(P0).d() 活跃)。
     * mb4.d() = !i0(teardown) && rc.G（认领标志，rc.a() 首次调用就置位，rc.java:109-110）。v2：播放器已创建或主 Surface 已认领即视为活跃。
     * rz.onTouch（rz，字节码 91-108）在 b1.D() 为 true 时直接 return（视频播放态屏蔽触摸）。
     */
    fun isPlaybackActive(): Boolean = player != null || mainSurfaceClaimed

    private fun unwrapBplistTreeInto(root: Map<*, *>, out: MutableMap<String, Any?>) {
        for ((k, v) in root) out[k.toString()] = v
        val outerParams = out["params"] as? Map<*, *>
        val innerDataBytes = outerParams?.get("data") as? ByteArray ?: return
        val innerMap = runCatching { BplistCodec.decode(innerDataBytes) as? Map<*, *> }.getOrNull() ?: return
        for ((k, v) in innerMap) out[k.toString()] = v
    }

    private fun stopPlayback(reason: String) {
        onDebugLog("CarPlay video playback stopping reason=$reason claimed=$mainSurfaceClaimed")
        runOnPlaybackThreadSync { releasePlaybackResources() }
    }

    private fun releasePlaybackResources() {
        player?.let { current -> runCatching { current.release() } }
        player = null
        currentItemUrl = null
        urlQueue.clear()
        lastKnownPlaybackRate = 0.0
        currentStreamId = null
        if (mainSurfaceClaimed) {
            mainSurfaceClaimed = false
            runCatching { releaseMainSurface() }
        }
    }

    private fun currentPlaybackInfo(): Map<String, Any?> {
        runOnPlaybackThreadSync {
            player?.exoPlayer?.let { player ->
                val durMs = player.duration
                if (durMs > 0 && durMs != C.TIME_UNSET) {
                    lastKnownDurationSec = durMs / 1000.0
                }
                val positionMs = player.currentPosition.coerceAtLeast(0L)
                lastKnownPositionSec = positionMs / 1000.0
                // 参照实现 kc.java:49-56：缓冲位置不小于（钳到不小于 0 的）当前播放位置
                lastKnownBufferedSec = maxOf(player.bufferedPosition, positionMs) / 1000.0
                // 参照实现 kc.java:59、75：playWhenReady 且非 IDLE 为「播放态」，此时 seekableTimeRanges 还要求 t11.z()。
                // t11 没有覆写 z()，kc（字节码 212）实际调的是 k0.z()（k0.java:559-562），读的是 wy3.h。wy3 即 media3 的
                // Timeline.Window：b()（= Window.set）的第 1 个布尔是 isDynamic、第 2 个是 isSeekable（wy3 里
                // p10→h、p11→i；e22.java:34 即 PlaceholderTimeline 传的是 false, true；tj3.java:87 第 1 个传 isDynamic
                // 字段）。所以 h 是 isDynamic，z() 对应 isCurrentMediaItemDynamic；isCurrentMediaItemSeekable 是读 i 的
                // k0.p0()，参照实现这条路径没有用它。
                val active = player.playWhenReady && player.playbackState != Player.STATE_IDLE
                lastKnownPlaybackActive = active
                lastKnownDynamic = player.isCurrentMediaItemDynamic
                // 参照实现 kc.java:65、82：readyToPlay = 播放状态 == READY
                lastKnownPlaybackReady = player.playbackState == Player.STATE_READY
                // 参照实现 kc（字节码 122-169；kc.java:59-64 的局部变量 d 在部分分支未赋值，是工具输出的失真）
                lastKnownPlaybackRate = playbackInfoRate(active, player.playbackState, player.playbackParameters.speed)
            }
        }
        // 无播放器时参照实现返回默认快照 rc.M（rc.java:66），见 playbackInfoSnapshot
        return playbackInfoSnapshot(
            hasPlayer = player != null,
            durationSec = lastKnownDurationSec,
            positionSec = lastKnownPositionSec,
            rate = lastKnownPlaybackRate,
            bufferedSec = lastKnownBufferedSec,
            active = lastKnownPlaybackActive,
            ready = lastKnownPlaybackReady,
            dynamic = lastKnownDynamic,
        )
    }

    /**
     * （参照实现 rc.l，rc.java:395-431）把 operation 交给播放线程并等它执行完，返回它的状态码。
     * 已在播放线程上就直接执行。线程不活 / 投递失败回 [defaultValue]；等不到（[playbackOpTimeoutMs]）记
     * "CarPlay video playback operation timed out" 后回已设的结果或 [defaultValue]；执行抛异常记
     * "CarPlay video playback operation failed" 后回 [defaultValue]；等待被打断则恢复中断标志。
     */
    private fun runOnPlaybackThreadResult(defaultValue: Int, operation: () -> Int): Int {
        if (executor.onPlaybackThread()) {
            return runCatching(operation)
                .onFailure { logPlaybackOpFailure("CarPlay video playback operation failed", it) }
                .getOrDefault(defaultValue)
        }
        val result = AtomicReference<Int?>(defaultValue)
        val failure = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(1)
        val posted = executor.post(
            task = {
                try {
                    result.set(operation())
                } catch (t: Throwable) {
                    failure.set(t)
                }
            },
            done = { done.countDown() },
        )
        if (!posted) return defaultValue
        try {
            if (!done.await(playbackOpTimeoutMs, TimeUnit.MILLISECONDS)) {
                logPlaybackOpTimeout()
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        failure.get()?.let { logPlaybackOpFailure("CarPlay video playback operation failed", it) }
        return result.get() ?: defaultValue
    }

    private fun logPlaybackOpFailure(message: String, error: Throwable) {
        onDebugLog("$message: ${error.javaClass.name}: ${error.message}")
        runCatching { Log.w(TAG, message, error) }
    }

    private fun logPlaybackOpTimeout() {
        onDebugLog("CarPlay video playback operation timed out")
        runCatching { Log.w(TAG, "CarPlay video playback operation timed out") }
    }

    /** 停播 / 释放 / playbackInfo 快照用：到播放线程上执行，最多等 [playbackOpTimeoutMs]；线程不活时什么都不做。 */
    private fun runOnPlaybackThreadSync(action: () -> Unit) {
        val done = CountDownLatch(1)
        val posted = executor.post({ runCatching(action) }, { done.countDown() })
        if (!posted) return
        try {
            done.await(playbackOpTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        activeStreams.values.forEach { runCatching { it.close() } }
        activeStreams.clear()
        executor.shutdown({ releasePlaybackResources() }, playbackOpTimeoutMs)
    }

    private fun okResponse(messageId: Number, response: Map<String, Any?>): Map<String, Any?> =
        linkedMapOf(
            "kind" to "response",
            "messageID" to messageId,
            "response" to response,
        )

    private fun errorResponse(messageId: Number, code: Int): Map<String, Any?> =
        linkedMapOf(
            "kind" to "response",
            "messageID" to messageId,
            "error" to code,
        )

    private fun extractUrl(map: Map<*, *>): String? {
        for (key in URL_KEYS) {
            (map[key] as? String)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val item = map["item"] as? Map<*, *>
        if (item != null) {
            for (key in URL_KEYS) {
                (item[key] as? String)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        val items = map["items"] as? List<*>
        val first = items?.firstOrNull() as? Map<*, *>
        if (first != null) {
            for (key in URL_KEYS) {
                (first[key] as? String)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return null
    }

    /** 参照实现 mb4.g(Object)：uuid 字符串原样；map 取其中的 uuid。 */
    private fun extractUuid(value: Any?): String? = when (value) {
        is String -> value
        is java.util.UUID -> value.toString()
        is Map<*, *> -> extractUuid(value["uuid"])
        else -> null
    }

    /**
     * 参照实现 mb4.java:432-434：起始位置取条目里的 Start-Position（秒），缺失或不是 Number 按 0；
     * 后两个键是 v2 既有的兼容项。
     */
    private fun extractStartPosition(map: Map<String, Any?>, params: Map<String, Any?>): Double =
        (((map["item"] as? Map<*, *>)?.get("Start-Position") as? Number)
            ?: map["startPosition"] as? Number
            ?: params["startPosition"] as? Number)?.toDouble() ?: 0.0

    private fun findBplistMagic(data: ByteArray): Int {
        if (data.size < 8) return -1
        for (i in 0..(data.size - 8)) {
            if (data[i] == 'b'.code.toByte() &&
                data[i + 1] == 'p'.code.toByte() &&
                data[i + 2] == 'l'.code.toByte() &&
                data[i + 3] == 'i'.code.toByte() &&
                data[i + 4] == 's'.code.toByte() &&
                data[i + 5] == 't'.code.toByte() &&
                data[i + 6] == '0'.code.toByte() &&
                data[i + 7] == '0'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    /**
     * 播放线程的生产实现（参照实现 rc.E = HandlerThread，rc.F = Handler）。首次用到时才建线程；
     * [shutdown] 之后不再建。JVM 单测里 HandlerThread 是 android.jar 的桩，建不出来，调用方拿到 false 走默认值。
     */
    private class HandlerPlaybackExecutor : PlaybackExecutor {
        private val lock = Any()
        private var thread: HandlerThread? = null
        private var handler: Handler? = null
        private var quit = false

        private fun obtain(): Pair<HandlerThread, Handler>? {
            val liveThread = thread
            val liveHandler = handler
            if (liveThread != null && liveHandler != null && liveThread.isAlive) return liveThread to liveHandler
            return synchronized(lock) {
                if (quit) return null
                val t = thread
                val h = handler
                if (t != null && h != null && t.isAlive) return t to h
                try {
                    val created = HandlerThread("carplay-video-playback", -4).apply { start() }
                    val createdHandler = Handler(created.looper)
                    thread = created
                    handler = createdHandler
                    created to createdHandler
                } catch (t: Throwable) {
                    runCatching { Log.w(TAG, "playbackThread unavailable: ${t.javaClass.simpleName}") }
                    null
                }
            }
        }

        override fun onPlaybackThread(): Boolean = Thread.currentThread() === thread

        override fun post(task: () -> Unit, done: () -> Unit): Boolean {
            val (target, targetHandler) = obtain() ?: return false
            if (!target.isAlive) return false
            if (Thread.currentThread() === target) {
                try {
                    task()
                } finally {
                    done()
                }
                return true
            }
            return targetHandler.post {
                try {
                    task()
                } finally {
                    done()
                }
            }
        }

        override fun shutdown(finalTask: () -> Unit, timeoutMs: Long) {
            val (target, targetHandler) = synchronized(lock) {
                quit = true
                val t = thread
                val h = handler
                thread = null
                handler = null
                t to h
            }
            if (target == null || targetHandler == null) return
            if (Thread.currentThread() === target) {
                finalTask()
            } else {
                val latch = CountDownLatch(1)
                val posted = targetHandler.post {
                    try {
                        finalTask()
                    } finally {
                        latch.countDown()
                    }
                }
                if (posted) {
                    try {
                        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                } else {
                    finalTask()
                }
            }
            runCatching { target.quitSafely() }
        }
    }

    companion object {
        /** 参照实现 qc.java:40-46：出错日志的 item= 取当前 MediaItem 的 URI（this.a.B()），为空回退到本次起播的 URL，再为 none。 */
        internal fun playerErrorItem(mediaItemUri: String?, fallbackUrl: String?): String {
            val item = mediaItemUri?.takeIf { it.isNotBlank() }
                ?: fallbackUrl?.takeIf { it.isNotBlank() }
            return item ?: "none"
        }

        private const val TAG = "xcertplay-usb"
        private const val STREAM_TYPE_DATA = 130
        private const val DATASTREAM_OUTPUT_KEY = "DataStream-Output-Encryption-Key"
        private const val DATASTREAM_INPUT_KEY = "DataStream-Input-Encryption-Key"
        private const val MAX_DATASTREAM_BUFFER_BYTES = ApTransport.MAX_PAYLOAD + ApTransport.HEADER_BYTES
        private const val MAX_ENCRYPTED_BUFFER_BYTES = 0xFFFF + 18
        const val UUID_VIDEO_TRANSPORT = "BB493F61-A6B8-4769-8D74-80C23A9F71C4"
        const val UUID_VIDEO_SETTINGS = "A6B27562-B43A-4F2D-B75F-82391E250194"

        /**
         * 参照实现 mb4（字节码 1010-1026）：0 < rate <= 4.0 才执行（NaN、<=0、>4 都跳过）。
         */
        internal fun isSetRateExecutable(rate: Double): Boolean = rate > 0.0 && rate <= 4.0

        /** （参照实现 lx1，字节码 2529-2628）绝对地址、scheme 小写后属 {http, https}、host 非空且非全空白、无 userInfo。 */
        internal fun isValidHttpUrl(uri: URI): Boolean {
            if (!uri.isAbsolute) return false
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host ?: return false
            return host.isNotBlank() && uri.userInfo == null
        }

        /** 参照实现 gc（字节码 983-1013）：条目 id 取 uuid；uuid 为 null 或全空白时取地址。 */
        internal fun queueEntryId(uuid: String?, url: String): String =
            if (uuid != null && !uuid.isBlank()) uuid else url

        /**
         * 参照实现 qc.java:16-27（qc.B）：播放器自动切到某条目时，这一条的起始位置大于 0 才 seek 过去；
         * 手动 seekTo / removeMediaItem 引发的切条（reason 不是 AUTO）或起始位置为 0 返回 null，不 seek。
         */
        internal fun autoTransitionSeekMs(reason: Int, startMs: Long?): Long? =
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && startMs != null && startMs > 0L) startMs else null

        /**
         * （参照实现 gc，字节码 1234-1297）MediaItem = { mediaId = 条目 id, uri, mimeType = "application/x-mpegURL",
         * metadata = 命令层 metadata 里的 title / artist / album }。mimeType 必须声明：media3 选媒体源时
         * （DefaultMediaSourceFactory → Util.inferContentTypeForUriAndMimeType）没有 mimeType 就只看地址最后一段的后缀，
         * 而网关地址的最后一段是 36 进制 id、没有后缀，会被当成渐进式媒体而播不起来。
         */
        private fun toMediaItem(entry: UrlQueueEntry): MediaItem = MediaItem.Builder()
            .setMediaId(entry.mediaId)
            .setUri(entry.url)
            .setMimeType(entry.mimeType)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(entry.title)
                    .setArtist(entry.artist)
                    .setAlbumTitle(entry.album)
                    .build(),
            )
            .build()

        /** 参照实现 gc（字节码 1103-1170）（键常量在 :70-74）：metadata 里的 title / artist / album 只认字符串。 */
        private fun Map<*, *>?.stringValue(key: String): String? = this?.get(key) as? String

        /**
         * 专用监听地址选择（参照实现 e7.java:2406-2416 → eh.java:38/92-97）：
         *  primary  = wireless ? "::" : (local ?: 按远端族选 "::"/"0.0.0.0")；IPv4 → "0.0.0.0"
         *  secondary = primary 为 IPv6 any-local("::") ? null : (primary 为 IPv6 ? "0.0.0.0" : "::")
         */
        internal fun dedicatedBindAddresses(
            wireless: Boolean,
            local: InetAddress?,
            remote: InetAddress?,
        ): Pair<InetAddress, InetAddress?> {
            val bindAddress: InetAddress = if (wireless) {
                InetAddress.getByName("::")
            } else {
                local ?: when (remote) {
                    is Inet6Address -> InetAddress.getByName("::")
                    else -> InetAddress.getByName("0.0.0.0")
                }
            }
            val primary: InetAddress =
                if (bindAddress is Inet4Address) InetAddress.getByName("0.0.0.0") else bindAddress
            val secondary: InetAddress? = when {
                primary is Inet6Address && primary.isAnyLocalAddress -> null
                primary is Inet6Address -> InetAddress.getByName("0.0.0.0")
                else -> InetAddress.getByName("::")
            }
            return primary to secondary
        }
    }
}

/**
 * （参照实现 gc，字节码 1103-1297）进播放队列的一条 URL 视频。
 * 不直接存 MediaItem：JVM 单测里 android.net.Uri 是桩，构不出 MediaItem 与 ExoPlayer。
 *
 * @property mediaId 条目 id：有 uuid 用 uuid，缺 uuid 用地址（gc，字节码 983-1013）；itemAfter 与删除都按它匹配
 * @property startMs 起始位置（毫秒）：入队时 seekTo 用，自动切到这一条时再 seek 一次（qc.B）
 * @property title / artist / album 命令层 metadata 里的字符串，缺失为 null
 */
internal data class UrlQueueEntry(
    val mediaId: String,
    val url: String,
    val startMs: Long,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
) {
    /** 参照实现 k62(uri, "application/x-mpegURL", …)：媒体项固定声明 HLS 类型，不靠地址后缀判类型。 */
    val mimeType: String get() = MimeTypes.APPLICATION_M3U8
}

/** 播放线程上对播放器的操作面；生产实现 [CarPlayVideoPlaybackController] 内的 ExoPlayer 包装，单测用假实现。 */
internal interface UrlPlayer {
    /** 参照实现 t11.r(I, List)：把条目插到播放器多条目列表的 [index]。 */
    fun addMediaItem(index: Int, entry: UrlQueueEntry)

    /** 参照实现 k0.A0(I) */
    fun removeMediaItem(index: Int)

    /** 参照实现 k0.O0(J, I)：seek 到指定条目的位置。 */
    fun seekTo(mediaItemIndex: Int, positionMs: Long)

    /** 参照实现 t11.F1(a0(), …)：seek 当前条目。 */
    fun seekToCurrentItem(positionMs: Long)

    /** 参照实现 t11.b() */
    fun prepare()

    /** 参照实现 t11.i(Z) */
    fun setPlayWhenReady(playWhenReady: Boolean)

    /** 参照实现 t11.d(uu2) */
    fun setPlaybackSpeed(speed: Float)

    /** 参照实现 rc.a(t11)（rc.java:106-138）把主 Surface 设到播放器，首次调用就置认领标志 rc.G、拿不到有效 Surface 只是不设；本方法约定设上了回 true、拿不到回 false。 */
    fun claimMainSurface(): Boolean

    /** 参照实现 rc.g(t11)：停、清 Surface、释放。 */
    fun release()

    /** 被包装的 ExoPlayer（playbackInfo 读快照用）；没有为 null。 */
    val exoPlayer: ExoPlayer? get() = null
}

/**
 * 03：播放线程的抽象（参照实现 rc.E / rc.F）。生产实现是 HandlerThread + Handler；
 * JVM 单测没有 Looper，换同步执行或可控的假实现。
 */
internal interface PlaybackExecutor {
    /** 当前线程是否就是播放线程（参照实现 rc.java:396 的 no1.c(Looper.myLooper(), F.getLooper())）。 */
    fun onPlaybackThread(): Boolean

    /**
     * 到播放线程上执行 task，结束（正常或抛异常）后回调 done；已在播放线程就直接执行。
     * 线程不活或投递失败返回 false，这时 task 与 done 都不会被调用。
     */
    fun post(task: () -> Unit, done: () -> Unit): Boolean

    /** 关闭：在播放线程上执行 finalTask（最多等 timeoutMs）后退出线程；之后不再接受任务。 */
    fun shutdown(finalTask: () -> Unit, timeoutMs: Long)
}

/** （参照实现 rc.I / J / K，rc.java:93-95）播放队列，与播放器的多条目列表按下标一一对应；增删只在播放线程上做。 */
internal class UrlVideoQueue {
    private val list = ArrayList<UrlQueueEntry>()

    val size: Int get() = synchronized(list) { list.size }

    fun ids(): List<String> = snapshot().map { it.mediaId }

    fun entries(): List<UrlQueueEntry> = snapshot()

    fun indexOf(mediaId: String): Int = synchronized(list) { list.indexOfFirst { it.mediaId == mediaId } }

    fun startMsOf(mediaId: String): Long? =
        synchronized(list) { list.firstOrNull { it.mediaId == mediaId }?.startMs }

    fun add(index: Int, entry: UrlQueueEntry) = synchronized(list) { list.add(index, entry) }

    fun removeAt(index: Int) = synchronized(list) { list.removeAt(index) }

    fun clear() = synchronized(list) { list.clear() }

    private fun snapshot(): List<UrlQueueEntry> = synchronized(list) { list.toList() }
}

/**
 * （参照实现 kc.java:36-96）playbackInfo 里 readyToPlay 与两个时间范围的取值。
 * rc.t(ms)（rc.java:98-104）= {start: 0.0, duration: ms/1000.0}。
 *
 * @param active playWhenReady 且播放状态不是 IDLE
 * @param ready 播放状态 == READY
 * @param dynamic t11.z() = isCurrentMediaItemDynamic（k0.java:559-562，读 wy3.h；依据见 currentPlaybackInfo 的注释）。
 *     注意不是 isCurrentMediaItemSeekable（那是读 wy3.i 的 k0.p0()）。
 */
internal fun playbackInfoStreamState(
    durationSec: Double,
    bufferedSec: Double,
    active: Boolean,
    ready: Boolean,
    dynamic: Boolean,
): Map<String, Any?> {
    fun ranges(seconds: Double): List<Map<String, Any?>> =
        if (seconds > 0.0) listOf(linkedMapOf("start" to 0.0, "duration" to seconds)) else emptyList()
    return linkedMapOf(
        "readyToPlay" to ready,
        "loadedTimeRanges" to ranges(bufferedSec),
        "seekableTimeRanges" to ranges(if (active && !dynamic) 0.0 else durationSec),
    )
}

/**
 * 参照实现 kc（字节码 122-169；kc.java:59-64 的局部变量 d 在部分分支未赋值，是工具输出的失真）：
 * rate 只在「播放态（playWhenReady 且非 IDLE）且未播完（state != ENDED）」时取 playbackParameters.speed，
 * 非播放态或已播完为 0。
 */
internal fun playbackInfoRate(active: Boolean, playbackState: Int, speed: Float): Double =
    if (active && playbackState != Player.STATE_ENDED) speed.toDouble() else 0.0

/**
 * （参照实现 rc.java:66 的默认快照 rc.M，kc.java:39-41 在没有播放器时返回）
 * 没有播放器 → duration / position / rate 全 0、两个时间范围空、readyToPlay=false。
 * 参照实现字节码 mb4:1180-1240：{"info":{duration,position,rate,readyToPlay,loadedTimeRanges,seekableTimeRanges}}
 */
internal fun playbackInfoSnapshot(
    hasPlayer: Boolean,
    durationSec: Double,
    positionSec: Double,
    rate: Double,
    bufferedSec: Double,
    active: Boolean,
    ready: Boolean,
    dynamic: Boolean,
): Map<String, Any?> {
    val scalars = if (hasPlayer) {
        linkedMapOf<String, Any?>("duration" to durationSec, "position" to positionSec, "rate" to rate)
    } else {
        linkedMapOf<String, Any?>("duration" to 0.0, "position" to 0.0, "rate" to 0.0)
    }
    return linkedMapOf(
        "info" to (scalars + playbackInfoStreamState(
            durationSec = if (hasPlayer) durationSec else 0.0,
            bufferedSec = if (hasPlayer) bufferedSec else 0.0,
            active = hasPlayer && active,
            ready = hasPlayer && ready,
            dynamic = hasPlayer && dynamic,
        )),
    )
}
