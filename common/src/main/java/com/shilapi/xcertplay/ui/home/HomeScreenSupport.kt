package com.shilapi.xcertplay.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.shilapi.xcertplay.ScreenLogLine
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LogLevel
import com.shilapi.xcertplay.ui.components.LogLine
import com.shilapi.xcertplay.ui.theme.Radius
import com.shilapi.xcertplay.ui.theme.Space
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 原 HomeScreen.kt 中
 * 仍被 CarPlayHostActivity 引用的顶层符号迁到本文件。
 */

/** Every icon the home screen can show, for [com.shilapi.xcertplay.ui.components.IconVectors.preload]. */
val HOME_SCREEN_ICONS = intArrayOf(
    R.drawable.ic_ms_airplay,
    R.drawable.ic_ms_arrow_back,
    R.drawable.ic_ms_arrow_forward,
    R.drawable.ic_ms_bluetooth,
    R.drawable.ic_ms_cancel_fill,
    R.drawable.ic_ms_cell_tower,
    R.drawable.ic_ms_check,
    R.drawable.ic_ms_check_circle_fill,
    R.drawable.ic_ms_close,
    R.drawable.ic_ms_error_fill,
    R.drawable.ic_ms_expand_more,
    R.drawable.ic_ms_fiber_manual_record,
    R.drawable.ic_ms_hourglass_empty,
    R.drawable.ic_ms_key,
    R.drawable.ic_ms_lan,
    R.drawable.ic_ms_layers,
    R.drawable.ic_ms_link,
    R.drawable.ic_ms_lock,
    R.drawable.ic_ms_play_circle,
    R.drawable.ic_ms_receipt_long,
    R.drawable.ic_ms_replay,
    R.drawable.ic_ms_settings,
    R.drawable.ic_ms_sync_alt,
    R.drawable.ic_ms_usb,
    R.drawable.ic_ms_verified_user,
    R.drawable.ic_ms_wifi,
)

/**
 * Debug log shown over running CarPlay video. Read-only: it never consumes touches, so input
 * still reaches the phone.
 */
@Composable
fun StreamingLogOverlay(lines: List<ScreenLogLine>, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val visible = lines.takeLast(MAX_OVERLAY_LINES)
    if (visible.isEmpty()) return
    Column(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(Space.s3)
            .clip(RoundedCornerShape(Radius.md))
            .background(scheme.surfaceContainerLowest.copy(alpha = 0.86f))
            .padding(vertical = Space.s2),
    ) {
        visible.forEach { line ->
            LogLine(formatTime(line.timestampMillis), levelOf(line.text), line.text)
        }
    }
}

private const val MAX_OVERLAY_LINES = 14

/** Three-letter level for a host log message (the host log carries no explicit level). */
internal fun levelOf(message: String): LogLevel {
    val text = message.lowercase(Locale.ROOT)
    return when {
        text.startsWith("error") || "failed" in text || "failure" in text || "error" in text ||
            "exception" in text || "timeout" in text -> LogLevel.ERROR
        "denied" in text || "unavailable" in text || "retrying" in text || "warn" in text ||
            "stale" in text || "reconnecting" in text -> LogLevel.WARN
        "granted" in text || "ready" in text || "active" in text || "complete" in text ||
            "saved" in text || "established" in text -> LogLevel.OK
        text.startsWith("trace") || text.startsWith("iap2 ") || text.startsWith("airplay rx") ||
            text.startsWith("airplay tx") -> LogLevel.DEBUG
        else -> LogLevel.INFO
    }
}

private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
}

private fun formatTime(millis: Long): String = timeFormat.get()!!.format(Date(millis))
