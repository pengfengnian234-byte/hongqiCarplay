package com.shilapi.xcertplay.ui.ultra

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 参照实现 h54：八种 Folia 效果，序号即配置值 `j74.x`（v2 `UltraEntertainmentConfig.FOLIA_*`）。 */
internal enum class MerchantFoliaFx(val id: Int) {
    FUME(0), LUMI(1), CAD(2), PAT(3), CAPPELLA(4), TILT(5), DIORAMA(6), PENDOLO(7);

    companion object {
        fun of(id: Int): MerchantFoliaFx? = values().firstOrNull { it.id == id }
    }
}

/** 一个词这一帧的姿态。[dx] 是 n54.f 的水平位移（只有效果 PENDOLO 用），alpha 0..255；[entry] 是入场进度（DIORAMA 倒影透明度用）。 */
internal class FoliaPose(val dx: Float, val dy: Float, val scale: Float, val alpha: Int, val entry: Float = 1f)

/**
 * 参照实现 n54.c:258-456：八种效果逐词动画参数。全部只跟「入场进度 fE」「行内时钟 j」有关，
 * 不叠加逐词进度（有时间轴时走 [timedPose]，LUMI / CAD 的无时间轴分支走各自的扫描公式）。
 */
internal object MerchantFoliaEffect {

    /** n54.e：入场按序号错开 110ms（r64.java:662 同一常量），320ms 内 smoothstep。 */
    const val ENTRY_STAGGER_MS = 110f
    const val ENTRY_DURATION_MS = 320f

    /** 参照实现 n54.e(i54, j, z)：有逐词时间轴或不做动画 → 1；否则 smoothstep((j − 序号 × 110) / 320)。 */
    fun entry(index: Int, lineMs: Long, animating: Boolean, hasTimeline: Boolean): Float =
        if (hasTimeline || !animating) {
            1f
        } else {
            MerchantLyricMath.smoothstep((lineMs.toFloat() - index * ENTRY_STAGGER_MS) / ENTRY_DURATION_MS)
        }

    /**
     * 有逐词时间轴时的姿态（n54.d）：sin = max(0, sin(πp))；
     * dy = −(CAD ? 8 : 6) × sin，scale = (CAD ? 0.25 : 0.14) × sin + 1，alpha = (int)(p × 145 + 110)。
     */
    fun timedPose(progress: Float, cad: Boolean): FoliaPose {
        val sn = max(0f, sin((progress * PI).toDouble()).toFloat())
        return FoliaPose(0f, -(if (cad) 8f else 6f) * sn, (if (cad) 0.25f else 0.14f) * sn + 1f, (progress * 145f + 110f).toInt())
    }

    /** 整行附加的水平摆动（只有效果 PENDOLO，n54.java:437）：sin((j % 1600) × 2π / 1600) × 36，不动画时 0。 */
    fun lineSwing(fx: MerchantFoliaFx, lineMs: Long, animating: Boolean): Float =
        if (fx == MerchantFoliaFx.PENDOLO && animating) {
            (sin(((lineMs % 1600L) * 2.0 * PI) / 1600.0) * 36f).toFloat()
        } else {
            0f
        }

    /** 整行附加的旋转角（度，只有效果 TILT，n54.java:386）：sin((j % 3000) × 2π / 3000) × 2.2，不动画时 0。 */
    fun lineRotation(fx: MerchantFoliaFx, lineMs: Long, animating: Boolean): Float =
        if (fx == MerchantFoliaFx.TILT && animating) {
            (sin(((lineMs % 3000L) * 2.0 * PI) / 3000.0) * 2.2f).toFloat()
        } else {
            0f
        }

    /** sin((j % period) × 2π / period + phase) × amp：相位在 sin 里面（n54.java:373、:393、:417、:442）。 */
    private fun wave(lineMs: Long, periodMs: Long, phase: Float, amp: Float): Float =
        sin(((lineMs % periodMs) * 6.283185307179586) / periodMs + phase.toDouble()).toFloat() * amp

    /**
     * 无逐词时间轴时一个词的姿态。[index] 是词在整行里的序号，[scan] 只对 LUMI / CAD 有意义：
     * LUMI 传扫描位置 `((j % 3400) / 3400) × 词数`，CAD 传当前脉冲词序号 `clamp((int)((j % (n × 900)) / 900), 0, n − 1)`。
     * 不做动画（暂停、或 PAT 已入场完）时返回 null，调用方按静态画（alpha 255、不位移、不缩放）。
     */
    fun pose(
        fx: MerchantFoliaFx,
        index: Int,
        lineMs: Long,
        animating: Boolean,
        clusterSide: Boolean,
        scan: Float,
    ): FoliaPose? {
        // 不做动画（暂停）时八个分支的 fE 都是 1、波浪都是 0，与静态画等价（n54Var.a）
        if (!animating) return null
        val j = lineMs
        return when (fx) {
            MerchantFoliaFx.FUME -> {
                // n54.java:264-270
                val fCos = ((1.0 - cos((j % 4200L) / 4200.0f * 6.283185307179586)) / 2.0).toFloat()
                val e = entry(index, j, animating, false)
                FoliaPose(0f, (1f - e) * 8f + (-fCos * 14f), (0.96f + 0.04f * e) * (0.05f * fCos + 0.97f), ((50f * fCos + 205f).toInt() * e).toInt())
            }

            MerchantFoliaFx.LUMI -> {
                // n54.java:286-296：扫描头附近的词放大上浮，扫描头之前的词全亮
                val passed = index.toFloat() <= scan
                val near = (1f - abs(scan - index)).coerceIn(0f, 1f)
                val alpha = if (passed || ((90f * near + 110f).toInt()) > 255) 255 else (90f * near + 110f).toInt()
                FoliaPose(0f, -6f * near * near, 0.14f * near * near + 1f, alpha)
            }

            MerchantFoliaFx.CAD -> {
                // n54.java:316-327：脉冲词 0.82 × 1.25 → 1.25，邻词 1.06，其余 ±1.5% 呼吸
                val dist = minOf(abs(index - scan.toInt()), 2)
                val pulse = ((1.0 - cos((scan - scan.toInt()) * 2.0 * PI)) / 2.0).toFloat()
                val scale = when (dist) {
                    0 -> (0.18f * pulse + 0.82f) * 1.25f
                    1 -> 1.06f
                    else -> (sin(((j % 4000L) * 2.0 * PI) / 4000.0) + index).toFloat() * 0.015f + 1f
                }
                FoliaPose(0f, -8f * pulse * (if (dist == 0) 1f else 0f), scale, 255)
            }

            MerchantFoliaFx.PAT -> {
                // n54.java:341-355：入场完（j ≥ (n − 1) × 110 + 320，由调用方置 animating = false）后静态
                val e = entry(index, j, animating, false)
                FoliaPose(0f, (1f - e) * 26f, 0.08f * e + 0.92f, (e * 255f).toInt())
            }

            MerchantFoliaFx.CAPPELLA -> {
                // n54.java:368-373：仪表左入 −60、主屏右入 +60；纵向呼吸 ±5，仪表向上、主屏向下
                val e = entry(index, j, animating, false)
                val breathe = if (animating) wave(j, 3200L, index * 0.5f, 5f) else 0f
                val sign = if (clusterSide) 1f else -1f
                FoliaPose((if (clusterSide) -60f else 60f) * (1f - e), breathe * sign, e * 0.05f + 0.95f, (e * 255f).toInt())
            }

            MerchantFoliaFx.TILT -> {
                // n54.java:389-399：整行旋转见 [lineRotation]，词间纵向错峰 ±3
                val e = entry(index, j, animating, false)
                val stagger = if (animating) wave(j, 2600L, index * 0.8f, 3f) else 0f
                FoliaPose(0f, (1f - e) * 6f + stagger, 1f, (e * 255f).toInt())
            }

            MerchantFoliaFx.DIORAMA -> {
                // n54.java:415-418：倒影由 View 画在「位图高 × 0.42 + y + dy」处（见 MerchantLyricsView）
                val e = entry(index, j, animating, false)
                val floatY = if (animating) wave(j, 3600L, index * 0.65f, 4f) else 0f
                FoliaPose(0f, (1f - e) * 6f + floatY, e * 0.04f + 0.96f, (255f * e).toInt(), e)
            }

            MerchantFoliaFx.PENDOLO -> {
                // n54.java:437-448：整行水平摆动见 [lineSwing]，词垂直浮动 ±4
                val e = entry(index, j, animating, false)
                val floatY = if (animating) wave(j, 1600L, index * 0.55f, 4f) else 0f
                FoliaPose(0f, (1f - e) * 6f + floatY, 1f, (e * 255f).toInt())
            }
        }
    }

    // ── 整行场景缩放（n54.g / n54.h）：把某效果下整行的最大活动范围缩进版心 ──

    class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    /** 一个词的位图中心（基线 Y 对应的位图中心）与位图尺寸。 */
    class WordBox(val cx: Float, val cy: Float, val bmpWidth: Float, val bmpHeight: Float)

    /** 参照实现 k54(scale, dx, dy)：先平移再以 pivot 为中心缩放。 */
    class Frame(val scale: Float, val dx: Float, val dy: Float)

    /** 参照实现 j54(pivotX, pivotY, frames[8], still)。 */
    class Scene(val pivotX: Float, val pivotY: Float, val frames: Array<Frame>, val still: Frame)

    /** 活动范围包围盒；[fx] = null 是静止包围盒（位图本身）。 */
    fun effectBounds(words: List<WordBox>, fx: MerchantFoliaFx?, clusterSide: Boolean): Bounds {
        var l = Float.POSITIVE_INFINITY
        var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY
        var b = Float.NEGATIVE_INFINITY
        for (w in words) {
            var s = 1f
            var up = 0f
            var down = 0f
            var shiftL = 0f
            var shiftR = 0f
            var halfH = w.bmpHeight / 2f
            when (fx) {
                null -> {}
                MerchantFoliaFx.FUME -> { s = 1.02f; up = 14f; down = 8f }
                MerchantFoliaFx.LUMI -> { s = 1.14f; up = 6f }
                MerchantFoliaFx.CAD -> { s = 1.25f; up = 8f }
                MerchantFoliaFx.PAT -> down = 26f
                MerchantFoliaFx.CAPPELLA -> {
                    if (clusterSide) shiftL = -60f else shiftR = 60f
                    up = 5f
                    down = 5f
                }
                MerchantFoliaFx.TILT -> { up = 3f; down = 9f }
                MerchantFoliaFx.DIORAMA -> { halfH = w.bmpHeight * 0.67f; up = 4f; down = 10f }
                MerchantFoliaFx.PENDOLO -> { shiftL = -36f; shiftR = 36f; up = 4f; down = 10f }
            }
            val halfW = w.bmpWidth / 2f * s
            l = min(l, (shiftL + w.cx) - halfW)
            r = max(r, w.cx + shiftR + halfW)
            t = min(t, (w.cy - up) - halfH * s)
            b = max(b, halfH * s + w.cy + down)
        }
        var box = Bounds(l, t, r, b)
        if (fx == MerchantFoliaFx.TILT) {
            // n54.java:621-628：扩到整行旋转 2.2° 后的外接框
            val cx = box.centerX
            val cy = box.centerY
            val reachX = max(abs(box.left - cx), abs(box.right - cx))
            val reachY = max(abs(box.top - cy), abs(box.bottom - cy))
            val sn = sin(Math.toRadians(2.2)).toFloat()
            val ex = reachY * sn + reachX
            val ey = reachX * sn + reachY
            box = Bounds(cx - ex, cy - ey, cx + ex, cy + ey)
        }
        return box
    }

    /** 参照实现 n54.h：scale = min(1, 版心宽 / 框宽, 版心高 / 框高)，再按缩进后的越界量平移。 */
    fun fitFrame(frame: Bounds, pivotX: Float, pivotY: Float, box: Bounds): Frame {
        val s = min(1f, min(frame.width / box.width, frame.height / box.height))
        val l = (box.left - pivotX) * s + pivotX
        val r = (box.right - pivotX) * s + pivotX
        val t = (box.top - pivotY) * s + pivotY
        val b = (box.bottom - pivotY) * s + pivotY
        val dx = if (l < frame.left) frame.left - l else if (r > frame.right) frame.right - r else 0f
        val dy = if (t < frame.top) frame.top - t else if (b > frame.bottom) frame.bottom - b else 0f
        return Frame(s, dx, dy)
    }

    /** n54.java:609-636：静止包围盒给出 pivot，八种效果各算一帧。 */
    fun scene(words: List<WordBox>, frame: Bounds, clusterSide: Boolean): Scene {
        val stillBox = effectBounds(words, null, clusterSide)
        val px = stillBox.centerX
        val py = stillBox.centerY
        val frames = MerchantFoliaFx.values().map { fitFrame(frame, px, py, effectBounds(words, it, clusterSide)) }.toTypedArray()
        return Scene(px, py, frames, fitFrame(frame, px, py, stillBox))
    }

    /** n54.java:286：LUMI 扫描位置 = ((j % 3400) / 3400.0f) × 词数，long / float 按 float 除。 */
    fun lumiScan(lineMs: Long, count: Int): Float = ((lineMs % 3400L) / 3400.0f) * count

    /** n54.java:317：CAD 脉冲相位 = (j % (n × 900)) / 900.0f，整数部分是当前脉冲词序号。 */
    fun cadScan(lineMs: Long, count: Int): Float = (lineMs % (count.toLong() * 900L)) / 900.0f

    /** 停车歌词 / Folia 两处通用的入场上限（n54.java:347、r64.java:505）：j ≥ (n − 1) × 110 + 320 即入场完。 */
    fun entryFinished(count: Int, lineMs: Long): Boolean = lineMs >= (max(0, count - 1) * ENTRY_STAGGER_MS + ENTRY_DURATION_MS).toLong()
}
