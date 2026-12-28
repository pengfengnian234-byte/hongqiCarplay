package com.shilapi.xcertplay.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.DiagnosticLogSource
import com.shilapi.xcertplay.ui.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Reference implementation `ia.java:3166-3185`: dark monospace live log box; shown only while the switch is on. */
val LiveLogBackground = Color(0xFF141820)
val LiveLogToolbar = Color(0xFF1B2029)
val LiveLogText = Color(0xFFC8D0DC)
val LiveLogMuted = Color(0xFF6E7886)
val LiveLogButton = Color(0xFF262C38)
val LiveLogAccent = Color(0xFFB71A31)

internal const val LIVE_LOG_REFRESH_MS = 500L
internal const val LIVE_LOG_HEIGHT_DP = 160
internal const val LIVE_LOG_MAX_LINES = 300
/** Copy and live view share the same cap so "copy" yields exactly what the user sees. */
internal const val COPY_MAX_LINES = LIVE_LOG_MAX_LINES

/** Polls the merged tail every [LIVE_LOG_REFRESH_MS] for as long as the composition lives. */
@Composable
internal fun rememberLiveLog(maxLines: Int = LIVE_LOG_MAX_LINES): List<String> {
    val context = LocalContext.current
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(maxLines) {
        while (true) {
            lines = withContext(Dispatchers.IO) { DiagnosticLogSource.load(context, maxLines) }
            delay(LIVE_LOG_REFRESH_MS)
        }
    }
    return lines
}

/** 160dp dark monospace tail that follows the newest line while the user is at the bottom. */
@Composable
fun LiveLogPanel(modifier: Modifier = Modifier) {
    val lines = rememberLiveLog()
    val state = rememberLazyListState()
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (last >= lines.lastIndex - 1) state.scrollToItem(lines.lastIndex)
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(LIVE_LOG_HEIGHT_DP.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(LiveLogBackground),
    ) {
        if (lines.isEmpty()) {
            Text(
                text = tr("settings.diagnostics.no_logs"),
                color = LiveLogMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                items(lines) { line ->
                    Text(
                        text = line,
                        color = LiveLogText,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Small toolbar button in the dark viewer chrome. */
@Composable
internal fun LogToolbarButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (accent) LiveLogAccent else LiveLogButton)
            .let { if (enabled) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (accent) Color.White else Color(0xFFD7DDE7).copy(alpha = if (enabled) 1f else 0.4f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * Full-screen viewer in the same dark chrome as the live panel: keyword filter, pause/resume,
 * clear display, copy the last [COPY_MAX_LINES] lines. Both the display and the clipboard text
 * are masked. Clear only empties the display; the files on disk are untouched.
 */
@Composable
fun DiagnosticLogScreen(
    onBack: () -> Unit,
    onCopied: () -> Unit,
) {
    val context = LocalContext.current
    var paused by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    var displayCleared by remember { mutableStateOf(false) }
    // `latest` keeps updating so resume shows current data; `shown` freezes while paused/cleared.
    var latest by remember { mutableStateOf<List<String>>(emptyList()) }
    var frozen by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        while (true) {
            latest = withContext(Dispatchers.IO) { DiagnosticLogSource.load(context, LIVE_LOG_MAX_LINES) }
            if (!paused) frozen = latest
            delay(LIVE_LOG_REFRESH_MS)
        }
    }
    val needle = filter.trim()
    val shown = remember(frozen, needle) {
        if (needle.isEmpty()) frozen else frozen.filter { it.contains(needle, ignoreCase = true) }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(shown.size) {
        if (shown.isNotEmpty()) {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (last >= shown.lastIndex - 1) listState.scrollToItem(shown.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LiveLogBackground)
            // IMMERSIVE_STICKY 下底栏落在系统手势区，需避让系统栏 insets。
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(LiveLogToolbar)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LogToolbarButton(label = tr("settings.diagnostics.back"), onClick = onBack)
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = { Text(tr("settings.diagnostics.filter_hint"), fontSize = 12.sp) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = LiveLogText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = LiveLogText,
                    unfocusedTextColor = LiveLogText,
                    focusedPlaceholderColor = LiveLogMuted,
                    unfocusedPlaceholderColor = LiveLogMuted,
                    cursorColor = LiveLogText,
                    focusedBorderColor = LiveLogMuted,
                    unfocusedBorderColor = LiveLogButton,
                ),
                modifier = Modifier.weight(1f).height(48.dp),
            )
            LogToolbarButton(
                label = tr(if (paused) "settings.diagnostics.resume" else "settings.diagnostics.pause"),
                onClick = { paused = !paused },
            )
            LogToolbarButton(
                label = tr("settings.diagnostics.clear"),
                enabled = shown.isNotEmpty(),
                // 清空后立即进入暂停：否则下一次 500ms 轮询会把 frozen 重新填满，清空等于没清
                onClick = { frozen = emptyList(); latest = emptyList(); paused = true },
            )
            LogToolbarButton(
                label = tr("settings.diagnostics.copy_logs"),
                accent = true,
                enabled = shown.isNotEmpty(),
                onClick = {
                    val text = shown.takeLast(COPY_MAX_LINES).joinToString("\n")
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("carup-log", text))
                    onCopied()
                },
            )
        }
        if (paused) {
            Text(
                text = tr("settings.diagnostics.paused_hint"),
                color = Color(0xFFE2B93B),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF2A2510))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        Box(modifier = Modifier.weight(1f)) {
            if (shown.isEmpty()) {
                Text(
                    text = tr("settings.diagnostics.no_logs"),
                    color = LiveLogMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        items(shown) { line ->
                            Text(
                                text = line,
                                color = LiveLogText,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
        Text(
            text = tr("settings.diagnostics.lines_hint", "count" to shown.size),
            color = LiveLogMuted,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier
                .fillMaxWidth()
                .background(LiveLogToolbar)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}
