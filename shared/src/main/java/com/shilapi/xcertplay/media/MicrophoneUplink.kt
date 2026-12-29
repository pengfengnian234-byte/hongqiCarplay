package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.util.Log
import com.carup.car.cluster.IncidentArchiveManager
import com.carup.car.cluster.LogcatCaptureService
import com.carup.car.media.SpeakerRefBuffer
import com.carup.car.media.SpeexAec
import com.carup.car.wireless.MicInputRouter
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.MicrophoneConfig
import com.shilapi.xcertplay.airplay.MicrophoneCounters
import com.shilapi.xcertplay.airplay.MicrophonePacketizer
import com.shilapi.xcertplay.airplay.microphoneBindAddress
import com.shilapi.xcertplay.airplay.toHexString
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val MIC_NO_PACKET_GRACE_NS = 5_000_000_000L
private const val MIC_STALL_NS = 2_000_000_000L

internal fun isMicPacketFlowHealthy(
    startNs: Long,
    packetsSent: Long,
    lastPacketSentNs: Long,
    nowNs: Long,
): Boolean {
    if (packetsSent <= 0L) {
        return startNs <= 0L || (nowNs - startNs) <= MIC_NO_PACKET_GRACE_NS
    }
    return lastPacketSentNs <= 0L || (nowNs - lastPacketSentNs) <= MIC_STALL_NS
}

/**
 * 参照实现 t61.java:163-177：一轮采集结束后，纪元没变就收工；变了（录音焦点 -1/-2/-3）就释放录音器等焦点恢复，
 * 限时内恢复才重建录音器续采，否则放弃采集。
 */
internal fun shouldRebuildCaptureAfterRound(running: Boolean, focusChanged: Boolean, focusRegained: Boolean): Boolean =
    running && focusChanged && focusRegained

/**
 * 实车通话期连续读到全零 PCM（持续约 1.2s）且从未见过任何非零采样时，
 * 判定当前硬件/音频源路由被车机 DSP 静音，触发向备用采集源（VOICE_COMMUNICATION <-> MIC）无感自愈切换。
 */
internal const val ZERO_PCM_FALLBACK_READ_THRESHOLD = 60

internal fun shouldTriggerZeroPcmFallback(
    consecutiveZeroReads: Int,
    anyNonZeroSeen: Boolean,
    alreadySwitched: Boolean,
    thresholdReads: Int = ZERO_PCM_FALLBACK_READ_THRESHOLD,
): Boolean = !anyNonZeroSeen && !alreadySwitched && consecutiveZeroReads >= thresholdReads

private const val MIC_STATS_INTERVAL_NS = 5_000_000_000L
private const val MIC_EMPTY_READ_SLEEP_MS = 5L
private const val MICROPHONE_TAG = "xcertplay-usb"

/**
 * 诊断日志开关（参照实现 xk(28) → vr0.b）。开关值存在宿主层（AirPlayPersistence），shared 读不到；
 * 诊断日志打开时宿主启动 LogcatCaptureService、关闭时停掉，所以用「logcat 抓取是否在跑」作它的运行时镜像。
 */
var microphoneDiagnosticLogging: () -> Boolean = { LogcatCaptureService.isRunning() }

/**
 * 麦克风诊断行的出口（参照实现 yc2.a/yc2.b → hn1(12) → cr3.c("call", line)；progress 行 → cr3.a(tag, line)）：
 * 写运行事件环（类别 call）。v2 的诊断日志文件是 LogcatCaptureService 抓的 logcat，所以同时写一条 logcat，
 * 否则诊断日志查看器里没有这一行（参照实现此处只进 sink）。
 */
internal var microphoneDiagnosticSink: (String) -> Unit = { line ->
    runCatching { IncidentArchiveManager.recordEvent(IncidentArchiveManager.CAT_CALL, line) }
    Log.i(MICROPHONE_TAG, line)
}

/** 开关关闭时不写（参照实现 yc2 同）。返回是否写出。 */
internal fun writeMicrophoneDiagnostic(line: String, sink: (String) -> Unit = microphoneDiagnosticSink): Boolean {
    if (!microphoneDiagnosticLogging()) return false
    sink(line)
    return true
}

/** 参照实现 media/a.java:735：`microphone progress frames= udpSent= captureBytes= emptyEncodedFrames= audioType= focusGranted= channels= micPeak= refPeak= aecFrames= bypassed=`。 */
internal fun microphoneProgressLine(
    frames: Long,
    captureBytes: Long,
    emptyEncodedFrames: Long,
    audioType: String,
    focusGranted: Boolean,
    channels: Int,
    micPeak: Int,
    refPeak: Int,
    aecFrames: Int,
    bypassed: Int,
): String =
    "microphone progress frames=$frames udpSent=$frames captureBytes=$captureBytes " +
        "emptyEncodedFrames=$emptyEncodedFrames audioType=$audioType focusGranted=$focusGranted " +
        "channels=$channels micPeak=$micPeak refPeak=$refPeak aecFrames=$aecFrames bypassed=$bypassed"

/**
 * 参照实现 media/a.java:732 → gx.java:101-120 → cd2.java:81：先对原始多声道缓冲做降混与 SpeexAEC，
 * 再对降混/消回声后的单声道输出乘麦克风增益（避免增益放大 ch0/ch1 远端参考声导致削波或误触发 refPeak > 32）。
 * 返回降混并施加增益后的单声道字节数。
 */
internal fun applyDownmixThenCaptureGain(
    buffer: ByteArray,
    count: Int,
    gainPercent: Int,
    downmix: (ByteArray, Int) -> Int = MicInputRouter::downmixInPlace,
): Int {
    val monoBytes = downmix(buffer, count)
    if (monoBytes > 0) {
        MicrophoneGain.applyPcm16InPlace(buffer, monoBytes, gainPercent)
    }
    return monoBytes
}

/** 参照实现 ia.P0：麦克风类型 →（stats 行里的 type，采集源）。 */
internal fun microphoneSourceFor(audioType: String): Pair<String, String> = when (audioType) {
    "telephony" -> "telephony" to "VOICE_COMMUNICATION"
    "speechrecognition" -> "speechrecognition" to "VOICE_RECOGNITION"
    else -> "other" to "MIC"
}

/** 参照实现 yc2 构造器（yc2.java:35-46）与 ia.K：`type= source= codec= rate= channels= frameMs=`。 */
internal fun microphoneStatsLabel(
    audioType: String,
    codec: String,
    rate: Int,
    channels: Int,
    frameMs: Int,
): String {
    val (type, source) = microphoneSourceFor(audioType)
    return "type=$type source=$source codec=$codec rate=$rate channels=$channels frameMs=$frameMs"
}

/** 参照实现 yc2.b：峰值 <= 0 记 silent，否则 round(20·log10(peak / 32768))。 */
internal fun peakDbfs(peak: Int): String =
    if (peak <= 0) "silent" else Math.round(Math.log10(peak / 32768.0) * 20.0).toString()

/** 参照实现 yc2.a：`Microphone: failure <label> stage=<阶段> error=<异常类名|none> code=<码|none>`。 */
internal fun microphoneFailureLine(label: String, stage: String, error: Throwable?, code: Int?): String {
    val errorName = error?.javaClass?.simpleName
        ?.replace(Regex("[^A-Za-z0-9_]"), "")?.take(64) ?: "none"
    return "Microphone: failure $label stage=$stage error=$errorName code=${code ?: "none"}"
}

/**
 * 参照实现 yc2（yc2.java:49-187）：麦克风采集统计。每 5 秒一条 `Microphone: stats`，结束时再打一条 `ended=true`。
 * 所有计数与输出都以诊断日志开关 [enabled] 为前提（参照实现 yc2.c/d/e/a/b 与 cd2.java:269、:363 都先查 b.a()）：
 * 开关关闭期间既不计数也不输出，关闭前没打出去的累计值留到下次输出。
 * 只在麦克风工作线程上访问。
 */
internal class MicrophoneStats(val label: String, nowNs: Long, private val enabled: () -> Boolean = { true }) {
    private var lastEmitNs = nowNs
    private var readStartNs = nowNs
    private var lastSendNs: Long? = null
    private var captureBytes = 0L
    private var reads = 0L
    private var zeroReads = 0L
    private var readErrors = 0L
    private var readMaxNs = 0L
    private var encodedFrames = 0L
    private var emptyEncodedFrames = 0L
    private var udpSent = 0L
    private var sendErrors = 0L
    private var sendGapMaxNs = 0L
    private var peak = 0

    fun onReadStart(nowNs: Long) {
        if (!enabled()) return
        readStartNs = nowNs
    }

    /** 参照实现 yc2.c：> 0 计字节，== 0 计空读，< 0 计读错误。 */
    fun onRead(count: Int, nowNs: Long) {
        if (!enabled()) return
        reads++
        readMaxNs = maxOf(readMaxNs, maxOf(0L, nowNs - readStartNs))
        when {
            count > 0 -> captureBytes += count
            count == 0 -> zeroReads++
            else -> readErrors++
        }
    }

    /** 参照实现 yc2.e：每次 UDP 发送成功后计一次，并记录与上次的间隔。 */
    fun onUdpSent(nowNs: Long) {
        if (!enabled()) return
        lastSendNs?.let { sendGapMaxNs = maxOf(sendGapMaxNs, maxOf(0L, nowNs - it)) }
        lastSendNs = nowNs
        udpSent++
    }

    fun onUdpError() {
        if (!enabled()) return
        sendErrors++
    }

    fun onEncoded(packets: Int, emptyFrames: Int, framePeak: Int) {
        if (!enabled()) return
        encodedFrames += packets
        emptyEncodedFrames += emptyFrames
        peak = maxOf(peak, framePeak)
    }

    /** 参照实现 yc2.b：没到 5 秒且未结束返回 null；否则返回要打的行并清零。 */
    fun emit(nowNs: Long, ended: Boolean, routedDeviceType: Int?): String? {
        if (!enabled()) return null
        if (!ended && nowNs - lastEmitNs < MIC_STATS_INTERVAL_NS) return null
        val line = "Microphone: stats $label routedDeviceType=${routedDeviceType ?: "unknown"} " +
            "captureBytes=$captureBytes reads=$reads zeroReads=$zeroReads readErrors=$readErrors " +
            "readMaxMs=${readMaxNs / 1_000_000} encodedFrames=$encodedFrames " +
            "emptyEncodedFrames=$emptyEncodedFrames udpSent=$udpSent sendErrors=$sendErrors " +
            "sendGapMaxMs=${sendGapMaxNs / 1_000_000} peakDbfs=${peakDbfs(peak)} ended=$ended"
        lastEmitNs = nowNs
        captureBytes = 0
        reads = 0
        zeroReads = 0
        readErrors = 0
        readMaxNs = 0
        encodedFrames = 0
        emptyEncodedFrames = 0
        udpSent = 0
        sendErrors = 0
        sendGapMaxNs = 0
        peak = 0
        return line
    }
}

// Each replacement uplink owns a fresh worker. Only its worker releases capture resources.
internal class MicrophoneWorker {
    private val running = AtomicBoolean(false)
    @Volatile private var thread: Thread? = null
    private var closed = false

    fun get(): Boolean = running.get()
    fun isAlive(): Boolean = thread?.isAlive == true

    @Synchronized
    fun start(capture: () -> Unit, release: () -> Unit): Boolean {
        if (closed || thread != null) return running.get()
        val worker = Thread({
            try {
                if (running.get()) capture()
            } finally {
                running.set(false)
                release()
            }
        }, "carplay-mic").apply { isDaemon = true }
        thread = worker
        running.set(true)
        try {
            worker.start()
        } catch (error: Exception) {
            running.set(false)
            throw error
        }
        return true
    }

    fun stop(unblock: () -> Unit) {
        val worker = synchronized(this) {
            if (closed) return
            closed = true
            if (running.getAndSet(false)) unblock()
            thread
        } ?: return
        if (worker === Thread.currentThread()) return
        try {
            worker.join(1_500L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (worker.isAlive) worker.interrupt()
    }
}

/** 采集 16 kHz 单声道 PCM，按协商格式发送 LPCM、Opus 或 AAC-ELD。 */
internal class MicrophoneUplink(
    private val context: Context,
    private val config: MicrophoneConfig,
    microphoneGainPercent: Int,
    private val onReleased: () -> Unit = {},
) : Closeable {
    private val microphoneGainPercent = MicrophoneGain.sanitize(microphoneGainPercent)
    private val running = MicrophoneWorker()
    @Volatile private var captureOwnerToken: Long = 0L
    private val firstPacketLogged = AtomicBoolean(false)
    private val packetsSent = AtomicLong(0L)
    @Volatile private var startNs: Long = 0L
    @Volatile private var lastPacketSentNs: Long = 0L
    @Volatile private var audioModeLease: Closeable? = null
    @Volatile private var recorder: AudioRecord? = null
    private val trackedRecorders = java.util.Collections.synchronizedSet(java.util.HashSet<AudioRecord>())
    @Volatile private var hardwareAec: AcousticEchoCanceler? = null
    @Volatile private var hardwareNs: NoiseSuppressor? = null
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var opusEncoder: OpusEncoder? = null
    @Volatile private var eldEncoder: AacEldEncoder? = null
    @Volatile private var speexAec: SpeexAec? = null
    private var aecRefBuffer: ShortArray? = null
    /**
     * 一个上行一份（参照实现 t61.java:134 的 fj 每个工作线程只建一次）：录音焦点恢复后重建采集也接着计数，
     * RTP 序号 / 时间戳不回绕，ChaCha nonce 不复用。
     */
    private val counters = MicrophoneCounters()
    /** 参照实现 a.k0 = new yc2(...)：一个麦克风上行一份统计，跨焦点恢复的轮次累计（只在打行时清零）。 */
    private val stats = MicrophoneStats(
        microphoneStatsLabel(
            config.audioType, config.codec.name, config.sampleRate, config.channels, config.frameMillis,
        ),
        System.nanoTime(),
        microphoneDiagnosticLogging,
    )
    // 参照实现 media/a.java:694-695 的局部计数（n33.X / j2）：每轮采集（startCapture）重新计。
    private var progressFrames = 0L
    private var progressCaptureBytes = 0L
    private var emptyEncodedFramesTotal = 0L
    private var lastProgressNs = 0L

    fun matchesConfig(other: MicrophoneConfig): Boolean = config == other

    fun isHealthy(nowNs: Long = System.nanoTime()): Boolean {
        if (!running.get()) return false
        if (!running.isAlive()) return false
        val activeRecorder = recorder
        if (activeRecorder != null && activeRecorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            return false
        }
        return isMicPacketFlowHealthy(startNs, packetsSent.get(), lastPacketSentNs, nowNs)
    }

    /** 采集固定使用 16 kHz，由 PcmMonoResampler 匹配协商输出采样率。 */
    private val captureRate = MICROPHONE_CAPTURE_RATE_HZ

    /** 一帧输出对应的采集字节数；每次 read 恰好取一帧，包的间隔就是帧长。 */
    private val captureFrameBytes: Int
        get() = (captureRate.toLong() * config.samplesPerPacket / config.sampleRate).toInt() * BYTES_PER_SAMPLE

    fun start(): Boolean = try {
        running.start(::startAndCapture, ::release)
    } catch (error: Exception) {
        Log.e(TAG, "microphone start failed", error)
        false
    }

    private fun startAndCapture() {
        try {
            startNs = System.nanoTime()
            MicInputRouter.init(context)
            captureOwnerToken = MicInputRouter.beginCaptureOwner()
            if (!MicInputRouter.acquireRecordFocusWithGate(5_000L)) {
                // 参照实现 t61.b()：焦点 5s 内未授予/被取消 → 不采集、不建 recorder、不发静音帧
                Log.w(TAG, "microphone focus unavailable/cancelled after bounded wait; no capture")
                throw IllegalStateException("microphone record focus not granted")
            }
            // 参照实现 t61.b()（t61.java:140-177）：每轮采集结束时焦点纪元没变就收工；变了（-1/-2/-3，c33.e 纪元自增并
            // 停掉录音器）就释放本轮资源、保留焦点请求，最多等 5s（c33.a）；恢复后重建录音器续采，超时放弃采集。
            while (running.get()) {
                val focusEpoch = MicInputRouter.recordFocusEpoch()
                val focusChanged = try {
                    val (activeRecorder, activeSocket) = startCapture(focusEpoch)
                    capture(activeRecorder, activeSocket, focusEpoch)
                } catch (error: Exception) {
                    // 参照实现 t61.java:168-171：焦点仍有效时的异常是真失败，照旧上抛结束；
                    // 焦点已变则视为本轮被焦点打断，下面照常等恢复（补的是建录音器那一段，采集循环里的同类判断见 capture）。
                    if (MicInputRouter.isRecordFocusCurrent(focusEpoch)) throw error
                    true
                } finally {
                    release(releaseRecordFocus = false)
                }
                val focusRegained = focusChanged && MicInputRouter.awaitRecordFocusRegain(5_000L)
                if (focusChanged && !focusRegained) {
                    Log.w(TAG, "microphone focus unavailable/cancelled after bounded wait; no capture")
                }
                if (!shouldRebuildCaptureAfterRound(running.get(), focusChanged, focusRegained)) break
                Log.i(TAG, "microphone record focus regained; rebuilding capture")
            }
        } catch (error: Exception) {
            if (running.get()) Log.e(TAG, "microphone start/capture failed", error)
        } finally {
            // 参照实现 t61.java:179/209/230：工作线程的每个出口都补一条 ended=true 的统计行。
            stats.emit(System.nanoTime(), ended = true, MicInputRouter.routedDeviceType())?.let(::writeMicrophoneDiagnostic)
        }
    }

    private fun startCapture(focusEpoch: Int): Pair<AudioRecord, DatagramSocket> {
        check(MicInputRouter.isRecordFocusCurrent(focusEpoch)) { "microphone recording focus is not granted" }
        check(running.get())
        audioModeLease = MicrophoneAudioMode.acquire(context)
        runCatching {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            if (am != null && am.isMicrophoneMute) {
                Log.w(TAG, "system microphone was muted before CarPlay call; unmuting")
                am.isMicrophoneMute = false
            }
        }
        progressFrames = 0
        progressCaptureBytes = 0
        emptyEncodedFramesTotal = 0
        lastProgressNs = System.nanoTime()

        if (config.codec == AudioCodecKind.OPUS) {
            opusEncoder = OpusEncoder(
                config.sampleRate,
                config.bitrate ?: 48_000,
                onFallback = { reason -> Log.w(TAG, "Opus encoder fallback: $reason") },
            )
        }

        if (config.codec == AudioCodecKind.AAC_ELD) {
            require(config.channels == 1)
            eldEncoder = AacEldEncoder.create(config.sampleRate, config.samplesPerPacket, config.bitrate ?: 48_000)
        }
        speexAec = null
        aecRefBuffer = null

        val shouldContinue = java.util.function.BooleanSupplier {
            running.get() && MicInputRouter.isRecordFocusCurrent(focusEpoch)
        }
        val nextRecorder = try {
            MicInputRouter.init(context)
            MicInputRouter.buildBestAudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MICROPHONE_CAPTURE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                captureFrameBytes * 4,
                shouldContinue,
            )
        } catch (_: Exception) {
            openMicrophoneRecorder(MICROPHONE_CAPTURE_RATE_HZ, captureFrameBytes * 4)
        } ?: throw IllegalStateException("microphone capture: no candidate initialized at 16000 Hz")
        // 返回 null = 参照实现 a.i（a，字节码 1598-1650）六路候选重开都失败「放弃采集」，不走上面的异常回退。
        recorder = nextRecorder
        trackedRecorders.add(nextRecorder)
        attachHardwareEffectsIfNeeded(nextRecorder)
        // 参照实现 media/a.java:613
        Log.i(
            TAG,
            "microphone system effects session=${nextRecorder.audioSessionId} " +
                "aec=${hardwareAec?.enabled} ns=${hardwareNs?.enabled}",
        )

        val nextSocket = DatagramSocket(null)
        socket = nextSocket
        nextSocket.apply {
            reuseAddress = true
            bind(InetSocketAddress(microphoneBindAddress(config.host), 0))
        }

        packetsSent.set(0L)
        startNs = System.nanoTime()
        lastPacketSentNs = 0L
        if (!running.get()) {
            throw IllegalStateException("Microphone uplink closed during init")
        }
        nextRecorder.startRecording()
        if (nextRecorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("Recorder not recording state=${nextRecorder.recordingState}")
        }
        Log.i(
            TAG,
            "microphone uplink started type=${config.audioType} codec=${config.codec} " +
                "captureRate=$captureRate outputRate=${config.sampleRate} " +
                "channels=${config.channels} gain=${microphoneGainPercent}% " +
                "frameMs=${config.frameMillis} port=${config.port}",
        )
        return nextRecorder to nextSocket
    }

    /** 返回 true 表示本轮是因录音焦点变化（参照实现 a.a() 为假）而结束，false 表示会话关闭或采集出错。 */
    private fun capture(activeRecorder: AudioRecord, activeSocket: DatagramSocket, focusEpoch: Int): Boolean {
        // 参照实现 t61.java:131：`try { Process.setThreadPriority(-16); } catch (Throwable unused) {}`，
        // 设置失败照常采集（此前 v2 不保护，抛异常会直接进 catch 结束采集）
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }
        val frame = ByteArray(config.samplesPerPacket * BYTES_PER_SAMPLE)
        var currentRecorder = activeRecorder
        var readBuffer = ByteArray(MicInputRouter.readBufferBytes(captureFrameBytes))
        val resampler = if (config.sampleRate == captureRate) {
            null
        } else {
            PcmMonoResampler(captureRate, config.sampleRate)
        }
        val counters = this.counters
        var filled = 0
        var anyNonZeroSeen = false
        var consecutiveZeroReads = 0
        var zeroPcmFallbackAttempted = false
        val ownerToken = captureOwnerToken
        MicInputRouter.setFocusCallbacks(
            ownerToken,
            Runnable {
                // 参照实现 c33.e(false, i == -1) → td case 16（td.java:99-106）：未授予时停掉所有录音器，阻塞中的 read 随之返回。
                Log.i(TAG, "microphone record focus lost; stopping capture")
                IncidentArchiveManager.recordEvent(
                    IncidentArchiveManager.CAT_CALL,
                    "mic record focus lost; capture stopped",
                )
                runCatching { currentRecorder.stop() }
            },
            Runnable {
                Log.i(TAG, "microphone record focus regained")
                IncidentArchiveManager.recordEvent(
                    IncidentArchiveManager.CAT_CALL,
                    "mic record focus regained",
                )
            },
        )
        try {
            while (running.get()) {
                // 参照实现 a.java:92-94 a() = e0.get() && c33.c(h0)：纪元变了（-1/-2/-3）就退出采集循环。
                if (!MicInputRouter.isRecordFocusCurrent(focusEpoch)) {
                    Log.i(TAG, "microphone capture stopped; record focus changed")
                    return true
                }
                stats.onReadStart(System.nanoTime())
                val rawCount = currentRecorder.read(
                    readBuffer,
                    0,
                    readBuffer.size,
                    AudioRecord.READ_BLOCKING,
                )
                val readDoneNs = System.nanoTime()
                stats.onRead(rawCount, readDoneNs)
                if (rawCount < 0) {
                    if (MicInputRouter.isRecordFocusCurrent(focusEpoch)) {
                        if (running.get()) {
                            Log.e(TAG, "microphone read failed code=$rawCount")
                            // 参照实现 media/a.java:707：yc2.a(k0, ad2.READ, null, code, 2)
                            writeMicrophoneDiagnostic(microphoneFailureLine(stats.label, "READ", null, rawCount))
                        }
                        return false
                    }
                    return true
                }
                if (rawCount == 0) {
                    // 参照实现 media/a.java:721-724：读到 0 字节先补统计行，再睡 5ms 重读。
                    emitStats(readDoneNs)
                    Thread.sleep(MIC_EMPTY_READ_SLEEP_MS)
                    continue
                }
                if (!MicInputRouter.isRecordFocusCurrent(focusEpoch)) return true

                if (!anyNonZeroSeen) {
                    val rawPeak = MicInputRouter.measureMicPeak(readBuffer, rawCount, MicInputRouter.activeChannelCount())
                    if (rawPeak > 0) {
                        anyNonZeroSeen = true
                        consecutiveZeroReads = 0
                    } else {
                        consecutiveZeroReads++
                        if (shouldTriggerZeroPcmFallback(consecutiveZeroReads, anyNonZeroSeen, zeroPcmFallbackAttempted)) {
                            zeroPcmFallbackAttempted = true
                            val failedSource = MicInputRouter.activeSource()
                            Log.w(
                                TAG,
                                "microphone live zero-PCM for $consecutiveZeroReads reads on source=$failedSource; switching fallback source",
                            )
                            val fallbackRec = MicInputRouter.openFallbackAudioRecord(
                                captureRate,
                                failedSource,
                                java.util.function.BooleanSupplier {
                                    running.get() && MicInputRouter.isRecordFocusCurrent(focusEpoch)
                                },
                            )
                            if (fallbackRec != null) {
                                releaseHardwareEffects()
                                runCatching { currentRecorder.stop() }
                                runCatching { currentRecorder.release() }
                                trackedRecorders.remove(currentRecorder)
                                currentRecorder = fallbackRec
                                recorder = fallbackRec
                                trackedRecorders.add(fallbackRec)
                                attachHardwareEffectsIfNeeded(fallbackRec)
                                fallbackRec.startRecording()
                                if (fallbackRec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                                    readBuffer = ByteArray(MicInputRouter.readBufferBytes(captureFrameBytes))
                                    consecutiveZeroReads = 0
                                    Log.i(
                                        TAG,
                                        "microphone switched to fallback source=${MicInputRouter.activeSource()} ch=${MicInputRouter.activeChannelCount()}",
                                    )
                                    continue
                                }
                            }
                        }
                    }
                }

                // 参照实现 media/a.java:732 → gx.a() → cd2.java:81 mn.g：先降混/回声消除，再对单声道输出乘增益。
                val count = applyDownmixThenCaptureGain(readBuffer, rawCount, microphoneGainPercent)
                if (count <= 0) continue
                progressCaptureBytes += rawCount

                val samples = resampler?.convert(readBuffer, 0, count) ?: readBuffer
                val sampleBytes = if (resampler == null) count else samples.size
                var offset = 0
                while (offset < sampleBytes && running.get()) {
                    val copied = minOf(frame.size - filled, sampleBytes - offset)
                    samples.copyInto(frame, filled, offset, offset + copied)
                    filled += copied
                    offset += copied
                    if (filled == frame.size) {
                        sendFrame(activeSocket, counters, frame)
                        filled = 0
                    }
                }
                // 参照实现 media/a.java:734-770：每 5 秒一条 microphone progress，随后补一条统计行（a.java:812）。
                if (readDoneNs - lastProgressNs >= MIC_STATS_INTERVAL_NS) {
                    lastProgressNs = readDoneNs
                    val aec = MicInputRouter.aecProgress()
                    // 参照实现 a.java:755-764：cr3.a(tag, line)（开关打开时进事件环并打 logcat）。
                    writeMicrophoneDiagnostic(
                        microphoneProgressLine(
                            frames = progressFrames,
                            captureBytes = progressCaptureBytes,
                            emptyEncodedFrames = emptyEncodedFramesTotal,
                            audioType = config.audioType,
                            focusGranted = MicInputRouter.isRecordFocusCurrent(focusEpoch),
                            channels = MicInputRouter.activeChannelCount(),
                            micPeak = aec.micPeak,
                            refPeak = aec.refPeak,
                            aecFrames = aec.frames,
                            bypassed = aec.bypassed,
                        ),
                    )
                    emitStats(readDoneNs)
                }
            }
            return false
        } catch (error: Exception) {
            // 参照实现 t61.java:168-171：焦点仍有效时的异常是真失败，照旧记日志结束；焦点已变则视为本轮被焦点打断。
            val focusCurrent = MicInputRouter.isRecordFocusCurrent(focusEpoch)
            if (focusCurrent && running.get()) {
                Log.e(TAG, "microphone capture failed", error)
                // 参照实现 t61.java:198：yc2.a(k0, ad2.CAPTURE, e2, null, 4)
                writeMicrophoneDiagnostic(microphoneFailureLine(stats.label, "CAPTURE", error, null))
            }
            return !focusCurrent
        } finally {
            MicInputRouter.setFocusCallbacks(ownerToken, null, null)
        }
    }

    private fun sendFrame(
        activeSocket: DatagramSocket,
        counters: MicrophoneCounters,
        monoFrame: ByteArray,
    ) {
        val bodies = when (config.codec) {
            AudioCodecKind.OPUS -> opusEncoder?.encode(monoFrame).orEmpty()
            AudioCodecKind.AAC_ELD -> eldEncoder?.encode(monoFrame).orEmpty()
            AudioCodecKind.LPCM -> listOf(MicrophonePacketizer.toWirePcm(expandMonoPcm(monoFrame, config.channels)))
            AudioCodecKind.AAC_LC -> error("AAC-LC microphone input is unsupported")
        }
        // 参照实现 cd2.java:142/230-282：送进编码器的帧数、空编码帧、降混后单声道帧的峰值。
        progressFrames++
        val emptyFrames = if (bodies.isEmpty()) 1 else 0
        emptyEncodedFramesTotal += emptyFrames
        stats.onEncoded(bodies.size, emptyFrames, MicrophoneGain.pcm16Peak(monoFrame, monoFrame.size))
        bodies.forEach { body ->
            val packet = MicrophonePacketizer.sealPacket(
                key = config.key,
                payloadType = config.payloadType,
                counters = counters,
                body = body,
                samples = config.timestampStepPerPacket,
            )
            try {
                activeSocket.send(DatagramPacket(packet, packet.size, config.host, config.port))
                packetsSent.incrementAndGet()
                lastPacketSentNs = System.nanoTime()
                stats.onUdpSent(lastPacketSentNs)
                if (firstPacketLogged.compareAndSet(false, true)) {
                    Log.i(
                        TAG,
                        "microphone first packet bytes=${packet.size} body=${body.size} " +
                            "head=${packet.copyOf(minOf(packet.size, 16)).toHexString()} " +
                            "peer=${config.host.hostAddress}:${config.port}",
                    )
                }
            } catch (error: Exception) {
                stats.onUdpError()
                if (running.get()) throw error
            }
        }
    }

    private fun emitStats(nowNs: Long, ended: Boolean = false) {
        stats.emit(nowNs, ended, MicInputRouter.routedDeviceType())?.let(::writeMicrophoneDiagnostic)
    }

    override fun close() {
        running.stop {
            runCatching { recorder?.stop() }
            runCatching { socket?.close() }
        }
    }

    private fun attachHardwareEffectsIfNeeded(record: AudioRecord) {
        if (MicInputRouter.is4chMode()) return
        val sessionId = record.audioSessionId
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                hardwareAec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                hardwareNs = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        }
    }

    private fun releaseHardwareEffects() {
        val aecFx = hardwareAec
        hardwareAec = null
        runCatching { aecFx?.release() }

        val nsFx = hardwareNs
        hardwareNs = null
        runCatching { nsFx?.release() }
    }

    /**
     * [releaseRecordFocus] 为 false 时只释放本轮的录音器与编码器，保留 OEM 焦点请求：
     * 参照实现 a.g() 在每轮结束时调用，al2.close()（放弃焦点）只在工作线程结束时调用（t61.java:178-183）。
     */
    private fun release(releaseRecordFocus: Boolean = true) {
        releaseHardwareEffects()

        val currentRecorder = recorder
        recorder = null
        if (currentRecorder != null) {
            trackedRecorders.add(currentRecorder)
        }
        val toRelease = synchronized(trackedRecorders) {
            val copy = trackedRecorders.toList()
            trackedRecorders.clear()
            copy
        }
        for (rec in toRelease) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }

        val currentSocket = socket
        socket = null
        try {
            currentSocket?.close()
        } catch (_: Exception) {
            // Best effort.
        }

        val currentEncoder = opusEncoder
        opusEncoder = null
        try {
            currentEncoder?.close()
        } catch (_: Exception) {
            // Best effort.
        }

        val currentEldEncoder = eldEncoder
        eldEncoder = null
        try {
            currentEldEncoder?.close()
        } catch (_: Exception) {
            // 关闭失败也必须继续释放音频模式。
        }

        val currentAudioModeLease = audioModeLease
        audioModeLease = null
        try {
            currentAudioModeLease?.close()
        } catch (_: Exception) {
            // Best effort.
        }

        val currentAec = speexAec
        speexAec = null
        aecRefBuffer = null
        try {
            currentAec?.closeQuietly()
        } catch (_: Exception) {
            // Best effort.
        }
        if (releaseRecordFocus) {
            runCatching { MicInputRouter.onCaptureReleased(captureOwnerToken) }
            // 参照实现 t61.java:185-239：工作线程收尾（录音器已释放、焦点已放弃）写一行 stopped，
            // 进诊断事件环、诊断开关打开时再打 logcat
            writeMicrophoneDiagnostic("microphone worker stopped; recorders released before focus abandonment")
            // 必须在 OEM source=7 录音焦点真实放弃之后通知宿主恢复媒体焦点，避免挂断/松手瞬间与车机仲裁竞态。
            runCatching { onReleased() }
        } else {
            runCatching { MicInputRouter.resetAec(captureOwnerToken) }
        }
    }

    private companion object {
        const val TAG = MICROPHONE_TAG
        const val BYTES_PER_SAMPLE = 2
    }
}
