package com.shilapi.xcertplay.ui.reconnect

import android.graphics.Matrix as AndroidMatrix
import android.graphics.SweepGradient
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.shilapi.xcertplay.ui.theme.LavenderSans
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * 重连页，按旧版 CarPlay 互联 App（CarUp-final.apk 的 com.carup.car.panel.HongqiReconnectOverlay）的重连界面复刻：
 * 深蓝径向底、56 颗绕行闪烁的星尘、6 秒一圈的彩虹描边圆角方框（内含弧与播放三角）、三行状态文字、
 * 左下角「回到首页」胶囊、右下角品牌角标。
 *
 * 与旧版的差别只有一处：多了「立即重试」（v2 自己的动作，旧版没有）。
 * 尺寸沿用旧版的系统 density / sp，不套首页的适配密度，车机上与旧版逐像素一致。
 * 状态文字仍经 v2 的清洗（见 [friendlyReconnectStatus] / [sanitizeReconnectHint]）。
 */
@Composable
fun HongqiReconnectScreen(
    phoneName: String,
    statusText: String,
    hintText: String?,
    isWired: Boolean = false,
    reconnectAttemptCount: Int,
    isHs5SosCapable: Boolean,
    wifiConflictMessage: String?,
    onOpenWifiSettings: () -> Unit,
    onBackHome: () -> Unit,
    onRetryNow: () -> Unit = {},
    bondedIphones: List<Pair<String, String>> = emptyList(),
    preferredBtMac: String = "",
    onSelectPreferredIphone: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    var retryFeedbackTick by remember { mutableIntStateOf(0) }
    var retryJustTriggered by remember { mutableStateOf(false) }
    var showPhonePicker by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            elapsedSeconds++
        }
    }
    LaunchedEffect(retryFeedbackTick) {
        if (retryFeedbackTick > 0) {
            retryJustTriggered = true
            delay(2200L)
            retryJustTriggered = false
        }
    }
    val ctx = LocalContext.current
    val motionEnabled = remember {
        runCatching {
            AndroidSettings.Global.getFloat(
                ctx.contentResolver,
                AndroidSettings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0.01f
        }.getOrDefault(true)
    }
    val transition = rememberInfiniteTransition(label = "reconnect-orbit")
    val rawProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = ORBIT_CYCLE_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "reconnect-progress",
    )
    val progress = if (motionEnabled) rawProgress else 0f

    val displayPhone = phoneName.trim().ifBlank { "iPhone" }
    val subtitle = if (retryJustTriggered) "正在发起新一轮重连…" else friendlyReconnectStatus(statusText)
    val baseHint = sanitizeReconnectHint(hintText, isWired) ?: DEFAULT_HINT
    val hint = when {
        reconnectAttemptCount >= 2 && elapsedSeconds >= 5 ->
            "第 $reconnectAttemptCount 次尝试 · 已等待 ${elapsedSeconds} 秒"
        reconnectAttemptCount >= 2 ->
            "第 $reconnectAttemptCount 次尝试 · $baseHint"
        elapsedSeconds >= 8 ->
            "已等待 ${elapsedSeconds} 秒 · $baseHint"
        else -> baseHint
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(BgMid),
    ) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val density = LocalDensity.current
        val iconPx = with(density) { (minOf(wPx, hPx) * 0.19f).coerceIn(84.dp.toPx(), 112.dp.toPx()) }
        val cx = wPx * 0.5f
        val cy = hPx * 0.39f
        val textTopDp = with(density) { (cy + iconPx * 0.72f).roundToInt().toDp() }

        // 静态背景单独一层，动画帧不重画全屏渐变
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val brush = Brush.radialGradient(
                        0f to BgCenter,
                        0.48f to BgMid,
                        1f to BgEdge,
                        center = Offset(cx, cy),
                        radius = maxOf(size.width, size.height) * 0.72f,
                    )
                    onDrawBehind { drawRect(brush) }
                },
        )
        ReconnectStage(progress = progress, cx = cx, cy = cy, iconPx = iconPx)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = textTopDp)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "正在重新连接 $displayPhone",
                color = TitleFg,
                fontSize = 21.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = LavenderSans,
                letterSpacing = 0.02.em,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = subtitle,
                color = SubtitleFg,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontFamily = LavenderSans,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = hint,
                color = HintFg,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontFamily = LavenderSans,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!wifiConflictMessage.isNullOrBlank()) {
                Spacer(Modifier.height(18.dp))
                WifiConflictBar(wifiConflictMessage, onOpenWifiSettings)
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 24.dp, end = 24.dp, bottom = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ReconnectPill(onClick = onBackHome) {
                Spacer(
                    Modifier
                        .size(14.dp)
                        .border(1.6.dp, HomeRing, CircleShape),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = "回到首页",
                    color = HomeText,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = LavenderSans,
                )
            }
            ReconnectPill(
                onClick = {
                    retryFeedbackTick++
                    onRetryNow()
                },
                emphasized = true,
            ) {
                Text(
                    text = "立即重试",
                    color = TitleFg,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = LavenderSans,
                )
            }
            if (bondedIphones.size >= 2 && onSelectPreferredIphone != null) {
                ReconnectPill(
                    onClick = { showPhonePicker = true },
                ) {
                    Text(
                        text = "切换手机",
                        color = HomeText,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = LavenderSans,
                    )
                }
            }
        }

        if (showPhonePicker && onSelectPreferredIphone != null) {
            ReconnectPhonePickerDialog(
                bondedIphones = bondedIphones,
                preferredBtMac = preferredBtMac,
                onSelect = { mac ->
                    showPhonePicker = false
                    retryFeedbackTick++
                    onSelectPreferredIphone(mac)
                },
                onDismiss = { showPhonePicker = false },
            )
        }

        Text(
            text = if (isHs5SosCapable) "红旗车联 · HS5" else "红旗车联",
            color = BrandFg,
            fontSize = 11.5.sp,
            fontFamily = LavenderSans,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(end = 26.dp, bottom = 24.dp),
        )
    }
}

@Composable
private fun WifiConflictBar(message: String, onOpenWifiSettings: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(ConflictAmber.copy(alpha = 40f / 255f))
            .border(1.dp, ConflictAmber.copy(alpha = 85f / 255f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, top = 8.dp, end = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            color = ConflictText,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            fontFamily = LavenderSans,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        Spacer(Modifier.size(10.dp))
        Text(
            text = "去关 Wi-Fi",
            color = ConflictBtnText,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = LavenderSans,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(ConflictAmber.copy(alpha = 68f / 255f))
                .clickable(role = Role.Button, onClick = onOpenWifiSettings)
                .padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

/** 左下角的胶囊动作：旧版「回到首页」的样式（半透明白底 + 细边），按下缩到 0.97，无涟漪。 */
@Composable
private fun ReconnectPill(
    onClick: () -> Unit,
    emphasized: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = tween(durationMillis = if (pressed) 60 else 140, easing = LinearEasing),
        label = "reconnect-pill-scale",
    )
    Row(
        modifier = Modifier
            .height(44.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(50))
            .background(if (emphasized) Color(0x1FFFFFFF) else Color(0x14FFFFFF))
            .border(
                1.dp,
                if (emphasized) Color(0x30FFFFFF) else Color(0x1EFFFFFF),
                RoundedCornerShape(50),
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun ReconnectPhonePickerDialog(
    bondedIphones: List<Pair<String, String>>,
    preferredBtMac: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .border(1.dp, Color(0xFF28334D), shape),
            shape = shape,
            color = Color(0xFF121828),
            tonalElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "切换重连手机",
                    color = TitleFg,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LavenderSans,
                )
                Text(
                    text = "选择要优先连接的 iPhone，选定后立即发起重连",
                    color = SubtitleFg,
                    fontSize = 13.sp,
                    fontFamily = LavenderSans,
                )
                Spacer(Modifier.height(2.dp))
                bondedIphones.forEach { (name, mac) ->
                    val selected = preferredBtMac.equals(mac, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) Color(0x2AE5394E) else Color(0xFF1A2236))
                            .border(
                                1.dp,
                                if (selected) Color(0xFFE5394E) else Color(0xFF2A3550),
                                RoundedCornerShape(14.dp),
                            )
                            .clickable(role = Role.Button) { onSelect(mac) }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = name.ifBlank { mac },
                            color = TitleFg,
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            fontFamily = LavenderSans,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "当前优先",
                                color = Color(0xFFFF7A8C),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    ReconnectPill(onClick = onDismiss) {
                        Text(
                            text = "取消",
                            color = HomeText,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = LavenderSans,
                        )
                    }
                }
            }
        }
    }
}

/** 徽标动画层：光环呼吸、星尘绕行、彩虹描边方框（内弧 + 播放三角），与旧版 ReconnectCanvasView 逐项对应。 */
@Composable
private fun ReconnectStage(
    progress: Float,
    cx: Float,
    cy: Float,
    iconPx: Float,
) {
    val particles = remember { Stardust() }
    val sweepShader = remember(cx, cy) { SweepGradient(cx, cy, SWEEP_COLORS, null) }
    val sweepBrush = remember(sweepShader) { SweepShaderBrush(sweepShader) }
    val shaderMatrix = remember { AndroidMatrix() }
    val cornerPx = with(LocalDensity.current) { 4.5.dp.toPx() }
    val cornerEffect = remember(cornerPx) { PathEffect.cornerPathEffect(cornerPx) }
    val auraBrush = remember(cx, cy, iconPx) {
        Brush.radialGradient(
            0f to Color(0x2E7E7CFF),
            0.45f to Color(0x164CC7E6),
            1f to Color.Transparent,
            center = Offset(cx, cy),
            radius = iconPx * 1.45f,
        )
    }
    val triPath = remember(cx, cy, iconPx, cornerPx) {
        val tipX = cx + 0.055f * iconPx
        val baseW = 0.175f * iconPx
        val baseX = tipX - 0.45f * baseW
        val halfH = iconPx * 0.195f * 0.5f
        // 顶点顺序与旧版一致：左上 → 右尖 → 左下
        roundedTriangle(
            a = Offset(baseX, cy - halfH),
            b = Offset(tipX + baseW * 0.62f, cy),
            c = Offset(baseX, cy + halfH),
            radius = cornerPx,
        )
    }
    Canvas(Modifier.fillMaxSize()) {
        if (iconPx <= 0f) return@Canvas
        val phase = progress * 6.2831855f
        // 呼吸：旧版 sin(phase * 2)，周期 3 秒
        val breathe = sin(phase * 2f) * 0.5f + 0.5f
        val auraScale = 0.96f + 0.08f * breathe
        val auraRadius = iconPx * 1.45f
        scale(auraScale, auraScale, Offset(cx, cy)) {
            drawCircle(
                brush = auraBrush,
                radius = auraRadius,
                center = Offset(cx, cy),
                alpha = alphaOf(85f * breathe + 165f),
            )
        }
        // 星尘：每颗按自己的角速度绕行，2 秒一次闪烁
        for (i in 0 until PARTICLE_COUNT) {
            val angle = particles.angle[i] + particles.speed[i] * phase
            val distance = iconPx * particles.dist[i]
            val twinkle = (sin(3f * phase + particles.phase[i]) * 0.5f + 0.5f) * 0.7f + 0.3f
            drawCircle(
                color = STAR_COLORS[i % 3],
                radius = (particles.size[i] * density).roundToInt().toFloat(),
                center = Offset(cx + cos(angle) * distance, cy + sin(angle) * distance),
                alpha = alphaOf(twinkle * 175f),
            )
        }
        // 彩虹描边方框：只转渐变，不转几何（旧版 SweepGradient.setLocalMatrix）
        shaderMatrix.setRotate(progress * 360f, cx, cy)
        sweepShader.setLocalMatrix(shaderMatrix)
        val half = iconPx * 0.5f
        val iconTopLeft = Offset(cx - half, cy - half)
        val iconSize = Size(iconPx, iconPx)
        val corner = CornerRadius(iconPx * 0.27f, iconPx * 0.27f)
        val baseStroke = max(3f, iconPx * 0.044f)
        val arcRadius = iconPx * 0.255f
        val arcCenterX = cx - iconPx * 0.015f
        val badgeScale = 0.985f + 0.03f * breathe
        scale(badgeScale, badgeScale, Offset(cx, cy)) {
            // 外发光两层
            drawRoundRect(
                brush = sweepBrush,
                topLeft = iconTopLeft,
                size = iconSize,
                cornerRadius = corner,
                alpha = alphaOf(20f * breathe + 28f),
                style = Stroke(width = baseStroke * 3.4f, cap = StrokeCap.Round),
            )
            drawRoundRect(
                brush = sweepBrush,
                topLeft = iconTopLeft,
                size = iconSize,
                cornerRadius = corner,
                alpha = alphaOf(30f * breathe + 62f),
                style = Stroke(width = baseStroke * 2f, cap = StrokeCap.Round),
            )
            // 本体描边
            drawRoundRect(
                brush = sweepBrush,
                topLeft = iconTopLeft,
                size = iconSize,
                cornerRadius = corner,
                alpha = alphaOf(245f),
                style = Stroke(width = baseStroke, cap = StrokeCap.Round),
            )
            // 内弧：40° 起扫 280°
            drawArc(
                brush = sweepBrush,
                startAngle = 40f,
                sweepAngle = 280f,
                useCenter = false,
                topLeft = Offset(arcCenterX - arcRadius, cy - arcRadius),
                size = Size(arcRadius * 2f, arcRadius * 2f),
                alpha = alphaOf(245f),
                style = Stroke(width = baseStroke * 0.92f, cap = StrokeCap.Round),
            )
            // 播放三角：先描一圈发光，再填充
            drawPath(
                path = triPath,
                brush = sweepBrush,
                alpha = alphaOf(25f * breathe + 45f),
                style = Stroke(
                    width = baseStroke * 2.2f,
                    join = StrokeJoin.Round,
                    pathEffect = cornerEffect,
                ),
            )
            drawPath(
                path = triPath,
                brush = sweepBrush,
                alpha = alphaOf(242f),
                style = Fill,
            )
        }
    }
}

/** 旧版 Paint.setAlpha(Math.round(x)) 的等价写法。 */
private fun alphaOf(value: Float): Float = (value + 0.5f).toInt() / 255f

/**
 * 圆角三角，等价于旧版对尖角三角套 CornerPathEffect(4.5dp) 后再填充（Compose 的 Fill 带不了拐角效果）。
 * 每个顶点沿两条邻边各退一段切线长得到切点，两切点间的圆弧用一段三次贝塞尔近似（端点相切，90° 以内误差可忽略）。
 */
private fun roundedTriangle(a: Offset, b: Offset, c: Offset, radius: Float): Path {
    val vertex = arrayOf(a, b, c)
    val toPrev = arrayOf(c - a, a - b, b - c)
    val toNext = arrayOf(b - a, c - b, a - c)
    val halfTan = FloatArray(3)
    val arcK = FloatArray(3)
    for (i in 0 until 3) {
        val cosAngle = (toPrev[i].x * toNext[i].x + toPrev[i].y * toNext[i].y) /
            (toPrev[i].getDistance() * toNext[i].getDistance())
        val half = acos(cosAngle.coerceIn(-1f, 1f)) / 2f
        halfTan[i] = tan(half)
        arcK[i] = 4f / 3f * tan(half / 2f)
    }
    // 一条边上两个圆角各占 r / tan(半角)，放不下就缩小半径（旧版 CornerPathEffect 的做法）
    val r = (0 until 3)
        .map { i -> toNext[i].getDistance() / (1f / halfTan[i] + 1f / halfTan[(i + 1) % 3]) }
        .min()
        .coerceAtMost(radius)
    val enter = arrayOf(a, b, c)
    val leave = arrayOf(a, b, c)
    val controlIn = arrayOf(a, b, c)
    val controlOut = arrayOf(a, b, c)
    for (i in 0 until 3) {
        val towardPrev = toPrev[i] / toPrev[i].getDistance()
        val towardNext = toNext[i] / toNext[i].getDistance()
        val tangent = r / halfTan[i]
        enter[i] = vertex[i] + towardPrev * tangent
        leave[i] = vertex[i] + towardNext * tangent
        controlIn[i] = enter[i] + towardPrev * (arcK[i] * r)
        controlOut[i] = leave[i] - towardNext * (arcK[i] * r)
    }
    return Path().apply {
        moveTo(leave[0].x, leave[0].y)
        for (i in 1..3) {
            val k = i % 3
            lineTo(enter[k].x, enter[k].y)
            cubicTo(controlIn[k].x, controlIn[k].y, controlOut[k].x, controlOut[k].y, leave[k].x, leave[k].y)
        }
        close()
    }
}

/** 旧版 SweepGradient + setLocalMatrix：几何不动，只转渐变；Compose 自带的 sweepGradient 没有旋转入口。 */
private class SweepShaderBrush(private val shader: Shader) : ShaderBrush() {
    override fun createShader(size: Size): Shader = shader
}

/**
 * 星尘参数表，对应旧版 ReconnectCanvasView.initParticles() 的同一条线性同余序列（种子 1511510171），
 * 所以每一颗的初始角度、半径、速度、大小、相位与旧版相同。
 */
private class Stardust {
    val dist = FloatArray(PARTICLE_COUNT)
    val angle = FloatArray(PARTICLE_COUNT)
    val speed = FloatArray(PARTICLE_COUNT)
    val size = FloatArray(PARTICLE_COUNT)
    val phase = FloatArray(PARTICLE_COUNT)

    init {
        var seed = 1511510171L
        for (i in 0 until PARTICLE_COUNT) {
            val s1 = seed * LCG_MULTIPLIER + LCG_INCREMENT
            val f = ((s1 ushr 16) and 65535L) / 65535f
            val s2 = s1 * LCG_MULTIPLIER + LCG_INCREMENT
            val f2 = ((s2 ushr 16) and 65535L) / 65535f
            seed = s2 * LCG_MULTIPLIER + LCG_INCREMENT
            val f3 = ((seed ushr 16) and 65535L) / 65535f
            dist[i] = 0.92f * f + 0.72f
            angle[i] = (i * 0.1121997376282069 + ((f2 - 0.5f) * 0.28f).toDouble()).toFloat()
            speed[i] = (if (i % 3 == 0) 1f else -0.65f) * (f3 * 0.32f + 0.18f)
            size[i] = f2 * 1.35f + 0.85f
            phase[i] = f * 6.28318f
        }
    }
}

private fun friendlyReconnectStatus(statusText: String): String {
    val s = statusText.trim()
    if (s.isEmpty()) return "正在恢复 CarPlay"
    val lower = s.lowercase(Locale.ROOT)
    val technical = listOf(
        "airplay", "bonjour", "iap2", "usb", "ncm", "wifi", "wlan", "rtp",
        "h.264", "h.265", "hevc", "cha", "attempt", "timeout", "error", "failed",
    )
    return if (technical.any { lower.contains(it) } || s.length > 28) {
        "正在重新建立连接，请稍候…"
    } else {
        s
    }
}

private fun sanitizeReconnectHint(hintText: String?, isWired: Boolean = false): String? {
    val s = hintText?.trim().orEmpty()
    if (s.isEmpty()) return null
    val lower = s.lowercase(Locale.ROOT)
    val technical = listOf(
        "airplay", "bonjour", "iap2", "usb", "ncm", "rtp", "h.264", "h.265",
        "hevc", "error", "fail", "timeout", "exception", "ssid", "tcp",
    )
    return if (technical.any { lower.contains(it) } || s.length > 34) {
        if (isWired) {
            "请检查数据线连接并解锁 iPhone，稍候会自动重连。"
        } else {
            "请保持 iPhone 蓝牙与 Wi-Fi 开启，并留在车机附近。"
        }
    } else {
        s
    }
}

private const val ORBIT_CYCLE_MS = 6000
private const val PARTICLE_COUNT = 56
private const val LCG_MULTIPLIER = 6364136223846793005L
private const val LCG_INCREMENT = 1442695040888963407L
private const val DEFAULT_HINT = "随时继续你的旅程"

private val BgCenter = Color(0xFF0E1832)
private val BgMid = Color(0xFF070C1B)
private val BgEdge = Color(0xFF03050C)
private val TitleFg = Color(0xFFF4F7FF)
private val SubtitleFg = Color(0xFFA8B6D0)
private val HintFg = Color(0xFF667490)
private val BrandFg = Color(0xFF424E66)
private val HomeRing = Color(0xFFD0DAEB)
private val HomeText = Color(0xFFDCE5F5)
private val ConflictAmber = Color(0xFFF59E0B)
private val ConflictText = Color(0xFFFDE68A)
private val ConflictBtnText = Color(0xFFFFFBEB)

/** 旧版 SWEEP_COLORS，首尾同色所以转起来无缝。 */
private val SWEEP_COLORS = intArrayOf(
    0xFFFF6688.toInt(),
    0xFFFFAF63.toInt(),
    0xFFE7FA78.toInt(),
    0xFF5AEAD4.toInt(),
    0xFF5D9BFF.toInt(),
    0xFFB36CFF.toInt(),
    0xFFFF6688.toInt(),
)

/** 旧版三色星点，透明度每帧另算。 */
private val STAR_COLORS = arrayOf(
    Color(0xFFD8E8FF),
    Color(0xFFFFD8F2),
    Color(0xFFBFF8FF),
)
