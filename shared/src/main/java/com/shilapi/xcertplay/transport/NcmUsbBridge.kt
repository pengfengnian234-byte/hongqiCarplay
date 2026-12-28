package com.shilapi.xcertplay.transport

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbConstants
import android.util.Log
import java.io.Closeable
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A blocking NCM data pipe that moves Ethernet frames as NTB16 blocks over bulk endpoints.
 *
 * The caller opens the USB connection while the CarPlay configuration is already active; this
 * bridge claims only the NCM control/data interfaces and owns the connection thereafter. All
 * calls may block and must run away from the Android main thread.
 */
class NcmUsbBridge internal constructor(
    private val connection: UsbDeviceConnection,
    private val outEndpoint: UsbEndpoint,
    private val inEndpoint: UsbEndpoint,
    private val statusEndpoint: UsbEndpoint?,
    private val claimedInterfaces: List<UsbInterface>,
    descriptorHostMac: ByteArray?,
) : Closeable {
    private val descriptorMac = descriptorHostMac?.copyOf()
    val hostMac: ByteArray? get() = descriptorMac?.copyOf()
    private val stateLock = Any()
    private val readLock = Any()
    private val writeLock = Any()
    private var closed = false
    private var failure: IphoneUsbException? = null
    private var sequence = 0
    private var loggedWriteTimeout = false
    private val frames = ArrayDeque<ByteArray>()
    private var queuedBytes = 0
    private var buffered = ByteArray(0)
    private var bufferedSize = 0
    private val readBuffer = ByteArray(READ_CHUNK_BYTES)
    private var readChunkLengthIndex = 0
    private val packetSize = inEndpoint.maxPacketSize.takeIf { it > 0 } ?: USB_PACKET_SIZE
    /** 参照实现 pi2.q0：上一块长度是 USB 包长整数倍时，下一字节可能是 ZLP 填充（0）或省略填充的 'N'。 */
    private var expectPad = false
    private val resyncTimes = ArrayDeque<Long>()
    private var resyncCount = 0
    private var pendingResyncReason: String? = null
    private var skippedBytes = 0
    private val statusRunning = AtomicBoolean(statusEndpoint != null)
    private val statusThread = statusEndpoint?.let { endpoint ->
        Thread({ drainStatus(endpoint) }, "ncm-status-in").apply {
            isDaemon = true
            start()
        }
    }

    /** Wraps one Ethernet frame in one NTB16 block and writes it to bulk OUT. */
    fun send(frame: ByteArray, timeoutMillis: Int) = synchronized(writeLock) {
        checkOpen()
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        val sequence = synchronized(stateLock) {
            checkOpenLocked()
            this.sequence.also { this.sequence = (this.sequence + 1) and 0xffff }
        }
        val block = Ntb16Codec.build(frame, sequence)
        // 参照实现 pi2.c()（pi2.java:147-187）：写请求只排队一次，最多等 200ms；超时后 cancel() 只等取消完成（250ms），
        // 不重发。position<=0（手机 NAK）→ 首次日志后立即返回，由上层下一帧重试。
        // 同步 bulkTransfer 返回时请求已经结束，没有「等取消」这一步，所以只发一次。
        checkOpen()
        val transferred = connection.bulkTransfer(
            outEndpoint,
            block,
            block.size,
            minOf(timeoutMillis, NCM_WRITE_WAIT_MILLIS),
        )
        if (transferred <= 0) {
            if (!loggedWriteTimeout) {
                loggedWriteTimeout = true
                Log.i(IphoneCarPlayConfiguration.TAG, "ncm bulk-out not ready; retaining bridge for retry")
            }
            return@synchronized
        }
        if (transferred != block.size) {
            throw IphoneUsbException.DeviceUnavailable(
                "NCM write transferred $transferred of ${block.size} bytes",
            )
        }
        if (loggedWriteTimeout) {
            loggedWriteTimeout = false
            Log.i(IphoneCarPlayConfiguration.TAG, "ncm bulk-out became ready")
        }
    }

    /**
     * Returns the next complete Ethernet frame, or null when [timeoutMillis] elapses without one.
     * USB reads may split or coalesce NTB blocks; this method reassembles whole blocks internally.
     */
    fun recv(timeoutMillis: Long): ByteArray? {
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        synchronized(readLock) {
            checkOpen()
            if (frames.isNotEmpty()) return pollFrame()

            val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLISECOND
            while (true) {
                drainFrames()
                if (frames.isNotEmpty()) return pollFrame()
                val remainingNanos = deadline - System.nanoTime()
                if (remainingNanos <= 0) return null
                val chunkLength =
                    readChunk((remainingNanos + NANOS_PER_MILLISECOND - 1) / NANOS_PER_MILLISECOND)
                        ?: continue
                appendBuffered(readBuffer, chunkLength)
            }
        }
    }

    override fun close() {
        statusRunning.set(false)
        synchronized(stateLock) {
            if (closed) return
            closed = true
        }
        // 参照实现 pi2.java:212-220：F0=false 之后先 interrupt() 再 join(270)
        statusThread?.let { thread ->
            thread.interrupt()
            try {
                thread.join(STATUS_THREAD_JOIN_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        for (usbInterface in claimedInterfaces.asReversed()) {
            try {
                connection.releaseInterface(usbInterface)
            } catch (_: RuntimeException) {
                // Best-effort release; the connection close below is authoritative.
            }
        }
        connection.close()
    }

    private fun drainStatus(endpoint: UsbEndpoint) {
        val buffer = ByteArray(endpoint.maxPacketSize.coerceAtLeast(64))
        var loggedFirst = false
        while (statusRunning.get()) {
            // 参照实现 ho0.java:470-488：单次 bulkTransfer 超时 20ms，空读后 sleep(500)；被中断或 RuntimeException → 退出
            val transferred = try {
                val count = connection.bulkTransfer(endpoint, buffer, buffer.size, STATUS_READ_TIMEOUT_MILLIS)
                if (count <= 0) Thread.sleep(STATUS_IDLE_SLEEP_MILLIS)
                count
            } catch (_: InterruptedException) {
                return
            } catch (_: RuntimeException) {
                return
            }
            if (transferred <= 0) continue
            if (!loggedFirst) {
                loggedFirst = true
                Log.i(
                    IphoneCarPlayConfiguration.TAG,
                    "ncm status notification bytes=$transferred data=${buffer.copyOf(transferred).hex(32)}",
                )
            }
        }
    }

    private fun ByteArray.hex(limit: Int): String =
        take(limit).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    /** 参照实现 pi2.f()：按 NTB16 逐块解析；畸形帧先按 pi2.m() 规则重同步，不再直接判会话失败。 */
    private fun drainFrames() {
        while (true) {
            if (expectPad && bufferedSize > 0) {
                expectPad = false
                val first = buffered[0].toInt() and 0xff
                if (first == 0) {
                    consumeBuffered(1)
                } else if (first != 'N'.code && !resync("Invalid NTB16 short-packet pad")) {
                    return
                }
            }
            if (bufferedSize < 12) return
            val blockLength = readU16(buffered, 8)
            if (readU32(buffered, 0) != Ntb16Codec.NTH16_SIG) {
                if (!resync("NCM read buffer does not begin with an NTB16 header")) return
                continue
            }
            if (blockLength < 28) {
                if (!resync("Invalid NTB16 block length $blockLength")) return
                continue
            }
            if (bufferedSize < blockLength) return
            for (frame in Ntb16Codec.parse(buffered, 0, blockLength)) enqueueFrame(frame)
            consumeBuffered(blockLength)
            expectPad = blockLength % packetSize == 0
            val reason = pendingResyncReason
            if (reason != null) {
                pendingResyncReason = null
                // 参照实现 pi2.java:335-341：前 5 次及之后每 50 次才打一条
                if (shouldLogNcmResync(resyncCount)) {
                    Log.i(
                        IphoneCarPlayConfiguration.TAG,
                        "NCM resynchronized after $reason; skipped=$skippedBytes resyncs=$resyncCount",
                    )
                }
            }
        }
    }

    private fun consumeBuffered(count: Int) {
        if (count <= 0) return
        val remaining = bufferedSize - count
        if (remaining > 0) buffered.copyInto(buffered, 0, count, bufferedSize)
        bufferedSize = remaining.coerceAtLeast(0)
    }

    /**
     * 参照实现 pi2.m(str)：10s 滑窗内重同步达到 16 次 → fail("$reason (repeated)")；
     * 扫描 1..size-12 找 NTH16 且 NDP 头合法（wNdpIndex(4)==12、wLength(8)>=28、wNdpLength(10)>=12 且 %4==0 且 +8<=wLength）；
     * 找到则丢弃到该偏移返回 true，否则丢弃到 max(0, size-11) 返回 false。
     */
    private fun resync(reason: String): Boolean {
        if (pendingResyncReason == null) {
            val now = System.nanoTime()
            while (resyncTimes.isNotEmpty() && now - resyncTimes.first() > RESYNC_WINDOW_NANOS) {
                resyncTimes.removeFirst()
            }
            if (resyncTimes.size >= MAX_RESYNCS_PER_WINDOW) {
                throw failSession("$reason (repeated)")
            }
            resyncTimes.addLast(now)
            resyncCount++
            pendingResyncReason = reason
            skippedBytes = 0
        }
        val found = findNtb16SignatureOffset(buffered, bufferedSize)
        val drop = if (found > 0) found else (bufferedSize - 11).coerceAtLeast(0)
        consumeBuffered(drop)
        skippedBytes += drop
        return found > 0
    }

    private fun appendBuffered(source: ByteArray, length: Int) {
        val required = bufferedSize + length
        if (required > buffered.size) {
            val capacity = maxOf(required, maxOf(READ_CHUNK_BYTES, buffered.size * 2))
            val grown = ByteArray(capacity)
            buffered.copyInto(grown, 0, 0, bufferedSize)
            buffered = grown
        }
        source.copyInto(buffered, bufferedSize, 0, length)
        bufferedSize += length
    }

    private fun enqueueFrame(frame: ByteArray) {
        if (frames.size >= MAX_QUEUED_FRAMES || queuedBytes + frame.size > MAX_QUEUED_BYTES) {
            throw failSession("NCM frame queue exceeded its bounds")
        }
        frames.addLast(frame)
        queuedBytes += frame.size
    }

    private fun pollFrame(): ByteArray {
        val frame = frames.removeFirst()
        queuedBytes -= frame.size
        return frame
    }

    private fun readChunk(timeoutMillis: Long): Int? {
        checkOpen()
        while (true) {
            val requestBytes = READ_BUFFER_SIZES[readChunkLengthIndex]
            val startedNanos = System.nanoTime()
            val transferred = try {
                connection.bulkTransfer(inEndpoint, readBuffer, requestBytes, timeoutMillis.toInt())
            } catch (error: RuntimeException) {
                if (readChunkLengthIndex < READ_BUFFER_SIZES.lastIndex) {
                    readChunkLengthIndex++
                    Log.w(
                        IphoneCarPlayConfiguration.TAG,
                        "NCM bulkTransfer threw at ${requestBytes}B; stepping down to ${READ_BUFFER_SIZES[readChunkLengthIndex]}B",
                    )
                    continue
                }
                throw failSession("NCM read failed", error)
            }
            if (transferred <= 0) {
                val elapsedNanos = System.nanoTime() - startedNanos
                // 同步 bulkTransfer 被主机控制器以负值立即拒绝（请求长度过大）时按参照实现 lm3 降档；
                // 普通超时（接近完整等待时间）仍按超时处理，继续轮询。
                if (transferred < 0 &&
                    elapsedNanos < timeoutMillis * 500_000L &&
                    readChunkLengthIndex < READ_BUFFER_SIZES.lastIndex
                ) {
                    readChunkLengthIndex++
                    Log.w(
                        IphoneCarPlayConfiguration.TAG,
                        "NCM bulkTransfer rejected at ${requestBytes}B (ret=$transferred, " +
                            "${elapsedNanos / 1_000_000L}ms); stepping down to ${READ_BUFFER_SIZES[readChunkLengthIndex]}B",
                    )
                    continue
                }
                return null
            }
            return transferred
        }
    }

    private fun failSession(message: String, cause: Throwable? = null): IphoneUsbException.DeviceUnavailable {
        val error = IphoneUsbException.DeviceUnavailable(message, cause)
        synchronized(stateLock) {
            if (failure == null) failure = error
        }
        return error
    }

    private fun checkOpen() {
        synchronized(stateLock) { checkOpenLocked() }
    }

    private fun checkOpenLocked() {
        failure?.let { throw it }
        if (closed) throw IphoneUsbException.DeviceUnavailable("NCM bridge is closed")
    }

    private fun readU16(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xff) or ((source[offset + 1].toInt() and 0xff) shl 8)

    private fun readU32(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xff) or
            ((source[offset + 1].toInt() and 0xff) shl 8) or
            ((source[offset + 2].toInt() and 0xff) shl 16) or
            ((source[offset + 3].toInt() and 0xff) shl 24)

    companion object {
        // 参照实现 pi2 读缓冲 32KB（lm3.o 首次 32KB，失败后 16K/8K/4K/2K）
        private val READ_BUFFER_SIZES = intArrayOf(32_768, 16_384, 8_192, 4_096, 2_048)
        private const val READ_CHUNK_BYTES = 32_768
        private const val RESYNC_WINDOW_NANOS = 10_000_000_000L
        private const val MAX_RESYNCS_PER_WINDOW = 16
        private const val USB_PACKET_SIZE = 512
        // 参照实现 ho0.java:472-474 / pi2.java:216：status 中断端点单次超时 20ms、空读后 sleep 500ms、close 时 join 270ms
        internal const val STATUS_READ_TIMEOUT_MILLIS = 20
        internal const val STATUS_IDLE_SLEEP_MILLIS = 500L
        internal const val STATUS_THREAD_JOIN_MILLIS = 270L
        // 参照实现 pi2.java:158 / pi2（字节码 572）：写请求最多等 200ms（0xc8），超时后 cancel() 只等取消完成，不重发
        internal const val NCM_WRITE_WAIT_MILLIS = 200
        private const val MAX_QUEUED_FRAMES = 256
        private const val MAX_QUEUED_BYTES = 1 shl 20
        private const val NANOS_PER_MILLISECOND = 1_000_000L
        private const val TRANSIENT_RETRY_COUNT = 5
        private const val TRANSIENT_RETRY_DELAY_MILLIS = 100L

        /** 参照实现 pi2.m() 扫描条件：NTH16 签名 + wNdpIndex=12 + wLength>=28 + wNdpLength>=12/%4/+8<=wLength。 */
        internal fun findNtb16SignatureOffset(buffer: ByteArray, size: Int): Int {
            val limit = minOf(size, buffer.size) - 12
            var offset = 0
            while (offset <= limit) {
                val sig = (buffer[offset].toInt() and 0xff) or
                    ((buffer[offset + 1].toInt() and 0xff) shl 8) or
                    ((buffer[offset + 2].toInt() and 0xff) shl 16) or
                    ((buffer[offset + 3].toInt() and 0xff) shl 24)
                if (sig == Ntb16Codec.NTH16_SIG) {
                    val ndpIndex = (buffer[offset + 4].toInt() and 0xff) or
                        ((buffer[offset + 5].toInt() and 0xff) shl 8)
                    val blockLength = (buffer[offset + 8].toInt() and 0xff) or
                        ((buffer[offset + 9].toInt() and 0xff) shl 8)
                    val ndpLength = (buffer[offset + 10].toInt() and 0xff) or
                        ((buffer[offset + 11].toInt() and 0xff) shl 8)
                    if (ndpIndex == 12 && blockLength >= 28 && ndpLength >= 12 &&
                        ndpLength % 4 == 0 && ndpLength + 8 <= blockLength
                    ) {
                        return offset
                    }
                }
                offset++
            }
            return -1
        }

        private fun claimInterfaceWithRetry(
            connection: UsbDeviceConnection,
            usbInterface: UsbInterface,
            attempts: Int = TRANSIENT_RETRY_COUNT,
            delayMillis: Long = TRANSIENT_RETRY_DELAY_MILLIS,
        ): Boolean {
            repeat(attempts) { attempt ->
                if (connection.claimInterface(usbInterface, true)) return true
                if (attempt + 1 < attempts) {
                    try {
                        Thread.sleep(delayMillis)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
            }
            return false
        }

        private fun setInterfaceWithRetry(connection: UsbDeviceConnection, usbInterface: UsbInterface): Boolean {
            repeat(TRANSIENT_RETRY_COUNT) { attempt ->
                if (connection.setInterface(usbInterface)) return true
                if (attempt + 1 < TRANSIENT_RETRY_COUNT) {
                    try {
                        Thread.sleep(TRANSIENT_RETRY_DELAY_MILLIS)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
            }
            return false
        }

        /** Claims and activates the NCM control/data interfaces; owns the connection on success. */
        fun open(connection: UsbDeviceConnection, function: NcmFunctionDiscovery.NcmFunction): NcmUsbBridge {
            val claimed = ArrayList<UsbInterface>(2)
            try {
                val descriptorHostMac = readNcmHostMac(connection, function.control.id)
                Log.i(
                    IphoneCarPlayConfiguration.TAG,
                    "ncm descriptor hostMac=${descriptorHostMac?.macString() ?: "unavailable"}",
                )
                // Apple's Ethernet function exposes control and data as alternate settings of the
                // same interface id, so it must be claimed once and switched with setInterface.
                val sameInterface = function.control.id == function.data.id
                val first = if (sameInterface) function.data else function.control
                val firstClaimed = claimInterfaceWithRetry(connection, first)
                Log.i(
                    IphoneCarPlayConfiguration.TAG,
                    "claim iface=${first.id}/${first.alternateSetting} class=${first.interfaceClass}" +
                        " subclass=${first.interfaceSubclass} proto=${first.interfaceProtocol} ok=$firstClaimed",
                )
                if (!firstClaimed) {
                    throw IphoneUsbException.DeviceUnavailable(
                        "Android could not claim the NCM interface ${first.id}",
                    )
                }
                claimed.add(first)
                if (!sameInterface) {
                    val dataClaimed = claimInterfaceWithRetry(connection, function.data)
                    Log.i(
                        IphoneCarPlayConfiguration.TAG,
                        "claim iface=${function.data.id}/${function.data.alternateSetting}" +
                            " class=${function.data.interfaceClass} ok=$dataClaimed",
                    )
                    if (!dataClaimed) {
                        throw IphoneUsbException.DeviceUnavailable(
                            "Android could not claim the NCM data interface ${function.data.id}",
                        )
                    }
                    claimed.add(function.data)
                }
                val altSelected = setInterfaceWithRetry(connection, function.data)
                Log.i(
                    IphoneCarPlayConfiguration.TAG,
                    "setInterface iface=${function.data.id}/${function.data.alternateSetting} ok=$altSelected",
                )
                if (!altSelected) {
                    throw IphoneUsbException.DeviceUnavailable(
                        "Android could not select the NCM data alternate setting",
                    )
                }
                Log.i(
                    IphoneCarPlayConfiguration.TAG,
                    "ncm status endpoint=${function.statusIn?.address?.let { "0x${it.toString(16)}" } ?: "none"}",
                )
                return NcmUsbBridge(
                    connection,
                    function.bulkOut,
                    function.bulkIn,
                    function.statusIn,
                    claimed,
                    descriptorHostMac,
                )
            } catch (error: Throwable) {
                for (usbInterface in claimed.asReversed()) {
                    try {
                        connection.releaseInterface(usbInterface)
                    } catch (_: RuntimeException) {
                        // The connection close below is authoritative.
                    }
                }
                connection.close()
                if (error is IphoneUsbException) throw error
                throw IphoneUsbException.DeviceUnavailable("Android NCM open failed", error)
            }
        }

        private fun readNcmHostMac(connection: UsbDeviceConnection, controlInterfaceId: Int): ByteArray? {
            val index = ethernetMacStringIndex(connection.rawDescriptors, controlInterfaceId) ?: return null
            val buffer = ByteArray(256)
            val length = connection.controlTransfer(
                UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_STANDARD,
                USB_REQUEST_GET_DESCRIPTOR,
                (USB_STRING_DESCRIPTOR_TYPE shl 8) or index,
                USB_ENGLISH_US,
                buffer,
                buffer.size,
                USB_CONTROL_TIMEOUT_MILLIS,
            )
            if (length < 4 || (buffer[1].toInt() and 0xff) != USB_STRING_DESCRIPTOR_TYPE) return null
            val descriptorLength = (buffer[0].toInt() and 0xff).coerceAtMost(length)
            if (descriptorLength < 4) return null
            val value = buffer.copyOfRange(2, descriptorLength).toString(Charsets.UTF_16LE)
            val hex = value.filter { it.digitToIntOrNull(16) != null }
            if (hex.length != 12) return null
            return ByteArray(6) { offset -> hex.substring(offset * 2, offset * 2 + 2).toInt(16).toByte() }
        }

        private fun ethernetMacStringIndex(raw: ByteArray, controlInterfaceId: Int): Int? {
            var offset = 0
            var currentInterface = -1
            while (offset + 2 <= raw.size) {
                val length = raw[offset].toInt() and 0xff
                val type = raw[offset + 1].toInt() and 0xff
                if (length < 2 || offset + length > raw.size) return null
                if (type == USB_INTERFACE_DESCRIPTOR_TYPE && length >= 9) {
                    currentInterface = raw[offset + 2].toInt() and 0xff
                } else if (
                    type == CDC_FUNCTIONAL_DESCRIPTOR_TYPE &&
                    length >= 4 &&
                    currentInterface == controlInterfaceId &&
                    (raw[offset + 2].toInt() and 0xff) == CDC_ETHERNET_SUBTYPE
                ) {
                    return (raw[offset + 3].toInt() and 0xff).takeIf { it != 0 }
                }
                offset += length
            }
            return null
        }

        private fun ByteArray.macString(): String =
            joinToString(":") { byte -> "%02x".format(byte.toInt() and 0xff) }

        private const val USB_INTERFACE_DESCRIPTOR_TYPE = 0x04
        private const val USB_REQUEST_GET_DESCRIPTOR = 0x06
        private const val USB_STRING_DESCRIPTOR_TYPE = 0x03
        private const val CDC_FUNCTIONAL_DESCRIPTOR_TYPE = 0x24
        private const val CDC_ETHERNET_SUBTYPE = 0x0f
        private const val USB_ENGLISH_US = 0x0409
        private const val USB_CONTROL_TIMEOUT_MILLIS = 1_000
    }
}

/** 参照实现 pi2.java:336：重同步成功日志只在前 5 次（i7 <= 5）及之后每 50 次（i7 % 50 == 0）打一条。 */
internal fun shouldLogNcmResync(resyncCount: Int): Boolean =
    resyncCount <= 5 || resyncCount % 50 == 0
