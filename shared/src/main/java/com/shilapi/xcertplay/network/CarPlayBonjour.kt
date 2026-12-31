package com.shilapi.xcertplay.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import com.carup.car.hs5.Hs5SessionState
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class CarPlayBonjourEndpoint(
    val serviceName: String,
    val host: String,
    val port: Int,
    val bluetoothId: String?,
)

sealed interface CarPlayBonjourEvent {
    data class Resolved(val endpoint: CarPlayBonjourEndpoint) : CarPlayBonjourEvent

    data class Probed(
        val endpoint: CarPlayBonjourEndpoint,
        val attempts: Int,
        val statusLine: String?,
        val error: IOException?,
    ) : CarPlayBonjourEvent
}

/** Pure protocol values shared by the Android runtime and JVM tests. */
object CarPlayBonjourProtocol {
    fun airPlayTxtRecords(
        config: AirPlayConfig,
        identity: AirPlayIdentity,
    ): Map<String, String> = linkedMapOf(
        "deviceid" to config.deviceId,
        "features" to "0x44540380,0x61",
        "flags" to "0x4",
        "model" to config.model,
        "srcvers" to config.sourceVersion,
        "protovers" to "1.1",
        "pi" to identity.pairingId,
        "pk" to identity.publicKeyHex,
    )

    fun connectProbeRequest(
        host: String,
        port: Int,
        sourceVersion: String,
        deviceId: String,
    ): String {
        val unbracketedHost = host.removeSurrounding("[", "]").substringBefore('%')
        require(unbracketedHost.isNotBlank()) { "host must not be blank" }
        require(port in 1..65535) { "port must be in 1..65535" }
        require(sourceVersion.isNotEmpty()) { "sourceVersion must not be empty" }
        require('\r' !in sourceVersion && '\n' !in sourceVersion) {
            "sourceVersion must not contain a line break"
        }
        require('\r' !in unbracketedHost && '\n' !in unbracketedHost) {
            "host must not contain a line break"
        }
        val receiverDeviceId = macAddressToDecimal(deviceId)
        val hostHeader = if (':' in unbracketedHost) {
            "[$unbracketedHost]:$port"
        } else {
            "$unbracketedHost:$port"
        }
        return "GET /ctrl-int/1/connect HTTP/1.1\r\n" +
            "Host: $hostHeader\r\n" +
            "User-Agent: AirPlay/$sourceVersion\r\n" +
            "AirPlay-Receiver-Device-ID: $receiverDeviceId\r\n" +
            "Connection: close\r\n" +
            "\r\n"
    }

    private fun macAddressToDecimal(value: String): String {
        val hexadecimal = value.replace(":", "")
        require(hexadecimal.length == 12 && hexadecimal.all { it.digitToIntOrNull(16) != null }) {
            "deviceId must contain exactly 12 hexadecimal digits"
        }
        return hexadecimal.toLong(16).toString()
    }
}

/**
 * Publishes the accessory AirPlay service and discovers the iPhone's CarPlay control service.
 *
 * The NSD callbacks only enqueue work. Resolution, probing, and [onEvent] all run on the worker
 * started by [start], so a blocking consumer callback never runs on the caller or main thread.
 *
 * 活跃判据 [shouldContinue]（参照实现 `qy` case 3）为假时，各入口丢弃当前这条解析 / 探测后继续轮询，
 * worker 线程只在 [close] 后退出（参照实现 `y8.java:466-508`）。
 * TBOX（[ipv4Only]）下定向端点进 [directedProbes]，同样由 worker 串行探测（参照实现 `p0.java:288-322`）。
 */
class CarPlayBonjour(
    context: Context,
    private val config: AirPlayConfig,
    private val identity: AirPlayIdentity,
    private val advertisedHost: String? = null,
    private val onEvent: (CarPlayBonjourEvent) -> Unit = {},
    private val shouldContinue: () -> Boolean = { true },
    private val ipv4Only: Boolean = false,
    private val acceptExternalProbes: Boolean = ipv4Only,
    private val socketBinder: ((Socket) -> Unit)? = null,
    private val shouldAcceptPeer: (bluetoothId: String?) -> Boolean = { true },
) : Closeable {
    private val nsdManager = (context.applicationContext ?: context)
        .getSystemService(Context.NSD_SERVICE) as NsdManager
    private val services = LinkedBlockingQueue<NsdServiceInfo>(QUEUE_CAPACITY)
    private val seenServices = ConcurrentHashMap<String, Long>()
    /** 参照实现 hy.i0：定向探测去重表，键 `host:port|serviceName`，值 = 投递时刻（ms），TTL 60000、上限 32。 */
    private val externalProbeLastMs = ConcurrentHashMap<String, Long>()
    /** 参照实现 hy.h0：定向探测队列，容量 16，由 worker 串行消费。 */
    private val directedProbes = LinkedBlockingQueue<DirectedProbe>(DIRECTED_QUEUE_CAPACITY)
    private val appContext = context.applicationContext ?: context
    private val lifecycleLock = Any()
    private val localAdvertisedAddress = advertisedHostAddress()

    private var started = false
    @Volatile
    private var closed = false
    private var registrationRequested = false
    private var discoveryRequested = false
    @Volatile
    private var worker: Thread? = null
    @Volatile
    private var activeSocket: Socket? = null

    private val registrationListener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit

        override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
            // 参照实现 fy.java:12-16：注册 / 注销失败日志受 vr0.b 门控
            diagW("AirPlay NSD registration failed code=$errorCode")
        }

        override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

        override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
            diagW("AirPlay NSD unregistration failed code=$errorCode")
        }
    }

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            diagW("CarPlay control discovery failed code=$errorCode")
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            diagW("CarPlay control discovery stop failed code=$errorCode")
        }

        override fun onDiscoveryStarted(serviceType: String) = Unit

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (closed || !shouldContinue()) return
            val name = serviceInfo.serviceName ?: return
            val type = serviceInfo.serviceType ?: CARPLAY_CONTROL_SERVICE_TYPE
            val key = "$type|$name"
            // 参照实现 ey.onServiceFound（ey.java:43-65，ey，字节码 81-211）：淘汰、判重、入队、登记整段在 k0 锁内。
            // 「没见过且去重表未满 64」才入队，入队成功才登记；表满即丢弃，不投递。
            synchronized(lifecycleLock) {
                if (closed) return
                val nowMs = System.nanoTime() / 1_000_000L
                seenServices.entries.removeIf { nowMs - it.value > SEEN_TTL_MILLIS }
                if (
                    !shouldEnqueueFoundService(
                        seenServices.containsKey(key),
                        seenServices.size,
                        SEEN_CAPACITY,
                    ) ||
                    !services.offer(serviceInfo)
                ) {
                    return
                }
                seenServices[key] = nowMs
            }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            val name = serviceInfo.serviceName ?: return
            val type = serviceInfo.serviceType ?: CARPLAY_CONTROL_SERVICE_TYPE
            val key = "$type|$name"
            synchronized(lifecycleLock) {
                seenServices.remove(key)
            }
            services.removeIf { pending ->
                pending.serviceName == name &&
                    (pending.serviceType ?: CARPLAY_CONTROL_SERVICE_TYPE) == type
            }
        }
    }

    /** Starts publication and discovery. Calling this more than once is harmless. */
    fun start() {
        synchronized(lifecycleLock) {
            check(!closed) { "CarPlayBonjour is closed" }
            if (started) return
            started = true
            try {
                registerAirPlay()
                registrationRequested = true
                nsdManager.discoverServices(
                    CARPLAY_CONTROL_SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD,
                    discoveryListener,
                )
                discoveryRequested = true
                worker = Thread(::runWorker, WORKER_NAME).apply {
                    isDaemon = true
                    start()
                }
            } catch (error: RuntimeException) {
                closed = true
                if (registrationRequested) {
                    registrationRequested = false
                    runCatching { nsdManager.unregisterService(registrationListener) }
                }
                if (discoveryRequested) {
                    discoveryRequested = false
                    runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
                }
                worker?.interrupt()
                worker = null
                throw error
            }
        }
    }

    override fun close() {
        Hs5SessionState.setBonjourAnnouncement(null)
        val workerToJoin: Thread?
        synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            if (registrationRequested) {
                registrationRequested = false
                runCatching { nsdManager.unregisterService(registrationListener) }
            }
            if (discoveryRequested) {
                discoveryRequested = false
                runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
            }
            activeSocket?.let { socket -> runCatching { socket.close() } }
            activeSocket = null
            services.clear()
            directedProbes.clear()
            externalProbeLastMs.clear()
            workerToJoin = worker
            worker = null
            workerToJoin?.interrupt()
        }
        workerToJoin?.let(::joinWorker)
    }

    @Suppress("DEPRECATION")
    private fun registerAirPlay() {
        val txtMap = CarPlayBonjourProtocol.airPlayTxtRecords(config, identity)
        val safeHost = config.deviceName.replace(Regex("[^A-Za-z0-9-]"), "-").trim('-').ifEmpty { "CarUp" }
        Hs5SessionState.setBonjourAnnouncement(
            Hs5SessionState.BonjourAnnouncement(
                config.deviceName,
                AIRPLAY_SERVICE_TYPE,
                "$safeHost.local.",
                config.port,
                localAdvertisedAddress as? Inet4Address,
                txtMap,
            ),
        )
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = config.deviceName
            serviceType = AIRPLAY_SERVICE_TYPE
            port = config.port
            txtMap.forEach { (key, value) ->
                setAttribute(key, value)
            }
            localAdvertisedAddress?.let(::setHost)
        }
        nsdManager.registerService(
            serviceInfo,
            NsdManager.PROTOCOL_DNS_SD,
            registrationListener,
        )
    }

    private fun advertisedHostAddress(): InetAddress? {
        val value = advertisedHost?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val address = try {
            InetAddress.getByName(value.removeSurrounding("[", "]"))
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid advertised host: $value", error)
        }
        require(!address.isLoopbackAddress) {
            "advertisedHost must not be a loopback address"
        }
        require(address !is Inet6Address || address.isLinkLocalAddress) {
            "advertisedHost must be link-local IPv6 or IPv4"
        }
        return address
    }

    /** 清理 Bonjour 端点去重表（在 0x4301/0x5703 下发后调用，防止握手前提前探到的旧端口占住 60s 导致重连超时）。 */
    fun clearProbeDeduplication() {
        synchronized(lifecycleLock) {
            externalProbeLastMs.clear()
            seenServices.clear()
        }
    }

    /**
     * 参照实现 `p0.java:288-322`（case 10 定向端点）：只在 TBOX（[ipv4Only]）下投递；端口合法、主机是严格的
     * IPv4 点分十进制；键 `host:port|serviceName` 60000ms 内只投一次，去重表上限 32；进定向队列后由 worker
     * 串行探测，不再每次起新线程。
     */
    fun probeExternalEndpoint(
        endpoint: CarPlayBonjourEndpoint,
        address: InetAddress,
    ) {
        if (closed || !acceptExternalProbes) return
        if (endpoint.port !in 1..65535) return
        val host = strictIpv4Host(endpoint.host) ?: return
        synchronized(lifecycleLock) {
            if (shouldDropBonjourWork(closed, shouldContinue())) return
            val nowMs = System.nanoTime() / 1_000_000L
            externalProbeLastMs.entries.removeIf { nowMs - it.value > EXTERNAL_PROBE_TTL_MILLIS }
            val key = "$host:${endpoint.port}|${endpoint.serviceName}"
            if (externalProbeLastMs.containsKey(key) || externalProbeLastMs.size >= EXTERNAL_PROBE_CAPACITY) return
            val normalized = if (host == endpoint.host) endpoint else endpoint.copy(host = host)
            if (!directedProbes.offer(DirectedProbe(normalized, address))) return
            externalProbeLastMs[key] = nowMs
            diagI(
                "wireless TBOX directed control resolved host=$host port=${endpoint.port}; " +
                    "control response and AirPlay session are separate checks",
            )
        }
    }

    private fun runWorker() {
        runBonjourWorkerLoop(
            object : BonjourWorkerSource<DirectedProbe, NsdServiceInfo> {
                override fun isClosed(): Boolean = closed

                override fun pollDirected(): DirectedProbe? = directedProbes.poll()

                override fun pollDiscovered(timeoutMillis: Long): NsdServiceInfo? =
                    services.poll(timeoutMillis, TimeUnit.MILLISECONDS)

                override fun handleDirected(item: DirectedProbe) {
                    // 参照实现 hy.b() 入口：关闭或判据为假就丢弃这条，不发 Resolved
                    if (shouldDropBonjourWork(closed, shouldContinue())) return
                    if (!shouldAcceptPeer(item.endpoint.bluetoothId)) return
                    probe(item.endpoint, item.address)?.let(::emit)
                }

                override fun handleDiscovered(item: NsdServiceInfo) = handleService(item)
            },
            onHandleFailure = { directed, error ->
                if (!closed) {
                    diagW(
                        if (directed) "Directed CarPlay control handling failed" else "CarPlay control service handling failed",
                        error,
                    )
                }
            },
        )
    }

    private fun handleService(service: NsdServiceInfo) {
        // 参照实现 hy.d()（hy.java:224）：每轮解析前查关闭标志与判据
        if (shouldDropBonjourWork(closed, shouldContinue())) return
        val resolved = resolveWithRetry(service) ?: return
        val address = preferredAddress(resolved) ?: return
        val port = resolved.port
        if (port !in 1..65535) return
        val serviceName = resolved.serviceName ?: service.serviceName ?: return
        val host = address.hostAddress ?: return
        val bluetoothId = resolved.attributes
            ?.get("id")
            ?.let(::decodeTxtValue)
            ?.takeIf { it.isNotBlank() }
        if (!shouldAcceptPeer(bluetoothId)) return
        // Resolved 事件改由 probe() 在入口判据之后发出（参照实现 hy.b()：a(ky) 在判据检查之后）
        probe(
            CarPlayBonjourEndpoint(
                serviceName = serviceName,
                host = host,
                port = port,
                bluetoothId = bluetoothId,
            ),
            address,
        )?.let(::emit)
    }

    @Suppress("DEPRECATION")
    private fun resolveWithRetry(service: NsdServiceInfo): NsdServiceInfo? {
        repeat(RESOLVE_ATTEMPTS) { attempt ->
            if (shouldDropBonjourWork(closed, shouldContinue())) return null
            val latch = CountDownLatch(1)
            val resolved = AtomicReference<NsdServiceInfo?>()
            val failure = AtomicInteger(FAILURE_NONE)
            val listener = object : NsdManager.ResolveListener {
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    resolved.set(serviceInfo)
                    latch.countDown()
                }

                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    failure.set(errorCode)
                    latch.countDown()
                }
            }
            val submitted = try {
                synchronized(lifecycleLock) {
                    if (shouldDropBonjourWork(closed, shouldContinue())) {
                        false
                    } else {
                        nsdManager.resolveService(service, listener)
                        true
                    }
                }
            } catch (error: RuntimeException) {
                diagW("CarPlay control service resolution failed", error)
                false
            }
            if (!submitted) return null
            val completed = try {
                latch.await(RESOLVE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            } catch (error: InterruptedException) {
                throw error
            }
            if (!completed) {
                diagW("CarPlay control service resolution timed out")
                return null
            }
            resolved.get()?.let { return it }
            if (failure.get() != NsdManager.FAILURE_ALREADY_ACTIVE) {
                diagW("CarPlay control service resolution failed code=${failure.get()}")
                return null
            }
            if (!shouldDropBonjourWork(closed, shouldContinue()) && attempt + 1 < RESOLVE_ATTEMPTS) {
                Thread.sleep(RESOLVE_RETRY_DELAY_MILLIS)
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun preferredAddress(serviceInfo: NsdServiceInfo): InetAddress? {
        val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            serviceInfo.hostAddresses.orEmpty()
        } else {
            listOfNotNull(serviceInfo.host)
        }
        if (ipv4Only) {
            val v4 = addresses.firstOrNull { it is Inet4Address }
            if (v4 == null) {
                diagI(
                    "TBOX Bonjour skipped service=${serviceInfo.serviceName}: IPv6 probe disabled addresses=$addresses",
                )
            }
            return v4
        }
        return addresses.firstOrNull { it is Inet6Address && it.isLinkLocalAddress }
            ?.let(::applyLocalScope)
            ?: addresses.firstOrNull { it is Inet4Address }
            ?: addresses.firstOrNull { it is Inet6Address }
            ?: addresses.firstOrNull()
    }

    private fun applyLocalScope(address: InetAddress): InetAddress {
        val scope = (localAdvertisedAddress as? Inet6Address)?.scopeId ?: return address
        if (address !is Inet6Address || address.scopeId != 0) return address
        return try {
            Inet6Address.getByAddress(null, address.address, scope)
        } catch (_: Exception) {
            address
        }
    }

    private fun probe(
        endpoint: CarPlayBonjourEndpoint,
        address: InetAddress,
    ): CarPlayBonjourEvent.Probed? {
        // 参照实现 hy.b()：入口判据通过后才发 Resolved，随后最多 7 轮、间隔 1500ms
        if (shouldDropBonjourWork(closed, shouldContinue())) return null
        emit(CarPlayBonjourEvent.Resolved(endpoint))
        var lastError: IOException? = null
        var attemptsRun = 0
        for (attempt in 0 until MAX_PROBE_ATTEMPTS) {
            attemptsRun = attempt + 1
            if (shouldDropBonjourWork(closed, shouldContinue())) return null
            try {
                val statusLine = probeOnce(address, endpoint.port)
                return CarPlayBonjourEvent.Probed(
                    endpoint = endpoint,
                    attempts = attemptsRun,
                    statusLine = statusLine,
                    error = null,
                )
            } catch (error: IOException) {
                lastError = error
            } catch (error: RuntimeException) {
                // 参照实现 hy（字节码 377-402）：RuntimeException 包成 IOException 后与 IOException 走同一条重试路径
                // （工具输出显示成 break; break; 是失真），7 轮用尽才发 Probed
                lastError = IOException("AirPlay control probe failed", error)
            }
            if (shouldDropBonjourWork(closed, shouldContinue())) return null
            if (attempt + 1 < MAX_PROBE_ATTEMPTS) {
                // 若已有更新的定向/NSD 端点排队，停止为当前失联端点继续死等重试，避免单工作线程被卡死 9~30s
                if (directedProbes.isNotEmpty() || services.isNotEmpty()) {
                    break
                }
                Thread.sleep(PROBE_RETRY_DELAY_MILLIS)
            }
        }
        // 探测全部失败时释放定向去重键，允许下一轮 DirectedBonjour 立即复探而不被锁死 60s
        synchronized(lifecycleLock) {
            externalProbeLastMs.remove("${endpoint.host}:${endpoint.port}|${endpoint.serviceName}")
        }
        return CarPlayBonjourEvent.Probed(
            endpoint = endpoint,
            attempts = attemptsRun,
            statusLine = null,
            error = lastError,
        )
    }

    private fun probeOnce(address: InetAddress, port: Int): String {
        val socket = Socket()
        synchronized(lifecycleLock) {
            // 参照实现 hy.f()（hy.java:393）：登记 socket 时复查
            if (shouldDropBonjourWork(closed, shouldContinue())) {
                throw IllegalStateException("CarPlayBonjour probe is stopped")
            }
            activeSocket = socket
        }
        try {
            if (socketBinder != null) {
                socketBinder.invoke(socket)
            } else {
                localAdvertisedAddress
                    ?.takeIf { local ->
                        (local is Inet6Address && address is Inet6Address) ||
                            (local is Inet4Address && address is Inet4Address)
                    }
                    ?.let { socket.bind(InetSocketAddress(it, 0)) }
            }
            // 参照实现 hy.java:412：connect 之前复查
            if (shouldDropBonjourWork(closed, shouldContinue())) {
                throw IOException("CarPlay control probe stopped")
            }
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MILLIS)
            socket.soTimeout = READ_TIMEOUT_MILLIS
            val host = address.hostAddress
                ?: throw IOException("AirPlay control service has no host address")
            val request = CarPlayBonjourProtocol.connectProbeRequest(
                host = host,
                port = port,
                sourceVersion = config.sourceVersion,
                deviceId = config.deviceId,
            )
            // 参照实现 hy.java:424：写请求之前再复查一次
            if (shouldDropBonjourWork(closed, shouldContinue())) {
                throw IOException("CarPlay control probe stopped")
            }
            val output = socket.getOutputStream()
            output.write(request.toByteArray(StandardCharsets.US_ASCII))
            output.flush()
            val reader = BufferedReader(
                InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII),
            )
            return reader.readLine()
                ?: throw IOException("AirPlay control probe returned no status line")
        } finally {
            synchronized(lifecycleLock) {
                if (activeSocket === socket) activeSocket = null
            }
            runCatching { socket.close() }
        }
    }

    private fun emit(event: CarPlayBonjourEvent) {
        if (closed) return
        try {
            onEvent(event)
        } catch (error: RuntimeException) {
            diagW("CarPlay Bonjour event callback failed", error)
        }
    }

    /** 参照实现 hy 的全部日志都包在 `if (vr0.b)` 里（hy.java:108、245、259、270、349）。 */
    private fun diagW(message: String, error: Throwable? = null) {
        if (isDiagnosticLoggingEnabled(appContext)) Log.w(TAG, message, error)
    }

    private fun diagI(message: String) {
        if (isDiagnosticLoggingEnabled(appContext)) Log.i(TAG, message)
    }

    private fun decodeTxtValue(value: ByteArray): String =
        String(value, StandardCharsets.UTF_8).trimEnd('\u0000')

    private fun joinWorker(worker: Thread) {
        if (worker === Thread.currentThread()) return
        try {
            worker.join(JOIN_TIMEOUT_MILLIS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        const val TAG = "xcertplay-bonjour"
        const val WORKER_NAME = "carplay-bonjour"
        const val AIRPLAY_SERVICE_TYPE = "_airplay._tcp"
        const val CARPLAY_CONTROL_SERVICE_TYPE = "_carplay-ctrl._tcp"
        const val WORKER_POLL_MILLIS = 500L
        const val RESOLVE_ATTEMPTS = 3
        const val RESOLVE_TIMEOUT_MILLIS = 10_000L
        const val RESOLVE_RETRY_DELAY_MILLIS = 250L
        const val MAX_PROBE_ATTEMPTS = 7
        const val PROBE_RETRY_DELAY_MILLIS = 1_500L
        // 参照实现 p0.java:296-322：定向端点去重表 TTL 60000ms、上限 32；hy.h0 定向队列容量 16（y8.java）
        const val EXTERNAL_PROBE_TTL_MILLIS = 60_000L
        const val EXTERNAL_PROBE_CAPACITY = 32
        const val DIRECTED_QUEUE_CAPACITY = 16
        const val SEEN_TTL_MILLIS = 60_000L
        // 参照实现 ey：去重表上限 64（type|name 键，TTL 60000ms）；发现队列 g0 上限 32。
        const val SEEN_CAPACITY = 64
        const val QUEUE_CAPACITY = 32
        const val CONNECT_TIMEOUT_MILLIS = 3_000
        const val READ_TIMEOUT_MILLIS = 3_000
        const val JOIN_TIMEOUT_MILLIS = 2_000L
        const val FAILURE_NONE = -1
    }
}

/** 参照实现 ey.java:60 `!containsKey && size < 64`：没见过且去重表未满才入队；表满即丢弃。 */
internal fun shouldEnqueueFoundService(
    alreadySeen: Boolean,
    seenCount: Int,
    capacity: Int = 64,
): Boolean = !alreadySeen && seenCount < capacity

/** 定向探测任务：参照实现 `iy`（端口 / 服务名 / 主机 / 蓝牙 id）加解析出的地址。 */
private class DirectedProbe(
    val endpoint: CarPlayBonjourEndpoint,
    val address: InetAddress,
)

/** 参照实现 `y8.java:466-508` 的 worker 循环用到的动作，抽象出来便于 JVM 单测。 */
internal interface BonjourWorkerSource<D, S> {
    fun isClosed(): Boolean

    /** 定向探测队列（参照实现 `hy.h0`），非阻塞取。 */
    fun pollDirected(): D?

    /** 服务发现队列（参照实现 `hy.g0`），阻塞等待。 */
    fun pollDiscovered(timeoutMillis: Long): S?

    /** 对应参照实现 `hy.b()`：入口自己查关闭标志与活跃判据，不满足就丢弃这一条。 */
    fun handleDirected(item: D)

    /** 对应参照实现 `hy.d()`：同上。 */
    fun handleDiscovered(item: S)
}

/**
 * 参照实现 `y8.java:466-508`：循环条件只有关闭标志 `hy.o0`；定向探测优先，发现队列阻塞等 500ms。
 * 活跃判据不在这里查——为假时由各入口丢弃当前这条，线程不退出，判据恢复后自动继续
 * （此前 v2 在这里 `return`，发现线程永久停掉）。
 */
internal fun <D, S> runBonjourWorkerLoop(
    source: BonjourWorkerSource<D, S>,
    pollMillis: Long = 500L,
    onHandleFailure: (directed: Boolean, error: Exception) -> Unit = { _, _ -> },
) {
    while (!source.isClosed()) {
        val directed = try {
            source.pollDirected()
        } catch (_: InterruptedException) {
            return
        }
        if (directed != null) {
            try {
                source.handleDirected(directed)
            } catch (_: InterruptedException) {
                return
            } catch (error: Exception) {
                onHandleFailure(true, error)
            }
            continue
        }
        val discovered = try {
            source.pollDiscovered(pollMillis)
        } catch (_: InterruptedException) {
            return
        } ?: continue
        if (source.isClosed()) return
        try {
            source.handleDiscovered(discovered)
        } catch (_: InterruptedException) {
            return
        } catch (error: Exception) {
            onHandleFailure(false, error)
        }
    }
}

/** 参照实现 `hy.b()` / `hy.d()` / `hy.f()` 各入口：`o0 || !shouldContinue()` 为真就丢弃当前这条。 */
internal fun shouldDropBonjourWork(closed: Boolean, shouldContinue: Boolean): Boolean =
    closed || !shouldContinue

/**
 * 参照实现 `vt3.R` 的格式部分（vt3.java:632-686）：长度 7–15、恰好 4 段、每段 1–3 位数字且不超过 255，
 * 返回去掉前导零的规范写法；不是 IPv4 点分十进制返回 null。
 * `vt3.R` 在这之后还要求落在 `192.168.10.2-254`，这一条 v2 未照搬。
 */
internal fun strictIpv4Host(host: String): String? {
    if (host.length !in 7..15) return null
    val parts = host.split('.')
    if (parts.size != 4) return null
    val values = IntArray(4)
    for ((index, part) in parts.withIndex()) {
        if (part.length !in 1..3) return null
        var value = 0
        for (c in part) {
            if (c !in '0'..'9') return null
            value = value * 10 + (c - '0')
        }
        if (value > 255) return null
        values[index] = value
    }
    return values.joinToString(".")
}
