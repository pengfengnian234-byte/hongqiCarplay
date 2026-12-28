package com.shilapi.xcertplay.airplay

import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bounded single-writer queue and write-timeout watchdog for AirPlay event socket commands.
 * Matches reference implementation `wq.java` (queue capacity 64, max write timeout 2000 ms).
 */
internal class AirPlayEventWriteQueue(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val onBeforeInterrupt: (String) -> Unit = {},
    private val onFailure: (String) -> Unit,
) : Closeable {

    private data class WriteJob(
        val label: String,
        val timeoutMs: Long,
        val action: () -> Unit,
        val coalesceKey: Any?,
        val enqueuedAtNanos: Long = System.nanoTime(),
    )

    private val queue = ArrayBlockingQueue<WriteJob>(capacity)
    private val closed = AtomicBoolean(false)
    private val worker = Thread(::runLoop, "airplay-event-write").apply {
        isDaemon = true
        start()
    }

    fun offer(
        label: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        coalesceKey: Any? = null,
        action: () -> Unit,
    ): Boolean {
        if (closed.get()) return false
        val bounded = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
        val job = WriteJob(label, bounded, action, coalesceKey)
        if (coalesceKey != null) {
            val tail = queue.toArray().lastOrNull() as? WriteJob
            if (tail?.coalesceKey == coalesceKey) {
                queue.remove(tail)
            }
        }
        if (queue.offer(job)) return true
        fail("event queue overflow label=$label")
        return false
    }

    fun scheduleWatchdog(
        label: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        onTimeout: (() -> Unit)? = null,
    ): ScheduledFuture<*>? {
        if (closed.get()) return null
        val bounded = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
        return try {
            WATCHDOG.schedule(
                {
                    if (!closed.get()) {
                        onTimeout?.invoke()
                        fail("event write timeout label=$label")
                    }
                },
                bounded,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun runLoop() {
        while (!closed.get()) {
            val job = try {
                queue.take()
            } catch (_: InterruptedException) {
                if (closed.get()) break
                continue
            }
            if (closed.get()) break
            val ageMs = ((System.nanoTime() - job.enqueuedAtNanos) / 1_000_000L).coerceAtLeast(0L)
            if (ageMs >= job.timeoutMs) {
                fail("event queue deadline label=${job.label} ageMs=$ageMs")
                break
            }
            val remainingTimeoutMs = (job.timeoutMs - ageMs).coerceAtLeast(1L)
            val timeoutFuture = scheduleWatchdog(job.label, remainingTimeoutMs) {
                worker.interrupt()
            }
            try {
                job.action()
            } catch (_: InterruptedException) {
                if (closed.get()) break
            } catch (t: Throwable) {
                fail("event write failed label=${job.label} error=${t.javaClass.simpleName}")
            } finally {
                timeoutFuture?.cancel(false)
            }
        }
    }

    private fun fail(reason: String) {
        if (!closed.compareAndSet(false, true)) return
        queue.clear()
        runCatching { onBeforeInterrupt(reason) }
        worker.interrupt()
        onFailure(reason)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        queue.clear()
        worker.interrupt()
    }

    companion object {
        const val DEFAULT_CAPACITY = 64
        const val DEFAULT_TIMEOUT_MS = 2_000L
        const val MAX_TIMEOUT_MS = 2_000L

        private val WATCHDOG = ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "airplay-event-watchdog").apply { isDaemon = true }
        }.apply {
            removeOnCancelPolicy = true
        }
    }
}
