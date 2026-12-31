package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Surface
import com.carup.car.media.SpeakerRefBuffer
import com.carup.car.wireless.AudioClockAndNavHelper
import com.carup.car.wireless.AudioRouteSelector
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.MediaSink
import com.shilapi.xcertplay.airplay.MicrophoneConfig
import com.shilapi.xcertplay.airplay.VideoAccessUnit
import com.shilapi.xcertplay.airplay.VideoBufferPool
import com.shilapi.xcertplay.airplay.VideoCodec
import com.shilapi.xcertplay.airplay.toHexString
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/**
 * Android rendering backend for the CarPlay media engine. Video frames are
 * decoded with MediaCodec onto a Surface; audio streams are decoded to PCM and
 * played through AudioTrack. Call [close] when the session tears down.
 */
class AndroidMediaSink(
    private val context: Context,
    surface: Surface? = null,
    private val videoWidth: Int = 1280,
    private val videoHeight: Int = 720,
    private val preferSoftwareHevcDecoder: Boolean = false,
    private val advancedAudioChannelMapping: Boolean = false,
    private val mainMediaAudioBufferDurationMs: Int = MainMediaAudioBuffer.DEFAULT_DURATION_MS,
    private val microphoneGainPercent: Int = MicrophoneGain.DEFAULT_PERCENT,
    mediaMetricsMonitor: MediaMetricsMonitor? = null,
    onScreenStreamActiveChanged: ((Int, Boolean) -> Unit)? = null,
    private val videoSizes: Map<Int, Pair<Int, Int>> = emptyMap(),
    private val mediaTap: MediaTap? = null,
    private val onClosed: () -> Unit = {},
    private val audioFocus: AudioFocusSession? = null,
    private val mirrorMainToCluster: Boolean = false,
    private val onAudioRendererExhausted: ((Int, Throwable) -> Unit)? = null,
    audioFocusEnabled: Boolean = true,
) : MediaSink {
    @Volatile private var focusEnabledFlag: Boolean = audioFocusEnabled
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var mainSurfaceClaimedForPlayback = false
    // 参照实现 rc.b(rc.java:149-172)：镜像解码器未在期限内释放 Surface → "attach skipped"，不认领。
    // rc.b 轮询 300×5ms=1500ms；v2 VideoDecoder.setSurface(null) 同步等待，这里用它返回的结果判定。
    @Volatile private var lastClaimSkippedForDetachTimeout = false
    /** 认领主 Surface 时按参照实现释放了 codec 的其余镜像解码器（流类型），释放主 Surface 时逐个恢复。 */
    private val mirrorDecodersReleasedForPlayback = ConcurrentHashMap.newKeySet<Int>()
    private val defaultSurface = surface
    @Volatile private var screenStreamActiveChanged = onScreenStreamActiveChanged
    @Volatile private var screenFirstFrameListener: ((Int) -> Unit)? = null
    private val surfaces = ConcurrentHashMap<Int, Surface>()
    private val videoDecoders = ConcurrentHashMap<Int, VideoDecoder>()
    private val audioRenderers = ConcurrentHashMap<Int, AudioRenderer>()
    private val terminatedAudioStreams = ConcurrentHashMap.newKeySet<Int>()
    private val microphoneUplinks = ConcurrentHashMap<Int, MicrophoneUplink>()
    private val videoRecoveryHandlers = ConcurrentHashMap<Int, () -> Boolean>()
    private val pendingVideoCodec = ConcurrentHashMap<Int, VideoCodec>()
    private val videoConfigs = ConcurrentHashMap<Int, Pair<VideoCodec, ByteArray>>()
    private val mirrorBufferPool = VideoBufferPool()
    private val previewLock = Any()
    @Volatile private var mediaMetricsMonitor = mediaMetricsMonitor

    private val duckListener: (Boolean) -> Unit = { ducked ->
        audioRenderers.values.forEach { it.applyDuckState(ducked) }
    }

    init {
        audioFocus?.retain(this)
        audioFocus?.addDuckListener(duckListener)
    }

    fun setAudioFocusEnabled(enabled: Boolean) {
        if (focusEnabledFlag == enabled) return
        focusEnabledFlag = enabled
        audioRenderers.values.forEach { it.onAudioFocusEnabledChanged(enabled) }
    }

    private fun effectiveAudioFocusEnabled(): Boolean =
        (audioFocus?.isEnabled() ?: true) && focusEnabledFlag

    /**
     * [streamStop]：参照实现 rc.i（rc，字节码 1476-1580）——流停止时对剩余每个已启动的媒体渲染器重取焦点，
     * 不看麦克风或其它渲染器。麦克风停止 / 导航空闲这两处是 v2 自有的触发点，保留原有门控。
     */
    private fun reacquireMediaFocus(reason: String, streamStop: Boolean = false) {
        if (!streamStop && blocksMediaRestore()) return
        audioRenderers.values.forEach { renderer ->
            if (renderer.isMediaChannel()) renderer.reacquireFocus(reason)
        }
    }

    private fun blocksMediaRestore(): Boolean =
        microphoneUplinks.isNotEmpty() || audioRenderers.values.any { it.blocksMediaRestore() }

    override fun hostContextOrNull(): Context = context

    override fun claimMainSurfaceForVideoPlayback(): Surface? {
        mainSurfaceClaimedForPlayback = true
        val mainDecoder = videoDecoders[STREAM_TYPE_MAIN_SCREEN]
        if (mainDecoder != null && !mainDecoder.setSurface(null)) {
            // 参照实现 rc.java:165-172 "CarPlay video playback Surface attach skipped: mirror decoder detach timed out"
            lastClaimSkippedForDetachTimeout = true
            Log.w(TAG, "CarPlay video playback Surface attach skipped: mirror decoder detach timed out")
            // 调用方拿到 null 不会再调 releaseMainSurfaceFromVideoPlayback()，
            // 认领态留在这里会让 110 的入帧、配置、换 Surface 一直被挡到会话结束；这里同样撤销。
            releaseMainSurfaceFromVideoPlayback()
            return null
        }
        lastClaimSkippedForDetachTimeout = false
        // 参照实现 rc.a（rc，字节码 340-378）：认领时对 x 里全部镜像解码器置 h0=false、x0=null，工作线程随即释放 codec。
        // 主解码器已在上面摘除；其余（如 111）同样摘除（工作线程 changeSurface(null) → releaseDecoder），
        // 释放主 Surface 时按各自的 lastConfig 重建。
        for (type in mirrorDecodersToReleaseOnClaim(videoDecoders.keys, STREAM_TYPE_MAIN_SCREEN)) {
            videoDecoders[type]?.let { decoder ->
                runCatching { decoder.setSurface(null) }
                mirrorDecodersReleasedForPlayback.add(type)
            }
        }
        val main = surfaces[STREAM_TYPE_MAIN_SCREEN]
        if (!isMainSurfaceAttachable(main != null, main?.isValid == true)) {
            // 参照实现 rc.a（rc，字节码 425-458）：只认挂在 110 上的 Surface，取不到或已失效就不挂接、直接返回，
            // 不回退默认 Surface。v2 的调用方拿到 null 不会再调 releaseMainSurfaceFromVideoPlayback()，
            // 这里自行撤销认领态，否则镜像帧会一直被 onVideoFrame 丢弃。
            releaseMainSurfaceFromVideoPlayback()
            return null
        }
        return main
    }

    override fun releaseMainSurfaceFromVideoPlayback() {
        mainSurfaceClaimedForPlayback = false
        // 参照实现 rc.g（rc，字节码 1307-1324）：认领时摘除的其余镜像解码器恢复到各自的 Surface；已无 codec 的按 lastConfig 重建。
        val releasedTypes = mirrorDecodersReleasedForPlayback.toList()
        mirrorDecodersReleasedForPlayback.clear()
        for (type in releasedTypes) {
            val target = surfaces[type] ?: continue
            if (!target.isValid) continue
            runCatching { videoDecoders[type]?.setSurface(target) }
                .onFailure { Log.w(TAG, "video decoder restore after playback failed type=$type", it) }
        }
        val targetSurface = surfaces[STREAM_TYPE_MAIN_SCREEN] ?: defaultSurface
        if (targetSurface == null || !targetSurface.isValid) return
        val existing = videoDecoders[STREAM_TYPE_MAIN_SCREEN]
        if (existing != null) {
            existing.setSurface(targetSurface)
        } else {
            videoConfigs[STREAM_TYPE_MAIN_SCREEN]?.let { (codec, data) ->
                videoDecoder(STREAM_TYPE_MAIN_SCREEN, midStream = true).configure(codec, data)
            }
        }
        val handler = videoRecoveryHandlers[STREAM_TYPE_MAIN_SCREEN]
        if (handler != null) {
            Thread { runCatching { handler() } }.apply { isDaemon = true; start() }
        }
    }

    fun setSurface(type: Int, surface: Surface) {
        surfaces[type] = surface
        if (type == STREAM_TYPE_MAIN_SCREEN && mainSurfaceClaimedForPlayback) {
            return
        }
        if (mirrorMainToCluster && type == STREAM_TYPE_ALT_SCREEN) {
            synchronized(previewLock) {
                val decoder = videoDecoders[type]
                if (decoder != null) {
                    decoder.setSurface(surface)
                } else {
                    videoConfigs[type]?.let { (codec, data) ->
                        videoDecoder(type, midStream = true).configure(codec, data)
                    }
                }
            }
            return
        }
        if (!forwarded(type)) {
            videoDecoders[type]?.setSurface(surface)
            return
        }
        // A forwarded stream has no local decoder until a preview appears; start at the last config.
        synchronized(previewLock) {
            val decoder = videoDecoders[type]
            if (decoder != null) decoder.setSurface(surface)
            else videoConfigs[type]?.let { (codec, data) -> videoDecoder(type, midStream = true).configure(codec, data) }
        }
    }

    fun clearSurface(type: Int, surface: Surface) {
        if (mirrorMainToCluster && type == STREAM_TYPE_ALT_SCREEN) {
            synchronized(previewLock) {
                if (surfaces.remove(type, surface)) {
                    videoDecoders.remove(type)?.apply { setSurface(null) }?.close()
                }
            }
            return
        }
        if (!forwarded(type)) {
            if (surfaces.remove(type, surface)) videoDecoders[type]?.setSurface(null)
            return
        }
        // Holding frames for a future Surface would apply backpressure to the forwarded stream.
        synchronized(previewLock) {
            if (surfaces.remove(type, surface)) videoDecoders.remove(type)?.apply { setSurface(null) }?.close()
        }
    }

    /** Asks the phone for a random access picture; false when the stream cannot be asked. */
    fun requestKeyFrame(type: Int): Boolean = videoRecoveryHandlers[type]?.invoke() ?: false

    fun setScreenStreamActiveChangedListener(listener: ((Int, Boolean) -> Unit)?) {
        screenStreamActiveChanged = listener
    }

    fun setScreenFirstFrameListener(listener: ((Int) -> Unit)?) {
        screenFirstFrameListener = listener
    }

    fun setMediaMetricsMonitor(monitor: MediaMetricsMonitor?) {
        mediaMetricsMonitor = monitor
        videoDecoders.values.forEach { it.setMediaMetricsMonitor(monitor) }
        audioRenderers.values.forEach { it.setMediaMetricsMonitor(monitor) }
    }

    override fun onVideoRecoveryHandler(type: Int, requestKeyFrame: (() -> Boolean)?) {
        if (requestKeyFrame == null) videoRecoveryHandlers.remove(type)
        else videoRecoveryHandlers[type] = requestKeyFrame
    }

    override fun onVideoCodec(type: Int, codec: VideoCodec) {
        pendingVideoCodec[type] = codec
        if (mirrorMainToCluster && type == STREAM_TYPE_MAIN_SCREEN) {
            pendingVideoCodec[STREAM_TYPE_ALT_SCREEN] = codec
        }
    }

    override fun onVideoConfig(type: Int, codecData: ByteArray) {
        // 参照实现 kf.java:120-123：配置 > 256KB 直接丢弃（不重建解码器）
        if (codecData.size > MAX_VIDEO_CONFIG_BYTES) {
            Log.w(TAG, "video config too large type=$type bytes=${codecData.size}; dropped")
            return
        }
        val codec = pendingVideoCodec[type] ?: VideoCodec.H264
        videoConfigs[type] = codec to codecData.copyOf()
        if (mirrorMainToCluster && type == STREAM_TYPE_MAIN_SCREEN) {
            videoConfigs[STREAM_TYPE_ALT_SCREEN] = codec to codecData.copyOf()
            synchronized(previewLock) {
                if (surfaces[STREAM_TYPE_ALT_SCREEN] != null) {
                    videoDecoder(STREAM_TYPE_ALT_SCREEN).configure(codec, codecData)
                }
            }
        }
        if (type == STREAM_TYPE_MAIN_SCREEN && mainSurfaceClaimedForPlayback) return
        if (!forwarded(type)) {
            videoDecoder(type).configure(codec, codecData)
            return
        }
        mediaTap?.onVideoConfig(type, codec, codecData.copyOf())
        synchronized(previewLock) {
            if (surfaces[type] != null) videoDecoder(type).configure(codec, codecData)
        }
    }

    override fun onVideoFrame(type: Int, accessUnit: VideoAccessUnit) {
        // 参照实现 kf.java:722：帧 > 4MB 直接丢弃（不触发解码器重建）
        if (accessUnit.size > MAX_VIDEO_FRAME_BYTES) {
            Log.w(TAG, "video frame too large type=$type bytes=${accessUnit.size}; dropped")
            accessUnit.close()
            return
        }
        val arrivalNs = System.nanoTime()
        val arrivalUs = arrivalNs / 1_000L
        if (type == STREAM_TYPE_MAIN_SCREEN) mediaMetricsMonitor?.recordVideoFrameReceived(arrivalNs)
        if (type == STREAM_TYPE_MAIN_SCREEN && mainSurfaceClaimedForPlayback) {
            accessUnit.close()
            return
        }
        if (mirrorMainToCluster && type == STREAM_TYPE_MAIN_SCREEN) {
            val altDecoder = videoDecoders[STREAM_TYPE_ALT_SCREEN]
            if (altDecoder != null && surfaces[STREAM_TYPE_ALT_SCREEN] != null) {
                val copyLease = mirrorBufferPool.acquire(accessUnit.size)
                accessUnit.bytes.copyInto(copyLease.bytes, 0, 0, accessUnit.size)
                altDecoder.submit(VideoAccessUnit(copyLease, accessUnit.size), arrivalUs)
            }
        }
        if (!forwarded(type)) {
            videoDecoder(type).submit(accessUnit, arrivalUs)
            return
        }
        if (mediaTap?.wantsVideoFrames(type) == true) {
            val forwardedUnit = MediaCodecSupport.toLengthPrefixed(accessUnit.bytes.copyOf(accessUnit.size))
            if (forwardedUnit.isNotEmpty()) mediaTap.onVideoFrame(type, forwardedUnit, arrivalUs)
        }
        // Only a preview decoder created with a Surface may take frames; it never holds them.
        val decoder = videoDecoders[type]
        if (decoder != null) decoder.submit(accessUnit, arrivalUs) else accessUnit.close()
    }

    override fun onScreenFirstFrame(type: Int) {
        screenFirstFrameListener?.invoke(type)
    }

    override fun onScreenStreamActive(type: Int, active: Boolean) {
        if (!active) {
            videoDecoders.remove(type)?.close()
            pendingVideoCodec.remove(type)
            videoConfigs.remove(type)
            videoRecoveryHandlers.remove(type)
        }
        mediaTap?.onVideoActive(type, active)
        screenStreamActiveChanged?.invoke(type, active)
        if (mirrorMainToCluster && type == STREAM_TYPE_MAIN_SCREEN) {
            if (!active) {
                videoDecoders.remove(STREAM_TYPE_ALT_SCREEN)?.close()
                pendingVideoCodec.remove(STREAM_TYPE_ALT_SCREEN)
                videoConfigs.remove(STREAM_TYPE_ALT_SCREEN)
            }
            screenStreamActiveChanged?.invoke(STREAM_TYPE_ALT_SCREEN, active)
        }
    }

    private fun forwarded(type: Int) = mediaTap?.forwardsVideo(type) == true

    override fun onAudioStarted(type: Int, format: AudioFormat, firstSample: Int) {
        terminatedAudioStreams.remove(type)
        audioRenderer(type, format).start()
    }

    override fun onAudioRtp(type: Int, format: AudioFormat, rtp: ByteArray, sample: Int) {
        if (type in terminatedAudioStreams) return
        val renderer = audioRenderer(type, format)
        // 通话/Siri/导航(100/101) 偶发 HAL 异常重建或中途切格式时 onAudioStarted 不会重发，
        // start() 本身幂等，确保重建后的渲染器立即启动不再永久静默丢包。
        renderer.start()
        renderer.submit(rtp, sample)
    }

    override fun onAudioStopped(type: Int) {
        terminatedAudioStreams.add(type)
        val removed = audioRenderers.remove(type)
        removed?.close()
        mediaTap?.onAudioStopped(type)
        if (shouldReacquireMediaFocusAfterStreamStop(removed != null, removed?.isMediaChannel() == true)) {
            reacquireMediaFocus("audio stream stopped type=$type", streamStop = true)
        }
    }

    override fun onMicrophoneStarted(type: Int, config: MicrophoneConfig) {
        val existing = microphoneUplinks[type]
        if (existing != null && existing.matchesConfig(config) && existing.isHealthy()) {
            return
        }
        if (existing != null) {
            microphoneUplinks.remove(type, existing)
            existing.close()
        }
        var uplinkRef: MicrophoneUplink? = null
        val uplink = MicrophoneUplink(
            context = context,
            config = config,
            microphoneGainPercent = microphoneGainPercent,
            onReleased = {
                uplinkRef?.let { microphoneUplinks.remove(type, it) }
                reacquireMediaFocus("microphone released type=$type")
            },
        )
        uplinkRef = uplink
        microphoneUplinks[type] = uplink
        if (!uplink.start()) microphoneUplinks.remove(type, uplink)
    }

    override fun onMicrophoneStopped(type: Int) {
        microphoneUplinks.remove(type)?.close()
        reacquireMediaFocus("microphone stopped type=$type")
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        audioFocus?.removeDuckListener(duckListener)
        videoDecoders.values.forEach(VideoDecoder::close)
        videoDecoders.clear()
        videoRecoveryHandlers.clear()
        pendingVideoCodec.clear()
        videoConfigs.clear()
        audioRenderers.values.forEach(AudioRenderer::close)
        audioRenderers.clear()
        terminatedAudioStreams.clear()
        microphoneUplinks.values.forEach(MicrophoneUplink::close)
        microphoneUplinks.clear()
        audioFocus?.release(this)
        onClosed()
    }

    private fun videoDecoder(type: Int, midStream: Boolean = false): VideoDecoder =
        videoDecoders.computeIfAbsent(type) {
            val keyFrameType = if (mirrorMainToCluster && type == STREAM_TYPE_ALT_SCREEN) {
                STREAM_TYPE_MAIN_SCREEN
            } else {
                type
            }
            val initialSurface = if (type == STREAM_TYPE_MAIN_SCREEN && mainSurfaceClaimedForPlayback) {
                null
            } else {
                surfaces[type] ?: defaultSurface
            }
            VideoDecoder(
                initialSurface,
                videoSizes[type]?.first ?: videoWidth,
                videoSizes[type]?.second ?: videoHeight,
                preferSoftwareHevcDecoder,
                mediaMetricsMonitor,
                requestKeyFrame = {
                    val handler = videoRecoveryHandlers[keyFrameType] ?: return@VideoDecoder false
                    if (isAndroidMainThread()) {
                        Thread { runCatching { handler() } }.apply { isDaemon = true; start() }
                        true
                    } else {
                        handler()
                    }
                },
                midStream = midStream,
            )
        }

    @Synchronized
    private fun audioRenderer(type: Int, format: AudioFormat): AudioRenderer {
        val existing = audioRenderers[type]
        if (existing?.format == format) return existing
        existing?.close()
        return AudioRenderer(
            context,
            type,
            format,
            advancedAudioChannelMapping,
            mainMediaAudioBufferDurationMs,
            mediaMetricsMonitor,
            mediaTap,
            audioFocusEnabled = ::effectiveAudioFocusEnabled,
            initialDucked = { audioFocus?.isDucked() == true },
            canReacquireMediaFocus = { !blocksMediaRestore() },
            onNavIdleRelease = {
                reacquireMediaFocus("navigation/voice idle type=$type")
            },
            onRendererExhausted = { err ->
                if (shouldAbortSessionOnAudioExhausted(type)) {
                    terminatedAudioStreams.add(type)
                } else {
                    // 通话/Siri/导航等瞬态音频流(100/101)偶发 AudioTrack 抖动时仅清理当前实例，
                    // 允许下一次通话/语音包重新创建渲染器，不拉黑流也不踢断整条 CarPlay 会话。
                    audioRenderers.remove(type)
                }
                onAudioRendererExhausted?.invoke(type, err)
            },
        ).also {
            audioRenderers[type] = it
        }
    }

    companion object {
        private const val STREAM_TYPE_MAIN_SCREEN = 110
        private const val STREAM_TYPE_ALT_SCREEN = 111
        private const val STREAM_TYPE_VOICE_AUDIO = 100
        private const val STREAM_TYPE_ALT_AUDIO = 101
        /** 参照实现 kf.java:120-123：视频配置上限 256KB。 */
        private const val MAX_VIDEO_CONFIG_BYTES = 262144
        /** 参照实现 kf.java:722：单帧上限 4MB。 */
        private const val MAX_VIDEO_FRAME_BYTES = 4194304
        private const val TAG = "xcertplay-usb"

        /**
         * 单路音频渲染器耗尽重试预算时，是否应中止整条 CarPlay 会话：
         * - `type=100`（电话/微信视频/Siri/提示音）与 `type=101`（导航播报）为瞬态辅助音频流，
         *   在来电/通话切换车机音频通道瞬间出现短暂 HAL 抖动时，绝不应踢断主屏投屏与仪表导航；
         * - 仅主媒体流（如 `type=102`）彻底不可恢复时才上报会话中止。
         */
        fun shouldAbortSessionOnAudioExhausted(streamType: Int): Boolean =
            streamType != STREAM_TYPE_VOICE_AUDIO && streamType != STREAM_TYPE_ALT_AUDIO

        private fun isAndroidMainThread(): Boolean =
            runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false)

        fun createAudioFocus(context: Context): AudioFocusSession = AudioFocusSession(
            context.applicationContext.getSystemService(AudioManager::class.java),
        )
    }

    /** Shared by the visible host and the background media pipeline. */
    class AudioFocusSession internal constructor(private val manager: AudioManager) {
        private val owners = mutableSetOf<Any>()
        private val duckListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
        private var enabled = true
        private var requested = false
        private var hasFocus = false
        @Volatile private var ducked = false
        private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(::onFocusChanged, Handler(Looper.getMainLooper()))
            .build()

        @Synchronized
        fun retain(owner: Any) {
            owners.add(owner)
        }

        fun acquire(owner: Any) {
            retain(owner)
            requestFromHost()
        }

        fun isEnabled(): Boolean = enabled

        fun isDucked(): Boolean = ducked

        fun addDuckListener(listener: (Boolean) -> Unit) {
            duckListeners.addIfAbsent(listener)
        }

        fun removeDuckListener(listener: (Boolean) -> Unit) {
            duckListeners.remove(listener)
        }

        private fun notifyDuck(value: Boolean) {
            if (ducked == value) return
            ducked = value
            duckListeners.forEach { runCatching { it(value) } }
        }

        /** When disabled, focus is never requested so phone audio mixes with other apps. */
        @Synchronized
        fun isFocusGranted(): Boolean = !enabled || hasFocus

        @Synchronized
        fun setEnabled(value: Boolean) {
            if (enabled == value) return
            enabled = value
            if (!value && requested) abandon()
            Log.i(TAG, "audio focus ${if (value) "enabled" else "disabled"}")
        }

        /** Called only when the user enters the host, never by arriving audio packets. */
        @Synchronized
        fun requestFromHost() {
            if (!enabled || owners.isEmpty() || hasFocus) return
            val result = manager.requestAudioFocus(request)
            requested = result != AudioManager.AUDIOFOCUS_REQUEST_FAILED
            hasFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            Log.i(TAG, "audio focus request result=$result granted=$hasFocus")
        }

        @Synchronized
        fun release(owner: Any) {
            owners.remove(owner)
            if (owners.isNotEmpty()) return
            abandon()
        }

        private fun abandon() {
            manager.abandonAudioFocusRequest(request)
            requested = false
            hasFocus = false
            notifyDuck(false)
            Log.i(TAG, "audio focus released")
        }

        @Synchronized
        private fun onFocusChanged(change: Int) {
            if (owners.isEmpty() || !requested) return
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    notifyDuck(false)
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    requested = false
                    hasFocus = false
                    notifyDuck(false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasFocus = false
                    notifyDuck(false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    // 可压低音量场景：保持写入（按 duck 音量播放），与参照实现 el.u(-3) 一致
                    hasFocus = true
                    notifyDuck(true)
                }
            }
            Log.i(TAG, "audio focus change=$change hasFocus=$hasFocus ducked=$ducked")
        }

        private companion object {
            const val TAG = "xcertplay-usb"
        }
    }
}

private sealed interface VideoJob {
    data class Config(val codec: VideoCodec, val codecData: ByteArray) : VideoJob
    data class Frame(val accessUnit: VideoAccessUnit, val receivedUs: Long) : VideoJob
    /** Wakes an idle worker to notice a Surface change. */
    data object Wake : VideoJob
}

/** Serial MediaCodec video decoder: one worker owns configure and frame feeding. */
private class VideoDecoder(
    surface: Surface?,
    private val width: Int,
    private val height: Int,
    private val preferSoftwareHevcDecoder: Boolean,
    mediaMetricsMonitor: MediaMetricsMonitor?,
    private val requestKeyFrame: () -> Boolean,
    /** Joining a running stream: the next random access picture may be a GOP away, or never on a static screen. */
    midStream: Boolean = false,
) : Closeable {
    private val queue = VideoWorkQueue<VideoJob>(8) { job ->
        if (job is VideoJob.Frame) job.accessUnit.close()
    }
    @Volatile private var running = true
    @Volatile private var decoder: MediaCodec? = null
    private var pump: VideoDecodePump? = null
    private var syncGate: VideoSyncGate? = null
    private var pendingSinceNs = 0L
    /** Pictures queued to the codec and not yet released; the worker waits on output only for these. */
    private var inFlight = 0
    private var lastQueuedNs = 0L
    private var lastPtsUs = 0L
    private var statsStartNs = System.nanoTime()
    private var inputCount = 0
    private var outputCount = 0
    private var inputRetries = 0
    private var syncSkips = 0
    private var maxOutputAgeUs = 0L
    private var needsKeyFrame = midStream
    private var lastKeyFrameRequestNs = 0L
    private var silentOutputDropCount = 0
    private var inputNoOutputSinceNs = 0L
    private var continuousInFlightSinceNs = 0L
    private var consecutiveHwFailures = 0
    @Volatile private var forceSoftwareAvc = false
    private val requestedSurfaceGen = AtomicLong(0L)
    @Volatile private var requestedSurface: Surface? = surface
    @Volatile private var detached: CountDownLatch? = null
    private var outputSurface: Surface? = surface
    private var outputSurfaceGen = 0L
    private var heldFrame: VideoJob.Frame? = null
    private var lastConfig: VideoJob.Config? = null
    private val drainInfo = MediaCodec.BufferInfo()
    private var renderedFrameLogged = false
    private var submittedFrameLogged = false
    private var duplicateConfigLogged = false
    @Volatile private var mediaMetricsMonitor = mediaMetricsMonitor
    private val thread = Thread(::run, "carplay-video").apply { isDaemon = true; start() }

    fun configure(codec: VideoCodec, codecData: ByteArray) {
        queue.control(VideoJob.Config(codec, codecData.copyOf()))
    }

    fun submit(accessUnit: VideoAccessUnit, arrivalUs: Long) {
        if (!queue.frame(VideoJob.Frame(accessUnit, arrivalUs))) accessUnit.close()
    }

    /**
     * Clearing waits until the worker has let go of the old Surface. A SurfaceView must not be
     * drawn to once it is destroyed, and it hands out the same Surface object for its next
     * window, so a detach the worker never saw would also hide the swap.
     * Returns false when called with null and the worker did not detach within the timeout
     * (reference implementation rc.b: caller then skips the Surface attach).
     */
    fun setSurface(surface: Surface?): Boolean {
        if (surface != null || Thread.currentThread() === thread || !thread.isAlive) {
            requestedSurface = surface
            requestedSurfaceGen.incrementAndGet()
            wake()
            return true
        }
        val latch = CountDownLatch(1)
        detached = latch
        requestedSurface = null
        requestedSurfaceGen.incrementAndGet()
        wake()
        if (!latch.await(SURFACE_DETACH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            Log.w(TAG, "video decoder did not detach from surface within ${SURFACE_DETACH_TIMEOUT_MS}ms")
            return false
        }
        return true
    }

    fun setMediaMetricsMonitor(monitor: MediaMetricsMonitor?) {
        mediaMetricsMonitor = monitor
    }

    override fun close() {
        running = false
        queue.close()
        thread.interrupt()
    }

    /** The worker blocks instead of polling, so a Surface change must interrupt its wait. */
    private fun wake() {
        queue.control(VideoJob.Wake)
        LockSupport.unpark(thread)
    }

    private fun run() {
        // Decode/render cadence is what the driver sees; keep it ahead of background work.
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
        try {
            while (running) {
                try {
                    val targetGen = requestedSurfaceGen.get()
                    val targetSurface = requestedSurface
                    if (outputSurface !== targetSurface || outputSurfaceGen != targetGen) {
                        changeSurface(targetSurface, targetGen)
                    }
                    if (outputSurface == null) detached?.countDown()
                    if (needsKeyFrame && outputSurface != null &&
                        System.nanoTime() - lastKeyFrameRequestNs >= KEY_FRAME_REQUEST_INTERVAL_NS
                    ) {
                        lastKeyFrameRequestNs = System.nanoTime()
                        Log.i(TAG, "video recovery key frame requested sent=${requestKeyFrame()}")
                    }
                    // Poll output independently of input arrival, including the final/static frame.
                    pump?.tick()
                    if (decoder != null && inFlight > 0 && continuousInFlightSinceNs > 0L) {
                        val noOutputElapsedNs = System.nanoTime() - continuousInFlightSinceNs
                        if (shouldRecoverContinuousNoOutput(inFlight, noOutputElapsedNs)) {
                            Log.w(
                                TAG,
                                "video decoder continuous silent stall inFlight=$inFlight " +
                                    "noOutputMs=${noOutputElapsedNs / 1_000_000L}; restarting decoder and requesting keyframe",
                            )
                            onDecoderFailure(surfaceValid = outputSurface?.isValid == true)
                            releaseDecoder()
                            needsKeyFrame = true
                            lastKeyFrameRequestNs = 0L
                            continue
                        }
                    }
                    logVideoStats()
                    if (pump?.hasPending == true) {
                        check(System.nanoTime() - pendingSinceNs < INPUT_STALL_NS) {
                            "Video decoder input stalled; waiting for a new random access frame"
                        }
                        Thread.sleep(2)
                        continue
                    }
                    if (heldFrame != null && outputSurface == null && lastConfig == null) {
                        // 仅在首次拿到配置/画面前保留首帧随机访问图；一旦已出图后切后台/倒车/AVM 销毁 Surface，
                        // 继续消费并丢弃视频帧，绝不阻塞 VideoWorkQueue(8) 反压 TCP 拖断整条 CarPlay 会话。
                        LockSupport.parkNanos(IDLE_WAIT_NS)
                        continue
                    }
                    when (val job = heldFrame ?: nextJob()) {
                        is VideoJob.Config -> configureDecoder(job)
                        is VideoJob.Frame -> {
                            if (outputSurface == null) {
                                if (lastConfig == null) {
                                    heldFrame = job
                                } else {
                                    job.accessUnit.close()
                                    needsKeyFrame = true
                                }
                            } else {
                                heldFrame = null
                                feed(job)
                            }
                        }
                        VideoJob.Wake, null -> Unit
                    }
                } catch (error: InterruptedException) {
                    throw error
                } catch (error: Exception) {
                    if (running) Log.e(TAG, "video decoder failed; restarting at random access", error)
                    onDecoderFailure(surfaceValid = outputSurface?.isValid == true)
                    releaseDecoder()
                    needsKeyFrame = true
                    lastKeyFrameRequestNs = 0L
                    if (running && consecutiveHwFailures > 1) {
                        Thread.sleep(50)
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Worker shut down.
        } finally {
            heldFrame?.accessUnit?.close()
            heldFrame = null
            releaseDecoder()
            detached?.countDown()
        }
    }

    /**
     * Waits for work without spinning: on the codec while a picture is still decoding (so the
     * final or only picture of a static screen is rendered promptly), otherwise on the queue.
     */
    private fun nextJob(): VideoJob? {
        queue.poll(0)?.let { return it }
        val codec = decoder
        if (codec != null && inFlight > 0) {
            val nowNs = System.nanoTime()
            if (nowNs - lastQueuedNs < OUTPUT_WAIT_LIMIT_NS) {
                drainOutput(codec, OUTPUT_WAIT_US)
                return null
            }
            // A picture the codec dropped never comes out; stop waiting on it, and recover if stalled.
            inFlight = 0
            continuousInFlightSinceNs = 0L
            silentOutputDropCount++
            val noOutputElapsedNs = if (inputNoOutputSinceNs > 0L) nowNs - inputNoOutputSinceNs else 0L
            if (shouldRecoverSilentVideoStall(silentOutputDropCount, noOutputElapsedNs)) {
                Log.w(
                    TAG,
                    "video decoder silent output stall drops=$silentOutputDropCount " +
                        "noOutputMs=${noOutputElapsedNs / 1_000_000L}; restarting decoder and requesting keyframe",
                )
                onDecoderFailure(surfaceValid = outputSurface?.isValid == true)
                releaseDecoder()
                needsKeyFrame = true
                lastKeyFrameRequestNs = 0L
                return null
            }
        }
        return queue.poll(IDLE_WAIT_MS)
    }

    private fun configureDecoder(config: VideoJob.Config) {
        val previous = lastConfig
        if (
            decoder != null &&
            previous?.codec == config.codec &&
            previous.codecData.contentEquals(config.codecData)
        ) {
            if (!duplicateConfigLogged) {
                duplicateConfigLogged = true
                Log.i(TAG, "video decoder config unchanged; keeping existing decoder")
            }
            return
        }
        lastConfig = config
        duplicateConfigLogged = false
        releaseDecoder()
        val surface = outputSurface?.takeIf { it.isValid } ?: return
        val codec = config.codec
        val codecData = config.codecData
        val mime = if (codec == VideoCodec.H265) MediaFormat.MIMETYPE_VIDEO_HEVC
        else MediaFormat.MIMETYPE_VIDEO_AVC
        val csd: ByteArray
        val pps: ByteArray?
        if (codec == VideoCodec.H265) {
            csd = MediaCodecSupport.hevcCodecSpecificData(codecData)
            pps = null
        } else {
            val sets = MediaCodecSupport.avcParameterSets(codecData)
            require(sets.first.isNotEmpty() && sets.second.isNotEmpty()) { "Missing AVC parameter sets" }
            csd = START_CODE + sets.first
            pps = START_CODE + sets.second
        }
        require(csd.isNotEmpty()) { "Missing or invalid video parameter sets" }
        val parameters = runCatching { VideoParameters.parse(codec, csd) }.getOrElse { error ->
            Log.w(TAG, "video SPS parse failed; falling back to negotiated ${width}x$height", error)
            VideoParameters(width, height, -1, -1, -1)
        }
        val next = createDecoder(mime)
        val format = buildVideoMediaFormat(mime, parameters, csd, pps)
        try {
            // 参照实现 kf（字节码 1338-1374）：low-latency 能力查询、configure、start 在同一个 try 里，失败就
            // release 后抛出，交给工作线程的「restarting at random access」；不去掉 low-latency 回退重建。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                next.codecInfo.getCapabilitiesForType(mime)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            ) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            next.configure(format, surface, null, 0)
            next.start()
        } catch (error: Exception) {
            next.release()
            throw error
        }
        decoder = next
        syncGate = VideoSyncGate(codec)
        pump = VideoDecodePump(object : VideoDecodePump.Port {
            override fun drain() = drainOutput(next)
            override fun queue(bytes: ByteArray, size: Int, presentationTimeUs: Long): Boolean {
                val index = next.dequeueInputBuffer(0)
                if (index < 0) {
                    inputRetries++
                    return false
                }
                val input = checkNotNull(next.getInputBuffer(index)) { "Missing video input buffer" }
                input.clear()
                check(size <= input.remaining()) { "Video access unit exceeds decoder input capacity" }
                input.put(bytes, 0, size)
                next.queueInputBuffer(index, 0, size, presentationTimeUs, 0)
                inputCount++
                val wasIdle = inFlight == 0
                inFlight++
                val nowNs = System.nanoTime()
                lastQueuedNs = nowNs
                if (inputNoOutputSinceNs == 0L) inputNoOutputSinceNs = nowNs
                if (wasIdle) continuousInFlightSinceNs = nowNs
                return true
            }
        })
        Log.i(TAG, "video SPS parameters=$parameters negotiated=${width}x$height inputFormat=$format")
        renderedFrameLogged = false
        submittedFrameLogged = false
        Log.i(TAG, "video decoder configured name=${next.name} mime=$mime; waiting for random access")
    }

    private fun buildVideoMediaFormat(
        mime: String,
        parameters: VideoParameters,
        csd: ByteArray,
        pps: ByteArray?,
    ): MediaFormat = MediaFormat.createVideoFormat(mime, parameters.width, parameters.height).apply {
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_SIZE)
        setByteBuffer("csd-0", ByteBuffer.wrap(csd))
        if (pps != null) setByteBuffer("csd-1", ByteBuffer.wrap(pps))
        // Unspecified VUI fields remain unspecified; do not force full range or BT.709.
        if (parameters.colorStandard != -1) setInteger(MediaFormat.KEY_COLOR_STANDARD, parameters.colorStandard)
        if (parameters.colorRange != -1) setInteger(MediaFormat.KEY_COLOR_RANGE, parameters.colorRange)
        if (parameters.colorTransfer != -1) setInteger(MediaFormat.KEY_COLOR_TRANSFER, parameters.colorTransfer)
        setInteger(MediaFormat.KEY_PRIORITY, 0)
    }

    private fun createDecoder(mime: String): MediaCodec {
        if (mime == MediaFormat.MIMETYPE_VIDEO_AVC && forceSoftwareAvc) {
            val software = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && mime in it.supportedTypes && isSoftwareCodecName(it.name)
            }
            if (software != null) {
                try {
                    Log.w(TAG, "using software AVC fallback decoder name=${software.name}")
                    return MediaCodec.createByCodecName(software.name)
                } catch (error: Exception) {
                    Log.w(TAG, "software AVC fallback decoder unavailable name=${software.name}", error)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            mime == MediaFormat.MIMETYPE_VIDEO_HEVC &&
            preferSoftwareHevcDecoder
        ) {
            val software = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && it.isSoftwareOnly && mime in it.supportedTypes
            }
            if (software != null) {
                try {
                    return MediaCodec.createByCodecName(software.name)
                } catch (error: Exception) {
                    Log.w(TAG, "software HEVC decoder unavailable name=${software.name}", error)
                }
            }
        }
        return MediaCodec.createDecoderByType(mime)
    }

    private fun onDecoderFailure(surfaceValid: Boolean) {
        if (!surfaceValid) {
            // 倒车/AVM 瞬间 Surface 刚销毁但 detach 尚未送达属于瞬态竞态，不算硬件解码器损坏。
            return
        }
        consecutiveHwFailures++
        if (!forceSoftwareAvc && shouldFallbackToSoftwareAvc(consecutiveHwFailures, lastConfig?.codec == VideoCodec.H264)) {
            forceSoftwareAvc = true
            Log.w(
                TAG,
                "video hardware H.264 decoder failed $consecutiveHwFailures consecutive times; " +
                    "enabling software AVC fallback",
            )
        }
    }

    private fun changeSurface(surface: Surface?, generation: Long) {
        if (outputSurface === surface && outputSurfaceGen == generation) return
        val wasDetached = outputSurface == null
        outputSurfaceGen = generation
        if (surface == null || !surface.isValid) {
            outputSurface = null
            releaseDecoder()
            Log.i(TAG, "video decoder detached from surface")
            return
        }
        if (wasDetached) {
            consecutiveHwFailures = 0
        }
        outputSurface = surface
        val codec = decoder
        if (codec != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                codec.setOutputSurface(surface)
                needsKeyFrame = true
                lastKeyFrameRequestNs = 0L
                Log.i(TAG, "video decoder output surface updated; requesting keyframe")
                return
            } catch (error: Exception) {
                Log.w(TAG, "video decoder output surface update failed; reconfiguring", error)
            }
        }
        releaseDecoder()
        needsKeyFrame = true
        lastKeyFrameRequestNs = 0L
        lastConfig?.let(::configureDecoder)
    }

    private fun feed(frame: VideoJob.Frame) {
        val accessUnit = frame.accessUnit
        if (decoder == null) {
            if (outputSurface == null) { accessUnit.close(); return }
            val config = lastConfig
            if (config == null) {
                // 参照实现 kf.f（kf.java:472-480）：从未收到配置（C0 == null）时没有解码器，帧静默丢弃，
                // 不置随机接入标志、不请求关键帧，等手机自己发配置。
                accessUnit.close()
                return
            }
            try { configureDecoder(config) } catch (error: Throwable) {
                accessUnit.close()
                throw error
            }
        }
        val activePump = pump ?: run { accessUnit.close(); return }
        val accepted = try {
            syncGate?.accept(accessUnit.bytes, accessUnit.size) == true
        } catch (error: Throwable) {
            accessUnit.close()
            throw error
        }
        if (!accepted) {
            // RASL intentionally skipped after CRA does not mean sync was lost.
            if (syncGate?.waitingForRandomAccess == true) {
                needsKeyFrame = true
                syncSkips++
            }
            accessUnit.close()
            return
        }
        needsKeyFrame = false
        if (!submittedFrameLogged) {
            submittedFrameLogged = true
            Log.i(TAG, "video decoder first random access input bytes=${accessUnit.size}")
        }
        lastPtsUs = maxOf(lastPtsUs + 1, frame.receivedUs)
        try {
            activePump.submit(accessUnit.bytes, accessUnit.size, lastPtsUs, accessUnit::close)
        } catch (error: Throwable) {
            accessUnit.close()
            throw error
        }
        pendingSinceNs = System.nanoTime()
        activePump.tick()
    }

    private fun drainOutput(codec: MediaCodec, firstTimeoutUs: Long = 0) {
        val info = drainInfo
        var timeoutUs = firstTimeoutUs
        while (running) {
            val index = codec.dequeueOutputBuffer(info, timeoutUs)
            timeoutUs = 0
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> logOutputFormat(codec.outputFormat)
                index >= 0 -> {
                    val render = outputSurface != null &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    outputCount++
                    if (inFlight > 0) inFlight--
                    maxOutputAgeUs = maxOf(maxOutputAgeUs, System.nanoTime() / 1000 - info.presentationTimeUs)
                    codec.releaseOutputBuffer(index, render)
                    if (render) {
                        silentOutputDropCount = 0
                        inputNoOutputSinceNs = 0L
                        continuousInFlightSinceNs = if (inFlight > 0) System.nanoTime() else 0L
                        consecutiveHwFailures = 0
                        // feed() assigns the System.nanoTime-based arrival as input PTS. This
                        // measurement assumes MediaCodec preserves that PTS in BufferInfo.
                        mediaMetricsMonitor?.recordVideoFrameRendered(
                            arrivalNs = info.presentationTimeUs * 1_000L,
                            renderedNs = System.nanoTime(),
                        )
                    }
                    if (render && !renderedFrameLogged) {
                        renderedFrameLogged = true
                        Log.i(TAG, "video decoder rendered first frame bytes=${info.size}")
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> return
            }
        }
    }

    private fun logVideoStats() {
        val now = System.nanoTime()
        if (now - statsStartNs < 5_000_000_000L) return
        if (inputCount + outputCount + inputRetries + syncSkips > 0) {
            val seconds = (now - statsStartNs) / 1e9
            Log.i(TAG, "video stats inputFps=${inputCount / seconds} decodedFps=${outputCount / seconds} " +
                "inputRetries=$inputRetries syncSkips=$syncSkips queued=${queue.size} " +
                "maxOutputAgeMs=${maxOutputAgeUs / 1000} waitingForSync=${syncGate?.waitingForRandomAccess}")
        }
        statsStartNs = now
        inputCount = 0
        outputCount = 0
        inputRetries = 0
        syncSkips = 0
        maxOutputAgeUs = 0
    }

    private fun logOutputFormat(format: MediaFormat) {
        Log.i(
            TAG,
            "video decoder output format " +
                "size=${format.intOrNull(MediaFormat.KEY_WIDTH)}x" +
                "${format.intOrNull(MediaFormat.KEY_HEIGHT)} " +
                "stride=${format.intOrNull(MediaFormat.KEY_STRIDE)} " +
                "slice=${format.intOrNull(MediaFormat.KEY_SLICE_HEIGHT)} " +
                "standard=${format.intOrNull(MediaFormat.KEY_COLOR_STANDARD)} " +
                "range=${format.intOrNull(MediaFormat.KEY_COLOR_RANGE)} " +
                "transfer=${format.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)}",
        )
    }

    @Synchronized
    private fun releaseDecoder() {
        val codec = decoder
        decoder = null
        pump?.clear()
        pump = null
        syncGate = null
        inFlight = 0
        silentOutputDropCount = 0
        inputNoOutputSinceNs = 0L
        continuousInFlightSinceNs = 0L
        if (codec != null) {
            needsKeyFrame = true
            try {
                codec.stop()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                codec.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val MAX_INPUT_SIZE = 8 * 1024 * 1024
        const val INPUT_STALL_NS = 2_000_000_000L
        const val KEY_FRAME_REQUEST_INTERVAL_NS = 2_000_000_000L
        // 参照实现 rc.java:161-162：认领主 Surface 时最多等 300 次 × 5ms = 1500ms。
        const val SURFACE_DETACH_TIMEOUT_MS = 1_500L
        /** Longest single block on the codec, so a newly queued picture is fed without much delay. */
        const val OUTPUT_WAIT_US = 8_000L
        /** After this, a queued picture with no output is treated as dropped by the codec. */
        const val OUTPUT_WAIT_LIMIT_NS = 500_000_000L
        /** Idle wait; Surface changes and new work wake the worker earlier. */
        const val IDLE_WAIT_MS = 100L
        const val IDLE_WAIT_NS = IDLE_WAIT_MS * 1_000_000L
        val START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)
        const val SILENT_OUTPUT_DROP_LIMIT = 3
        const val SILENT_NO_OUTPUT_LIMIT_NS = 3_000_000_000L
        const val HW_FAILURE_SW_FALLBACK_THRESHOLD = 3
    }
}

internal fun shouldRecoverSilentVideoStall(
    silentDropCount: Int,
    noOutputElapsedNs: Long,
    dropLimit: Int = 3,
    noOutputLimitNs: Long = 3_000_000_000L,
): Boolean = silentDropCount >= dropLimit || (silentDropCount > 0 && noOutputElapsedNs >= noOutputLimitNs)

internal fun shouldRecoverContinuousNoOutput(
    inFlight: Int,
    noOutputElapsedNs: Long,
    noOutputLimitNs: Long = 3_000_000_000L,
): Boolean = inFlight > 0 && noOutputElapsedNs >= noOutputLimitNs

internal fun shouldFallbackToSoftwareAvc(
    consecutiveFailures: Int,
    isH264: Boolean,
    threshold: Int = 3,
): Boolean = isH264 && consecutiveFailures >= threshold

internal fun isSoftwareCodecName(codecName: String): Boolean {
    val lower = codecName.trim().lowercase(Locale.ROOT)
    return lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
}

private fun MediaFormat.intOrNull(key: String): Int? =
    if (!containsKey(key)) {
        null
    } else {
        try {
            getInteger(key)
        } catch (_: Exception) {
            null
        }
    }

/**
 * 参照实现 rc.i（rc，字节码 1476-1580）：被停的渲染器存在且不是媒体流（el.r() 为假）时，
 * 对剩余每个已启动的媒体渲染器重取焦点；不看麦克风或其它渲染器是否还在跑。
 */
internal fun shouldReacquireMediaFocusAfterStreamStop(stoppedExisted: Boolean, stoppedIsMedia: Boolean): Boolean =
    stoppedExisted && !stoppedIsMedia

/**
 * 参照实现 rc.a（rc，字节码 340-378）：认领主 Surface 时对 x 里全部镜像解码器置 h0=false、x0=null。
 * 主解码器由调用方同步等待摘除，这里返回其余需要同样摘除（释放 codec）的流类型。
 */
internal fun mirrorDecodersToReleaseOnClaim(decoderTypes: Collection<Int>, mainType: Int): List<Int> =
    decoderTypes.filter { it != mainType }.sorted()

/** 参照实现 rc.a（rc，字节码 425-458）：只认挂在 110 上的 Surface；取不到或 isValid() 为假都不挂接。 */
internal fun isMainSurfaceAttachable(present: Boolean, valid: Boolean): Boolean = present && valid

/** Reference implementation 22hs5play zk.java / el.java stream focus & AudioAttributes policy. */
internal data class StreamFocusPolicy(
    val usage: Int,
    val contentType: Int,
    val focusGain: Int,
    val label: String,
    val isMedia: Boolean,
)

private val MERCHANT_VOICE_AUDIO_TYPES = setOf(
    "telephony",
    "speechrecognition",
    "voicerecognition",
    "siri",
    "assistant",
)

internal fun resolveMerchantStreamFocusPolicy(
    audioType: String,
    selection: AudioChannelSelection,
): StreamFocusPolicy {
    val normalized = audioType.lowercase(Locale.ROOT).replace("_", "").replace(" ", "")
    return when {
        normalized in MERCHANT_VOICE_AUDIO_TYPES ||
            selection.channel == AudioChannel.PHONE ||
            selection.channel == AudioChannel.ASSISTANT ||
            selection.channel == AudioChannel.RINGTONE -> StreamFocusPolicy(
            usage = AudioAttributes.USAGE_VOICE_COMMUNICATION,
            contentType = AudioAttributes.CONTENT_TYPE_SPEECH,
            focusGain = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            label = "phone/siri",
            isMedia = false,
        )
        selection.channel == AudioChannel.MEDIA -> StreamFocusPolicy(
            usage = AudioAttributes.USAGE_MEDIA,
            contentType = AudioAttributes.CONTENT_TYPE_MUSIC,
            focusGain = AudioManager.AUDIOFOCUS_GAIN,
            label = "media",
            isMedia = true,
        )
        else -> StreamFocusPolicy(
            usage = AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
            contentType = AudioAttributes.CONTENT_TYPE_SPEECH,
            focusGain = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            label = "navigation",
            isMedia = false,
        )
    }
}

/**
 * 音频焦点门控纯逻辑（严格对齐参照实现 el.java:232-316 `B()` 与 `u(change)`）。
 *
 * - 构造初值 `j1 = true`（el.java:115），写入路径 `F()` 仅在 `!j1` 时 return（el.java:454）；
 * - 焦点请求 `B()` 按 `result == AUDIOFOCUS_REQUEST_GRANTED` 置 `j1`（el.java:280-284），
 *   DELAYED / FAILED 暂不写 PCM，待系统回调 `AUDIOFOCUS_GAIN` 恢复写入；
 * - `LOSS` / `LOSS_TRANSIENT` 置 `j1 = false` 并 pause/flush；`CAN_DUCK` 保持写入并压低音量。
 */
internal object AudioFocusGate {
    /** 是否应丢弃 PCM：焦点功能开启且未持有焦点（请求未获批或收到 LOSS/LOSS_TRANSIENT）。 */
    fun shouldDropPcm(focusEnabled: Boolean, focusLost: Boolean): Boolean = focusEnabled && focusLost

    /**
     * 请求焦点后的门控取值（focusLost 语义，对齐参照实现 el.java:280-284 `B()`）：
     * 焦点关闭时恒为 false；焦点开启时仅 `AUDIOFOCUS_REQUEST_GRANTED` 返回 false，DELAYED/FAILED 返回 true。
     */
    fun focusLostAfterRequest(focusEnabled: Boolean, granted: Boolean): Boolean = focusEnabled && !granted

    /**
     * 焦点回调后的状态转移（el.java:1245-1292 `u(change)`）：
     * - GAIN(1)：恢复写 + 恢复播放（el.java:1287 `j1=true; b(); C(audioTrack3)`）
     * - LOSS(-1)/LOSS_TRANSIENT(-2)：停写 + pause/flush（el.java:1258-1270 `j1=false`）
     * - CAN_DUCK(-3)：继续写，降音量（el.java:1247 `k1=d0; b()`）
     */
    data class State(val focusLost: Boolean, val ducked: Boolean, val resumePlayback: Boolean)

    fun onFocusChange(change: Int): State = when (change) {
        AudioManager.AUDIOFOCUS_GAIN -> State(focusLost = false, ducked = false, resumePlayback = true)
        AudioManager.AUDIOFOCUS_LOSS,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> State(focusLost = true, ducked = false, resumePlayback = false)
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> State(focusLost = false, ducked = true, resumePlayback = false)
        else -> State(focusLost = false, ducked = false, resumePlayback = false)
    }

    /**
     * 媒体流在丢失焦点后收到新 PCM 时是否应发起节流重申：
     * 仅媒体通道、当前无活跃语音/导航/麦克风抢占、且距上次重申已过 [retryIntervalMs] 时返回 true，
     * 用于兜底微信通话/语音结束后车机未补发 GAIN 回调或首次重申竞态失败导致的永久静音。
     */
    fun shouldRetryMediaFocusOnPcm(
        isMediaChannel: Boolean,
        canReacquire: Boolean,
        nowMs: Long,
        lastRetryMs: Long,
        retryIntervalMs: Long = MEDIA_FOCUS_RETRY_INTERVAL_MS,
    ): Boolean = isMediaChannel && canReacquire && (lastRetryMs == 0L || nowMs - lastRetryMs >= retryIntervalMs)

    const val MEDIA_FOCUS_RETRY_INTERVAL_MS = 1_500L
}

/** Decodes AAC-LC/Opus to PCM and plays it, or plays wired LPCM directly. */
private class AudioRenderer(
    private val context: Context,
    private val stream: Int,
    val format: AudioFormat,
    private val advancedAudioChannelMapping: Boolean,
    private val mainMediaAudioBufferDurationMs: Int,
    mediaMetricsMonitor: MediaMetricsMonitor?,
    private val mediaTap: MediaTap?,
    private val audioFocusEnabled: () -> Boolean = { true },
    private val initialDucked: () -> Boolean = { false },
    private val canReacquireMediaFocus: () -> Boolean = { true },
    private val onNavIdleRelease: () -> Unit = {},
    private val onRendererExhausted: (Throwable) -> Unit = {},
) : Closeable {
    // 参照实现 f20.java:115 / el.java:1119：包带流纪元与入队时刻，清队后漏进来的旧纪元包出队即丢。
    private val queue = AudioPacketQueue(MAX_QUEUED_PACKETS)
    @Volatile private var running = true
    @Volatile private var started = false
    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    private var mappedChannelName: AudioChannel? = null
    private var pcm = ByteArray(64 * 1024)
    private var playbackStarted = false
    private var prebufferBytes = 0
    private var startThresholdBytes = 0
    private var lastAppliedFadeGen = -1
    private var fadeFramesTotal = 0
    private var fadeFramesDone = 0
    private val streamGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private val focusRequestGen = java.util.concurrent.atomic.AtomicInteger(0)
    private val focusGranted = java.util.concurrent.atomic.AtomicBoolean(true)
    @Volatile private var firstLpcmInvalidLogged = false
    @Volatile private var lastFocusDropLogAtMs = 0L
    @Volatile private var lastMediaFocusRetryAtMs = 0L
    @Volatile private var focusDucked = false
    private var streamFocusRequest: AudioFocusRequest? = null
    private val focusLock = Any()
    private val audioManager: AudioManager? =
        runCatching { context.applicationContext.getSystemService(AudioManager::class.java) }.getOrNull()
    private var lastUnderrunCount = 0
    private var rebuffering = false
    private var rebufferStartNs = 0L
    private var trackRecoverAttempts = 0
    private val recoveryBudget = if (stream == 100) {
        // 通话 / 微信视频 / Siri 切换车机音频通道时偶发 HAL 短暂阻塞，给 6 次退避重试空间（约 6 秒窗口）
        AudioRecoveryBudget(
            windowMs = AudioRecoveryBudget.DEFAULT_WINDOW_MS,
            maxRecoveries = 6,
            baseBackoffMs = 150L,
            maxBackoffMs = AudioRecoveryBudget.DEFAULT_MAX_BACKOFF_MS,
        )
    } else {
        AudioRecoveryBudget()
    }
    private var droppedPacketsLogged = false
    private var firstAacPayloadLogged = false
    private var firstOpusShortPacketLogged = false
    private var firstInputQueuedLogged = false
    private var inputQueued = 0
    private var inputDropped = 0
    private var outputBuffers = 0
    private var firstPcmLogged = false
    private var trackBytesPerFrame = 0
    private var totalBytesWritten = 0L
    private var playbackHeadWraps = 0L
    private var lastPlaybackHeadRaw = 0L
    private var lastPlaybackHeadFrames = 0L
    private val audioTimestamp = AudioTimestamp()
    private var lastAudioTimestampQueryNs = 0L
    private var timestampHeadWraps = 0L
    private var lastTimestampHeadRaw = 0L
    private var lastTimestampHeadFrames = 0L
    private var latestOutputLatencyMs: Float? = null
    @Volatile private var lastArrivalNs = 0L
    @Volatile private var mediaMetricsMonitor = mediaMetricsMonitor
    private val thread = Thread(::run, "carplay-audio").apply { isDaemon = true }

    @Volatile private var navigationIdle = false

    fun blocksMediaRestore(): Boolean = running && !navigationIdle && !isMediaChannel()

    fun isMediaChannel(): Boolean =
        resolveMerchantStreamFocusPolicy(format.audioType, resolveChannelSelection()).isMedia

    private fun isPhoneChannel(): Boolean =
        resolveChannelSelection().channel == AudioChannel.PHONE

    fun reacquireFocus(reason: String) {
        if (!running || !started || !audioFocusEnabled()) return
        requestStreamAudioFocus(reason)
    }

    fun onAudioFocusEnabledChanged(enabled: Boolean) {
        if (!running) return
        if (!enabled) {
            abandonStreamAudioFocus()
            focusGranted.set(true)
            focusDucked = false
            applyDuckState(false)
        } else if (!navigationIdle) {
            requestStreamAudioFocus("focus setting enabled")
        }
    }

    fun start() {
        if (started) return
        started = true
        thread.start()
    }

    fun submit(rtp: ByteArray, sample: Int) {
        if (!started) return
        lastArrivalNs = System.nanoTime()
        if (queue.submit(rtp, sample)) {
            if (!droppedPacketsLogged) {
                droppedPacketsLogged = true
                Log.w(TAG, "audio queue full; evicting oldest packet to bound latency")
            }
        }
    }

    fun applyDuckState(ducked: Boolean) {
        val t = track ?: return
        runCatching { AudioClockAndNavHelper.onDuckOrFocusChanged(t) }
        if (mappedChannelName == AudioChannel.NAVIGATION) return
        val effectiveDuck = ducked || focusDucked
        val raw = if (effectiveDuck) AudioRouteSelector.resolveDuckGain(0.25f) else 1.0f
        // 参照实现 el zk case3：PCM 级 trim（非 MEDIA 通道 speech=-3dB，NAV 再叠 navTrim）
        val trim = AudioRouteSelector.merchantTrimGain(mappedChannelName)
        val vol = (raw * trim).coerceIn(0f, 1f)
        runCatching { t.setVolume(vol) }
    }

    private fun resolveChannelSelection(): AudioChannelSelection {
        val mode = if (advancedAudioChannelMapping) {
            AudioChannelMappingMode.AUTOMOTIVE_BUS
        } else {
            AudioChannelMappingMode.MOBILE_COMPATIBLE
        }
        return AudioChannelMapper.map(
            audioType = format.audioType,
            payloadType = format.payloadType,
            mode = mode,
        )
    }

    private fun requestStreamAudioFocus(reason: String = "stream") {
        if (!audioFocusEnabled()) {
            focusGranted.set(true)
            focusDucked = false
            applyDuckState(false)
            return
        }
        val selection = resolveChannelSelection()
        val policy = resolveMerchantStreamFocusPolicy(format.audioType, selection)
        val am = audioManager ?: return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioRouteSelector.adjustUsage(policy.usage))
            .setContentType(policy.contentType)
            .build()
        synchronized(focusLock) {
            if (!running) return
            val existing = streamFocusRequest
            val req = if (existing != null) {
                existing
            } else {
                val gen = focusRequestGen.incrementAndGet()
                AudioFocusRequest.Builder(policy.focusGain)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener({ change ->
                        onStreamFocusChange(gen, change)
                    }, Handler(Looper.getMainLooper()))
                    .build()
                    .also { streamFocusRequest = it }
            }
            val result = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            if (!running || streamFocusRequest !== req) return
            // 严格对齐参照实现 el.java:280-288 `B()`：`j1 = (running && result == AUDIOFOCUS_REQUEST_GRANTED)`。
            val allow = running && result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            val focusLost = AudioFocusGate.focusLostAfterRequest(audioFocusEnabled(), allow)
            focusGranted.set(!focusLost)
            if (allow) {
                focusDucked = false
                applyDuckState(false)
                if (track != null && !playbackStarted) {
                    prebufferBytes = 0
                    rebuffering = true
                    rebufferStartNs = System.nanoTime()
                }
            }
            Log.i(
                TAG,
                "audio focus request type=${format.payloadType} audioType=${format.audioType} " +
                    "kind=${policy.label} gain=${policy.focusGain} reason=$reason " +
                    "result=$result allow=$allow",
            )
        }
    }

    private fun abandonStreamAudioFocus() {
        val req: AudioFocusRequest?
        synchronized(focusLock) {
            focusRequestGen.incrementAndGet()
            req = streamFocusRequest
            streamFocusRequest = null
        }
        if (req == null) return
        val am = audioManager ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
        Log.i(TAG, "audio focus abandoned type=${format.payloadType} audioType=${format.audioType}")
    }

    private fun onStreamFocusChange(gen: Int, change: Int) {
        synchronized(focusLock) {
            if (!running || gen != focusRequestGen.get()) return
        }
        runCatching { AudioClockAndNavHelper.onDuckOrFocusChanged(track) }
        val state = AudioFocusGate.onFocusChange(change)
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusDucked = state.ducked
                focusGranted.set(!state.focusLost)
                applyDuckState(false)
                // GAIN 后不空缓冲直接 play()（会触发 checkUnderrunRebuffer 抖动），
                // 也不逐字复刻参照实现 `P0>=Q0`（参照实现 LOSS 后 P0=0 永不满足 → 永不恢复）。改为进入 rebuffer：
                // 由 writePcm() 的 prebufferBytes >= startThresholdBytes 起播，REBUFFER_TIMEOUT_NS(100ms) 兜底，
                // 与参照实现 s():1238-1241「等 prebuffer 或 100ms」的真实意图一致。
                if (track != null && !playbackStarted && state.resumePlayback) {
                    prebufferBytes = 0
                    rebuffering = true
                    rebufferStartNs = System.nanoTime()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusDucked = state.ducked
                focusGranted.set(!state.focusLost)
                streamGeneration.incrementAndGet()
                queue.clearAndAdvance()
                pauseAndFlushTrackForFocusLoss()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                focusGranted.set(!state.focusLost)
                focusDucked = state.ducked
                applyDuckState(true)
            }
        }
        Log.i(TAG, "audio focus change type=${format.payloadType} audioType=${format.audioType} change=$change ducked=$focusDucked allow=${focusGranted.get()}")
    }

    private fun pauseAndFlushTrackForFocusLoss() {
        val t = track
        if (t != null) {
            runCatching {
                t.pause()
                t.flush()
            }
        }
        playbackStarted = false
        prebufferBytes = 0
        rebuffering = false
        totalBytesWritten = 0L
        playbackHeadWraps = 0L
        lastPlaybackHeadRaw = 0L
        lastPlaybackHeadFrames = 0L
    }

    fun setMediaMetricsMonitor(monitor: MediaMetricsMonitor?) {
        mediaMetricsMonitor = monitor
    }

    @Synchronized
    override fun close() {
        running = false
        focusGranted.set(false)
        queue.clear()
        abandonStreamAudioFocus()
        thread.interrupt()
    }

    private fun run() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        try {
            while (running) {
                try {
                    when (format.codec) {
                        AudioCodecKind.AAC_LC, AudioCodecKind.AAC_ELD, AudioCodecKind.OPUS -> configureCodec()
                        AudioCodecKind.LPCM -> Unit
                    }
                    createTrack()
                    if (track == null) {
                        throw IllegalStateException("AudioTrack unavailable")
                    }
                    navigationIdle = false
                    requestStreamAudioFocus("stream started/recovered")
                    while (running) {
                        val packet = queue.poll(IDLE_POLL_TIMEOUT_MS)
                        if (packet != null) {
                            val t = track
                            if (t != null && AudioClockAndNavHelper.consumeNavFocusReacquireNeeded(t)) {
                                navigationIdle = false
                                requestStreamAudioFocus("navigation audio resumed")
                            }
                            handle(packet)
                        } else {
                            checkUnderrunRebuffer()
                            if (AudioClockAndNavHelper.shouldReleaseIdleNavigation(
                                    track,
                                    mappedChannelName,
                                    playbackStarted,
                                    lastArrivalNs,
                                )
                            ) {
                                track?.let { navTrack ->
                                    runCatching { navTrack.pause() }
                                    runCatching { navTrack.flush() }
                                }
                                playbackStarted = false
                                prebufferBytes = 0
                                rebuffering = false
                                lastArrivalNs = 0L
                                navigationIdle = true
                                abandonStreamAudioFocus()
                                runCatching { onNavIdleRelease() }
                            }
                        }
                    }
                } catch (e: InterruptedException) {
                    throw e
                } catch (error: Exception) {
                    if (!running) break
                    val delayMs = recoveryBudget.nextDelayMs(System.nanoTime() / 1_000_000L)
                    Log.w(TAG, "audio worker failure type=$stream retry=${delayMs != null}", error)
                    release()
                    queue.clearAndAdvance()
                    if (delayMs == null) {
                        runCatching { onRendererExhausted(error) }
                        break
                    }
                    Thread.sleep(delayMs)
                }
            }
        } catch (_: InterruptedException) {
            // Worker shut down.
        } finally {
            release()
        }
    }

    private fun recoverTrack(cause: Exception): AudioTrack? {
        val delayMs = recoveryBudget.nextDelayMs(System.nanoTime() / 1_000_000L)
        if (delayMs == null) {
            Log.e(TAG, "audio track recovery budget exhausted type=$stream", cause)
            runCatching { onRendererExhausted(cause) }
            running = false
            return null
        }
        Log.w(TAG, "audio track recovery type=$stream delayMs=$delayMs", cause)
        abandonStreamAudioFocus()
        Thread.sleep(delayMs)
        if (!running) return null
        val rebuilt = recreateDeadTrack()
        if (rebuilt == null) {
            runCatching { onRendererExhausted(IllegalStateException("AudioTrack rebuild unavailable", cause)) }
            running = false
            return null
        }
        requestStreamAudioFocus("track recovered")
        runCatching { codec?.flush() }
        return rebuilt
    }

    private fun configureCodec() {
        // 与 AudioQualityCapabilities 的探测走同一套格式和解码器选择，探测通过就一定能在这里打开。
        val mediaFormat = AudioDecoders.format(format.codec, format.sampleRate, format.channels, format.framesPerPacket)
        val mime = mediaFormat.getString(MediaFormat.KEY_MIME)
        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
            Log.i(
                TAG,
                "audio AAC config codec=${format.codec} rate=${format.sampleRate} channels=${format.channels} " +
                    "csd0=${aacAudioSpecificConfig().toHexString()}",
            )
        }
        codec = try {
            val (decoder, name) = AudioDecoders.open(mediaFormat, AudioDecoders.candidates(format.codec))
            Log.i(TAG, "audio decoder configured mime=$mime name=$name")
            decoder
        } catch (error: Exception) {
            Log.e(TAG, "audio decoder configuration failed mime=$mime", error)
            throw error
        }
    }

    private fun createTrack() {
        val encoding = AndroidAudioFormat.ENCODING_PCM_16BIT
        val trackChannelCount = if (format.channels >= 2) 2 else 1
        val channelMask = if (trackChannelCount == 2) AndroidAudioFormat.CHANNEL_OUT_STEREO
        else AndroidAudioFormat.CHANNEL_OUT_MONO
        val minBuffer = AudioTrack.getMinBufferSize(format.sampleRate, channelMask, encoding)
        if (minBuffer <= 0) {
            Log.e(TAG, "AudioTrack buffer size unavailable rate=${format.sampleRate} channels=${format.channels}")
            return
        }
        val configuredMainMediaBuffer = MainMediaAudioBuffer.isMainMedia(
            audioType = format.audioType,
            payloadType = format.payloadType,
        )
        val selection = resolveChannelSelection()
        mappedChannelName = selection.channel
        val frameBytes = trackChannelCount * BYTES_PER_PCM_16_SAMPLE
        val bufferBytes = if (configuredMainMediaBuffer || selection.channel == AudioChannel.MEDIA) {
            val sanitizedMs = MainMediaAudioBuffer.sanitizeDurationMs(mainMediaAudioBufferDurationMs)
            val startRaw = (format.sampleRate.toLong() * frameBytes * sanitizedMs / 1000L).toInt()
            val extra500Ms = (format.sampleRate.toLong() * frameBytes * 500L / 1000L).toInt()
            val minTotal = maxOf(minBuffer * 4, MIN_TRACK_BUFFER_BYTES, startRaw + extra500Ms)
            val alignedTotal = maxOf(frameBytes, (minTotal / frameBytes) * frameBytes)
            val maxStart = maxOf(2048, alignedTotal - 2048)
            val alignedStart = maxOf(minBuffer, MIN_START_BUFFER_BYTES, (startRaw / frameBytes) * frameBytes)
            startThresholdBytes = alignedStart.coerceIn(2048, maxStart)
            alignedTotal
        } else {
            val total = maxOf(minBuffer * 4, MIN_TRACK_BUFFER_BYTES)
            val defaultStart = maxOf(minBuffer, MIN_START_BUFFER_BYTES)
            startThresholdBytes = defaultStart.coerceIn(2048, maxOf(2048, total - 2048))
            total
        }
        val createdTrack = AudioTrack.Builder()
            .setAudioAttributes(audioAttributes())
            .setAudioFormat(
                AndroidAudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(format.sampleRate)
                    .setChannelMask(channelMask)
                    .build(),
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = createdTrack
        val halBufferBytes = if (Build.VERSION.SDK_INT >= 23) {
            runCatching { createdTrack.bufferSizeInFrames * frameBytes }.getOrDefault(bufferBytes)
        } else {
            bufferBytes
        }
        if (halBufferBytes > frameBytes) {
            val minStartFloor = minOf(halBufferBytes / 2, maxOf(frameBytes, 2048))
            val maxStartCap = maxOf(minStartFloor, halBufferBytes - frameBytes)
            startThresholdBytes = startThresholdBytes.coerceIn(minStartFloor, maxStartCap)
        }
        lastUnderrunCount = if (Build.VERSION.SDK_INT >= 24) {
            runCatching { createdTrack.underrunCount }.getOrDefault(0)
        } else {
            0
        }
        // 参照实现 el.java:835-944：Z=false，从不 setPreferredDevice，交给 AudioPolicy 选路。
        // v2 保留为可选开关（默认关闭），避免与 OEM 音频策略冲突。
        if (context.getSharedPreferences("diplay", Context.MODE_PRIVATE)
                .getBoolean("audio_explicit_bus_routing", false)) {
            runCatching { AudioRouteSelector.routeWithMeta(createdTrack, selection.channel, -1) }
        }
        applyDuckState(initialDucked())
        // 导航通道在 applyDuckState 里直接 return（保持 duck 不压低），但参照实现对其 PCM 仍做 trim
        if (mappedChannelName == AudioChannel.NAVIGATION) {
            runCatching {
                val trim = AudioRouteSelector.merchantTrimGain(mappedChannelName)
                if (trim < 1f) createdTrack.setVolume(trim)
            }
        }
        // AudioTrack consumes 16-bit PCM, so frame size follows the channel mask configured above.
        trackBytesPerFrame = frameBytes
        Log.i(
            TAG,
            "audio track prepared type=${format.payloadType} audioType=${format.audioType} " +
                "codec=${format.codec} " +
                "rate=${format.sampleRate} channels=${format.channels} " +
                "bufferBytes=$bufferBytes startThresholdBytes=$startThresholdBytes" +
                if (configuredMainMediaBuffer || selection.channel == AudioChannel.MEDIA) {
                    " configuredDurationMs=${MainMediaAudioBuffer.sanitizeDurationMs(mainMediaAudioBufferDurationMs)}"
                } else {
                    ""
                },
        )
    }

    private fun aacAudioSpecificConfig(): ByteArray {
        if (format.codec == AudioCodecKind.AAC_ELD) {
            return AacEldFormat.audioSpecificConfig(format.sampleRate, format.channels,
                format.framesPerPacket ?: AacEldFormat.DEFAULT_FRAMES_PER_PACKET)
        }
        return AacLcFormat.audioSpecificConfig(format.sampleRate, format.channels)
    }

    private fun audioAttributes(): AudioAttributes {
        val mode = if (advancedAudioChannelMapping) {
            AudioChannelMappingMode.AUTOMOTIVE_BUS
        } else {
            AudioChannelMappingMode.MOBILE_COMPATIBLE
        }
        val selection = AudioChannelMapper.map(
            audioType = format.audioType,
            payloadType = format.payloadType,
            mode = mode,
        )
        val policy = resolveMerchantStreamFocusPolicy(format.audioType, selection)
        val usage = com.carup.car.wireless.AudioRouteSelector.adjustUsage(policy.usage)
        val contentType = policy.contentType
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(contentType)
            .build()
            .also {
                Log.i(
                    TAG,
                    "audio route type=${format.payloadType} audioType=${format.audioType} " +
                        "mode=$mode channel=${selection.channel} kind=${policy.label} " +
                        "usage=$usage contentType=$contentType",
                )
            }
    }

    private fun usageFor(channel: AudioChannel): Int = when (channel) {
        AudioChannel.MEDIA -> AudioAttributes.USAGE_MEDIA
        AudioChannel.PHONE -> AudioAttributes.USAGE_VOICE_COMMUNICATION
        AudioChannel.ASSISTANT -> AudioAttributes.USAGE_ASSISTANT
        AudioChannel.NAVIGATION -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        AudioChannel.RINGTONE -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE
    }

    private fun contentTypeFor(contentType: AudioContentType): Int = when (contentType) {
        AudioContentType.MUSIC -> AudioAttributes.CONTENT_TYPE_MUSIC
        AudioContentType.SPEECH -> AudioAttributes.CONTENT_TYPE_SPEECH
    }

    private fun handle(packet: AudioPacket) {
        val rtp = packet.rtp
        val timestampUs = sampleTimestampUs(packet.sample)
        when (format.codec) {
            AudioCodecKind.LPCM -> {
                // 参照实现 el.java "invalid LPCM RTP payload"：载荷须为整数帧
                val payloadLen = rtp.size - 12
                val frameSize = maxOf(1, format.channels.coerceIn(1, 2) * 2)
                if (payloadLen <= 0 || payloadLen % frameSize != 0) {
                    if (!firstLpcmInvalidLogged) {
                        firstLpcmInvalidLogged = true
                        Log.i(TAG, "audio LPCM invalid payload bytes=$payloadLen frameSize=$frameSize")
                    }
                    return
                }
                writePcm(byteSwapS16(rtp.copyOfRange(12, rtp.size)))
            }
            AudioCodecKind.AAC_LC -> {
                val accessUnit = rtp.copyOfRange(12, rtp.size)
                if (accessUnit.isNotEmpty()) {
                    if (!firstAacPayloadLogged) {
                        firstAacPayloadLogged = true
                        Log.i(
                            TAG,
                            "audio AAC access unit bytes=${accessUnit.size} " +
                                "head=${accessUnit.copyOf(minOf(accessUnit.size, 16)).toHexString()}",
                        )
                    }
                    feedCodec(
                        MediaCodecSupport.adtsFrame(accessUnit, format.sampleRate, format.channels),
                        timestampUs,
                    )
                }
            }
            AudioCodecKind.AAC_ELD -> {
                val accessUnit = rtp.copyOfRange(12, rtp.size)
                if (accessUnit.isNotEmpty()) feedCodec(accessUnit, timestampUs)
            }
            AudioCodecKind.OPUS -> {
                val accessUnit = rtp.copyOfRange(12, rtp.size)
                if (accessUnit.size < MIN_OPUS_PACKET_BYTES) {
                    if (!firstOpusShortPacketLogged) {
                        firstOpusShortPacketLogged = true
                        Log.i(
                            TAG,
                            "audio Opus skipping short packet bytes=${accessUnit.size} " +
                                "head=${accessUnit.toHexString()}",
                        )
                    }
                    return
                }
                feedCodec(accessUnit, timestampUs)
            }
        }
    }

    private fun sampleTimestampUs(sample: Int): Long =
        (sample.toLong() and 0xffff_ffffL) * 1_000_000L / format.sampleRate

    private fun feedCodec(payload: ByteArray, presentationTimeUs: Long) {
        val codec = codec ?: return
        var index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (index < 0) {
            val deadlineNs = System.nanoTime() + INPUT_BACKPRESSURE_RETRY_NS
            while (index < 0 && running && System.nanoTime() < deadlineNs) {
                drainCodec(codec)
                index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (index < 0) {
                    try {
                        Thread.sleep(4L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return
                    }
                }
            }
        }
        if (index < 0) {
            inputDropped++
            Log.w(
                TAG,
                "audio decoder input unavailable after 250ms codec=${format.codec} " +
                    "queued=$inputQueued dropped=$inputDropped maxQueueWaitMs=${queue.maxQueueWaitMs}",
            )
            throw IllegalStateException("audio decoder input stalled after 250ms codec=${format.codec}")
        }
        val input = codec.getInputBuffer(index) ?: return
        input.clear()
        if (payload.size <= input.remaining()) {
            input.put(payload)
            codec.queueInputBuffer(index, 0, payload.size, presentationTimeUs, 0)
            inputQueued++
            if (!firstInputQueuedLogged) {
                firstInputQueuedLogged = true
                Log.i(
                    TAG,
                    "audio decoder first input codec=${format.codec} bytes=${payload.size} " +
                        "head=${payload.copyOf(minOf(payload.size, 16)).toHexString()}",
                )
            }
        } else {
            codec.queueInputBuffer(index, 0, 0, 0, 0)
            inputDropped++
        }
        drainCodec(codec)
    }

    private fun drainCodec(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                index >= 0 -> {
                    val size = info.size
                    if (size > 0) {
                        outputBuffers++
                        if (outputBuffers == 1 || outputBuffers % DECODED_BUFFER_LOG_INTERVAL == 0) {
                            Log.i(
                                TAG,
                                "audio decoder output codec=${format.codec} " +
                                    "buffers=$outputBuffers bytes=$size " +
                                    "queued=$inputQueued dropped=$inputDropped " +
                                    "maxQueueWaitMs=${queue.maxQueueWaitMs}",
                            )
                        }
                    }
                    if (size > 0) {
                        val output = codec.getOutputBuffer(index)
                        if (output != null) {
                            if (size > pcm.size) pcm = ByteArray(size)
                            output.position(info.offset)
                            output.limit(info.offset + size)
                            output.get(pcm, 0, size)
                            writePcm(pcm, 0, size)
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> return
            }
        }
    }

    private fun checkUnderrunRebuffer() {
        if (mappedChannelName != AudioChannel.MEDIA) return
        val currentTrack = track ?: return
        if (!playbackStarted || Build.VERSION.SDK_INT < 24 || trackBytesPerFrame <= 0) return
        val underruns = runCatching { currentTrack.underrunCount }.getOrDefault(lastUnderrunCount)
        if (underruns > lastUnderrunCount) {
            lastUnderrunCount = underruns
            val totalWrittenFrames = totalBytesWritten / trackBytesPerFrame
            val headFrames = playbackHeadFrames(currentTrack)
            val bufferedBytes = ((totalWrittenFrames - headFrames).coerceAtLeast(0L)) * trackBytesPerFrame
            if (queue.isEmpty() && bufferedBytes <= startThresholdBytes / 2) {
                runCatching { currentTrack.pause() }
                playbackStarted = false
                prebufferBytes = 0
                rebuffering = true
                rebufferStartNs = System.nanoTime()
                streamGeneration.incrementAndGet()
                Log.w(TAG, "audio underrun detected (count=$underruns), entering rebuffer")
            }
        }
    }

    private fun recreateDeadTrack(): AudioTrack? {
        val old = track
        track = null
        if (old != null) {
            runCatching { AudioClockAndNavHelper.onTrackReleased(old) }
            runCatching { old.pause() }
            runCatching { old.flush() }
            runCatching { old.release() }
        }
        playbackStarted = false
        prebufferBytes = 0
        rebuffering = false
        totalBytesWritten = 0L
        playbackHeadWraps = 0L
        lastPlaybackHeadRaw = 0L
        lastPlaybackHeadFrames = 0L
        streamGeneration.incrementAndGet()
        createTrack()
        return track
    }

    private fun writePcm(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        if (mediaTap?.takesAudio() == true) {
            forwardPcm(data, offset, length)
            return
        }
        // 参照实现 el.java:452-455 `F()`：唯一的门控点，仅 `!j1` 时 return。handle() 不再重复判定。
        if (AudioFocusGate.shouldDropPcm(audioFocusEnabled(), !focusGranted.get())) {
            val nowMs = android.os.SystemClock.elapsedRealtime()
            if (AudioFocusGate.shouldRetryMediaFocusOnPcm(
                    isMediaChannel = isMediaChannel() || isPhoneChannel(),
                    canReacquire = if (isPhoneChannel()) true else canReacquireMediaFocus(),
                    nowMs = nowMs,
                    lastRetryMs = lastMediaFocusRetryAtMs,
                )
            ) {
                lastMediaFocusRetryAtMs = nowMs
                if (isPhoneChannel()) {
                    requestStreamAudioFocus("phone pcm resumed")
                } else {
                    requestStreamAudioFocus("media pcm resumed")
                }
            }
            if (AudioFocusGate.shouldDropPcm(audioFocusEnabled(), !focusGranted.get())) {
                if (nowMs - lastFocusDropLogAtMs > 3000L) {
                    lastFocusDropLogAtMs = nowMs
                    Log.i(TAG, "audio focus lost; dropping PCM type=${format.payloadType} channel=$mappedChannelName")
                }
                return
            }
        }
        var currentTrack = track ?: return
        if (!firstPcmLogged && length > 0) {
            firstPcmLogged = true
            val end = minOf(data.size, offset + minOf(length, 16))
            Log.i(
                TAG,
                "audio first PCM type=${format.payloadType} bytes=$length " +
                    "head=${data.copyOfRange(offset, end).toHexString()}",
            )
        }
        val gen = streamGeneration.get()
        if (lastAppliedFadeGen != gen && length > 0) {
            lastAppliedFadeGen = gen
            fadeFramesTotal = maxOf(1, format.sampleRate / 100)
            fadeFramesDone = 0
        }
        if (fadeFramesDone < fadeFramesTotal && length > 0 && trackBytesPerFrame > 0) {
            applyFadeIn(data, offset, length)
        }
        var written = 0
        var lastWriteProgressNs = System.nanoTime()
        var lastHeadFrames = playbackHeadFrames(currentTrack)
        var lastHeadAdvanceNs = lastWriteProgressNs
        while (written < length && running) {
            // 参照实现 l8.g()（l8.java:148-190）：每写 min(remaining, O0 ? 16384 : 2048)；O0 = AudioTrack 正在播放。
            val writeLength = if (playbackStarted) {
                minOf(length - written, PLAYING_WRITE_CHUNK_BYTES)
            } else {
                minOf(length - written, PREBUFFER_WRITE_CHUNK_BYTES)
            }
            val count = currentTrack.write(data, offset + written, writeLength, AudioTrack.WRITE_NON_BLOCKING)
            if (count == AudioTrack.ERROR_DEAD_OBJECT || count < 0) {
                Log.w(TAG, "AudioTrack write error=$count, attempts=$trackRecoverAttempts")
                trackRecoverAttempts++
                currentTrack = recoverTrack(IllegalStateException("AudioTrack write failed code=$count")) ?: break
                lastWriteProgressNs = System.nanoTime()
                lastHeadAdvanceNs = lastWriteProgressNs
                lastHeadFrames = playbackHeadFrames(currentTrack)
                continue
            }
            val nowNs = System.nanoTime()
            if (count == 0) {
                val headNow = playbackHeadFrames(currentTrack)
                if (headNow > lastHeadFrames) {
                    lastHeadFrames = headNow
                    lastHeadAdvanceNs = nowNs
                }
                if (playbackStarted && currentTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { currentTrack.play() }
                }
                if (nowNs - lastWriteProgressNs >= TRACK_STALL_WATCHDOG_NS ||
                    (playbackStarted && nowNs - lastHeadAdvanceNs >= TRACK_STALL_WATCHDOG_NS)
                ) {
                    Log.w(TAG, "AudioTrack write/head stall >= 2000ms, recovering track type=${format.payloadType}")
                    currentTrack = recoverTrack(IllegalStateException("AudioTrack stalled type=${format.payloadType}")) ?: break
                    lastWriteProgressNs = System.nanoTime()
                    lastHeadAdvanceNs = lastWriteProgressNs
                    lastHeadFrames = playbackHeadFrames(currentTrack)
                    continue
                }
                try {
                    Thread.sleep(5L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                continue
            }
            lastWriteProgressNs = nowNs
            val headNow = playbackHeadFrames(currentTrack)
            if (headNow > lastHeadFrames) {
                lastHeadFrames = headNow
                lastHeadAdvanceNs = nowNs
            }
            trackRecoverAttempts = 0
            SpeakerRefBuffer.setCurrentMediaRate(format.sampleRate)
            SpeakerRefBuffer.setPlaybackHeadFrames(headNow)
            SpeakerRefBuffer.feedPcm16(
                data,
                offset + written,
                count,
                format.sampleRate,
                if (format.channels >= 2) 2 else 1,
            )
            if (mappedChannelName == null || mappedChannelName == AudioChannel.MEDIA) {
                com.carup.car.ultra.AmbientRhythmController.get().feedPcm16(
                    data,
                    offset + written,
                    count,
                    if (format.channels >= 2) 2 else 1,
                )
            }
            written += count
            totalBytesWritten += count
            val totalFramesWrittenNow = totalBytesWritten / trackBytesPerFrame
            runCatching {
                AudioClockAndNavHelper.onPlaybackTick(
                    currentTrack,
                    mappedChannelName ?: format.audioType,
                    totalFramesWrittenNow,
                    startThresholdBytes,
                    trackBytesPerFrame,
                    playbackStarted,
                )
            }
            val monitor = mediaMetricsMonitor
            if (monitor != null) {
                val nowNs = System.nanoTime()
                val totalFramesWritten = totalBytesWritten / trackBytesPerFrame
                monitor.recordAudioBuffer(
                    totalFramesWritten = totalFramesWritten,
                    playbackHeadFrames = playbackHeadFrames(currentTrack),
                    sampleRate = format.sampleRate,
                    nowNs = nowNs,
                    outputLatencyMs = outputLatencyMs(currentTrack, totalFramesWritten, nowNs),
                )
            }
            if (!playbackStarted) {
                prebufferBytes += count
                val rebufferTimeoutElapsed = rebuffering &&
                    (System.nanoTime() - rebufferStartNs) >= REBUFFER_TIMEOUT_NS
                if (prebufferBytes >= startThresholdBytes || rebufferTimeoutElapsed) {
                    currentTrack.play()
                    playbackStarted = true
                    rebuffering = false
                    Log.i(
                        TAG,
                        "audio playback started type=${format.payloadType} prebufferBytes=$prebufferBytes" +
                            if (rebufferTimeoutElapsed) " (rebuffer timeout)" else "",
                    )
                }
            } else {
                checkUnderrunRebuffer()
            }
        }
    }

    /** Remote playback silences the local track; returning to it starts over with prebuffering. */
    private fun forwardPcm(data: ByteArray, offset: Int, length: Int) {
        val tap = mediaTap ?: return
        val track = track
        if (track != null && (playbackStarted || prebufferBytes > 0)) {
            try {
                track.pause()
                track.flush()
            } catch (_: Exception) {
                // Best effort.
            }
            playbackStarted = false
            prebufferBytes = 0
            rebuffering = false
            streamGeneration.incrementAndGet()
            Log.i(TAG, "audio forwarded remotely type=${format.payloadType}")
        }
        tap.onAudioPcm(stream, format.sampleRate, if (format.channels >= 2) 2 else 1, data, offset, length)
    }

    private fun playbackHeadFrames(track: AudioTrack): Long {
        val raw = track.playbackHeadPosition.toLong() and UINT32_MASK
        if (raw < lastPlaybackHeadRaw && lastPlaybackHeadRaw - raw > UINT32_HALF_RANGE) {
            playbackHeadWraps++
        }
        lastPlaybackHeadRaw = raw
        val unwrapped = playbackHeadWraps * UINT32_MODULUS + raw
        lastPlaybackHeadFrames = maxOf(lastPlaybackHeadFrames, unwrapped)
        return lastPlaybackHeadFrames
    }

    private fun outputLatencyMs(
        track: AudioTrack,
        totalFramesWritten: Long,
        nowNs: Long,
    ): Float? {
        if (!playbackStarted) return null
        if (nowNs - lastAudioTimestampQueryNs < AUDIO_TIMESTAMP_INTERVAL_NS) {
            return latestOutputLatencyMs
        }
        lastAudioTimestampQueryNs = nowNs
        if (!track.getTimestamp(audioTimestamp)) {
            latestOutputLatencyMs = null
            return null
        }
        val raw = audioTimestamp.framePosition and UINT32_MASK
        if (raw < lastTimestampHeadRaw && lastTimestampHeadRaw - raw > UINT32_HALF_RANGE) {
            timestampHeadWraps++
        }
        lastTimestampHeadRaw = raw
        val unwrapped = timestampHeadWraps * UINT32_MODULUS + raw
        lastTimestampHeadFrames = maxOf(lastTimestampHeadFrames, unwrapped)
        val elapsedNs = (nowNs - audioTimestamp.nanoTime).coerceAtLeast(0L)
        val elapsedFrames = (elapsedNs.toDouble() * format.sampleRate / NANOS_PER_SECOND).toLong()
        val presentedFrames = minOf(totalFramesWritten, lastTimestampHeadFrames + elapsedFrames)
        return MediaMetricsMonitor.audioLatencyMs(
            totalFramesWritten,
            presentedFrames,
            format.sampleRate,
        ).also { latestOutputLatencyMs = it }
    }

    private fun applyFadeIn(data: ByteArray, offset: Int, length: Int) {
        val frameBytes = if (trackBytesPerFrame > 0) trackBytesPerFrame else 2
        val channels = maxOf(1, frameBytes / BYTES_PER_PCM_16_SAMPLE)
        val framesInBuf = length / frameBytes
        val total = maxOf(1, fadeFramesTotal)
        var done = fadeFramesDone
        val framesToFade = minOf(framesInBuf, total - done)
        for (f in 0 until framesToFade) {
            val framePos = offset + f * frameBytes
            val gainNum = (done + 1).toLong()
            for (ch in 0 until channels) {
                val pos = framePos + ch * BYTES_PER_PCM_16_SAMPLE
                if (pos + 1 >= offset + length) break
                val sample = ((data[pos].toInt() and 0xff) or (data[pos + 1].toInt() shl 8)).toShort().toInt()
                val scaled = (sample.toLong() * gainNum / total).toInt()
                data[pos] = scaled.toByte()
                data[pos + 1] = (scaled shr 8).toByte()
            }
            done++
        }
        fadeFramesDone = done
    }

    private fun byteSwapS16(source: ByteArray): ByteArray {
        for (index in 0 until source.size - 1 step 2) {
            val tmp = source[index]
            source[index] = source[index + 1]
            source[index + 1] = tmp
        }
        return source
    }

    @Synchronized
    private fun release() {
        abandonStreamAudioFocus()
        val codec = codec
        this.codec = null
        if (codec != null) {
            try {
                codec.stop()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                codec.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
        val track = track
        this.track = null
        if (track != null) {
            runCatching { AudioClockAndNavHelper.onTrackReleased(track) }
            try {
                track.pause()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                track.flush()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                track.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val MIN_OPUS_PACKET_BYTES = 4
        const val INPUT_TIMEOUT_US = 10_000L
        const val MAX_QUEUED_PACKETS = 64
        const val IDLE_POLL_TIMEOUT_MS = 20L
        const val TRACK_STALL_WATCHDOG_NS = 2_000_000_000L
        const val MIN_TRACK_BUFFER_BYTES = 16 * 1024
        const val MIN_START_BUFFER_BYTES = 4 * 1024
        const val PREBUFFER_WRITE_CHUNK_BYTES = 2 * 1024
        /** 参照实现 l8.g()：O0（播放中）时每次 write 上限 16384。 */
        const val PLAYING_WRITE_CHUNK_BYTES = 16 * 1024
        const val DECODED_BUFFER_LOG_INTERVAL = 50
        const val AUDIO_TIMESTAMP_INTERVAL_NS = 200_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val BYTES_PER_PCM_16_SAMPLE = 2
        const val UINT32_MASK = 0xffff_ffffL
        const val UINT32_HALF_RANGE = 0x8000_0000L
        const val UINT32_MODULUS = 0x1_0000_0000L
        const val INPUT_BACKPRESSURE_RETRY_NS = 250_000_000L
        const val REBUFFER_TIMEOUT_NS = 100_000_000L
        const val MAX_TRACK_RECOVER_ATTEMPTS = 3
    }
}

/**
 * Sliding-window retry budget for audio track/decoder recovery (aligned with 22hs5play qg1.O):
 * allows up to [maxRecoveries] attempts inside [windowMs] with exponential backoff
 * (`baseBackoffMs << (count - 1)` capped at [maxBackoffMs]), returning `null` when exhausted.
 */
internal class AudioRecoveryBudget(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val maxRecoveries: Int = DEFAULT_MAX_RECOVERIES,
    private val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
) {
    private val timestamps = ArrayDeque<Long>()

    @Synchronized
    fun nextDelayMs(nowMs: Long): Long? {
        while (timestamps.isNotEmpty()) {
            val oldest = timestamps.first()
            if (nowMs - oldest < windowMs && nowMs >= oldest) break
            timestamps.removeFirst()
        }
        if (timestamps.size >= maxRecoveries) return null
        timestamps.addLast(nowMs)
        val shift = (timestamps.size - 1).coerceAtMost(10)
        return minOf(baseBackoffMs shl shift, maxBackoffMs)
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 60_000L
        const val DEFAULT_MAX_RECOVERIES = 3
        const val DEFAULT_BASE_BACKOFF_MS = 100L
        const val DEFAULT_MAX_BACKOFF_MS = 1_600L
    }
}
