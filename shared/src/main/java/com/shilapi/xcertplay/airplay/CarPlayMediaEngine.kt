package com.shilapi.xcertplay.airplay

import android.content.Context
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import java.io.Closeable
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

/** Rendering seam for the decrypted CarPlay media streams. */
interface MediaSink {
    fun hostContextOrNull(): Context? = null
    fun claimMainSurfaceForVideoPlayback(): Surface? = null
    fun releaseMainSurfaceFromVideoPlayback() {}
    fun onVideoCodec(type: Int, codec: VideoCodec) {}
    fun onVideoRecoveryHandler(type: Int, requestKeyFrame: (() -> Boolean)?) {}
    fun onVideoConfig(type: Int, codecData: ByteArray) {}
    fun onVideoFrame(type: Int, accessUnit: VideoAccessUnit) { accessUnit.close() }
    fun onScreenStreamActive(type: Int, active: Boolean) {}
    fun onScreenFirstFrame(type: Int) {}
    fun onAudioStarted(type: Int, format: AudioFormat, firstSample: Int) {}
    fun onAudioRtp(type: Int, format: AudioFormat, rtp: ByteArray, sample: Int) {}
    fun onAudioStopped(type: Int) {}
    fun onMicrophoneStarted(type: Int, config: MicrophoneConfig) {}
    fun onMicrophoneStopped(type: Int) {}
    fun onIapMessage(bytes: ByteArray) {}
}

/**
 * Concrete [AirPlayMediaHandler] that binds the screen, audio and iAP2 DataStream ports,
 * decrypts their payloads, and hands decoded media to a [MediaSink]. Main audio streams can
 * additionally return microphone audio when the phone supplies an input port.
 */
class CarPlayMediaEngine(
    private val sink: MediaSink,
    private val microphoneEnabled: Boolean = false,
    private val audioCaptureDirectory: File? = null,
    private val videoPacketLog: ((Int, VideoCodec, Long, ByteArray, ByteArray, Int, ByteArray?, Int) -> Unit)? = null,
) : AirPlayMediaHandler {
    internal data class StreamKey(
        val session: AirPlaySession,
        val type: Int,
        val uuid: String = "",
    )

    private data class AudioMeta(
        val owner: AirPlaySession,
        val type: Int,
        val format: AudioFormat,
        val connectionId: Any?,
        val playoutLatencyMs: Int,
        @Volatile var firstSample: Int? = null,
        @Volatile var originNs: Long? = null,
    )

    private data class PendingIapTunnel(
        val bridge: AirPlayIapTunnelStream,
        val handler: (BlockingDuplexByteStream) -> Boolean,
    )

    private val streams = ConcurrentHashMap<StreamKey, Closeable>()
    private val audioMeta = ConcurrentHashMap<Int, AudioMeta>()
    private val pendingMicrophone = ConcurrentHashMap<StreamKey, MicrophoneConfig>()
    private val startedMicrophone = ConcurrentHashMap.newKeySet<StreamKey>()
    private val audioCaptures = ConcurrentHashMap<Int, AudioPacketCapture>()
    private val pendingIapTunnels = ConcurrentHashMap<AirPlaySession, PendingIapTunnel>()
    @Volatile private var iapTunnelHandler: ((BlockingDuplexByteStream) -> Boolean)? = null

    override fun hostContextOrNull(): Context? = sink.hostContextOrNull()

    override fun claimMainSurfaceForVideoPlayback(): Surface? = sink.claimMainSurfaceForVideoPlayback()

    override fun releaseMainSurfaceFromVideoPlayback() = sink.releaseMainSurfaceFromVideoPlayback()

    override fun setIapTunnelHandler(handler: ((BlockingDuplexByteStream) -> Boolean)?) {
        iapTunnelHandler = handler
    }

    override fun onScreen(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Int? {
        if (streams.keys.any { it.type == type && it.session !== session }) {
            runCatching { Log.w(TAG, "rejecting screen stream type=$type from non-owner session; active owner present") }
            return null
        }
        val key = outputKey(session, stream) ?: return null
        val streamKey = StreamKey(session, type)
        Log.i(TAG, "airplay screen key connectionID=${unsignedPlistDecimal(stream["streamConnectionID"])}")
        val screen = ScreenStream(key)
        var streamCodec = VideoCodec.H264
        var firstFrameLogged = false
        // The no-display-UUID forceKeyFrame command targets the primary screen; any other
        // screen is addressed by the uuid its SETUP carried (defaulting to ALT_UUID on alt screen).
        val keyFrameCommand = if (type == STREAM_TYPE_MAIN_SCREEN) mainScreenKeyFrameCommand()
        else {
            val resolvedUuid = (stream["uuid"] as? String)?.takeIf { it.isNotEmpty() }
                ?: if (type == STREAM_TYPE_ALT_SCREEN) AirPlayInfoPlist.ALT_UUID else null
            resolvedUuid?.let(::screenKeyFrameCommand)
        }
        if (keyFrameCommand != null) {
            sink.onVideoRecoveryHandler(type) { session.sendCommand(keyFrameCommand) }
        }
        streams.put(streamKey, screen)?.close()
        val port = try {
            screen.listen(
                object : ScreenStream.Listener {
                    override fun onCodec(codec: VideoCodec) {
                        if (streams[streamKey] !== screen) return
                        streamCodec = codec
                        sink.onVideoCodec(type, codec)
                    }
                    override fun onPacket(
                        sequence: Long, header: ByteArray, wire: ByteArray, wireLength: Int,
                        plain: ByteArray?, plainLength: Int,
                    ) {
                        if (streams[streamKey] !== screen) return
                        videoPacketLog?.invoke(
                            type, streamCodec, sequence, header, wire, wireLength, plain, plainLength,
                        )
                    }
                    override fun onConfig(codecData: ByteArray) {
                        if (streams[streamKey] !== screen) return
                        session.logDebug("airplay screen config type=$type codec=$streamCodec bytes=${codecData.size}")
                        sink.onVideoConfig(type, codecData)
                    }
                    override fun onFrame(accessUnit: VideoAccessUnit) {
                        if (streams[streamKey] !== screen) {
                            accessUnit.close()
                            return
                        }
                        if (!firstFrameLogged) {
                            firstFrameLogged = true
                            session.logDebug("airplay screen first frame type=$type codec=$streamCodec bytes=${accessUnit.size}")
                            sink.onScreenFirstFrame(type)
                        }
                        sink.onVideoFrame(type, accessUnit)
                    }
                    override fun onClosed(cause: Throwable?) {
                        Log.w(
                            TAG,
                            "screen stream ended type=$type reason=${cause?.message ?: "peer EOF"}",
                        )
                        handleScreenClosed(session, streamKey, screen)
                    }
                },
            )
        } catch (error: Throwable) {
            streams.remove(streamKey, screen)
            runCatching { screen.close() }
            throw error
        }
        sink.onScreenStreamActive(type, true)
        return port
    }

    internal fun handleScreenClosed(session: AirPlaySession, streamKey: StreamKey, screen: Closeable) {
        if (!streams.remove(streamKey, screen)) {
            runCatching { Log.i(TAG, "ignored stale screen close type=${streamKey.type}") }
            return
        }
        val ownedByOther = streams.keys.any { it.type == streamKey.type && it.session !== session }
        if (!ownedByOther) {
            sink.onVideoRecoveryHandler(streamKey.type, null)
            sink.onScreenStreamActive(streamKey.type, false)
        }
        if (streamKey.type == STREAM_TYPE_ALT_SCREEN) {
            runCatching { Log.w(TAG, "alternate screen degraded type=111; awaiting peer SETUP") }
            return
        }
        session.abort("main screen stream ended type=${streamKey.type}")
    }

    override fun onAudio(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Map<String, Any?>? {
        if (streams.keys.any { it.type == type && it.session !== session }) {
            runCatching { Log.w(TAG, "rejecting audio stream type=$type from non-owner session; active owner present") }
            return null
        }
        val streamKey = StreamKey(session, type)
        streams.remove(streamKey)?.close()
        audioMeta.remove(type)
        audioCaptures.remove(type)?.close()
        stopMicrophone(streamKey)
        sink.onAudioStopped(type)

        val key = outputKey(session, stream) ?: return null
        val audioType = stream["audioType"]?.toString()?.lowercase() ?: "default"
        val format = AudioStreamCodec.fromFormatBits(
            (stream["audioFormat"] as? Number)?.toLong() ?: 0L,
            type,
            audioType,
        ).copy(framesPerPacket = (stream["framesPerPacket"] as? Number)?.toInt()?.takeIf { it > 0 })
        Log.i(
            TAG,
            "airplay audio format type=$type audioType=$audioType codec=${format.codec} " +
                "rate=${format.sampleRate} channels=${format.channels} " +
                "micPort=${(stream["dataPort"] as? Number)?.toInt() ?: 0}",
        )
        val connectionId = stream["streamConnectionID"]
        val latencyMs = (stream["audioLatencyMs"] as? Number)?.toInt() ?: 0
        val meta = AudioMeta(session, type, format, connectionId, latencyMs)
        val microphone = microphoneConfig(session, type, stream, format)
        if (microphone != null) pendingMicrophone[streamKey] = microphone

        val capture = audioCaptureDirectory?.let { AudioPacketCapture(it, type) }
        if (capture != null) audioCaptures[type] = capture
        val audio = AudioStream(key, type)
        streams.put(streamKey, audio)?.close()
        audioMeta[type] = meta
        val (dataPort, controlPort) = try {
            audio.listen(
                object : AudioStream.Listener {
                    override fun onStarted(firstSample: Int) {
                        if (streams[streamKey] !== audio) return
                        meta.firstSample = firstSample
                        meta.originNs = System.nanoTime()
                        sink.onAudioStarted(type, format, firstSample)
                    }

                    override fun onRtp(rtp: ByteArray, sample: Int) {
                        if (streams[streamKey] !== audio) return
                        sink.onAudioRtp(type, format, rtp, sample)
                    }

                    override fun onError(cause: Exception) {
                        if (streams.remove(streamKey, audio)) {
                            try {
                                sink.onAudioStopped(type)
                            } finally {
                                session.abort(
                                    "audio receive failed type=$type: ${cause.javaClass.simpleName}",
                                )
                            }
                        }
                    }

                    override fun onPacket(
                        wire: ByteArray,
                        rtp: ByteArray?,
                        sample: Int?,
                        error: Throwable?,
                    ) {
                        if (streams[streamKey] !== audio) return
                        capture?.record(wire, rtp, sample, error)
                    }
                },
            )
        } catch (error: Throwable) {
            streams.remove(streamKey, audio)
            audioMeta.remove(type, meta)
            runCatching { audio.close() }
            throw error
        }
        return linkedMapOf(
            "type" to type,
            "dataPort" to dataPort,
            "controlPort" to controlPort,
            "streamConnectionID" to unsignedPlistInteger(connectionId ?: 0L),
        )
    }

    override fun onDataStream(session: AirPlaySession, stream: Map<String, Any?>): Map<String, Any?>? {
        if (streams.keys.any { it.session !== session && (it.type == STREAM_TYPE_MAIN_SCREEN || it.type == STREAM_TYPE_DATA) }) {
            runCatching { Log.w(TAG, "rejecting data stream SETUP from non-owner session; active owner present") }
            return null
        }
        runCatching { com.carup.car.ultra.lane.VehicleLaneBridge.interceptSetup(session, stream) }
        val redirectPort = runCatching {
            com.carup.car.ultra.lane.VehicleLaneBridge.consumeRedirectPort()
        }.getOrDefault(0)
        if (redirectPort > 0) {
            // 参照实现 e7（字节码 8618-8635）：lane 的 streamID 取会话计数器 M0（初值 1），取到 1 时跳过。
            val streamId = session.nextLaneDataStreamId()
            session.logDebug(
                "AirPlay Ultra lane redirected clientTypeUUID=${stream["clientTypeUUID"]} " +
                    "dataPort=$redirectPort streamID=$streamId",
            )
            return ultraRedirectStreamResponse(redirectPort, streamId)
        }
        val uuid = (stream["clientTypeUUID"] as? String)?.uppercase() ?: return null
        val isPrimaryIap = uuid == IAP_DATASTREAM_UUID
        // （参照实现 g20.java:368-376、483、553-556）只有「有处理器」的 clientTypeUUID 才建隧道，其余一律拒绝
        // （不建隧道、不回 dataPort）。能走到这里的非 iAPChannel UUID 都没人认领：三条 lane 与 A6B27562/BB493F61
        // 已由 VehicleLaneBridge.interceptSetup、CarPlayVideoPlaybackController 在前面处理，CarPlayUpdateData、
        // CarPlayLoggingData 及未知 UUID 没有负载处理器。
        val rejectLog = dataStreamRejectLog(uuid)
        if (rejectLog != null) {
            if (rejectLog.isNotEmpty()) session.logDebug(rejectLog)
            return null
        }
        val shared = session.sharedSecret ?: return null
        val seed = unsignedPlistDecimal(stream["seed"]) ?: return null
        session.logDebug(
            "AirPlay iAP SETUP uuid=$uuid seed=$seed " +
                "streamConnectionID=${unsignedPlistDecimal(stream["streamConnectionID"]) ?: "none"}",
        )
        reapStaleDataStreams(activeSession = session)
        val key = AirPlayCrypto.hkdfSha512(
            shared,
            "DataStream-Salt$seed".toByteArray(Charsets.US_ASCII),
            DATASTREAM_OUTPUT_KEY.toByteArray(Charsets.US_ASCII),
            32,
        )
        val tunnel = IapTunnel(
            readKey = key,
            bindAddress = if (session.isWireless) {
                InetAddress.getByName("::")
            } else {
                session.localAddress
                    ?: when (session.remoteAddress) {
                        is Inet6Address -> InetAddress.getByName("::")
                        is Inet4Address -> InetAddress.getByName("0.0.0.0")
                        else -> InetAddress.getByName("0.0.0.0")
                    }
            },
        )
        val bridge = AirPlayIapTunnelStream(session, tunnel)
        val handler = iapTunnelHandler
        val usePrimaryHandler = isPrimaryIap && handler != null
        val port = try {
            if (usePrimaryHandler) {
                val boundPort = bridge.listen()
                session.logDebug(
                    "AirPlay iAP tunnel listening address=" +
                        "${if (session.isWireless) "::" else session.localAddress?.hostAddress ?: "wildcard"} " +
                        "port=$boundPort",
                )
                replacePendingIapTunnel(session, PendingIapTunnel(bridge, checkNotNull(handler)))
                boundPort
            } else {
                tunnel.listen(
                    object : IapTunnel.Listener {
                        override fun onIap(bytes: ByteArray) = sink.onIapMessage(bytes)

                        override fun onClosed(cause: Throwable?) {
                            Log.w(
                                TAG,
                                "iAP tunnel ended reason=${cause?.message ?: "peer EOF"}",
                            )
                            session.close()
                        }
                    },
                )
            }
        } catch (error: Throwable) {
            bridge.close()
            throw error
        }
        val streamKey = StreamKey(session, STREAM_TYPE_DATA, if (isPrimaryIap) "" else uuid)
        val stored: Closeable = if (usePrimaryHandler) bridge else tunnel
        val displaced = streams.put(streamKey, stored)
        if (displaced != null && displaced !== stored) {
            runCatching { displaced.close() }
        }
        return linkedMapOf<String, Any?>("type" to STREAM_TYPE_DATA, "streamID" to 1L, "dataPort" to port)
            .apply {
                stream["streamConnectionID"]?.let { connectionId ->
                    this["streamConnectionID"] = unsignedPlistInteger(connectionId)
                }
            }
    }

    override fun onSetupResponseSent(session: AirPlaySession) {
        pendingMicrophone.forEach { (key, config) ->
            if (key.session === session && startedMicrophone.add(key)) {
                sink.onMicrophoneStarted(key.type, config)
            }
        }
        val pending = pendingIapTunnels.remove(session) ?: return
        val attached = try {
            pending.handler(pending.bridge)
        } catch (error: Throwable) {
            Log.w(TAG, "iAP tunnel relay attachment failed", error)
            false
        }
        if (!attached) {
            Log.w(TAG, "iAP tunnel relay attachment was rejected after SETUP")
            pending.bridge.close()
            session.close()
        }
    }

    override fun onFeedback(session: AirPlaySession): Map<String, Any?>? {
        val active = audioMeta.values.filter { it.owner === session }
        if (active.isEmpty()) return null
        val streams = active.map { meta ->
            val entry = linkedMapOf<String, Any?>(
                "type" to meta.type,
                "sampleRate" to meta.format.sampleRate,
            )
            val firstSample = meta.firstSample
            val originNs = meta.originNs
            if (firstSample != null && originNs != null) {
                val nowNs = System.nanoTime()
                val elapsedSec = Math.max(
                    0.0,
                    (nowNs - originNs) / 1e9 - meta.playoutLatencyMs / 1000.0,
                )
                val firstUnsigned = firstSample.toLong() and 0xffff_ffffL
                val sampleTime = (firstUnsigned + Math.round(elapsedSec * meta.format.sampleRate)) and
                    0xffff_ffffL
                entry["streamConnectionID"] = unsignedPlistInteger(meta.connectionId ?: 0L)
                entry["timestamp"] = session.syncedNtp()
                entry["timestampRawNs"] = nowNs
                entry["sampleTime"] = sampleTime
            }
            entry
        }
        return linkedMapOf("streams" to streams)
    }

    override fun onTeardown(session: AirPlaySession, type: Int) {
        val hadOwnStream: Boolean = if (type == STREAM_TYPE_DATA) {
            clearPendingIapTunnel(session)
            val ownDataKeys = streams.keys.filter { it.session === session && it.type == STREAM_TYPE_DATA }
            ownDataKeys.forEach { key -> streams.remove(key)?.let { runCatching { it.close() } } }
            ownDataKeys.isNotEmpty()
        } else {
            streams.remove(StreamKey(session, type))?.also { runCatching { it.close() } } != null
        }
        stopMicrophone(StreamKey(session, type))
        val ownedByOther = streams.keys.any { it.type == type && it.session !== session }
        val otherSessionActive = streams.keys.any { it.session !== session }
        if (ownedByOther || (otherSessionActive && !hadOwnStream)) {
            runCatching { Log.i(TAG, "ignored teardown cleanup for type=$type from non-owner session") }
            return
        }
        if (audioMeta[type]?.owner === session || !otherSessionActive) {
            audioMeta.remove(type)
        }
        audioCaptures.remove(type)?.close()
        sink.onAudioStopped(type)
        if (isScreenStreamType(type)) {
            sink.onVideoRecoveryHandler(type, null)
            sink.onScreenStreamActive(type, false)
        }
    }

    override fun onSessionClosed(session: AirPlaySession) {
        clearPendingIapTunnel(session)
        pendingMicrophone.keys.filter { it.session === session }.forEach(::stopMicrophone)
        val sessionStreams = streams.keys.filter { it.session === session }
        sessionStreams.forEach { streams.remove(it)?.close() }
        val otherSessionTypes = streams.keys.filter { it.session !== session }.mapTo(HashSet()) { it.type }
        sessionStreams
            .filter { isScreenStreamType(it.type) && it.type !in otherSessionTypes }
            .forEach {
                sink.onVideoRecoveryHandler(it.type, null)
                sink.onScreenStreamActive(it.type, false)
            }
        sessionStreams
            .filter { it.type in STREAM_TYPE_MAIN_AUDIO..STREAM_TYPE_MAIN_HIGH_AUDIO && it.type !in otherSessionTypes }
            .forEach {
                audioMeta.remove(it.type)
                audioCaptures.remove(it.type)?.close()
                sink.onAudioStopped(it.type)
            }
        if (otherSessionTypes.none { it in STREAM_TYPE_MAIN_AUDIO..STREAM_TYPE_MAIN_HIGH_AUDIO }) {
            audioMeta.clear()
            audioCaptures.values.forEach(AudioPacketCapture::close)
            audioCaptures.clear()
        }
    }

    private fun replacePendingIapTunnel(session: AirPlaySession, next: PendingIapTunnel) {
        val previous = pendingIapTunnels.put(session, next)
        previous?.bridge?.close()
    }

    private fun reapStaleDataStreams(activeSession: AirPlaySession) {
        streams.keys
            .filter { it.type == STREAM_TYPE_DATA && it.session !== activeSession }
            .forEach { key -> streams.remove(key)?.let { runCatching { it.close() } } }
        pendingIapTunnels.keys
            .filter { it !== activeSession }
            .forEach { staleSession ->
                pendingIapTunnels.remove(staleSession)?.bridge?.let { runCatching { it.close() } }
            }
    }

    private fun clearPendingIapTunnel(session: AirPlaySession? = null) {
        if (session == null) {
            val pending = pendingIapTunnels.values.toList()
            pendingIapTunnels.clear()
            pending.forEach { it.bridge.close() }
            return
        }
        pendingIapTunnels.remove(session)?.bridge?.close()
    }

    private fun outputKey(session: AirPlaySession, stream: Map<String, Any?>): ByteArray? {
        return dataStreamKey(session, stream, DATASTREAM_OUTPUT_KEY)
    }

    private fun stopMicrophone(key: StreamKey) {
        pendingMicrophone.remove(key)
        if (startedMicrophone.remove(key)) sink.onMicrophoneStopped(key.type)
    }

    private fun microphoneConfig(
        session: AirPlaySession,
        type: Int,
        stream: Map<String, Any?>,
        format: AudioFormat,
    ): MicrophoneConfig? {
        val port = requestedMicrophonePort(microphoneEnabled, type, stream) ?: return null
        if (format.codec == AudioCodecKind.AAC_LC) {
            Log.w(TAG, "microphone input requested with unsupported AAC-LC format")
            return null
        }
        val host = session.remoteAddress ?: return null
        val key = dataStreamKey(session, stream, DATASTREAM_INPUT_KEY) ?: return null
        val formatBits = (stream["audioFormat"] as? Number)?.toLong() ?: 0L
        val micRate = if (format.codec == AudioCodecKind.OPUS) {
            AudioStreamCodec.opusCaptureRate(formatBits)
        } else {
            format.sampleRate
        }
        // 采集固定 16 kHz，速率由 PcmMonoResampler 变换到手机协商的速率，不再拒绝高速率；
        // 只有 AAC-ELD 编码器是单声道的，LPCM 的多声道由 expandMonoPcm 复制。
        if (format.codec == AudioCodecKind.AAC_ELD && format.channels != 1) {
            Log.w(TAG, "microphone AAC-ELD requires mono, requested channels=${format.channels}")
            return null
        }
        val framesPerPacket = (stream["framesPerPacket"] as? Number)?.toInt() ?: 0
        val eldFrames = if (format.codec == AudioCodecKind.AAC_ELD) {
            val samples = framesPerPacket.takeIf { it > 0 }
                ?: com.shilapi.xcertplay.media.AacEldFormat.DEFAULT_FRAMES_PER_PACKET
            if (samples != 480 && samples != 512) {
                Log.w(TAG, "unsupported AAC-ELD framesPerPacket=$samples")
                return null
            }
            samples
        } else null
        val frameMillis = if (format.codec == AudioCodecKind.OPUS) {
            20
        } else if (framesPerPacket > 0) {
            Math.round(framesPerPacket * 1000.0 / micRate).toInt().coerceIn(5, 60)
        } else {
            20
        }
        val opusBitrate = if (micRate <= 24_000) 48_000 else 96_000
        return MicrophoneConfig(
            audioType = format.audioType,
            sampleRate = micRate,
            channels = if (format.codec == AudioCodecKind.OPUS) 1 else format.channels,
            payloadType = type,
            frameMillis = frameMillis,
            host = host,
            port = port,
            key = key,
            codec = format.codec,
            bitrate = when (format.codec) {
                AudioCodecKind.OPUS -> opusBitrate
                AudioCodecKind.AAC_ELD -> 48_000
                else -> null
            },
            framesPerPacket = eldFrames ?: framesPerPacket.takeIf { it > 0 && format.codec != AudioCodecKind.OPUS },
        )
    }

    private fun dataStreamKey(
        session: AirPlaySession,
        stream: Map<String, Any?>,
        label: String,
    ): ByteArray? {
        val shared = session.sharedSecret ?: return null
        val connectionId = unsignedPlistDecimal(stream["streamConnectionID"]) ?: return null
        return AirPlayCrypto.hkdfSha512(
            shared,
            "DataStream-Salt$connectionId".toByteArray(Charsets.US_ASCII),
            label.toByteArray(Charsets.US_ASCII),
            32,
        )
    }

    private fun isScreenStreamType(type: Int): Boolean =
        type == STREAM_TYPE_MAIN_SCREEN || type == STREAM_TYPE_ALT_SCREEN

    private companion object {
        const val TAG = "xcertplay-usb"
        const val STREAM_TYPE_MAIN_SCREEN = 110
        const val STREAM_TYPE_ALT_SCREEN = 111
        const val STREAM_TYPE_MAIN_AUDIO = 100
        const val STREAM_TYPE_MAIN_HIGH_AUDIO = 102
        const val STREAM_TYPE_DATA = 130
        const val DATASTREAM_OUTPUT_KEY = "DataStream-Output-Encryption-Key"
        const val DATASTREAM_INPUT_KEY = "DataStream-Input-Encryption-Key"
    }
}

/** 参照实现 j23.java:42（iAPChannel）。 */
private const val IAP_DATASTREAM_UUID = "E9459FD0-BCAD-4C45-820F-1E72447EF2F2"

/** 参照实现 j23.java:32-41（j23.d、j23.e）：六通道表里没有处理器的两个通道。 */
private val RCS_UUIDS_WITHOUT_HANDLER = setOf(
    "09A8AA2D-8932-4048-9492-6B658D42C2A3", // CarPlayUpdateData
    "75AD9926-4777-42B2-A7D8-823EBEECF7AA", // CarPlayLoggingData
)

/**
 * （参照实现 g20.java:368-376、483、553-556）130 通道只给「有处理器」的 clientTypeUUID 建隧道。
 * 到 onDataStream 的 UUID 里 v2 有负载处理器的只有 iAPChannel；三条 lane（CarPlayProtocolData、
 * CarPlayProtocolData2、CarPlayClusterControl）与 A6B27562、BB493F61 由各自的认领者在前面接管，
 * 落到这里就是没人认领。
 *
 * @param uuid 已转大写的 clientTypeUUID
 * @return null = 接受；非 null = 拒绝，值为参照实现原文的失败日志（未知 UUID 参照实现静默，返回空串）
 */
internal fun dataStreamRejectLog(uuid: String): String? = when {
    uuid == IAP_DATASTREAM_UUID -> null
    uuid in RCS_UUIDS_WITHOUT_HANDLER ->
        "AirPlay Ultra RCS SETUP rejected clientType=$uuid: no handler"
    else -> ""
}

/**
 * 参照实现 e7（字节码 8804-8842）：lane 的 SETUP 应答只有 type / streamID / dataPort 三个键，
 * 不回显 streamConnectionID（回显该键的是上面的通用 130 通道分支）。
 */
internal fun ultraRedirectStreamResponse(
    redirectPort: Int,
    streamId: Long,
): Map<String, Any?> = linkedMapOf<String, Any?>(
    "type" to 130,
    "streamID" to streamId,
    "dataPort" to redirectPort,
)

/** The input port, rather than the downlink category, signals that the phone requests a mic. */
internal fun requestedMicrophonePort(
    microphoneEnabled: Boolean,
    type: Int,
    stream: Map<String, Any?>,
): Int? {
    if (!microphoneEnabled || type != 100) return null
    return (stream["dataPort"] as? Number)?.toLong()?.takeIf { it in 1..65535 }?.toInt()
}

internal fun unsignedPlistDecimal(value: Any?): String? = when (value) {
    is Long -> java.lang.Long.toUnsignedString(value)
    is Int -> Integer.toUnsignedString(value)
    is Short -> (value.toInt() and 0xffff).toString()
    is Byte -> (value.toInt() and 0xff).toString()
    is BigInteger -> if (value.signum() >= 0) value.toString() else null
    else -> (value as? Number)?.toLong()?.let(java.lang.Long::toUnsignedString)
}

internal fun unsignedPlistInteger(value: Any?): Any = when (value) {
    is Long -> if (value < 0) BigInteger(java.lang.Long.toUnsignedString(value)) else value
    is Int -> if (value < 0) BigInteger(Integer.toUnsignedString(value)) else value
    else -> value ?: 0L
}

/** AirPlaySender carEndpoint_forceKeyFrame defaults to the primary stream with empty params. */
internal fun mainScreenKeyFrameCommand(): Map<String, Any?> =
    linkedMapOf("type" to "forceKeyFrame", "params" to emptyMap<String, Any?>())

/**
 * AirPlaySender reads params["uuid"] as a CFString (0x25154d538) and, when non-empty, restarts
 * the bitstream of carEndpoint_getScreenStreamForDisplayUUID instead of the primary stream.
 */
internal fun screenKeyFrameCommand(displayUuid: String): Map<String, Any?> =
    linkedMapOf("type" to "forceKeyFrame", "params" to linkedMapOf("uuid" to displayUuid))
