package com.shilapi.xcertplay.network

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import com.carup.car.hs5.Hs5DevicePolicy
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayMediaHandler
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import com.shilapi.xcertplay.transport.NcmUsbBridge
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hosts the AirPlay TCP listener for both NCM/VPN and local-only Wi-Fi transports.
 *
 * The wired path also owns the Android VPN tunnel and NCM IPv6 bridge. VPN consent is requested
 * with [prepare] before binding.
 */
class CarPlayVpnService : VpnService() {
    inner class LocalBinder : Binder() {
        val service: CarPlayVpnService get() = this@CarPlayVpnService
    }

    sealed class AttachResult {
        data object Started : AttachResult()
        data object AlreadyStarted : AttachResult()
        data class Failed(val message: String) : AttachResult()
    }

    private data class AirPlayAttachment(
        val bindAddress: InetAddress,
        val config: AirPlayConfig,
        val identity: AirPlayIdentity,
        val pairings: PairingStore,
        val mfi: MfiAuthenticator?,
        val listener: AirPlaySessionListener,
        val media: AirPlayMediaHandler,
    )

    private val binder = LocalBinder()
    private val sessionsLock = Any()
    private val sessions = mutableSetOf<AirPlaySession>()
    @Volatile private var attachment: AirPlayAttachment? = null
    private var bridge: Ipv6NcmBridge? = null

    // 参照实现 CarPlayVpnService 的 Y / h0 / e0 / g0；释放例程 d() / h() 在 VpnAttachmentState 里，JVM 单测直接驱动。
    private val state = VpnAttachmentState<ParcelFileDescriptor, ServerSocket>(
        closeSessions = ::closeSessionsLocked,
        closeBridge = ::closeBridgeLocked,
    )
    private val active: AtomicBoolean get() = state.active
    private val attachGeneration: Int get() = state.generation
    private var serverSocket: ServerSocket?
        get() = state.listener
        set(value) {
            state.listener = value
        }
    private val tun: ParcelFileDescriptor? get() = state.tunnel

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    @Synchronized
    fun attach(
        ncm: NcmUsbBridge,
        linkLocal: String,
        hostMac: ByteArray,
        config: AirPlayConfig,
        identity: AirPlayIdentity,
        pairings: PairingStore,
        mfi: MfiAuthenticator?,
        listener: AirPlaySessionListener,
        media: AirPlayMediaHandler,
    ): AttachResult {
        // 参照实现 a()（CarPlayVpnService.java:62-77）：Y 为真、tun 与监听都在、监听绑定地址等于本次请求地址才复用；
        // 否则 h() 整份释放后重新 establish()。
        val reuseTun = active.get() && shouldReuseVpnTunnel(tun, serverSocket?.inetAddress, linkLocal)
        val generation = if (reuseTun) {
            // 参照实现 g()（:232-254）：只换桥与会话，监听与 tun 不动，也不重新自钉 f()。
            if (diagnosticLoggingEnabled()) {
                Log.i(TAG, "re-attaching NCM bridge onto live VPN tunnel (no re-establish)")
            }
            releaseBridgeOnlyLocked()
            state.beginAttachment()
        } else {
            if (active.get() || tun != null) {
                if (diagnosticLoggingEnabled()) Log.i(TAG, "replacing stale NCM/VPN attachment")
                releaseLocked()
            }
            state.beginAttachment().also {
                // 参照实现 CarPlayVpnService.java:87-92 f()：自钉在 establish() 之前；失败只告警（VpnPinHelper.selfPin 内部已吞异常）。
                com.carup.car.wireless.VpnPinHelper.selfPin(this)
            }
        }
        return try {
            val address = InetAddress.getByName(linkLocal)
            if (address !is Inet6Address || !address.isLinkLocalAddress) {
                throw IllegalArgumentException("linkLocal must be a link-local IPv6 literal")
            }
            require(hostMac.size == 6) { "hostMac must be 6 bytes" }

            val tunFd = if (reuseTun && tun != null) {
                tun!!
            } else {
                Builder()
                    .addAddress(linkLocal, LINK_PREFIX)
                    .addRoute(LINK_LOCAL_ROUTE, LINK_PREFIX)
                    .setSession(SESSION_NAME)
                    .setMtu(TUN_MTU)
                    .setBlocking(true)
                    // Reference implementation CarPlayVpnService.java:100 builds the tunnel with no allowed/disallowed
                    // application list (every UID routes through the VPN); no per-app scoping.
                    .establish()
                    ?.also { state.tunnelEstablished(it, linkLocal) }
                    ?: throw IOException("VpnService.establish returned null")
            }

            // 参照实现 tp1：NCM 读端出错回调 tunSide=false，tun 读端为 true（Ipv6NcmBridge 内部分派）
            val ipv6Bridge = Ipv6NcmBridge(ncm, tunFd, hostMac) { error, tunSide ->
                onTransportError(generation, listener, error, tunSide)
            }
            bridge = ipv6Bridge
            ipv6Bridge.start()

            startAirPlayServer(
                generation,
                AirPlayAttachment(address, config, identity, pairings, mfi, listener, media),
            )
            AttachResult.Started
        } catch (error: Exception) {
            releaseLocked()
            AttachResult.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    /**
     * Starts the AirPlay listener on the local-only Wi-Fi AP address without establishing a VPN or
     * NCM bridge.
     */
    @Synchronized
    fun attachWireless(
        config: AirPlayConfig,
        identity: AirPlayIdentity,
        pairings: PairingStore,
        mfi: MfiAuthenticator?,
        listener: AirPlaySessionListener,
        media: AirPlayMediaHandler,
        bindAddress: InetAddress? = null,
    ): AttachResult {
        // 参照实现 b()（CarPlayVpnService.java:129-135）：只要 Y 仍为真就整份 h()，残留的有线 tun 一并关掉
        // （此前只拆桥不关 tun，无线期间 VPN 接口一直挂着）。
        if (active.get() || tun != null || serverSocket != null) {
            if (diagnosticLoggingEnabled()) {
                Log.i(TAG, "replacing stale local-only Wi-Fi attachment")
            }
            releaseLocked()
        }
        val generation = state.beginAttachment()
        // 参照实现 CarPlayVpnService.java:136-140 f()：自钉在建监听之前；失败只告警。
        com.carup.car.wireless.VpnPinHelper.selfPin(this)
        return try {
            startAirPlayServer(
                generation,
                AirPlayAttachment(
                    bindAddress ?: InetAddress.getByName("::"),
                    config,
                    identity,
                    pairings,
                    mfi,
                    listener,
                    media,
                ),
            )
            AttachResult.Started
        } catch (error: Exception) {
            releaseLocked()
            AttachResult.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    /**
     * Soft-detaches active bridge/sessions while retaining live VPN TUN for quick wired reconnect.
     * 参照实现 d()：有 tun 时只关桥与会话，`Y`、监听、tun 都留着（下次有线 attach 直接复用）。
     */
    @Synchronized
    fun detach() {
        if (tun != null) {
            releaseBridgeOnlyLocked()
        } else {
            releaseLocked()
        }
    }

    /** Fully tears down all AirPlay sockets and any live VPN TUN interface. */
    @Synchronized
    fun releaseAll() {
        releaseLocked()
    }

    fun isAttached(): Boolean = active.get() && attachment != null

    fun hasAnySession(): Boolean = synchronized(sessionsLock) { sessions.isNotEmpty() }

    fun hasAuthorizedSession(strictPreferredLocked: Boolean): Boolean = synchronized(sessionsLock) {
        sessions.any { session ->
            !session.isClosed() &&
                !session.isPeerRejected() &&
                (!strictPreferredLocked || session.hasCompletedAuthorizedSetup())
        }
    }

    fun boundPort(): Int = serverSocket?.localPort ?: 0

    override fun onDestroy() {
        releaseAll()
        super.onDestroy()
    }

    private fun startAirPlayServer(
        generation: Int,
        replacement: AirPlayAttachment,
    ) {
        val existing = serverSocket
        val reusable = existing != null && !existing.isClosed &&
            existing.inetAddress == replacement.bindAddress
        if (reusable && existing != null) {
            val bound = existing.localPort
            attachment = if (bound > 0 && bound != replacement.config.port) {
                replacement.copy(config = replacement.config.copy(port = bound))
            } else {
                replacement
            }
            if (diagnosticLoggingEnabled()) {
                Log.i(TAG, "airplay listener reused=${existing.localSocketAddress}")
            }
            return
        }
        runCatching { existing?.close() }
        val server = bindAirPlayServerSocket(replacement.bindAddress, replacement.config.port)
        val bound = server.localPort
        // 参照实现 CarPlayVpnService.java:285 i()：绑定日志受 vr0.b 门控
        if (diagnosticLoggingEnabled()) {
            Log.i(TAG, "airplay listener bound=${server.localSocketAddress}")
        }
        attachment = if (bound > 0 && bound != replacement.config.port) {
            replacement.copy(config = replacement.config.copy(port = bound))
        } else {
            replacement
        }
        serverSocket = server
        Thread(
            { acceptLoop(server) },
            "airplay-accept",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun acceptLoop(server: ServerSocket) {
        try {
            while (!server.isClosed) {
                val socket: Socket = server.accept()
                // 参照实现 u6（字节码 228-236）：accept 日志只在调试开关 vr0.b 打开时打
                if (diagnosticLoggingEnabled()) {
                    Log.i(TAG, "airplay connection accepted from ${socket.remoteSocketAddress}")
                }
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.setSoLinger(false, 0)
                Hs5DevicePolicy.tuneLowLatency(socket)
                val session = synchronized(this) {
                    if (!active.get() || server !== serverSocket) {
                        socket.close()
                        // 参照实现 u6（字节码 256-262）：服务已停或监听已被替换 → 关这条连接并结束线程
                        return
                    } else {
                        val current = attachment
                        if (current == null) {
                            socket.close()
                            null
                        } else if (!current.listener.shouldAcceptTcpPeer(socket.inetAddress)) {
                            Log.w(
                                TAG,
                                "airplay connection rejected by active session guard from ${socket.remoteSocketAddress}",
                            )
                            runCatching { socket.close() }
                            null
                        } else {
                            AirPlaySession(
                                socket = socket,
                                config = current.config,
                                identity = current.identity,
                                pairings = current.pairings,
                                mfi = current.mfi,
                                listener = object : AirPlaySessionListener by current.listener {
                                    override fun onSessionEnded(session: AirPlaySession) {
                                        removeSession(session)
                                        current.listener.onSessionEnded(session)
                                    }
                                },
                                media = current.media,
                            ).also(::addSession)
                        }
                    }
                }
                session?.start()
            }
        } catch (error: IOException) {
            // 参照实现 u6（字节码 376-427）：仍活动、监听未被替换、附着非空才回调，tunSide=true
            if (active.get() && !server.isClosed) {
                attachment?.listener?.let {
                    onTransportError(attachGeneration, it, error, tunSide = true)
                }
            }
        }
    }

    /** 参照实现 vr0.b：偏好文件 xcertplay_airplay 的 diagnostic_logging_enabled，默认关；读不到按关处理。 */
    private fun diagnosticLoggingEnabled(): Boolean = isDiagnosticLoggingEnabled(this)

    private fun addSession(session: AirPlaySession) {
        synchronized(sessionsLock) { sessions.add(session) }
    }

    private fun removeSession(session: AirPlaySession?) {
        if (session == null) return
        synchronized(sessionsLock) { sessions.remove(session) }
    }

    private fun closeSessionsLocked() {
        synchronized(sessionsLock) {
            sessions.toList().forEach { session ->
                try {
                    session.close()
                } catch (error: Exception) {
                    // 参照实现 CarPlayVpnService.java:171-176 c()：替换失败日志受 vr0.b 门控
                    if (diagnosticLoggingEnabled()) {
                        Log.w(TAG, "AirPlay session replacement failed", error)
                    }
                }
            }
            sessions.clear()
        }
    }

    private fun closeBridgeLocked() {
        bridge?.close()
        bridge = null
    }

    private fun onTransportError(
        generation: Int,
        listener: AirPlaySessionListener,
        error: Throwable,
        tunSide: Boolean = true,
    ) {
        val message = error.message ?: error.javaClass.simpleName
        // 参照实现 CarPlayVpnService.java:197-211 e()：日志带 tunSide，且只在 vr0.b 为真时打
        if (diagnosticLoggingEnabled()) {
            Log.e(TAG, "CarPlay transport stopped (tunSide=$tunSide): $message", error)
        }
        Thread(
            {
                synchronized(this) {
                    if (generation != attachGeneration) return@Thread
                    releaseLocked()
                }
                listener.onTransportError(message)
                stopSelf()
            },
            "airplay-teardown",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** 参照实现 d()：关桥与活动会话，监听 socket 与 tun 留着供有线快速重连。 Caller must hold this service's monitor. */
    private fun releaseBridgeOnlyLocked() {
        attachment = null
        state.releaseBridgeOnly()
    }

    /** Caller must hold this service's monitor. Closes only resources active for this attachment. */
    private fun releaseLocked() {
        attachment = null
        state.releaseFully()
    }

    companion object {
        private const val TAG = "xcertplay-usb"
        private const val LINK_PREFIX = 64
        private const val LINK_LOCAL_ROUTE = "fe80::"
        private const val SESSION_NAME = "红旗车联 CarPlay"
        private const val TUN_MTU = 1500

        /** Returns the VPN consent intent, or null when consent is already granted. */
        fun prepare(context: Context): Intent? = VpnService.prepare(context)
    }
}

/**
 * 参照实现 CarPlayVpnService.i()（CarPlayVpnService.java:268-283）：`serverSocket.bind(InetSocketAddress(addr, 7000))`，
 * 无 try/catch、无临时端口回退；IOException 直接向上传递，attach 以失败结果结束。
 * [preferredPort] == 0 时同样不回退（回退本身已无意义）。
 */
internal fun bindAirPlayServerSocket(
    bindAddress: InetAddress,
    preferredPort: Int,
): ServerSocket {
    val primary = ServerSocket()
    primary.reuseAddress = true
    try {
        primary.bind(InetSocketAddress(bindAddress, preferredPort))
        return primary
    } catch (error: Exception) {
        runCatching { primary.close() }
        throw error
    }
}
