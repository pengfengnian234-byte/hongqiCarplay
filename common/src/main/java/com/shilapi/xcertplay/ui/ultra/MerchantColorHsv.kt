package com.shilapi.xcertplay.ui.ultra

import kotlin.math.max
import kotlin.math.min

/** 参照实现 v54.d 取色用的 android.graphics.Color.colorToHSV / HSVToColor 的纯算术版：不依赖 android.graphics.Color，单测可跑。 */
internal object MerchantColorHsv {

    fun rgbToHsv(c: Int, out: FloatArray): FloatArray {
        val r = MerchantCoverTint.red(c)
        val g = MerchantCoverTint.green(c)
        val b = MerchantCoverTint.blue(c)
        val vMax = max(r, max(g, b))
        val delta = vMax - min(r, min(g, b))
        val s = if (vMax == 0) 0f else delta.toFloat() / vMax
        var h = 0f
        if (delta != 0) {
            h = when (vMax) {
                r -> (g - b).toFloat() / delta
                g -> 2f + (b - r).toFloat() / delta
                else -> 4f + (r - g).toFloat() / delta
            } * 60f
            if (h < 0f) h += 360f
        }
        out[0] = h
        out[1] = s
        out[2] = vMax / 255f
        return out
    }

    /**
     * 参照实现 Color.HSVToColor（Skia HsvToRgb）：h 分 6 段，p = v(1 − s)、q = v(1 − s·f)、t = v(1 − s(1 − f))，
     * 第 f 段依次是 (v,t,p) (q,v,p) (p,v,t) (p,q,v) (t,p,v) (v,p,q)，各分量 ×255 四舍五入。
     */
    fun hsvToRgb(h0: Float, s0: Float, v0: Float): Int {
        val s = s0.coerceIn(0f, 1f)
        val v = v0.coerceIn(0f, 1f)
        var h = h0 % 360f
        if (h < 0f) h += 360f
        if (h >= 360f) h = 0f
        val hx = (h / 60f).toInt().coerceIn(0, 5)
        val f = h / 60f - hx
        val p = v * (1f - s)
        val q = v * (1f - s * f)
        val t = v * (1f - s * (1f - f))
        val rgb = when (hx) {
            0 -> floatArrayOf(v, t, p)
            1 -> floatArrayOf(q, v, p)
            2 -> floatArrayOf(p, v, t)
            3 -> floatArrayOf(p, q, v)
            4 -> floatArrayOf(t, p, v)
            else -> floatArrayOf(v, p, q)
        }
        fun byte(x: Float) = (x * 255f + 0.5f).toInt().coerceIn(0, 255)
        return MerchantCoverTint.argb(255, byte(rgb[0]), byte(rgb[1]), byte(rgb[2]))
    }
}
