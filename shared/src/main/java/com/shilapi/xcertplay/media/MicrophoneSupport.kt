package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import com.carup.car.wireless.MicInputRouter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.pow

internal const val MICROPHONE_CAPTURE_RATE_HZ = 16_000

internal fun openMicrophoneRecorder(sampleRate: Int, requestedBufferBytes: Int): AudioRecord {
    val minBuffer = AudioRecord.getMinBufferSize(
        sampleRate,
        AndroidAudioFormat.CHANNEL_IN_MONO,
        AndroidAudioFormat.ENCODING_PCM_16BIT,
    )
    check(minBuffer > 0) { "microphone unavailable at $sampleRate Hz" }
    val recorder = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.MIC)
        .setAudioFormat(
            AndroidAudioFormat.Builder()
                .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AndroidAudioFormat.CHANNEL_IN_MONO)
                .build(),
        )
        .setBufferSizeInBytes(maxOf(minBuffer * 2, requestedBufferBytes))
        .build()
    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
        recorder.release()
        error("microphone recorder failed to initialize")
    }
    return recorder
}

object MicrophoneGain {
    const val MIN_PERCENT = 50
    const val MAX_PERCENT = 1000
    const val DEFAULT_PERCENT = 100

    /** Slider positions are spaced evenly in decibels: 1 dB per step, -6 dB (0.5x) to +20 dB (10x). */
    const val MIN_DB = -6
    const val MAX_DB = 20
    const val STEP_DB = 1
    const val STEP_COUNT = (MAX_DB - MIN_DB) / STEP_DB + 1

    fun sanitize(percent: Int): Int =
        percent.coerceIn(MIN_PERCENT, MAX_PERCENT)

    fun percentForStep(step: Int): Int {
        val db = MIN_DB + step.coerceIn(0, STEP_COUNT - 1) * STEP_DB
        return sanitize(Math.round(DEFAULT_PERCENT * 10.0.pow(db / 20.0)).toInt())
    }

    fun stepForPercent(percent: Int): Int {
        val db = 20.0 * log10(sanitize(percent).toDouble() / DEFAULT_PERCENT)
        return Math.round((db - MIN_DB) / STEP_DB).toInt().coerceIn(0, STEP_COUNT - 1)
    }

    internal fun applyPcm16InPlace(buffer: ByteArray, count: Int, percent: Int): Int {
        require(count in 0..buffer.size)
        val gain = sanitize(percent)
        var peak = 0
        var offset = 0
        while (offset + 1 < count) {
            val sample = (
                (buffer[offset].toInt() and 0xff) or
                    (buffer[offset + 1].toInt() shl 8)
                ).toShort().toInt()
            val amplified =
                (sample * gain / 100).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buffer[offset] = amplified.toByte()
            buffer[offset + 1] = (amplified ushr 8).toByte()
            peak = maxOf(peak, kotlin.math.abs(amplified))
            offset += 2
        }
        return peak
    }

    /** [0, count) 内 PCM16 样本的绝对值峰值（参照实现 cd2.java:142：对降混后的单声道帧取峰，喂给 yc2.t）。 */
    internal fun pcm16Peak(buffer: ByteArray, count: Int): Int {
        require(count in 0..buffer.size)
        var peak = 0
        var offset = 0
        while (offset + 1 < count) {
            val sample = (buffer[offset].toInt() and 0xff) or (buffer[offset + 1].toInt() shl 8)
            peak = maxOf(peak, kotlin.math.abs(sample.toShort().toInt()))
            offset += 2
        }
        return peak
    }

    internal fun peakPercent(peak: Int): Int =
        (peak.coerceIn(0, 32_768) * 100 / 32_768).coerceIn(0, 100)
}

/** Keeps communication mode active until every microphone recorder has closed. */
internal class AudioModeLeaseManager(
    private val readMode: () -> Int,
    private val writeMode: (Int) -> Unit,
    private val communicationMode: Int,
    private val strictModeVerify: Boolean = true,
) {
    private var users = 0
    private var previousMode = 0
    private var changedMode = false

    @Synchronized
    fun acquire(): Closeable {
        if (users == 0) {
            previousMode = readMode()
            changedMode = previousMode != communicationMode
            if (changedMode) writeMode(communicationMode)
            val actualMode = readMode()
            if (actualMode != communicationMode) {
                if (strictModeVerify) {
                    error("Android communication audio mode was not enabled")
                }
                changedMode = false
                runCatching {
                    android.util.Log.w(
                        "xcertplay-usb",
                        "communication audio mode request ignored by system (actual=$actualMode); continuing mic capture",
                    )
                }
            }
        }
        users++
        val closed = AtomicBoolean(false)
        return Closeable {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    @Synchronized
    private fun release() {
        check(users > 0)
        users--
        if (users == 0 && changedMode && readMode() == communicationMode) {
            writeMode(previousMode)
        }
    }
}

internal object MicrophoneAudioMode {
    private var leases: AudioModeLeaseManager? = null

    @Synchronized
    fun acquire(context: Context): Closeable {
        val manager = leases ?: run {
            val audioManager =
                context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            AudioModeLeaseManager(
                readMode = { audioManager.mode },
                writeMode = { audioManager.mode = it },
                communicationMode = AudioManager.MODE_IN_COMMUNICATION,
                strictModeVerify = false,
            ).also { leases = it }
        }
        return manager.acquire()
    }
}

/** Records the same stream used by CarPlay and reports the amplified peak every ~100 ms. */
class MicrophoneLevelMonitor(
    context: Context,
    private val gainPercent: () -> Int,
    private val onPeakPercent: (Int) -> Unit,
    private val onStopped: (Throwable?) -> Unit,
) : Closeable {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    private var thread: Thread? = null

    val isRunning: Boolean get() = running.get()

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            thread = Thread(::capture, "microphone-level-test").apply {
                isDaemon = true
                start()
            }
            true
        } catch (error: Exception) {
            running.set(false)
            onStopped(error)
            false
        }
    }

    private fun capture() {
        var failure: Throwable? = null
        var audioModeLease: Closeable? = null
        var activeRecorder: AudioRecord? = null
        try {
            MicInputRouter.init(appContext)
            // 参照实现 t61.java:748-800：等焦点 ≤5s，未授予就抛 microphone record focus not granted
            if (!MicInputRouter.acquireRecordFocusWithGate(5_000L)) {
                throw IllegalStateException("microphone record focus not granted")
            }
            audioModeLease = MicrophoneAudioMode.acquire(appContext)
            val frameBytes =
                MICROPHONE_CAPTURE_RATE_HZ * BYTES_PER_SAMPLE * REPORT_MILLIS / 1000
            activeRecorder = openMicrophoneRecorder(MICROPHONE_CAPTURE_RATE_HZ, frameBytes * 2)
            recorder = activeRecorder
            if (!running.get()) return
            activeRecorder.startRecording()
            val focusEpoch = MicInputRouter.recordFocusEpoch()
            val buffer = ByteArray(frameBytes)
            // 参照实现 t61.java:727 `while (d0.get() && f0.X.d())`：运行标志仍在且焦点仍持有才继续读。
            // 焦点被原车语音等抢走时线程自行结束、界面回到「开始测试」。
            while (shouldContinueLevelTest(running.get(), MicInputRouter.isRecordFocusCurrent(focusEpoch))) {
                val count =
                    activeRecorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (count < 0) error("microphone level read failed code=$count")
                if (count == 0) continue
                val peak =
                    MicrophoneGain.applyPcm16InPlace(buffer, count, gainPercent())
                onPeakPercent(MicrophoneGain.peakPercent(peak))
            }
        } catch (error: Exception) {
            if (running.get()) failure = error
        } finally {
            running.set(false)
            recorder = null
            try {
                activeRecorder?.stop()
            } catch (_: Exception) {
                // The recorder may already have been stopped by close().
            }
            try {
                activeRecorder?.release()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                audioModeLease?.close()
            } catch (_: Exception) {
                // Best effort.
            }
            runCatching { MicInputRouter.releaseRecordFocus() }
            onStopped(failure)
        }
    }

    override fun close() {
        running.set(false)
        // 参照实现 bd2.close() 的 `f0.X.b()`（c33.b）只把焦点状态标成「已收回」并唤醒等待者，不在这里放弃
        // AudioFocusRequest；放弃只发生一次，在线程收尾（al2.close()，幂等）。v2 的
        // MicInputRouter.releaseRecordFocus() 兼做了放弃焦点，且焦点是进程内单例：这里不调它——
        // 线程收尾还会再放一次，可能放掉两次之间别的麦克风线程刚拿到的焦点。
        try {
            recorder?.stop()
        } catch (_: Exception) {
            // Best effort; the worker releases the recorder.
        }
        thread?.let { worker ->
            try {
                worker.join(CLOSE_JOIN_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (worker.isAlive) worker.interrupt()
        }
    }

    private companion object {
        const val BYTES_PER_SAMPLE = 2
        const val REPORT_MILLIS = 100
        const val CLOSE_JOIN_MILLIS = 500L
    }
}

/** 参照实现 t61.java:727 `bd2.d0.get() && al2.X.d()`：电平测试线程在运行且焦点仍持有时才继续读。 */
internal fun shouldContinueLevelTest(running: Boolean, focusCurrent: Boolean): Boolean =
    running && focusCurrent

internal fun expandMonoPcm(input: ByteArray, channels: Int): ByteArray {
    require(channels > 0 && input.size % 2 == 0)
    if (channels == 1) return input
    return ByteArray(input.size * channels).also { output ->
        for (sample in 0 until input.size / 2) {
            for (channel in 0 until channels) {
                val outputOffset = (sample * channels + channel) * 2
                output[outputOffset] = input[sample * 2]
                output[outputOffset + 1] = input[sample * 2 + 1]
            }
        }
    }
}

/** Streaming mono PCM16 resampler used between fixed Android capture and negotiated output. */
internal class PcmMonoResampler(
    private val inputRate: Int,
    private val outputRate: Int,
) {
    private var inputSamples = 0L
    private var nextOutputPosition = 0L
    private var previousSample = 0
    private var pendingLowByte = -1

    init {
        require(inputRate > 0 && outputRate > 0)
    }

    fun convert(input: ByteArray, offset: Int, count: Int): ByteArray {
        require(offset >= 0 && count >= 0 && offset + count <= input.size)
        val output = ByteArrayOutputStream((count.toLong() * outputRate / inputRate + 4).toInt())
        var cursor = offset
        val end = offset + count
        if (pendingLowByte >= 0 && cursor < end) {
            writeSample(pendingLowByte or (input[cursor].toInt() shl 8), output)
            pendingLowByte = -1
            cursor++
        }
        while (cursor + 1 < end) {
            val sample =
                (input[cursor].toInt() and 0xff) or (input[cursor + 1].toInt() shl 8)
            writeSample(sample, output)
            cursor += 2
        }
        if (cursor < end) pendingLowByte = input[cursor].toInt() and 0xff
        return output.toByteArray()
    }

    private fun writeSample(rawSample: Int, output: ByteArrayOutputStream) {
        val sample = rawSample.toShort().toInt()
        val currentPosition = inputSamples * outputRate
        while (nextOutputPosition <= currentPosition) {
            val leftIndex = nextOutputPosition / outputRate
            val fraction = nextOutputPosition % outputRate
            val value = if (leftIndex == inputSamples || inputSamples == 0L) {
                sample
            } else {
                (
                    previousSample.toLong() * (outputRate - fraction) +
                        sample.toLong() * fraction
                ).div(outputRate).toInt()
            }
            output.write(value and 0xff)
            output.write((value ushr 8) and 0xff)
            nextOutputPosition += inputRate
        }
        previousSample = sample
        inputSamples++
    }
}
