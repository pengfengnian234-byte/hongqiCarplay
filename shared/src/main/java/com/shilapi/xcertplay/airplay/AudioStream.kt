package com.shilapi.xcertplay.airplay

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class AudioCodecKind { AAC_LC, AAC_ELD, OPUS, LPCM }

data class AudioFormat(
    val codec: AudioCodecKind,
    val sampleRate: Int,
    val channels: Int,
    val payloadType: Int,
    val audioType: String = "media",
    val framesPerPacket: Int? = null,
)

/**
 * Binds the RTP data and RTCP control UDP ports for one CarPlay audio stream.
 *
 * Wire layout follows LIVI `livi_audio_stream`: one RTP packet per datagram, a 12-byte header,
 * ciphertext, a 16-byte tag, then an 8-byte little-endian nonce. The header's last eight bytes
 * (timestamp + SSRC) are the AEAD associated data.
 */
class AudioStream(
    private val key: ByteArray,
    private val streamType: Int = -1,
) : Closeable {
    interface Listener {
        fun onStarted(firstSample: Int) {}
        fun onRtp(rtp: ByteArray, sample: Int) {}
        fun onError(cause: Exception) {}
        fun onPacket(
            wire: ByteArray,
            rtp: ByteArray?,
            sample: Int?,
            error: Throwable?,
        ) {}
    }

    private val closed = AtomicBoolean(false)
    private val receivedPackets = AtomicInteger()
    private val decryptedPackets = AtomicInteger()
    private val authenticationFailures = AtomicInteger()
    private var dataSocket: DatagramSocket? = null
    private var controlSocket: DatagramSocket? = null
    private var dataThread: Thread? = null
    private var controlThread: Thread? = null
    private var started = false

    fun listen(listener: Listener): Pair<Int, Int> {
        val data = bindAnyPort(isData = true)
        val control = bindAnyPort(isData = false)
        dataSocket = data
        controlSocket = control
        val dThread = Thread({ runData(data, listener) }, "airplay-audio-rx").apply {
            isDaemon = true
        }
        val cThread = Thread({ runControl(control) }, "airplay-rtcp-rx").apply {
            isDaemon = true
        }
        dataThread = dThread
        controlThread = cThread
        dThread.start()
        cThread.start()
        return data.localPort to control.localPort
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        dataSocket?.close()
        controlSocket?.close()
        dataThread?.interrupt()
        controlThread?.interrupt()
    }

    private fun runData(socket: DatagramSocket, listener: Listener) {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Throwable) {
            // Pure-JVM unit tests stub/throw on android.os.Process.
        }
        val buffer = ByteArray(DATAGRAM_BYTES)
        var consecutiveAuthFailures = 0
        var consecutiveFailureLogBudget = CONSECUTIVE_FAILURE_LOG_BUDGET
        val downstreamFailures = DownstreamDeliveryTolerance()
        try {
            while (!closed.get()) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (error: Exception) {
                    if (closed.get()) return
                    throw error
                }
                val wire = packet.data.copyOf(packet.length)
                val packetNumber = receivedPackets.incrementAndGet()
                if (wire.size < RTP_HEADER_LEN + TAIL_LEN) {
                    if (packetNumber == 1) {
                        runCatching {
                            android.util.Log.w(
                                TAG,
                                "audio stream type=$streamType short packet bytes=${wire.size}",
                            )
                        }
                    }
                    listener.onPacket(
                        wire,
                        null,
                        null,
                        IOException("audio packet shorter than RTP header plus tail"),
                    )
                    continue
                }

                val aad = wire.copyOfRange(4, RTP_HEADER_LEN)
                val sealedEnd = wire.size - NONCE_LEN
                val sealed = wire.copyOfRange(RTP_HEADER_LEN, sealedEnd)
                val shortNonce = wire.copyOfRange(sealedEnd, wire.size)
                val nonce = ByteArray(12).also { shortNonce.copyInto(it, 4) }
                val sample = readU32Be(wire, 4)

                val payload = try {
                    AirPlayCrypto.chachaOpen(key, nonce, sealed, aad)
                } catch (error: Exception) {
                    val failureNumber = authenticationFailures.incrementAndGet()
                    consecutiveAuthFailures++
                    if (failureNumber == 1) {
                        runCatching {
                            android.util.Log.w(
                                TAG,
                                "audio stream type=$streamType first decrypt failure " +
                                    "wire=${wire.toHexString()}",
                                error,
                            )
                        }
                    }
                    listener.onPacket(wire, null, sample, error)
                    // 参照实现 oc.java:923-1324 无限容忍：解密失败的包丢弃即可，绝不能因此 abort
                    // 整个会话。无线弱信号下连续几个损坏包就断开 CarPlay 是 v2 独有的回归；
                    // 密钥错误会在首包就暴露，不需要靠连续失败计数来发现。
                    if (consecutiveAuthFailures == 1 || consecutiveFailureLogBudget > 0) {
                        if (consecutiveAuthFailures > 1) consecutiveFailureLogBudget--
                        runCatching {
                            android.util.Log.w(
                                TAG,
                                "audio stream type=$streamType auth failure streak=$consecutiveAuthFailures total=${authenticationFailures.get()}",
                                error,
                            )
                        }
                    }
                    continue
                }
                consecutiveAuthFailures = 0
                val rtp = wire.copyOf(RTP_HEADER_LEN) + payload
                val decryptedNumber = decryptedPackets.incrementAndGet()
                if (decryptedNumber <= FIRST_PACKET_LOG_COUNT) {
                    runCatching {
                        android.util.Log.i(
                            TAG,
                            "audio stream type=$streamType packet=$decryptedNumber sample=$sample " +
                                "wireBytes=${wire.size} payloadBytes=${payload.size} " +
                                "payloadHead=${payload.copyOf(minOf(payload.size, 16)).toHexString()}",
                        )
                    }
                } else if (decryptedNumber % PACKET_LOG_INTERVAL == 0) {
                    runCatching {
                        android.util.Log.i(
                            TAG,
                            "audio stream type=$streamType decrypted=$decryptedNumber " +
                                "authFailures=${authenticationFailures.get()}",
                        )
                    }
                }
                // 参照实现 oc（字节码 3860-4035）：投递段的异常按连续失败计数，不足 8 次就带过这一包继续收，
                // 成功投递一包即清零（此前 v2 一次异常就停流）。
                try {
                    listener.onPacket(wire, rtp, sample, null)
                    if (!started) {
                        // 参照实现 `f20.d(sample); k0 = true`：onStarted 调用成功后才置已启动标志
                        listener.onStarted(sample)
                        started = true
                    }
                    listener.onRtp(rtp, sample)
                    downstreamFailures.onSuccess()
                } catch (error: Exception) {
                    if (downstreamFailures.onFailure()) throw error
                    if (downstreamFailures.isFirstFailure) {
                        runCatching {
                            android.util.Log.w(
                                TAG,
                                "audio stream type=$streamType downstream delivery failure=" +
                                    "${downstreamFailures.consecutiveFailures}/8; retrying",
                                error,
                            )
                        }
                    }
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) {
                close()
                runCatching {
                    android.util.Log.e(
                        TAG,
                        "audio rx thread died type=$streamType received=${receivedPackets.get()} " +
                            "decrypted=${decryptedPackets.get()} authFailures=${authenticationFailures.get()}",
                        error,
                    )
                }
                runCatching { listener.onError(error) }
            }
        }
    }

    private fun runControl(socket: DatagramSocket) {
        val buffer = ByteArray(DATAGRAM_BYTES)
        while (!closed.get()) {
            try {
                socket.receive(DatagramPacket(buffer, buffer.size))
            } catch (_: Exception) {
                if (closed.get()) return
            }
        }
    }

    private fun bindAnyPort(isData: Boolean): DatagramSocket {
        val socket = DatagramSocket(null)
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("::"), 0))
        if (isData) {
            val original = runCatching { socket.receiveBufferSize }.getOrDefault(0)
            if (original < UDP_RECV_BUFFER_BYTES) {
                runCatching { socket.receiveBufferSize = UDP_RECV_BUFFER_BYTES }
            }
            val actual = runCatching { socket.receiveBufferSize }.getOrDefault(0)
            runCatching {
                android.util.Log.i(
                    TAG,
                    "audio UDP receive buffer type=$streamType original=$original " +
                        "requested=$UDP_RECV_BUFFER_BYTES actual=$actual",
                )
            }
        }
        return socket
    }

    private fun readU32Be(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xff) shl 24) or
            ((source[offset + 1].toInt() and 0xff) shl 16) or
            ((source[offset + 2].toInt() and 0xff) shl 8) or
            (source[offset + 3].toInt() and 0xff)

    private companion object {
        const val TAG = "xcertplay-usb"
        const val DATAGRAM_BYTES = 4_096
        const val RTP_HEADER_LEN = 12
        const val TAG_LEN = 16
        const val NONCE_LEN = 8
        const val TAIL_LEN = TAG_LEN + NONCE_LEN
        const val FIRST_PACKET_LOG_COUNT = 3
        const val PACKET_LOG_INTERVAL = 100
        /** 连续解密失败只在首次和随后几次记日志，避免弱信号下刷屏；永不 abort 会话。 */
        const val CONSECUTIVE_FAILURE_LOG_BUDGET = 4
        const val UDP_RECV_BUFFER_BYTES = 524_288
    }
}

/** Maps the phone's negotiated audioFormat bits to a decode/render format. */
object AudioStreamCodec {
    /** Opus input uses the selected rate, and its RTP timestamp clock follows the same rate. */
    fun opusCaptureRate(bits: Long): Int = when {
        bits and 0x40000000L != 0L -> 48_000
        bits and 0x20000000L != 0L -> 24_000
        bits and 0x10000000L != 0L -> 16_000
        else -> 48_000
    }

    fun fromFormatBits(bits: Long, payloadType: Int, audioType: String = "media"): AudioFormat {
        val isAacLc = (bits and (AAC_LC_44K_STEREO or AAC_LC_48K_STEREO)) != 0L
        val isOpus = (bits and (0x10000000L or 0x20000000L or 0x40000000L)) != 0L
        val pcm = PCM_FORMAT[bits]
        return when {
            isOpus -> AudioFormat(AudioCodecKind.OPUS, 48_000, 1, payloadType, audioType)
            isAacLc -> AudioFormat(
                AudioCodecKind.AAC_LC,
                if ((bits and AAC_LC_48K_STEREO) != 0L) 48_000 else 44_100,
                2,
                payloadType,
                audioType,
            )
            pcm != null -> AudioFormat(AudioCodecKind.LPCM, pcm.first, pcm.second, payloadType, audioType)
            else -> AudioFormat(AudioCodecKind.LPCM, 44_100, 2, payloadType, audioType)
        }
    }

    private const val AAC_LC_44K_STEREO = 0x400000L
    private const val AAC_LC_48K_STEREO = 0x800000L

    private val PCM_FORMAT = mapOf(
        0x4L to (8_000 to 1),
        0x8L to (8_000 to 2),
        0x10L to (16_000 to 1),
        0x20L to (16_000 to 2),
        0x40L to (24_000 to 1),
        0x80L to (24_000 to 2),
        0x100L to (32_000 to 1),
        0x200L to (32_000 to 2),
        0x400L to (44_100 to 1),
        0x800L to (44_100 to 2),
        0x4000L to (48_000 to 1),
        0x8000L to (48_000 to 2),
    )
}

/**
 * 参照实现 `oc（字节码 3998-4035）`：下游投递（onPacket / onStarted / onRtp）抛异常时按连续失败计数，
 * 不足 8 次就带过这一包继续收，成功投递一包即清零；满 8 次才让接收线程走死亡分支。
 */
internal class DownstreamDeliveryTolerance(
    private val limit: Int = MERCHANT_DOWNSTREAM_DELIVERY_FAILURE_LIMIT,
) {
    var consecutiveFailures: Int = 0
        private set

    /** @return true = 已到上限，调用方应把这次异常当作致命错误抛出。 */
    fun onFailure(): Boolean {
        consecutiveFailures++
        return consecutiveFailures >= limit
    }

    fun onSuccess() {
        consecutiveFailures = 0
    }

    /** 参照实现只在第 1 次失败时打一行 `downstream delivery failure=1/8; retrying`。 */
    val isFirstFailure: Boolean get() = consecutiveFailures == 1

    companion object {
        const val MERCHANT_DOWNSTREAM_DELIVERY_FAILURE_LIMIT = 8
    }
}
