package com.shilapi.xcertplay.ui.ultra

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 参照实现 `v54`（歌词层封面主色）：32×32 采样 → 24 个色相桶 → 主色调，再按 WCAG 对比度 ≥ 4.5 提亮，
 * 换封面后 800ms 平滑过渡。纯算术，不依赖 android.graphics.Color（单测可跑）。
 * 字面量来源 v54（字节码 87-791）、lb0.b/c/d。
 */
internal object MerchantCoverTint {

    /** 参照实现 v54.b / v54.c 的缺省色 -4602671 == 0xFFB9C4D1（v54.java:12-13、:141、:175）。 */
    const val FALLBACK = -4602671

    /** v54.java:21、:25：换色过渡 800ms。 */
    const val FADE_MS = 800L

    const val MIN_CONTRAST = 4.5

    /** 取色门限（v54，字节码 333-353）：alpha ≥ 128，饱和度 < 0.12 或明度 < 0.08 的像素不计。 */
    const val MIN_ALPHA = 128
    const val MIN_SAT = 0.12f
    const val MIN_VAL = 0.08f

    const val HUE_BUCKETS = 24
    const val HUE_BUCKET_DEG = 15.0f

    /** 取色状态（v54.a / b / c / d 四个字段）。 */
    class Tint(
        var from: Int = FALLBACK,
        var to: Int = FALLBACK,
        var anchorMs: Long = 0L,
        var started: Boolean = false,
    )

    // ── 颜色分量（等价 android.graphics.Color 的静态取值）──

    fun alpha(c: Int): Int = (c ushr 24) and 0xFF
    fun red(c: Int): Int = (c ushr 16) and 0xFF
    fun green(c: Int): Int = (c ushr 8) and 0xFF
    fun blue(c: Int): Int = c and 0xFF
    fun argb(a: Int, r: Int, g: Int, b: Int): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

    /** 参照实现 lb0.b：argb 按 t 线性插值，各分量 (int) 截断。 */
    fun lerpArgb(t: Float, c0: Int, c1: Int): Int {
        val k = 1.0f - t
        fun mix(x: Int, y: Int) = ((y * t) + (x * k)).toInt()
        return argb(mix(alpha(c0), alpha(c1)), mix(red(c0), red(c1)), mix(green(c0), green(c1)), mix(blue(c0), blue(c1)))
    }

    /** 参照实现 lb0.d：WCAG 相对亮度 Y = 0.2126R + 0.7152G + 0.0722B。 */
    fun luminance(c: Int): Double {
        fun lin(v: Int): Double {
            val d = v / 255.0
            return if (d < 0.04045) d / 12.92 else Math.pow((d + 0.055) / 1.055, 2.4)
        }
        val r = lin(red(c))
        val g = lin(green(c))
        val b = lin(blue(c))
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** 参照实现 lb0.e：(((255 − fgA) × (bg × bgA)) + (fg × 255 × fgA)) / (outA × 255)，整除。 */
    private fun composite(fg: Int, fgA: Int, bg: Int, bgA: Int, outA: Int): Int {
        if (outA == 0) return 0
        return (((255 - fgA) * (bg * bgA)) + ((fg * 255) * fgA)) / (outA * 255)
    }

    /** 参照实现 lb0.c：对比度 (L1 + 0.05) / (L2 + 0.05)；背景半透明直接返回 0。 */
    fun contrast(fg0: Int, bg: Int): Double {
        if (alpha(bg) != 255) return 0.0
        var fg = fg0
        val bgA = alpha(bg)
        val fgA = alpha(fg)
        if (fgA < 255) {
            val outA = 255 - ((255 - fgA) * (255 - bgA) / 255)
            fg = argb(outA, composite(red(fg), fgA, red(bg), bgA, outA),
                composite(green(fg), fgA, green(bg), bgA, outA), composite(blue(fg), fgA, blue(bg), bgA, outA))
        }
        val a = luminance(fg) + 0.05
        val b = luminance(bg) + 0.05
        return max(a, b) / min(a, b)
    }

    /** 参照实现 v54.c：与背景对比度已 ≥ 4.5 原样返回；否则 12 次二分，取最小的「向白色靠拢比例」。 */
    fun ensureContrast(color: Int, background: Int): Int {
        if (contrast(color, background) >= MIN_CONTRAST) return color
        val white = -1
        var lo = 0.0f
        var hi = 1.0f
        repeat(12) {
            val mid = (lo + hi) / 2.0f
            if (contrast(lerpArgb(mid, color, white), background) >= MIN_CONTRAST) hi = mid else lo = mid
        }
        return lerpArgb(hi, color, white)
    }

    // ── v54.d：换封面时的取色 ──

    /** v54.java:54-67：蒙版背景位图里相对亮度最大的像素（默认黑色）。 */
    fun brightest(pixels: IntArray): Int {
        var best = -16777216
        var bestY = 0.0
        for (p in pixels) {
            val y = luminance(p)
            if (y > bestY) {
                bestY = y
                best = p
            }
        }
        return best
    }

    /**
     * v54.java:68-176 的取色主体。[samples] 是封面 32×32 采样（行优先），[background] 是歌词层背景最亮像素。
     * 返回值已经过 [ensureContrast]，即 v54.c。没有任何有效像素时返回 [ensureContrast] 过的 [FALLBACK]。
     */
    fun dominant(samples: IntArray, background: Int): Int {
        if (samples.isEmpty()) return ensureContrast(FALLBACK, background)
        val weight = FloatArray(HUE_BUCKETS)
        val satSum = FloatArray(HUE_BUCKETS)
        val valSum = FloatArray(HUE_BUCKETS)
        val cosSum = DoubleArray(HUE_BUCKETS)
        val sinSum = DoubleArray(HUE_BUCKETS)
        val hsv = FloatArray(3)
        for (p in samples) {
            if (alpha(p) < MIN_ALPHA) continue
            MerchantColorHsv.rgbToHsv(p, hsv)
            if (hsv[1] < MIN_SAT || hsv[2] < MIN_VAL) continue
            val bucket = ((hsv[0] / HUE_BUCKET_DEG).toInt()).coerceIn(0, HUE_BUCKETS - 1)
            // v54.java:94：权重 = s × √v × alpha / 255
            val w = (hsv[1] * sqrt(hsv[2])) * alpha(p) / 255f
            weight[bucket] += w
            satSum[bucket] += hsv[1] * w
            valSum[bucket] += hsv[2] * w
            val rad = hsv[0] * PI / 180.0
            cosSum[bucket] += cos(rad) * w
            sinSum[bucket] += sin(rad) * w
        }
        var best = 0
        for (i in 1 until HUE_BUCKETS) {
            if (weight[best] < weight[i]) best = i
        }
        if (weight[best] == 0.0f) return ensureContrast(FALLBACK, background)
        val ring = intArrayOf((best + 23) % 24, best, (best + 1) % 24)
        var w = 0.0
        var sx = 0.0
        var cx = 0.0
        var ss = 0.0
        var vv = 0.0
        for (i in ring) {
            w += weight[i].toDouble()
            sx += sinSum[i]
            cx += cosSum[i]
            ss += satSum[i].toDouble()
            vv += valSum[i].toDouble()
        }
        val hue = (((atan2(sx, cx) * 180.0 / PI) + 360.0) % 360.0).toFloat()
        val sat = ((ss / w).toFloat() * 1.18f).coerceIn(0.58f, 0.82f)
        val bri = ((vv / w).toFloat() * 0.92f).coerceIn(0.72f, 0.9f)
        return ensureContrast(MerchantColorHsv.hsvToRgb(hue, sat, bri), background)
    }

    /** v54.d 全流程：算出新主色写入 [tint.to]，旧显示色记入 [tint.from]，锚点记 [nowMs]。返回新的显示色。 */
    fun update(tint: Tint, samples: IntArray, background: Int, nowMs: Long): Int {
        val previous = current(tint, nowMs)
        val target = dominant(samples, background)
        tint.to = target
        tint.from = if (tint.started) ensureContrast(previous, background) else target
        tint.anchorMs = nowMs
        tint.started = true
        return tint.from
    }

    /** 参照实现 v54.b：显示色 = from → to 的 smoothstep((now - anchor) / 800)。 */
    fun current(tint: Tint, nowMs: Long): Int {
        val f = ((nowMs - tint.anchorMs) / FADE_MS.toFloat()).coerceIn(0f, 1f)
        val s = (3.0f - 2.0f * f) * f * f
        return lerpArgb(s, tint.from, tint.to)
    }

    /** 参照实现 v54.a：正在换色过渡（已取过色、新旧不同、且距锚点 0 ≤ dt < 800）。 */
    fun fading(tint: Tint, nowMs: Long): Boolean {
        if (!tint.started || tint.from == tint.to) return false
        val dt = nowMs - tint.anchorMs
        return dt in 0L until FADE_MS
    }

    /** 供 View 采样：封面按 (w × i) / 32、(h × j) / 32 取 32×32 个像素（v54.java:86）。 */
    inline fun sample32(width: Int, height: Int, pixel: (x: Int, y: Int) -> Int): IntArray {
        val out = IntArray(32 * 32)
        for (row in 0 until 32) {
            for (col in 0 until 32) {
                out[row * 32 + col] = pixel(width * col / 32, height * row / 32)
            }
        }
        return out
    }
}
