package com.shilapi.xcertplay.ui.home

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class HongqiActionIconKind {
    WIFI,
    DISPLAY,
    GAUGE,
}

@Composable
internal fun HongqiHeaderIconButton(
    darkMode: Boolean,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val bg = Color(if (darkMode) 0xFF161920 else 0xFFFFFFFF)
    val stroke = Color(if (darkMode) 0xFF252A35 else 0xFFE5E7EC)
    val pressedBg = Color(if (darkMode) 0xFF2E141B else 0xFFFDECEE)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
        label = "header-icon-press",
    )
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(RoundedCornerShape(14.dp))
            .background(if (pressed) pressedBg else bg)
            .border(1.dp, if (pressed) Color(if (darkMode) 0xFFE5394E else 0xFFC81E32) else stroke, RoundedCornerShape(14.dp))
            .semantics { contentDescription = description }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * Ported from legacy CarUp HongqiHomePage HeaderIconView:
 * Dark mode draws the crisp radiant sun (tap to switch to day);
 * Light mode draws a crisp crescent moon + star (tap to switch to night).
 */
@Composable
internal fun SunMoonThemeIcon(
    darkMode: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val u = min(w, h)
        if (darkMode) {
            val strokeColor = Color(0xFFE8ECF4)
            val strokeWidth = maxOf(1.8f, u * 0.08f)
            drawCircle(
                color = strokeColor,
                radius = u * 0.21f,
                center = Offset(cx, cy),
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
            val r1 = u * 0.32f
            val r2 = u * 0.43f
            for (i in 0 until 8) {
                val ang = i * PI / 4.0
                val c = cos(ang).toFloat()
                val s = sin(ang).toFloat()
                drawLine(
                    color = strokeColor,
                    start = Offset(cx + c * r1, cy + s * r1),
                    end = Offset(cx + c * r2, cy + s * r2),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
            }
        } else {
            val moonColor = Color(0xFF343A46)
            val outer = Path().apply {
                addOval(
                    androidx.compose.ui.geometry.Rect(
                        cx - u * 0.31f,
                        cy - u * 0.31f,
                        cx + u * 0.31f,
                        cy + u * 0.31f,
                    ),
                )
            }
            val cutout = Path().apply {
                addOval(
                    androidx.compose.ui.geometry.Rect(
                        cx - u * 0.09f,
                        cy - u * 0.41f,
                        cx + u * 0.43f,
                        cy + u * 0.13f,
                    ),
                )
            }
            val crescent = Path.combine(PathOperation.Difference, outer, cutout)
            drawPath(path = crescent, color = moonColor)
            // Small crisp accent star in upper-right gap
            val sx = cx + u * 0.22f
            val sy = cy - u * 0.22f
            val sr = u * 0.085f
            val starStroke = maxOf(1.5f, u * 0.06f)
            drawLine(moonColor, Offset(sx - sr, sy), Offset(sx + sr, sy), starStroke, StrokeCap.Round)
            drawLine(moonColor, Offset(sx, sy - sr), Offset(sx, sy + sr), starStroke, StrokeCap.Round)
        }
    }
}

/**
 * Exact Compose port of legacy CarUp HeaderIconView.KIND_CAR:
 * Hongqi crimson front-view car silhouette with roof trapezoid, windshield cutout,
 * round headlights, and tires.
 */
@Composable
internal fun HongqiRedCarIcon(
    darkMode: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val u = min(w, h) * 1.45f
        val red = Color(if (darkMode) 0xFFE2455A else 0xFFA9152B)
        val hole = Color(if (darkMode) 0xFF1A1D24 else 0xFFFFFFFF)

        // Roof trapezoid cabin
        val roof = Path().apply {
            moveTo(cx - u * 0.20f, cy - u * 0.02f)
            lineTo(cx - u * 0.13f, cy - u * 0.19f)
            lineTo(cx + u * 0.13f, cy - u * 0.19f)
            lineTo(cx + u * 0.20f, cy - u * 0.02f)
            close()
        }
        drawPath(path = roof, color = red)

        // Lower body
        drawRoundRect(
            color = red,
            topLeft = Offset(cx - u * 0.25f, cy - u * 0.04f),
            size = Size(u * 0.50f, u * 0.19f),
            cornerRadius = CornerRadius(u * 0.06f, u * 0.06f),
        )

        // Left & right tires
        drawRoundRect(
            color = red,
            topLeft = Offset(cx - u * 0.22f, cy + u * 0.11f),
            size = Size(u * 0.09f, u * 0.11f),
            cornerRadius = CornerRadius(u * 0.025f, u * 0.025f),
        )
        drawRoundRect(
            color = red,
            topLeft = Offset(cx + u * 0.13f, cy + u * 0.11f),
            size = Size(u * 0.09f, u * 0.11f),
            cornerRadius = CornerRadius(u * 0.025f, u * 0.025f),
        )

        // Windshield cutout
        val windshield = Path().apply {
            moveTo(cx - u * 0.15f, cy - u * 0.04f)
            lineTo(cx - u * 0.10f, cy - u * 0.145f)
            lineTo(cx + u * 0.10f, cy - u * 0.145f)
            lineTo(cx + u * 0.15f, cy - u * 0.04f)
            close()
        }
        drawPath(path = windshield, color = hole)

        // Round headlights cutout
        drawCircle(
            color = hole,
            radius = u * 0.036f,
            center = Offset(cx - u * 0.15f, cy + u * 0.055f),
        )
        drawCircle(
            color = hole,
            radius = u * 0.036f,
            center = Offset(cx + u * 0.15f, cy + u * 0.055f),
        )
    }
}

/**
 * Exact Compose port of legacy CarUp ActionIconView (WIFI / DISPLAY / GAUGE with red needle).
 */
@Composable
internal fun HongqiActionIcon(
    kind: HongqiActionIconKind,
    darkMode: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(19.dp)) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val u = min(w, h) * 1.2f
        val strokeColor = Color(if (darkMode) 0xFFD9DEE8 else 0xFF343A46)
        val accentRed = Color(if (darkMode) 0xFFE2455A else 0xFFA9152B)
        val strokeWidth = maxOf(1.8f, u * 0.072f)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (kind) {
            HongqiActionIconKind.WIFI -> {
                val baseY = cy + u * 0.18f
                val r1 = u * 0.16f
                val r2 = u * 0.29f
                drawArc(
                    color = strokeColor,
                    startAngle = -135f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(cx - r1, baseY - r1),
                    size = Size(r1 * 2f, r1 * 2f),
                    style = stroke,
                )
                drawArc(
                    color = strokeColor,
                    startAngle = -135f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(cx - r2, baseY - r2),
                    size = Size(r2 * 2f, r2 * 2f),
                    style = stroke,
                )
                drawCircle(
                    color = strokeColor,
                    radius = u * 0.052f,
                    center = Offset(cx, baseY - u * 0.02f),
                )
            }
            HongqiActionIconKind.DISPLAY -> {
                drawRoundRect(
                    color = strokeColor,
                    topLeft = Offset(cx - u * 0.26f, cy - u * 0.20f),
                    size = Size(u * 0.52f, u * 0.32f),
                    cornerRadius = CornerRadius(u * 0.055f, u * 0.055f),
                    style = stroke,
                )
                drawLine(
                    color = strokeColor,
                    start = Offset(cx - u * 0.12f, cy + u * 0.22f),
                    end = Offset(cx + u * 0.12f, cy + u * 0.22f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = strokeColor,
                    start = Offset(cx, cy + u * 0.12f),
                    end = Offset(cx, cy + u * 0.22f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
            }
            HongqiActionIconKind.GAUGE -> {
                val r = u * 0.25f
                drawArc(
                    color = strokeColor,
                    startAngle = -205f,
                    sweepAngle = 230f,
                    useCenter = false,
                    topLeft = Offset(cx - r, cy - r + u * 0.04f),
                    size = Size(r * 2f, r * 2f),
                    style = stroke,
                )
                drawLine(
                    color = accentRed,
                    start = Offset(cx, cy + u * 0.06f),
                    end = Offset(cx + u * 0.13f, cy - u * 0.09f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = accentRed,
                    radius = u * 0.048f,
                    center = Offset(cx, cy + u * 0.06f),
                )
            }
        }
    }
}
