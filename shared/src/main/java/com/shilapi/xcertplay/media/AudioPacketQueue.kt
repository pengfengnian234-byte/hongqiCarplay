package com.shilapi.xcertplay.media

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One RTP audio packet as the worker sees it (reference implementation `bl`): the stream epoch taken at enqueue time
 * and the enqueue instant on the [System.nanoTime] clock.
 *
 * [epoch] is compared against the queue's epoch at dequeue time, so a packet that slipped in while
 * the queue was being drained for a focus loss or a navigation-idle release is discarded instead of
 * being fed to the decoder.
 */
internal class AudioPacket(
    val rtp: ByteArray,
    val sample: Int,
    val epoch: Int,
    val queuedAtNs: Long,
)

/**
 * Packet queue bookkeeping for [AndroidMediaSink] (reference implementation `f20.java:115-120`, `el.java:1119`,
 * `y8.java:93`).
 *
 * - [submit] stamps the packet with the current epoch and the enqueue instant; a full queue evicts
 *   its oldest packet first (reported through the return value).
 * - [clearAndAdvance] bumps the epoch before draining, so a packet offered concurrently with the drain
 *   carrying the old epoch is dropped at dequeue time.
 * - [poll] records the queue wait of every dequeued packet, stale or not, and keeps the maximum in
 *   [maxQueueWaitMs]; stale packets are discarded and the next one is taken without waiting.
 *
 * The epoch is independent of the sink's fade generation: underrun rebuffering and remote forwarding
 * bump the fade generation without discarding queued audio.
 */
internal class AudioPacketQueue(
    capacity: Int = DEFAULT_CAPACITY,
    private val clockNs: () -> Long = System::nanoTime,
) {
    private val queue = LinkedBlockingQueue<AudioPacket>(capacity.coerceAtLeast(1))
    private val epoch = AtomicInteger(0)

    /** Largest queue wait observed since construction (reference implementation `el.H0`, never reset), in milliseconds. */
    @Volatile var maxQueueWaitMs: Long = 0L
        private set

    fun isEmpty(): Boolean = queue.isEmpty()

    /** Enqueues a packet; returns true when the queue was full and the oldest packet was evicted. */
    fun submit(rtp: ByteArray, sample: Int): Boolean {
        val packet = AudioPacket(rtp, sample, epoch.get(), clockNs())
        if (queue.offer(packet)) return false
        queue.poll()
        queue.offer(packet)
        return true
    }

    /** Waits up to [timeoutMillis] for a packet of the current epoch; returns null on timeout. */
    @Throws(InterruptedException::class)
    fun poll(timeoutMillis: Long): AudioPacket? {
        var first = true
        while (true) {
            val packet = if (first) queue.poll(timeoutMillis, TimeUnit.MILLISECONDS) else queue.poll()
            first = false
            if (packet == null) return null
            val waitMs = (clockNs() - packet.queuedAtNs) / NANOS_PER_MILLISECOND
            if (waitMs > maxQueueWaitMs) maxQueueWaitMs = waitMs
            if (packet.epoch == epoch.get()) return packet
        }
    }

    /** Drains every queued packet without touching the epoch (reference implementation `el.close()`). */
    fun clear() {
        queue.clear()
    }

    /** Bumps the epoch, then drains every queued packet. */
    fun clearAndAdvance() {
        epoch.incrementAndGet()
        queue.clear()
    }

    companion object {
        const val DEFAULT_CAPACITY = 64
        private const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}
