package com.shilapi.xcertplay.airplay

import android.os.Looper
import android.os.NetworkOnMainThreadException
import android.util.Log
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import com.shilapi.xcertplay.network.isDiagnosticLoggingEnabled
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class AirPlayDeviceInfo(
    val name: String,
    val deviceId: String,
    val wifiMac: String,
    val model: String,
)

/** Session lifecycle and command callbacks for the driver/UI layer. */
interface AirPlaySessionListener {
    fun shouldAcceptTcpPeer(remoteAddress: InetAddress?): Boolean = true
    fun isPeerPairingAllowed(session: AirPlaySession): Boolean = true
    fun authorizePeer(
        session: AirPlaySession,
        controllerId: String?,
        deviceBtMac: String?,
        deviceName: String?,
        requireDeviceBtMac: Boolean = false,
    ): Boolean = true
    fun isSessionOwnerForCleanup(session: AirPlaySession): Boolean = true
    fun shouldReportSessionDebugLog(session: AirPlaySession): Boolean = true
    fun onSessionActive(session: AirPlaySession) {}
    fun onSessionEnded(session: AirPlaySession) {}
    fun onTransportError(message: String) {}
    fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {}
    fun onHostUiRequested(session: AirPlaySession) {}
    fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {}
    fun onDebugLog(message: String) {}
}

/** Stream transport seam; media decode/render is supplied by a later layer. */
interface AirPlayMediaHandler {
    fun hostContextOrNull(): android.content.Context? = null
    fun claimMainSurfaceForVideoPlayback(): android.view.Surface? = null
    fun releaseMainSurfaceFromVideoPlayback() {}
    fun onScreen(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Int? = null
    fun onAudio(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Map<String, Any?>? = null
    fun onDataStream(session: AirPlaySession, stream: Map<String, Any?>): Map<String, Any?>? = null
    fun onFeedback(session: AirPlaySession): Map<String, Any?>? = null
    fun onTeardown(session: AirPlaySession, type: Int) {}
    fun onSessionClosed(session: AirPlaySession) {}
    fun setIapTunnelHandler(handler: ((BlockingDuplexByteStream) -> Boolean)?) {}
    fun onSetupResponseSent(session: AirPlaySession) {}
}

/**
 * One CarPlay AirPlay control connection.
 *
 * It owns the RTSP framing, pairing/auth/info routing, the encrypted event channel used for HID
 * input, stream SETUP/TEARDOWN routing, the NTP timing exchange, and the keep-alive socket.
 */
class AirPlaySession(
    private val socket: Socket,
    private val config: AirPlayConfig,
    private val identity: AirPlayIdentity,
    private val pairings: PairingStore,
    private val mfi: MfiAuthenticator?,
    private val listener: AirPlaySessionListener,
    private val media: AirPlayMediaHandler,
) : Closeable {
    internal val pairSetup = PairSetup(identity, pairings)
    internal val pairVerify = PairVerify(identity, pairings)
    internal var cipher: ControlCipher? = null
    internal var encBuf = ByteArray(0)
    @Volatile internal var deviceBtMac = ""
    @Volatile internal var peerDeviceName: String = ""
    @Volatile internal var noMainScreenTimedOut: Boolean = false
    @Volatile private var sessionSetupCompletedAtNanos: Long = 0L
    @Volatile private var closeAfterCurrentResponse: Boolean = false
    @Volatile private var peerRejected: Boolean = false
    private val deferredDebugLogs = ArrayDeque<String>()
    internal val activeStreams: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    private data class ActiveStreamEntry(
        val type: Int,
        val clientTypeUuid: String? = null,
        val streamId: Long? = null,
    )

    private val activeStreamEntries = linkedSetOf<ActiveStreamEntry>()
    private val closed = AtomicBoolean(false)
    private val notified = AtomicBoolean(false)
    private val outboundTeardownStarted = AtomicBoolean(false)
    private val aborting = AtomicBoolean(false)
    private val controlWriteLock = Any()
    @Volatile private var feedbackHeartbeatObserved = false
    @Volatile private var pendingTeardownCseq: String? = null
    @Volatile private var teardownResponseStatus: Int? = null
    @Volatile private var teardownAckLatch = CountDownLatch(0)
    private var eventServer: ServerSocket? = null
    @Volatile private var eventSocket: Socket? = null
    @Volatile private var eventCipher: ControlCipher? = null
    private var eventCseq = 0
    private var pendingNightMode: Boolean? = null
    private val firstTouchSendLogged = AtomicBoolean(false)
    private val touchSendFailureLogged = AtomicBoolean(false)
    private val ntp = NtpClock()
    private var keepAliveSocket: DatagramSocket? = null
    private var keepAliveThread: Thread? = null
    private val eventWriteLock = Any()
    private val eventThreads = CopyOnWriteArrayList<Thread>()
    private val eventWriteQueue = AirPlayEventWriteQueue(
        onBeforeInterrupt = {
            safeClose(eventSocket)
            safeClose(socket)
        },
        onFailure = { reason ->
            runCatching { Log.w(TAG, "airplay event watchdog triggered: $reason") }
            close()
        },
    )
    internal var isMainThreadCheck: () -> Boolean = ::isAndroidMainThread
    /** 参照实现 e7.M0（e7.java:163 初值 1）：130 通道 streamID 的会话级计数器。 */
    private val dataStreamIdCounter = java.util.concurrent.atomic.AtomicLong(1L)
    private val displayControl = AirPlayDisplayControlFactory.create(config, ::sendCommand) { debugLog(it) }
    private val videoPlaybackController: CarPlayVideoPlaybackController? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        if (!config.videoPlayback.enabled) null
        else CarPlayVideoPlaybackController(
            contextProvider = { media.hostContextOrNull() },
            claimMainSurface = { media.claimMainSurfaceForVideoPlayback() },
            releaseMainSurface = { media.releaseMainSurfaceFromVideoPlayback() },
            sendStreamCommand = { streamId, body -> sendStreamCommand(streamId, body) },
            onDebugLog = ::debugLog,
            sendSharedApTransport = ::sendSharedApTransport,
        )
    }
    /** 参照实现 e7.R0（kb4）：视频代理网关，setProxyParameters 到达时替换，会话关闭时释放。 */
    @Volatile private var videoProxyGateway: VideoProxyGateway? = null

    init {
        runCatching { socket.keepAlive = true }
        runCatching { socket.tcpNoDelay = true }
        runCatching { socket.setSoLinger(false, 0) }
    }

    val host: String = socket.inetAddress?.hostAddress ?: ""
    val localAddress: InetAddress? = socket.localAddress
    internal val isWireless: Boolean = config.wirelessAudio
    private val peerAddress: InetAddress? = socket.inetAddress
    internal val remoteAddress: InetAddress?
        get() = (socket.remoteSocketAddress as? InetSocketAddress)?.address
    /** 参照实现 e7.l()：对端（iPhone）地址，供 Ultra lane 监听做来源 IP 校验。 */
    fun peerInetAddress(): InetAddress? = remoteAddress
    val controllerId: String? get() = pairVerify.verifiedControllerId
    val sharedSecret: ByteArray? get() = pairVerify.shared?.copyOf()
    fun isClosed(): Boolean = closed.get()
    fun isPeerRejected(): Boolean = peerRejected
    fun hasCompletedAuthorizedSetup(): Boolean = !peerRejected && sessionSetupCompletedAtNanos > 0L
    fun hasMainScreenStream(): Boolean = STREAM_TYPE_MAIN_SCREEN in activeStreams

    fun syncedNtp(): BigInteger = ntp.syncedNtp()

    fun notifyVehicleSpeed(speedKmh: Int) {
        if (config.videoPlayback.enabled) {
            videoPlaybackController?.onVehicleMoving(speedKmh)
        }
    }

    /** 参照实现 hz.D()：视频播放态（任一流活跃）。rz.onTouch 在此为 true 时屏蔽触摸。 */
    fun isVideoPlaybackActive(): Boolean =
        config.videoPlayback.enabled && videoPlaybackController?.isPlaybackActive() == true

    internal fun logDebug(message: String) = debugLog(message)

    internal fun logTrace(message: String) = trace(message)

    fun start() {
        Thread(::runControl, "airplay-control").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        outboundTeardownStarted.set(true)
        teardownAckLatch.countDown()
        safeClose(socket)
        if (!peerRejected && listener.isSessionOwnerForCleanup(this)) {
            runCatching { com.carup.car.ultra.lane.VehicleLaneBridge.closeActiveClients() }
        }
        // 参照实现 e7.close()（e7.java:583-640）：先关 RCS 控制器与视频代理，再清媒体流（f0.f()）。
        closeVideoPlayback()
        try {
            media.onSessionClosed(this)
        } catch (error: Exception) {
            Log.w(TAG, "airplay media stream teardown failed", error)
        }
        teardown()
        if (notified.compareAndSet(false, true)) listener.onSessionEnded(this)
    }

    fun shutdownGracefully(timeoutMillis: Long = OUTBOUND_TEARDOWN_TIMEOUT_MILLIS): Boolean {
        if (closed.get() || !outboundTeardownStarted.compareAndSet(false, true)) {
            close()
            return false
        }
        var acknowledged = false
        val latch = CountDownLatch(1)
        teardownAckLatch = latch
        var fallbackTask: ScheduledFuture<*>? = null
        try {
            fallbackTask = TEARDOWN_TIMER.schedule(
                {
                    safeClose(socket)
                    latch.countDown()
                },
                timeoutMillis,
                TimeUnit.MILLISECONDS,
            )
            synchronized(controlWriteLock) {
                val activeCipher = cipher
                if (activeCipher != null && !socket.isClosed && socket.isConnected) {
                    val entries = synchronized(activeStreamEntries) {
                        if (activeStreamEntries.isNotEmpty()) {
                            activeStreamEntries.toList()
                        } else {
                            activeStreams.map { ActiveStreamEntry(it) }
                        }
                    }
                    val streamsPayload = entries.map { entry ->
                        linkedMapOf<String, Any?>("type" to entry.type).apply {
                            entry.clientTypeUuid?.let { put("clientTypeUUID", it) }
                            entry.streamId?.let { put("streamID", it) }
                        }
                    }
                    val body = BplistCodec.encode(mapOf("streams" to streamsPayload))
                    pendingTeardownCseq = "1"
                    teardownResponseStatus = null
                    val head = "TEARDOWN /stream RTSP/1.0\r\n" +
                        "Content-Type: $PLIST_CONTENT_TYPE\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "CSeq: 1\r\n\r\n"
                    val wire = activeCipher.encrypt(head.toByteArray(Charsets.US_ASCII) + body)
                    val out = socket.getOutputStream()
                    out.write(wire)
                    out.flush()
                    debugLog("airplay outbound TEARDOWN streams=$streamsPayload; waiting for peer reply")
                    latch.await(timeoutMillis, TimeUnit.MILLISECONDS)
                    val status = teardownResponseStatus
                    acknowledged = status != null && status in 200..299
                    debugLog("airplay teardown peer acknowledged=$acknowledged status=$status")
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w(TAG, "airplay outbound TEARDOWN failed", error)
        } finally {
            fallbackTask?.cancel(false)
            close()
        }
        return acknowledged
    }

    fun abort(reason: String) {
        if (closed.get()) return
        if (!aborting.compareAndSet(false, true)) return
        debugLog("airplay session abort: $reason", true)
        runCatching { listener.onTransportError(reason) }
        safeClose(eventSocket)
        safeClose(socket)
        Thread({ close() }, "airplay-abort-cleanup").apply {
            isDaemon = true
            start()
        }
    }

    fun sendCommand(command: Map<String, Any?>): Boolean {
        if (isMainThreadCheck()) {
            runCatching {
                Log.w(TAG, "airplay event command called on main thread type=${command["type"]}; offloading")
            }
            return dispatchCommandAsync(command)
        }
        return synchronized(eventWriteLock) {
            sendCommandLocked(command)
        }
    }

    private fun dispatchCommandAsync(command: Map<String, Any?>): Boolean {
        if (closed.get() || eventSocket == null || eventCipher == null) return false
        return eventWriteQueue.offer("command:${command["type"]}") {
            if (closed.get()) return@offer
            synchronized(eventWriteLock) {
                sendCommandLocked(command, offloadIfMainThread = false)
            }
        }
    }

    private fun sendCommandLocked(
        command: Map<String, Any?>,
        offloadIfMainThread: Boolean = true,
    ): Boolean {
        if (offloadIfMainThread && isMainThreadCheck()) {
            return dispatchCommandAsync(command)
        }
        val socket = eventSocket ?: return false
        val cipher = eventCipher ?: return false
        eventCseq++
        val body = BplistCodec.encode(command)
        val head = "POST /command RTSP/1.0\r\n" +
            "Content-Type: $PLIST_CONTENT_TYPE\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "CSeq: $eventCseq\r\n\r\n"
        trace { "airplay event tx headers=$head bodyHex=${body.toHex()}" }
        val bytes = cipher.encrypt(head.toByteArray(Charsets.US_ASCII) + body)
        val watchdog = if (offloadIfMainThread) {
            eventWriteQueue.scheduleWatchdog("command:${command["type"]}") {
                safeClose(socket)
            }
        } else {
            null
        }
        return try {
            val output = socket.getOutputStream()
            output.write(bytes)
            output.flush()
            true
        } catch (error: NetworkOnMainThreadException) {
            runCatching {
                Log.w(TAG, "airplay event command blocked on main thread type=${command["type"]}", error)
            }
            false
        } catch (error: Exception) {
            runCatching { Log.w(TAG, "airplay event command failed type=${command["type"]}", error) }
            close()
            false
        } finally {
            watchdog?.cancel(false)
        }
    }

    private fun sendStreamCommand(streamId: Long, bplistBody: ByteArray): Boolean {
        if (closed.get()) return false
        return synchronized(eventWriteLock) {
            val socket = eventSocket ?: return@synchronized false
            val cipher = eventCipher ?: return@synchronized false
            eventCseq++
            val head = "POST /command RTSP/1.0\r\n" +
                "Content-Type: $PLIST_CONTENT_TYPE\r\n" +
                "X-Apple-StreamID: ${java.lang.Long.toUnsignedString(streamId)}\r\n" +
                "Content-Length: ${bplistBody.size}\r\n" +
                "CSeq: $eventCseq\r\n\r\n"
            val bytes = cipher.encrypt(head.toByteArray(Charsets.US_ASCII) + bplistBody)
            val watchdog = eventWriteQueue.scheduleWatchdog("videoPlayback:$streamId") {
                safeClose(socket)
            }
            try {
                val output = socket.getOutputStream()
                output.write(bytes)
                output.flush()
                true
            } catch (_: Exception) {
                false
            } finally {
                watchdog?.cancel(false)
            }
        }
    }

    fun acceptsViewAreas(): Boolean = !closed.get() && displayControl.acceptsViewAreas()

    /** Sends updateViewArea through POST /command, serialized by the [sendCommand] write lock. */
    fun showViewArea(index: Int): Boolean = displayControl.showViewArea(index)

    fun sendTouch(contacts: List<AirPlayContact>): Boolean {
        if (closed.get() || eventSocket == null || eventCipher == null) return false
        val mainCanvas = runCatching {
            com.carup.car.ultra.UltraInfoInjector.activeMainCanvasSize(
                com.carup.car.ultra.UltraEapBridge.appContext(),
            )
        }.getOrNull()
        val touchWidth = if (mainCanvas != null && mainCanvas.size == 2) mainCanvas[0] else config.main.widthPixels
        val touchHeight = if (mainCanvas != null && mainCanvas.size == 2) mainCanvas[1] else config.main.heightPixels
        val scaled = contacts.map {
            it.copy(x = it.x * touchWidth, y = it.y * touchHeight)
        }
        val report = AirPlayHid.touchReport(scaled)
        val ids = scaled.map { it.id }.toSet()
        val sent = eventWriteQueue.offer(
            label = "touch ids=$ids",
            coalesceKey = "touch" to ids,
        ) {
            if (!closed.get()) {
                synchronized(eventWriteLock) {
                    sendCommandLocked(
                        linkedMapOf(
                            "type" to "hidSendReport",
                            "uuid" to AirPlayHid.TOUCH_HID_UID.toString(16),
                            "hidReport" to report,
                        ),
                        offloadIfMainThread = false,
                    )
                }
            }
        }
        if (sent && firstTouchSendLogged.compareAndSet(false, true)) {
            val first = scaled.firstOrNull()
            Log.i(
                TAG,
                "airplay touch report sent contacts=${scaled.size} first=" +
                    "(${first?.x},${first?.y},down=${first?.down}) report=${report.toHexString()}",
            )
        } else if (!sent && touchSendFailureLogged.compareAndSet(false, true)) {
            Log.w(TAG, "airplay touch dropped: event channel is not ready")
        }
        return sent
    }

    private fun sendHidPulse(uid: Int, downReport: ByteArray, upReport: ByteArray) {
        if (closed.get() || eventSocket == null || eventCipher == null) return
        val queued = eventWriteQueue.offer("hid-pulse uid=$uid", HID_PULSE_QUEUE_TIMEOUT_MILLIS) {
            if (closed.get()) return@offer
            synchronized(eventWriteLock) {
                try {
                    sendCommandLocked(
                        linkedMapOf("type" to "hidSendReport", "uuid" to uid.toString(16), "hidReport" to downReport),
                        offloadIfMainThread = false,
                    )
                    Thread.sleep(HID_PULSE_HOLD_MILLIS)
                } finally {
                    if (!closed.get()) {
                        sendCommandLocked(
                            linkedMapOf("type" to "hidSendReport", "uuid" to uid.toString(16), "hidReport" to upReport),
                            offloadIfMainThread = false,
                        )
                    }
                }
            }
        }
        if (!queued && !closed.get()) {
            Log.w(TAG, "HID pulse could not queue press/release uid=$uid")
        }
    }

    fun sendKnob(state: AirPlayKnobState, momentary: Boolean = true) {
        val press = AirPlayHid.knobReport(state)
        if (!momentary) {
            sendHidReport(AirPlayHid.KNOB_HID_UID, press)
        } else {
            sendHidPulse(AirPlayHid.KNOB_HID_UID, press, AirPlayHid.knobReport(AirPlayKnobState()))
        }
    }

    fun sendKnobSelect(down: Boolean) =
        sendHidReport(AirPlayHid.KNOB_HID_UID, AirPlayHid.knobReport(AirPlayKnobState(select = down)))

    fun sendMedia(index: Int) {
        val report = AirPlayHid.mediaReport(index)
        if (index == 0) {
            sendHidReport(AirPlayHid.MEDIA_HID_UID, report)
        } else {
            sendHidPulse(AirPlayHid.MEDIA_HID_UID, report, AirPlayHid.mediaReport(0))
        }
    }

    fun sendTelephony(index: Int) {
        val report = AirPlayHid.telephonyReport(index)
        if (index == 0) {
            sendHidReport(AirPlayHid.TELEPHONY_HID_UID, report)
        } else {
            sendHidPulse(AirPlayHid.TELEPHONY_HID_UID, report, AirPlayHid.telephonyReport(0))
        }
    }

    /** 参照实现 u6.java：车机返回键 → CarPlay 视频播放器 RCS 返回事件。 */
    fun sendVideoPlayerBackButtonEvent(): Boolean =
        videoPlaybackController?.sendBackButtonEvent() == true

    fun invokeSiri() {
        sendCommand(linkedMapOf("type" to "requestSiri", "params" to linkedMapOf("siriAction" to 2)))
        sendCommand(linkedMapOf("type" to "requestSiri", "params" to linkedMapOf("siriAction" to 3)))
    }

    fun requestSiri(action: Int) {
        sendCommand(linkedMapOf("type" to "requestSiri", "params" to linkedMapOf("siriAction" to action)))
    }

    fun sendIapMessage(data: ByteArray, timeoutMillis: Long = 0L): Boolean {
        require(timeoutMillis >= 0) { "timeoutMillis must not be negative" }
        val command = linkedMapOf<String, Any?>(
            "type" to "iAPSendMessage",
            "params" to linkedMapOf("data" to data),
        )
        if (timeoutMillis == 0L) return sendCommand(command)

        val deadlineNanos = System.nanoTime() + timeoutMillis * NANOS_PER_MILLISECOND
        while (true) {
            val sent = synchronized(eventWriteLock) {
                if (eventSocket == null || eventCipher == null) {
                    null
                } else {
                    sendCommandLocked(command)
                }
            }
            if (sent != null) return sent
            if (closed.get()) return false

            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0) return false
            val sleepMillis = minOf(
                EVENT_READY_POLL_MILLIS,
                (remainingNanos + NANOS_PER_MILLISECOND - 1) / NANOS_PER_MILLISECOND,
            ).coerceAtLeast(1)
            try {
                Thread.sleep(sleepMillis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    fun setNightMode(night: Boolean): Boolean {
        if (isMainThreadCheck()) {
            synchronized(eventWriteLock) {
                pendingNightMode = night
            }
            if (closed.get() || eventSocket == null || eventCipher == null) return false
            return eventWriteQueue.offer("setNightMode") {
                if (closed.get()) return@offer
                synchronized(eventWriteLock) {
                    sendPendingNightModeLocked(offloadIfMainThread = false)
                }
            }
        }
        return synchronized(eventWriteLock) {
            pendingNightMode = night
            sendPendingNightModeLocked()
        }
    }

    private fun sendPendingNightModeLocked(offloadIfMainThread: Boolean = true): Boolean {
        val night = pendingNightMode ?: return true
        val sent = sendCommandLocked(
            linkedMapOf("type" to "setNightMode", "params" to linkedMapOf("nightMode" to night)),
            offloadIfMainThread = offloadIfMainThread,
        )
        if (sent) pendingNightMode = null
        return sent
    }

    private fun sendHidReport(uid: Int, report: ByteArray): Boolean =
        sendCommand(
            linkedMapOf(
                "type" to "hidSendReport",
                "uuid" to uid.toString(16),
                "hidReport" to report,
            ),
        )

    private fun runControl() {
        runCatching { socket.soTimeout = controlSocketTimeoutMillis }
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())
        var accumulated = ByteArray(0)
        val buffer = ByteArray(READ_CHUNK_BYTES)
        var closeReason = "session closed"
        var lastActivityNanos = System.nanoTime()
        try {
            while (!closed.get()) {
                val count = try {
                    input.read(buffer)
                } catch (_: SocketTimeoutException) {
                    val nowNanos = System.nanoTime()
                    if (shouldAbortForNoMainScreen(
                            setupCompletedAtNanos = sessionSetupCompletedAtNanos,
                            nowNanos = nowNanos,
                            hasMainScreenStream = STREAM_TYPE_MAIN_SCREEN in activeStreams,
                            limitMillis = noMainScreenTimeoutMillis,
                        )
                    ) {
                        noMainScreenTimedOut = true
                        val code = if (isWireless) "WL-37-NODATA" else "WD-23-NODATA"
                        closeReason = "$code: no main screen stream after SETUP (peer=${deviceBtMac.ifEmpty { host }})"
                        break
                    }
                    val idleMs = (nowNanos - lastActivityNanos) / NANOS_PER_MILLISECOND
                    val idleLimitMs = resolveControlIdleTimeoutMillis(
                        feedbackObserved = feedbackHeartbeatObserved,
                        hasActiveStreams = activeStreams.isNotEmpty(),
                    )
                    if (idleMs >= idleLimitMs) {
                        closeReason = "control idle timeout after ${idleMs}ms (limit=${idleLimitMs}ms)"
                        break
                    }
                    continue
                }
                if (count < 0) {
                    closeReason = "peer EOF"
                    break
                }
                lastActivityNanos = System.nanoTime()
                var plaintext = buffer.copyOf(count)
                val activeCipher = cipher
                if (activeCipher != null) {
                    encBuf += plaintext
                    val decrypted = try {
                        activeCipher.decrypt(encBuf)
                    } catch (error: Exception) {
                        closeReason = "control decrypt failed: ${error.message ?: error.javaClass.simpleName}"
                        Log.e(TAG, "airplay $closeReason encrypted=${encBuf.size}", error)
                        break
                    }
                    encBuf = decrypted.rest
                    plaintext = decrypted.data
                }
                accumulated += plaintext
                accumulated = drainApTransport(accumulated, output, eventChannel = false, channelCipher = activeCipher)
                // 以 APTransport 头开头的半包必须整体等待：若交给 RTSP 解析，负载里恰好出现
                // \r\n\r\n 会被当成请求头，生成幽灵请求并丢掉二进制前缀，破坏后续帧对齐。
                if (ApTransport.startsWithHeader(accumulated)) {
                    continue
                }
                val parsed = RtspMessage.parseMessages(accumulated)
                accumulated = parsed.rest
                if (parsed.messages.isNotEmpty()) displayControl.responseStarted()
                for (request in parsed.messages) {
                    if (request.method.startsWith("RTSP/") || request.method.startsWith("HTTP/")) {
                        if (request.headers["cseq"] == pendingTeardownCseq) {
                            teardownResponseStatus = request.path.trim().toIntOrNull()
                            teardownAckLatch.countDown()
                        }
                        continue
                    }
                    val cseq = request.headers["cseq"] ?: "-"
                    val path = request.path.lowercase()
                    val showInDebugOverlay =
                        !path.endsWith("/feedback") &&
                            !(request.method == "POST" && path.endsWith("/command"))
                    debugLog(
                        "airplay rx ${request.method} ${request.path} cseq=$cseq body=${request.body.size}",
                        showInDebugOverlay,
                    )
                    trace { controlRxTraceLine(path, request.headers, request.body) }
                    val response = try {
                        handle(request)
                    } catch (error: Exception) {
                        Log.e(
                            TAG,
                            "airplay handler failed ${request.method} ${request.path} cseq=$cseq",
                            error,
                        )
                        RtspMessage.Response(status = 500)
                    }
                    debugLog(
                        "airplay tx status=${response.status ?: 200} cseq=$cseq body=${response.body.size}",
                        showInDebugOverlay,
                    )
                    val wire = RtspMessage.buildResponse(request, response)
                    trace { "airplay control tx wireHex=${wire.toHex()}" }
                    synchronized(controlWriteLock) {
                        output.write(cipher?.encrypt(wire) ?: wire)
                        if (!closeAfterCurrentResponse && cipher == null && pairVerify.controlKeys != null) {
                            val keys = pairVerify.controlKeys!!
                            cipher = ControlCipher(keys.readKey, keys.writeKey)
                            debugLog("airplay control encryption enabled")
                        }
                    }
                    if (closeAfterCurrentResponse) {
                        break
                    }
                }
                synchronized(controlWriteLock) {
                    output.flush()
                }
                if (closeAfterCurrentResponse) {
                    closeReason = "peer rejected by session guard"
                    break
                }
                if (shouldAbortForNoMainScreen(
                        setupCompletedAtNanos = sessionSetupCompletedAtNanos,
                        nowNanos = System.nanoTime(),
                        hasMainScreenStream = STREAM_TYPE_MAIN_SCREEN in activeStreams,
                        limitMillis = noMainScreenTimeoutMillis,
                    )
                ) {
                    noMainScreenTimedOut = true
                    val code = if (isWireless) "WL-37-NODATA" else "WD-23-NODATA"
                    closeReason = "$code: no main screen stream after SETUP (peer=${deviceBtMac.ifEmpty { host }})"
                    break
                }
                if (parsed.messages.isNotEmpty()) displayControl.responseSent()
                notifySetupResponseSent()
            }
        } catch (error: Exception) {
            closeReason = "control I/O failed: ${error.message ?: error.javaClass.simpleName}"
            if (!closed.get()) Log.e(TAG, "airplay $closeReason", error)
        } finally {
            debugLog("airplay control closing reason=$closeReason activeStreams=$activeStreams")
            close()
        }
    }

    private fun handle(request: RtspMessage.Request): RtspMessage.Response {
        when (request.method) {
            "SETUP" -> return handleSetup(request)
            "RECORD" -> {
                if (!listener.authorizePeer(
                        this,
                        controllerId,
                        deviceBtMac.ifEmpty { null },
                        peerDeviceName.ifEmpty { null },
                        requireDeviceBtMac = true,
                    )
                ) {
                    debugLog("airplay RECORD rejected for unauthorized peer=${deviceBtMac.ifEmpty { host }}")
                    peerRejected = true
                    closeAfterCurrentResponse = true
                    return RtspMessage.Response(status = 403)
                }
                if (sessionSetupCompletedAtNanos == 0L) {
                    sessionSetupCompletedAtNanos = System.nanoTime()
                }
                listener.onSessionActive(this)
                return RtspMessage.Response(status = 200)
            }
            "TEARDOWN" -> return handleTeardown(request)
        }

        val path = request.path.lowercase()
        return when {
            path.endsWith("/pair-setup") -> {
                if (!listener.isPeerPairingAllowed(this)) {
                    debugLog("airplay /pair-setup rejected while active session is running peer=$host")
                    peerRejected = true
                    closeAfterCurrentResponse = true
                    RtspMessage.Response(status = 403)
                } else {
                    RtspMessage.Response(
                        headers = mapOf("Content-Type" to PAIRING_CONTENT_TYPE),
                        body = pairSetup.handle(request.body),
                    )
                }
            }
            path.endsWith("/pair-verify") -> {
                val body = pairVerify.handle(request.body)
                val verifiedId = pairVerify.verifiedControllerId
                if (verifiedId != null && !listener.authorizePeer(
                        this,
                        verifiedId,
                        deviceBtMac.ifEmpty { null },
                        peerDeviceName.ifEmpty { null },
                        requireDeviceBtMac = false,
                    )
                ) {
                    debugLog("airplay /pair-verify rejected for unauthorized controller=$verifiedId peer=$host")
                    peerRejected = true
                    closeAfterCurrentResponse = true
                    RtspMessage.Response(status = 403)
                } else {
                    RtspMessage.Response(
                        headers = mapOf("Content-Type" to PAIRING_CONTENT_TYPE),
                        body = body,
                    )
                }
            }
            path.endsWith("/auth-setup") -> {
                val body = mfi?.let { MfiSapAuthSetup.handle(request.body, it) }
                if (body == null) RtspMessage.Response(status = 400)
                else RtspMessage.Response(headers = mapOf("Content-Type" to OCTET_CONTENT_TYPE), body = body)
            }
            path.endsWith("/info") -> {
                val requestInfo = try {
                    if (request.body.isEmpty()) emptyMap() else asMap(BplistCodec.decode(request.body)) ?: emptyMap()
                } catch (_: Exception) {
                    debugLog("airplay /info request=<unparseable ${request.body.size} bytes>")
                    emptyMap()
                }
                val baseInfo = displayControl.info(requestInfo)
                // 参照实现 e7.o()（/info 构建）抛出的异常由控制循环 catch Exception → 500（e7.java:1755-1766）。
                // v2 对齐：不再用 runCatching 吞掉 UltraInfoInjector 的 VSPI 校验失败，让它穿透到下方
                // handle(request) 的 catch → RtspMessage.Response(status = 500)（AirPlaySession.kt:611-620）。
                @Suppress("UNCHECKED_CAST")
                val info: Map<String, Any?> =
                    com.carup.car.ultra.UltraInfoInjector.inject(LinkedHashMap(baseInfo)) as? Map<String, Any?> ?: baseInfo
                Log.i(
                    TAG,
                    "airplay /info features=${info["features"]} " +
                        "audioFormats=${(info["audioFormats"] as? List<*>)?.size ?: 0} " +
                        "audioLatencies=${(info["audioLatencies"] as? List<*>)?.size ?: 0}",
                )
                debugLog(
                    "airplay /info audio=${if (config.wirelessAudio) "wireless PCM+Opus" else "wired PCM"} " +
                        "microphone=${config.microphone}",
                )
                debugLog("airplay /info displays=${info["displays"]}")
                RtspMessage.Response(
                    headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE),
                    body = BplistCodec.encode(info),
                )
            }
            request.method == "POST" && path.endsWith("/command") -> handleCommand(request)
            request.method == "POST" && path.endsWith("/feedback") -> {
                feedbackHeartbeatObserved = true
                val body = media.onFeedback(this)
                if (body == null) {
                    RtspMessage.Response(status = 200)
                } else {
                    RtspMessage.Response(
                        headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE),
                        body = BplistCodec.encode(body),
                    )
                }
            }
            else -> RtspMessage.Response(status = 200)
        }
    }

    private fun notifySetupResponseSent() {
        try {
            media.onSetupResponseSent(this)
        } catch (error: Exception) {
            Log.w(TAG, "airplay SETUP response callback failed", error)
        }
    }

    private fun debugLog(message: String, uiVisible: Boolean = true) {
        runCatching { Log.i(TAG, message) }
        if (!uiVisible) return
        if (!listener.shouldReportSessionDebugLog(this)) {
            if (!peerRejected) {
                synchronized(deferredDebugLogs) {
                    if (deferredDebugLogs.size >= MAX_DEFERRED_DEBUG_LOGS) {
                        deferredDebugLogs.removeFirst()
                    }
                    deferredDebugLogs.addLast(message)
                }
            }
            return
        }
        flushDeferredDebugLogs()
        try {
            listener.onDebugLog(message)
        } catch (error: Exception) {
            runCatching { Log.w(TAG, "debug log callback failed", error) }
        }
    }

    private fun flushDeferredDebugLogs() {
        val pending = synchronized(deferredDebugLogs) {
            if (deferredDebugLogs.isEmpty()) return
            deferredDebugLogs.toList().also { deferredDebugLogs.clear() }
        }
        for (line in pending) {
            try {
                listener.onDebugLog(line)
            } catch (error: Exception) {
                runCatching { Log.w(TAG, "deferred debug log callback failed", error) }
            }
        }
    }

    private fun isTraceEnabled(): Boolean {
        val ctx = media.hostContextOrNull() ?: return true
        return isDiagnosticLoggingEnabled(ctx)
    }

    private fun trace(message: String) {
        if (!isTraceEnabled()) return
        try {
            listener.onDebugLog("TRACE $message")
        } catch (error: Exception) {
            Log.w(TAG, "trace log callback failed", error)
        }
    }

    private inline fun trace(message: () -> String) {
        if (!isTraceEnabled()) return
        trace(message())
    }

    private fun handleSetup(request: RtspMessage.Request): RtspMessage.Response {
        val dict = try {
            asMap(BplistCodec.decode(request.body)) ?: return RtspMessage.Response(status = 400)
        } catch (error: Exception) {
            Log.e(TAG, "airplay SETUP plist decode failed body=${request.body.size}", error)
            return RtspMessage.Response(status = 400)
        }
        debugLog("airplay SETUP keys=${dict.keys.sorted()}")
        val streams = dict["streams"] as? List<*>
        if (streams != null) {
            if (!listener.authorizePeer(
                    this,
                    controllerId,
                    deviceBtMac.ifEmpty { null },
                    peerDeviceName.ifEmpty { null },
                    requireDeviceBtMac = true,
                )
            ) {
                debugLog("airplay SETUP(streams) rejected for unauthorized peer=${deviceBtMac.ifEmpty { host }}")
                peerRejected = true
                closeAfterCurrentResponse = true
                return RtspMessage.Response(status = 403)
            }
            val responseStreams = handleStreams(streams)
            debugLog("airplay SETUP response streams=$responseStreams")
            val body = BplistCodec.encode(linkedMapOf("streams" to responseStreams))
            trace { "airplay SETUP response bplistHex=${body.toHex()}" }
            return RtspMessage.Response(headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE), body = body)
        }

        val name = string(dict["name"])
        val deviceId = string(dict["deviceID"])
        val wifiMac = string(dict["macAddress"]).lowercase()
        val model = string(dict["model"])
        if (!listener.authorizePeer(
                this,
                controllerId,
                deviceId.ifEmpty { null },
                name.ifEmpty { null },
                requireDeviceBtMac = true,
            )
        ) {
            debugLog("airplay SETUP rejected for unauthorized peer name=$name deviceId=$deviceId host=$host")
            peerRejected = true
            closeAfterCurrentResponse = true
            return RtspMessage.Response(status = 403)
        }
        if (name.isNotEmpty()) peerDeviceName = name
        if (deviceId.isNotEmpty()) deviceBtMac = deviceId
        if (listener.shouldReportSessionDebugLog(this)) {
            flushDeferredDebugLogs()
        }
        if (name.isNotEmpty() || deviceId.isNotEmpty() || wifiMac.isNotEmpty()) {
            listener.onDeviceInfo(this, AirPlayDeviceInfo(name, deviceId, wifiMac, model))
        }

        val peerTimingPort = long(dict["timingPort"])?.toInt() ?: 0
        val eventPort = openEvent()
        val response = linkedMapOf<String, Any?>(
            "timingPort" to openTiming(peerTimingPort),
            "eventPort" to eventPort,
        )
        if (dict["keepAliveLowPower"] == true || dict["keepAliveLowPower"] == 1L) {
            response["keepAlivePort"] = openKeepAlive()
        }
        val enabledList = ArrayList(displayControl.negotiate(dict["features"], eventPort > 0))
        try {
            (dict["features"] as? List<*>)?.let { proposal ->
                ultraFeatureNegotiator(proposal, enabledList)
            }
        } catch (error: com.carup.car.ultra.UltraInfoInjector.UltraNegotiationException) {
            // 参照实现 e7.java:1288-1294：SETUP 协商段抛异常 → 400，连接保留（不落到控制循环的 500）。
            runCatching {
                Log.e(TAG, "airplay SETUP feature negotiation rejected proposal=${dict["features"]}", error)
            }
            return RtspMessage.Response(status = 400)
        }
        displayControl.syncNegotiatedFeatures(enabledList)
        response["enabledFeatures"] = enabledList
        if (sessionSetupCompletedAtNanos == 0L) {
            sessionSetupCompletedAtNanos = System.nanoTime()
        }
        return RtspMessage.Response(
            headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE),
            body = BplistCodec.encode(response),
        )
    }

    private fun handleStreams(streams: List<*>): List<Any?> {
        val result = arrayListOf<Any?>()
        for (entry in streams) {
            val stream = asMap(entry) ?: continue
            val type = long(stream["type"])?.toInt() ?: continue
            debugLog("airplay SETUP stream type=$type payload=$stream")
            when (type) {
                STREAM_TYPE_MAIN_SCREEN, STREAM_TYPE_ALT_SCREEN -> {
                    // 参照实现 e7.java:1916-2029 的 s()：111 与 110 同样直接交给媒体层，没有「未协商 altScreen 且未配仪表就拒」的分支。
                    val port = media.onScreen(this, type, stream)
                    debugLog("airplay screen stream type=$type dataPort=${port ?: "rejected"}")
                    if (port != null) {
                        activeStreams.add(type)
                        synchronized(activeStreamEntries) {
                            activeStreamEntries.add(ActiveStreamEntry(type))
                        }
                        displayControl.screenReady(type)
                        result.add(linkedMapOf("type" to type, "dataPort" to port))
                    }
                }
                STREAM_TYPE_MAIN_AUDIO, STREAM_TYPE_ALT_AUDIO, STREAM_TYPE_MAIN_HIGH_AUDIO -> {
                    val streamResponse = media.onAudio(this, type, stream)
                    debugLog(
                        "airplay audio stream type=$type accepted=${streamResponse != null} " +
                            "dataPort=${streamResponse?.get("dataPort") ?: "none"} " +
                            "controlPort=${streamResponse?.get("controlPort") ?: "none"}",
                    )
                    if (streamResponse != null) {
                        activeStreams.add(type)
                        val streamId = long(streamResponse["streamID"])
                            ?: long(stream["streamID"])
                            ?: long(stream["streamConnectionID"])
                        synchronized(activeStreamEntries) {
                            activeStreamEntries.add(ActiveStreamEntry(type, streamId = streamId))
                        }
                        result.add(streamResponse)
                    }
                }
                STREAM_TYPE_DATA -> {
                    val uuid = stream["clientTypeUUID"] as? String
                    val vpController = videoPlaybackController
                    val streamResponse = if (vpController != null && vpController.isVideoPlaybackUuid(uuid)) {
                        vpController.onSetupStream(this, stream)
                    } else {
                        media.onDataStream(this, stream)
                    }
                    debugLog(
                        "airplay data stream type=$type accepted=${streamResponse != null} " +
                            "dataPort=${streamResponse?.get("dataPort") ?: "none"}",
                    )
                    if (streamResponse != null) {
                        activeStreams.add(type)
                        val streamId = long(streamResponse["streamID"])
                            ?: long(stream["streamID"])
                            ?: long(stream["streamConnectionID"])
                        synchronized(activeStreamEntries) {
                            activeStreamEntries.add(
                                ActiveStreamEntry(type, uuid?.uppercase()?.takeIf { it.isNotEmpty() }, streamId),
                            )
                        }
                        result.add(streamResponse)
                    }
                }
                else -> debugLog("airplay unsupported stream type=$type")
            }
        }
        return result
    }


    /** APTransport 负载若是 RTSP 文本（大写方法名开头），交给后面的 RTSP 解析。 */
    private fun isRtspLike(payload: ByteArray): Boolean {
        if (payload.isEmpty()) return false
        val first = payload[0].toInt() and 0xFF
        return first in 'A'.code..'Z'.code
    }

    /** 参照实现 e7.java:1783-1825：把控制/事件通道里的 APTransport 二进制包解出来。 */
    private fun drainApTransport(
        buffer: ByteArray,
        output: BufferedOutputStream,
        eventChannel: Boolean,
        channelCipher: ControlCipher?,
    ): ByteArray {
        var rest = buffer
        var guard = 0
        while (ApTransport.hasHeader(rest) && guard++ < 8) {
            val (frame, remaining) = ApTransport.decode(rest)
            rest = remaining
            debugLog(
                "airplay APTransport rx type=${frame.typeName()} group=${frame.groupId} " +
                    "message=${frame.messageType} status=${frame.replyStatus} payload=${frame.payload.size}",
            )
            if (frame.type == ApTransport.SYNC || frame.type == ApTransport.ASYN) {
                // 参照实现 e7.r：先让视频设置控制器认领（mb4.f），没人认领的 sync 才回 rply status=-4。
                val reply = videoPlaybackController?.onApTransportFrame(frame)
                    ?: if (frame.type == ApTransport.SYNC) ApTransport.rejectSync(frame) else null
                if (reply != null) {
                    // 参照实现 e7.K()（e7.java:508-535，控制通道）与 L()（:537-553，事件通道）：应答在来包通道的
                    // 写锁内、经该通道的加密器加密后写出，不能明文直写，也不能在写锁外写。
                    val sent = if (eventChannel) {
                        synchronized(eventWriteLock) { writeSealed(output, channelCipher, reply) }
                    } else {
                        synchronized(controlWriteLock) { writeSealed(output, channelCipher, reply) }
                    }
                    if (!sent) debugLog("airplay APTransport rply failed")
                }
            } else if (isRtspLike(frame.payload)) {
                rest = frame.payload + rest
            }
        }
        return rest
    }

    /** 写锁内调用：有加密器就加密，没有（配对完成前）原样写出。 */
    private fun writeSealed(output: java.io.OutputStream, channelCipher: ControlCipher?, bytes: ByteArray): Boolean =
        try {
            output.write(channelCipher?.encrypt(bytes) ?: bytes)
            output.flush()
            true
        } catch (_: Exception) {
            false
        }

    /**
     * 参照实现 e7.L()（e7.java:537-553）：事件应答以标签 shared event response 交给写队列，超时 2000ms。
     * 执行体 s6 case 0 写前复核会话未关闭未中止、事件 socket 身份未变，不符就丢弃（event response generation changed）。
     */
    internal fun writeSharedEventResponse(
        source: Socket,
        eventChannelCipher: ControlCipher,
        response: ByteArray,
        output: java.io.OutputStream,
    ) {
        eventWriteQueue.offer("shared event response", SHARED_EVENT_WRITE_TIMEOUT_MILLIS) {
            if (closed.get() || aborting.get() || eventSocket !== source || source.isClosed) {
                debugLog("airplay event response generation changed")
                return@offer
            }
            synchronized(eventWriteLock) {
                output.write(eventChannelCipher.encrypt(response))
                output.flush()
            }
        }
    }

    /**
     * 共享通道形态下视频控制器主动发出的 APTransport 帧（返回键通知）走同一条事件写队列，
     * 写前复核与事件应答相同。没有事件通道或会话已关闭 / 已中止回 false。
     */
    private fun sendSharedApTransport(frame: ByteArray): Boolean {
        val socket = eventSocket ?: return false
        val cipher = eventCipher ?: return false
        if (closed.get() || aborting.get()) return false
        val output = runCatching { socket.getOutputStream() }.getOrNull() ?: return false
        writeSharedEventResponse(socket, cipher, frame, output)
        return true
    }

    /**
     * 参照实现 e7.java:2324（视频控制 A6B27562）、:2354（视频传输 BB493F61，共享与专用在分叉前同一次取值）：streamID 与 lane
     * 共用会话计数器 M0（初值 1，e7.java:163），但视频不跳 1。
     */
    internal fun nextVideoDataStreamId(): Long = dataStreamIdCounter.getAndIncrement()

    /** 参照实现 e7（字节码 8618-8635）：Ultra lane 的 streamID 取会话计数器，取到 1 时再取一次（1 留给 iAP 隧道，g20.java:542）。 */
    internal fun nextLaneDataStreamId(): Long {
        val id = dataStreamIdCounter.getAndIncrement()
        return if (id == 1L) dataStreamIdCounter.getAndIncrement() else id
    }

    /** 参照实现 e7.java:2109-2116：视频播放能力是否协商开启（Y.n.a）。 */
    internal fun isVideoPlaybackEnabled(): Boolean = config.videoPlayback.enabled

    private fun handleCommand(request: RtspMessage.Request): RtspMessage.Response {
        val streamIdHeader = request.headers["x-apple-streamid"]
        val vpController = videoPlaybackController
        if (streamIdHeader != null) {
            val streamId = runCatching { java.lang.Long.parseUnsignedLong(streamIdHeader.trim()) }.getOrNull()
                ?: return RtspMessage.Response(status = 400)
            if (vpController != null) {
                val reply = vpController.handleCommand(streamId, request.body)
                return if (reply != null) {
                    RtspMessage.Response(headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE), body = reply)
                } else {
                    RtspMessage.Response(status = 200)
                }
            }
            // 参照实现 e7.java:1657-1664：带 streamID 但没有对应的 RCS 流（v2：没有播放控制器）→ 只记日志并回 200，
            // 不进会话级命令分支。
            debugLog("airplay video playback command ignored: no RCS streamID=$streamId")
            return RtspMessage.Response(status = 200)
        }
        val body = try {
            asMap(BplistCodec.decode(request.body)) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap<String, Any?>()
        }
        val type = string(body["type"])
        val params = asMap(body["params"]) ?: emptyMap()
        try {
            displayControl.receive(type, params)
        } catch (error: IllegalArgumentException) {
            debugLog("airplay display command ignored type=$type reason=${error.message}")
        }
        debugLog("airplay command type=$type keys=${params.keys.sorted()}")
        if (type == "modesChanged") {
            val resources = (params["resources"] as? List<*>)
                ?.mapNotNull(::asMap)
                ?.sortedBy { long(it["resourceID"]) ?: Long.MAX_VALUE }
                ?.joinToString { resource ->
                    "id=${long(resource["resourceID"])} owner=${long(resource["entity"])} " +
                        "permanent=${long(resource["permanentEntity"])}"
                }
            debugLog("airplay modesChanged resources=${resources ?: "missing"}")
        }
        if (type == "requestUI") listener.onHostUiRequested(this)
        if (type == "setProxyParameters") {
            // 参照实现 e7.java:1572-1608：视频 feature 未协商 → 501；参数校验失败 → 400；成功 → 建网关回 200。
            if (!isVideoPlaybackEnabled()) {
                debugLog("airplay setProxyParameters rejected: video playback not negotiated (501)")
                return RtspMessage.Response(status = 501)
            }
            val peer = remoteAddress ?: run {
                debugLog("airplay setProxyParameters rejected: no session peer (400)")
                return RtspMessage.Response(status = 400)
            }
            val proxyParams = VideoProxyGateway.parseParams(params, peer)
            if (proxyParams == null) {
                debugLog("airplay setProxyParameters rejected: invalid parameters (400)")
                return RtspMessage.Response(status = 400)
            }
            videoProxyGateway?.close()
            val gateway = try {
                VideoProxyGateway(proxyParams, ::debugLog)
            } catch (error: Exception) {
                debugLog("airplay setProxyParameters gateway failed: ${error.javaClass.simpleName} (400)")
                return RtspMessage.Response(status = 400)
            }
            videoProxyGateway = gateway
            videoPlaybackController?.setProxyGateway(gateway)
            debugLog("airplay setProxyParameters accepted port=${gateway.localPort} https=${proxyParams.https}")
            return RtspMessage.Response(status = 200)
        }
        if (type == "ScreenMain") {
            // 参照实现 e7.java:1630-1652：切回主屏时本地停止视频（audio-only），不发 TEARDOWN；
            // 之后与其它命令一样回调 f7.u(this, type, params)（e7.java:1649）再回 200。
            videoPlaybackController?.onScreenMain()
        }
        if (type == "carplayUltra") {
            // 参照实现 qg1.u(e7,"carplayUltra",map)：体积/空调/电台命令由宿主桥接执行
            runCatching { com.carup.car.ultra.UltraEapBridge.handleCarplayUltraCommand(params) }
        }
        listener.onCommand(this, type, params)
        return RtspMessage.Response(status = 200)
    }

    private fun handleTeardown(request: RtspMessage.Request): RtspMessage.Response {
        var decodedBody: Any? = null
        val types = try {
            val decoded = BplistCodec.decode(request.body)
            decodedBody = decoded
            val dict = asMap(decoded)
            (dict?.get("streams") as? List<*>)
                ?.mapNotNull { entry -> long(asMap(entry)?.get("type"))?.toInt() }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        debugLog(
            "airplay TEARDOWN types=$types activeBefore=$activeStreams " +
                "body=${request.body.size} bytes payload=$decodedBody",
        )
        trace { "airplay TEARDOWN raw${request.body.size}Hex=${request.body.toHex()}" }

        val vpController = videoPlaybackController
        val dictMap = asMap(decodedBody)
        val rawStreams = (dictMap?.get("streams") as? List<*>)?.mapNotNull(::asMap) ?: emptyList()
        if (vpController != null && rawStreams.isNotEmpty()) {
            var handledVideoOnly = true
            var sawVideo = false
            for (s in rawStreams) {
                val t = long(s["type"])?.toInt()
                val uuid = s["clientTypeUUID"] as? String
                val streamId = long(s["streamID"]) ?: long(s["streamConnectionID"])
                if (t == STREAM_TYPE_DATA && vpController.isVideoPlaybackUuid(uuid)) {
                    sawVideo = true
                    vpController.onTeardownStream(uuid, streamId)
                } else {
                    handledVideoOnly = false
                }
            }
            if (sawVideo && handledVideoOnly) {
                return RtspMessage.Response(status = 200)
            }
        }

        if (types.isEmpty()) {
            vpController?.close()
            synchronized(activeStreamEntries) { activeStreamEntries.clear() }
            activeStreams.toList().forEach { displayControl.screenClosed(it); media.onTeardown(this, it) }
            activeStreams.clear()
        } else if (rawStreams.isNotEmpty()) {
            for (s in rawStreams) {
                val type = long(s["type"])?.toInt() ?: continue
                val uuid = (s["clientTypeUUID"] as? String)?.uppercase()?.takeIf { it.isNotEmpty() }
                val streamId = long(s["streamID"]) ?: long(s["streamConnectionID"])
                if (type == STREAM_TYPE_DATA && uuid == null && streamId == null) {
                    vpController?.close()
                }
                if (type == STREAM_TYPE_DATA && uuid != null && !peerRejected && listener.isSessionOwnerForCleanup(this)) {
                    // 参照实现 e7.I()：TEARDOWN 带 lane UUID → 只关对应 lane（不整会话回收）
                    runCatching { com.carup.car.ultra.lane.VehicleLaneBridge.closeLaneByUuid(uuid) }
                }
                val stillHasType = synchronized(activeStreamEntries) {
                    activeStreamEntries.removeAll { entry ->
                        when {
                            streamId != null -> entry.type == type && entry.streamId == streamId
                            uuid != null -> entry.type == type && entry.clientTypeUuid == uuid
                            else -> entry.type == type
                        }
                    }
                    activeStreamEntries.any { it.type == type }
                }
                if (!stillHasType && activeStreams.remove(type)) {
                    displayControl.screenClosed(type)
                    media.onTeardown(this, type)
                }
            }
        } else {
            types.forEach { type ->
                synchronized(activeStreamEntries) { activeStreamEntries.removeAll { it.type == type } }
                if (activeStreams.remove(type)) {
                    displayControl.screenClosed(type)
                    media.onTeardown(this, type)
                }
            }
        }
        return RtspMessage.Response(status = 200)
    }

    private fun openTiming(peerPort: Int): Int {
        val port = ntp.listen()
        if (peerPort > 0) peerAddress?.let { ntp.start(it, peerPort) }
        return port
    }

    private fun openKeepAlive(): Int {
        val socket = DatagramSocket(null)
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("::"), 0))
        keepAliveSocket = socket
        keepAliveThread = Thread({ runKeepAlive(socket) }, "airplay-keepalive").apply {
            isDaemon = true
            start()
        }
        return socket.localPort
    }

    private fun runKeepAlive(socket: DatagramSocket) {
        val buffer = ByteArray(512)
        while (!closed.get()) {
            try {
                socket.receive(DatagramPacket(buffer, buffer.size))
            } catch (_: Exception) {
                if (closed.get()) return
            }
        }
    }

    private fun openEvent(): Int {
        val server = ServerSocket(0, 50, InetAddress.getByName("::"))
        eventServer = server
        spawnEvent("airplay-event-accept") { acceptEvent(server) }
        return server.localPort
    }

    /** 参照实现 e7.close() 里的 b()（关 RCS 控制器）、d()（关 CarPlayVideoSettings）与 R0.close()（关视频代理）。 */
    private fun closeVideoPlayback() {
        runCatching { videoPlaybackController?.setProxyGateway(null) }
        runCatching { videoProxyGateway?.close() }
        videoProxyGateway = null
        runCatching { videoPlaybackController?.close() }
    }

    private fun teardown() {
        ntp.close()
        safeClose(keepAliveSocket)
        keepAliveSocket = null
        keepAliveThread?.interrupt()
        keepAliveThread = null
        safeClose(eventServer)
        eventServer = null
        safeClose(eventSocket)
        eventSocket = null
        eventCipher = null
        eventWriteQueue.close()
        eventThreads.forEach { it.interrupt() }
        eventThreads.clear()
    }

    private fun acceptEvent(server: ServerSocket) {
        try {
            val socket = server.accept()
            socket.setSoLinger(true, 0)
            runCatching { socket.tcpNoDelay = true }
            runCatching { socket.keepAlive = true }
            debugLog("airplay event connection accepted from ${socket.remoteSocketAddress}")
            eventSocket = socket
            val shared = pairVerify.shared
            if (shared == null) {
                Log.e(TAG, "airplay event rejected: pair-verify shared secret unavailable")
                safeClose(socket)
                close()
                return
            }
            val writeKey = AirPlayCrypto.hkdfSha512(
                shared,
                "Events-Salt".asciiBytes(),
                "Events-Write-Encryption-Key".asciiBytes(),
                32,
            )
            val readKey = AirPlayCrypto.hkdfSha512(
                shared,
                "Events-Salt".asciiBytes(),
                "Events-Read-Encryption-Key".asciiBytes(),
                32,
            )
            eventCipher = ControlCipher(readKey, writeKey)
            synchronized(eventWriteLock) {
                sendPendingNightModeLocked()
            }
            displayControl.flush()
            runEventRead(socket)
        } catch (error: Exception) {
            if (!closed.get()) {
                Log.e(TAG, "airplay event accept failed", error)
                close()
            }
        }
    }

    private fun runEventRead(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            var encrypted = ByteArray(0)
            var plaintext = ByteArray(0)
            val buffer = ByteArray(READ_CHUNK_BYTES)
            while (!closed.get()) {
                val count = input.read(buffer)
                if (count < 0) break
                val cipher = eventCipher ?: break
                encrypted += buffer.copyOf(count)
                val decrypted = try {
                    cipher.decrypt(encrypted)
                } catch (error: Exception) {
                    Log.e(TAG, "airplay event decrypt failed encrypted=${encrypted.size}", error)
                    break
                }
                encrypted = decrypted.rest
                plaintext += decrypted.data
                plaintext = drainApTransport(plaintext, output, eventChannel = true, channelCipher = cipher)
                val parsed = RtspMessage.parseMessages(plaintext)
                plaintext = parsed.rest
                for (message in parsed.messages) {
                    if (message.method.startsWith("RTSP/") || message.method.startsWith("HTTP/")) continue
                    debugLog(
                        "airplay event rx ${message.method} ${message.path} cseq=${message.headers["cseq"] ?: "-"} body=${message.body.size}",
                    )
                    displayControl.responseStarted()
                    val result = RtspMessage.Response(status = 200)
                    val response = RtspMessage.buildResponse(message, result)
                    trace {
                        "airplay event rx headers=${message.headers} " +
                            "bodyHex=${message.body.toHex()}"
                    }
                    trace { "airplay event tx wireHex=${response.toHex()}" }
                    writeSharedEventResponse(socket, cipher, response, output)
                    displayControl.responseSent()
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) Log.e(TAG, "airplay event read failed", error)
        } finally {
            debugLog("airplay event connection closed")
            if (eventSocket === socket) eventSocket = null
            eventCipher = null
            safeClose(socket)
            if (!closed.get()) close()
        }
    }

    private fun spawnEvent(name: String, body: () -> Unit) {
        val thread = Thread(body, name).apply { isDaemon = true }
        eventThreads.add(thread)
        thread.start()
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val PLIST_CONTENT_TYPE = "application/x-apple-binary-plist"
        const val PAIRING_CONTENT_TYPE = "application/pairing+tlv8"
        const val OCTET_CONTENT_TYPE = "application/octet-stream"

        const val STREAM_TYPE_MAIN_SCREEN = 110
        const val STREAM_TYPE_ALT_SCREEN = 111
        const val STREAM_TYPE_MAIN_AUDIO = 100
        const val STREAM_TYPE_ALT_AUDIO = 101
        const val STREAM_TYPE_MAIN_HIGH_AUDIO = 102
        const val STREAM_TYPE_DATA = 130

        const val READ_CHUNK_BYTES = 16 * 1024
        const val CONTROL_SOCKET_TIMEOUT_MILLIS = 2_000
        const val CONTROL_IDLE_TIMEOUT_MILLIS = 60_000L
        const val ACTIVE_FEEDBACK_IDLE_TIMEOUT_MILLIS = 10_000L
        const val OUTBOUND_TEARDOWN_TIMEOUT_MILLIS = 750L
        const val HID_PULSE_HOLD_MILLIS = 80L
        const val HID_PULSE_QUEUE_TIMEOUT_MILLIS = 500L
        /** 参照实现 wq.b("shared event response", 2000L, …)（e7.java:549）。 */
        const val SHARED_EVENT_WRITE_TIMEOUT_MILLIS = 2000L
        const val EVENT_READY_POLL_MILLIS = 25L
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val MAX_DEFERRED_DEBUG_LOGS = 24

        private val TEARDOWN_TIMER = ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "airplay-teardown-timer").apply { isDaemon = true }
        }.apply {
            removeOnCancelPolicy = true
        }
    }
}

@Volatile
internal var controlSocketTimeoutMillis: Int = 2_000

@Volatile
internal var controlIdleTimeoutMillis: Long = 60_000L

@Volatile
internal var activeFeedbackIdleTimeoutMillis: Long = 10_000L

@Volatile
internal var noMainScreenTimeoutMillis: Long = 18_000L

/**
 * 握手阶段保持 60s 宽裕超时；进入活跃投屏并收到周期性 `/feedback` 心跳后，
 * 若连续约 10s 无任何控制通道活动（如对端直接关闭 Wi-Fi 造成 TCP 半开），提前收口释放会话。
 */
internal fun resolveControlIdleTimeoutMillis(
    feedbackObserved: Boolean,
    hasActiveStreams: Boolean,
): Long = if (feedbackObserved && hasActiveStreams) {
    activeFeedbackIdleTimeoutMillis
} else {
    controlIdleTimeoutMillis
}

/**
 * 会话 SETUP / RECORD 成功后，若超过 [limitMillis]（默认 18s）仍未建立主屏视频流（type=110），
 * 即使对端仍在发 `/feedback` 心跳（典型如未开 Siri 的 iPhone 抢连）也必须超时收口，避免界面卡死在「显示画面」60s+。
 */
internal fun shouldAbortForNoMainScreen(
    setupCompletedAtNanos: Long,
    nowNanos: Long,
    hasMainScreenStream: Boolean,
    limitMillis: Long = noMainScreenTimeoutMillis,
): Boolean {
    if (setupCompletedAtNanos <= 0L || hasMainScreenStream || limitMillis <= 0L) return false
    return (nowNanos - setupCompletedAtNanos) >= limitMillis * 1_000_000L
}

/** 特性协商入口（Ultra 路径）；单测可替换，用于验证协商异常时 SETUP 回 400（参照实现 e7.java:1288-1294）。 */
@Volatile
internal var ultraFeatureNegotiator: (proposal: List<*>, enabledList: ArrayList<String>) -> Unit =
    ::applyUltraNegotiationFeatures

internal fun applyUltraNegotiationFeatures(proposal: List<*>, enabledList: ArrayList<String>) {
    try {
        com.carup.car.ultra.UltraInfoInjector.negotiateUltra(proposal, enabledList)
    } catch (error: com.carup.car.ultra.UltraInfoInjector.UltraNegotiationException) {
        // 配置自相矛盾（参照实现 t5）：向上抛给 handleSetup，回 400。
        throw error
    } catch (_: Throwable) {
        // 协商入口内部的意外异常照旧吞掉，不影响普通会话。
    }
    if ("altScreen" in enabledList && "uiContext" !in enabledList && proposal.contains("uiContext")) {
        enabledList.add("uiContext")
    }
}

/**
 * 参照实现 e7.q()（e7.java:1750-1754）：路径是 /command 且请求体文本含 setProxyParameters 时 trace 只记
 * `airplay control rx proxy parameters body=<redacted>`；其余请求才记 headers 与整包十六进制。
 */
internal fun controlRxTraceLine(path: String, headers: Map<String, String>, body: ByteArray): String =
    if (path.endsWith("/command") && String(body, Charsets.UTF_8).contains("setProxyParameters")) {
        "airplay control rx proxy parameters body=<redacted>"
    } else {
        "airplay control rx headers=$headers bodyHex=${body.toHexString()}"
    }

internal fun safeClose(closeable: Closeable?) {
    try {
        closeable?.close()
    } catch (_: Exception) {
        // Best-effort close.
    }
}

private fun ByteArray.toHex(): String = toHexString()

private fun asMap(value: Any?): Map<String, Any?>? {
    val map = value as? Map<*, *> ?: return null
    val result = LinkedHashMap<String, Any?>(map.size)
    for ((key, entry) in map) result[key.toString()] = entry
    return result
}

private fun string(value: Any?): String = value as? String ?: ""

private fun long(value: Any?): Long? = (value as? Number)?.toLong()

private fun isAndroidMainThread(): Boolean =
    runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false)
