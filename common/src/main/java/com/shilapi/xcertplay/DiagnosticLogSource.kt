package com.shilapi.xcertplay

import android.content.Context
import java.io.File

/**
 * Merged, masked tail of the two log files shown by the in-app viewer: the session log
 * (`logs/xcertplay.log`, always written) and the logcat capture (`logs/logcat.txt`, only while
 * the diagnostic logging switch is on). Both use `HH:mm:ss` timestamps so the merged view is
 * sorted by time; lines without a timestamp keep their relative order at the end of each batch.
 */
internal object DiagnosticLogSource {
    const val MAX_LINES = 300
    const val MAX_LINE_CHARS = 400

    fun sessionLogFile(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(File(base, "logs"), "xcertplay.log")
    }

    fun logcatFile(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(File(base, "logs"), "logcat.txt")
    }

    /** Reads the last [maxLines] lines of each file, merges by timestamp, scrubs and caps. */
    fun load(context: Context, maxLines: Int = MAX_LINES): List<String> {
        val session = readTail(sessionLogFile(context), maxLines)
        val logcat = readTail(logcatFile(context), maxLines)
        val merged = merge(session, logcat)
        return DiagnosticLogScrubber.scrubAll(merged.takeLast(maxLines))
    }

    /** Raw (unmasked) tail used by the copy button; masking is applied by the caller. */
    fun loadRaw(context: Context, maxLines: Int): List<String> =
        merge(
            readTail(sessionLogFile(context), maxLines),
            readTail(logcatFile(context), maxLines),
        ).takeLast(maxLines)

    internal fun merge(session: List<String>, logcat: List<String>): List<String> {
        if (session.isEmpty()) return logcat
        if (logcat.isEmpty()) return session
        // Interleave by timestamp: both sources are already chronological within themselves.
        val indexed = ArrayList<Pair<Long, String>>(session.size + logcat.size)
        session.forEach { indexed.add(parseTime(it) to it) }
        logcat.forEach { indexed.add(parseTime(it) to it) }
        // Stable sort keeps same-second lines in source order (session first, then logcat).
        return indexed.sortedBy { it.first }.map { it.second }
    }

    /** `HH:mm:ss(.SSS)` prefix -> epoch-of-day millis; `-1` when absent (sorts first, keeps order). */
    internal fun parseTime(line: String): Long {
        val s = line.trimStart()
        // logcat threadtime lines begin with "MM-DD HH:mm:ss.mmm"; skip the date.
        val body = if (s.length >= 6 && s[2] == '-' && s[5] == ' ') s.substring(6) else s
        if (body.length < 8) return -1
        val h = body.substring(0, 2).toIntOrNull() ?: return -1
        if (body[2] != ':') return -1
        val m = body.substring(3, 5).toIntOrNull() ?: return -1
        if (body[5] != ':') return -1
        val sec = body.substring(6, 8).toIntOrNull() ?: return -1
        var millis = 0L
        if (body.length >= 12 && body[8] == '.') {
            millis = (body.substring(9, 12).toIntOrNull() ?: 0).toLong()
        }
        return ((h * 60L + m) * 60L + sec) * 1000L + millis
    }

    /** Test seam: same tail logic without needing a Context. */
    internal fun readTailForTest(file: File, maxLines: Int): List<String> = readTail(file, maxLines)

    private fun readTail(file: File, maxLines: Int): List<String> {
        if (!file.isFile || maxLines <= 0) return emptyList()
        return try {
            // xcertplay.log 可达 30MB，500ms 轮询不能用 useLines 全文件扫描；
            // 改为 RandomAccessFile 尾窗（窗口不足 maxLines 行时倍增，上限 8MB）。
            var window = 256L * 1024L
            val cap = 8L * 1024L * 1024L
            while (true) {
                val result = readTailWindow(file, window, maxLines) ?: return emptyList()
                if (result.complete) return result.lines
                if (window >= cap || window >= file.length()) return result.lines
                window *= 4
            }
            @Suppress("UNREACHABLE_CODE")
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private class TailResult(val lines: List<String>, val complete: Boolean)

    /** Trailing lines within the last [window] bytes. [TailResult.complete] is false when the window
     *  was clipped at the head and still holds fewer than [maxLines] lines (caller widens it). */
    private fun readTailWindow(file: File, window: Long, maxLines: Int): TailResult? {
        java.io.RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            if (length <= 0L) return TailResult(emptyList(), true)
            val start = (length - window).coerceAtLeast(0L)
            raf.seek(start)
            val bytes = ByteArray((length - start).toInt())
            raf.readFully(bytes)
            var text = String(bytes, Charsets.UTF_8)
            if (start > 0L) {
                // The first line is likely partial; drop everything up to and including the first newline.
                val nl = text.indexOf('\n')
                text = if (nl >= 0) text.substring(nl + 1) else ""
            }
            val parts = text.split('\n')
            // A trailing newline yields a final empty element; it is not a line.
            val lineCount = if (parts.isNotEmpty() && parts.last().isEmpty()) parts.size - 1 else parts.size
            val ring = ArrayDeque<String>(maxLines)
            for (i in 0 until lineCount) {
                val raw = parts[i]
                val line = if (raw.length > MAX_LINE_CHARS) raw.take(MAX_LINE_CHARS) + "…" else raw
                if (ring.size == maxLines) ring.removeFirst()
                ring.addLast(line)
            }
            val clipped = start > 0L
            return TailResult(ring.toList(), complete = !clipped || lineCount >= maxLines)
        }
    }
}
