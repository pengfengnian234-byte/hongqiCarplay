package com.shilapi.xcertplay.ui.ultra

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.text.TextPaint
import android.graphics.Typeface
import kotlin.math.ceil

/**
 * 参照实现字形位图：x64.java:144-169 与 n54.java:556-586 两处写法相同 ——
 * `sans-serif-medium` 常规字重，3px 描边 0xE8080A0D + 白色填充，位图宽 `ceil(量宽 + 16)`、
 * 高 `ceil(descent − ascent + 16)`（下限 16），基线 `(h / 2) − (descent + ascent) / 2`，按（文本, 字号）缓存，
 * 整行用封面主色 `PorterDuffColorFilter(MULTIPLY)` 重染到第二张位图；主色变了才重染（x64.java:270-300）。
 * 联动时另画三个漂浮大词：无描边白字，位图宽高各留 32（x64.java:213-236）。
 */
internal class MerchantGlyphRaster {

    companion object {
        /** 参照实现 Paint(3)：x64.java:21、n54.java:20、e64.java:20、i64.java:27 —— flags = 3 = ANTI_ALIAS_FLAG | FILTER_BITMAP_FLAG。 */
        const val PAINT_FLAGS = Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG

        /** x64.java:45、n54.java:48、e64.java:21、i64.java:60：Typeface.create("sans-serif-medium", 0)。 */
        const val FONT_FAMILY = "sans-serif-medium"

        /** x64.java:160、n54.java:576：-402126323 == 0xE8080A0D。 */
        const val STROKE_COLOR = -402126323

        /** x64.java:159、n54.java:575。 */
        const val STROKE_WIDTH_PX = 3f
        const val FILL_COLOR = -1
        const val PAD_PX = 16f
        const val MIN_BMP_PX = 16

        /** 漂浮大词（x64.java:218-225）。 */
        const val FLOAT_PAD_PX = 32f
        const val FLOAT_MIN_PX = 32

        /** 字形位图高：ceil(descent − ascent + 16)，下限 16（n54.java:561-564）。 */
        fun height(lineHeight: Float): Int = ceil(lineHeight + PAD_PX).toInt().coerceAtLeast(MIN_BMP_PX)

        /** 字形位图宽：ceil(量宽 + 16)，下限 16（x64.java:149-152）。 */
        fun width(textWidth: Float): Int = ceil(textWidth + PAD_PX).toInt().coerceAtLeast(MIN_BMP_PX)

        /** 基线 Y：x64.java:157、n54.java:573。 */
        fun baseline(bmpHeight: Int, ascent: Float, descent: Float): Float =
            (bmpHeight / 2f) - ((descent + ascent) / 2f)

        /** 漂浮大词位图宽 / 高：x64.java:218-225。 */
        fun floatWidth(textWidth: Float): Int = ceil(textWidth + FLOAT_PAD_PX).toInt().coerceAtLeast(FLOAT_MIN_PX)
        fun floatHeight(lineHeight: Float): Int = ceil(lineHeight + FLOAT_PAD_PX).toInt().coerceAtLeast(FLOAT_MIN_PX)
    }

    /** 对应参照实现 w64 / l54：原样位图 a、着色位图 b 与它的画布。 */
    class Raster(val mask: Bitmap, val tinted: Bitmap, val canvas: Canvas = Canvas(tinted))

    private val typeface: Typeface = Typeface.create(FONT_FAMILY, Typeface.NORMAL)
    private val paint = TextPaint(PAINT_FLAGS).apply {
        typeface = this@MerchantGlyphRaster.typeface
        textAlign = Paint.Align.CENTER
    }
    private val drawPaint = Paint(PAINT_FLAGS)
    private val glyphCache = HashMap<Pair<String, Float>, Raster>()
    /** 漂浮大词位图（按 文本 / 字号 / 旋转角 缓存）；与字形一样持有原样位图和着色位图（参照实现 w64）。 */
    private val floatCache = HashMap<Triple<String, Float, Float>, Raster>()
    private var filterColor = Int.MIN_VALUE
    private var filter: PorterDuffColorFilter? = null
    private var tintedWith = Int.MIN_VALUE

    /** 单元量宽 / 行高（供排版器 [MerchantLyricMath.Measurer] 用，字号以 px 计）。 */
    fun measure(text: String, size: Float): Float {
        paint.textSize = size
        return paint.measureText(text)
    }

    fun lineHeight(size: Float): Float {
        paint.textSize = size
        return paint.descent() - paint.ascent()
    }

    val measurer = object : MerchantLyricMath.Measurer {
        override fun width(text: String, size: Float): Float = measure(text, size)
        override fun lineHeight(size: Float): Float = this@MerchantGlyphRaster.lineHeight(size)
    }

    /** 取（或生成）一个词的原样位图（x64.java:146-171）。着色位图在 [tint] 里统一重染。 */
    fun glyph(text: String, size: Float): Raster {
        glyphCache[text to size]?.let { return it }
        paint.textSize = size
        val h = height(paint.descent() - paint.ascent())
        val w = width(paint.measureText(text))
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(mask)
        val base = baseline(h, paint.ascent(), paint.descent())
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = STROKE_WIDTH_PX
        paint.color = STROKE_COLOR
        c.drawText(text, w / 2f, base, paint)
        paint.style = Paint.Style.FILL
        paint.color = FILL_COLOR
        c.drawText(text, w / 2f, base, paint)
        val r = Raster(mask, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        glyphCache[text to size] = r
        tintNow(r)
        return r
    }

    /**
     * 让全部字形位图的着色副本对应当前主色 [color]（x64.java:269-300）：主色没变、或已经按这个颜色染过就不动；
     * 否则 CLEAR 后带乘法滤镜把原样位图重画一遍。返回这一帧有没有做重染。
     */
    fun tint(color: Int): Boolean {
        if (filterColor != color || filter == null) {
            filterColor = color
            filter = PorterDuffColorFilter(color, PorterDuff.Mode.MULTIPLY)
        }
        if (tintedWith == color) return false
        drawPaint.colorFilter = filter
        // 参照实现 x64.java:270-296 重染时字形与漂浮大词一起染（同一张 s64 表），
        // 改前只染字形，漂浮大词恒为白色。
        for (r in glyphCache.values) retint(r)
        for (r in floatCache.values) retint(r)
        tintedWith = color
        return true
    }

    private fun retint(r: Raster) {
        r.canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        r.canvas.drawBitmap(r.mask, 0f, 0f, drawPaint)
    }

    /**
     * 新建的位图立刻按当前主色染一遍。主色没变时 [tint] 会整批跳过，新位图不先染就是一张空白。
     * 还没染过任何颜色（没有滤镜）时留给下一次 [tint]。
     */
    private fun tintNow(r: Raster) {
        val current = filter ?: return
        drawPaint.colorFilter = current
        retint(r)
    }

    /**
     * 漂浮大词位图（x64.java:213-236）：白字、无描边、已按 [angleDeg] 旋转，绘制时整张以 (x, y) 为中心。
     * 返回原样位图与着色位图（参照实现 w64 的 a / b），画的是着色位图 [Raster.tinted]。
     */
    fun floatWord(text: String, size: Float, angleDeg: Float): Raster {
        floatCache[Triple(text, size, angleDeg)]?.let { return it }
        val p = TextPaint(PAINT_FLAGS)
        p.typeface = typeface
        p.textSize = size
        p.textAlign = Paint.Align.CENTER
        p.color = FILL_COLOR
        val w = floatWidth(p.measureText(text))
        val h = floatHeight(p.descent() - p.ascent())
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(mask)
        c.translate(w / 2f, h / 2f)
        c.rotate(angleDeg)
        c.drawText(text, 0f, (-(p.descent() + p.ascent())) / 2f, p)
        val r = Raster(mask, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        floatCache[Triple(text, size, angleDeg)] = r
        tintNow(r)
        return r
    }

    /**
     * 回收位图（参照实现 x64.a()：换行时字形与漂浮大词全部回收并清空着色标记）。
     * 漂浮大词按（文本, 字号）缓存，而旋转角只随槽位变化，同一文本换槽位时角度可能不同 —— 调用方每帧自取 [releaseFloats]。
     */
    fun releaseFloats() {
        for (r in floatCache.values) {
            r.mask.recycle()
            r.tinted.recycle()
        }
        floatCache.clear()
    }

    fun release() {
        releaseFloats()
        for (r in glyphCache.values) {
            r.mask.recycle()
            r.tinted.recycle()
        }
        glyphCache.clear()
        tintedWith = Int.MIN_VALUE
    }
}
