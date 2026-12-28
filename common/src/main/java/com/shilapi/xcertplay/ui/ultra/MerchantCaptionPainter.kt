package com.shilapi.xcertplay.ui.ultra

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils

/**
 * 参照实现 i64.b：歌词下方的小封面与标题 / 歌手两行文字，只认 1920×720 逻辑坐标。
 * 槽位由 [MerchantSlotTable] 按屏别 × 有无歌词 × 有无封面选；槽位或原文变了才重新做末尾省略。
 */
internal class MerchantCaptionPainter {

    private val coverPaint = Paint(MerchantGlyphRaster.PAINT_FLAGS)
    private val textPaint = TextPaint(MerchantGlyphRaster.PAINT_FLAGS).apply {
        typeface = Typeface.create(MerchantGlyphRaster.FONT_FAMILY, Typeface.NORMAL)
    }
    private val shaderMatrix = Matrix()
    private var shader: BitmapShader? = null
    private var shaderFor: Bitmap? = null

    private var cachedSlot: MerchantCaptionSlot? = null
    private var cachedTitleRaw: String? = null
    private var cachedArtistRaw: String? = null
    private var title = ""
    private var artist = ""

    fun draw(
        canvas: Canvas,
        side: MerchantLyricMath.Side,
        hasLyrics: Boolean,
        albumEnabled: Boolean,
        cover: Bitmap?,
        rawTitle: String,
        rawArtist: String,
    ) {
        val bmp = cover?.takeIf { !it.isRecycled }
        val slot = MerchantSlotTable.pick(side, hasLyrics, albumEnabled, bmp != null)
        if (slot !== cachedSlot || cachedTitleRaw != rawTitle || cachedArtistRaw != rawArtist) {
            cachedSlot = slot
            cachedTitleRaw = rawTitle
            cachedArtistRaw = rawArtist
            // i64.java:124-136：先按标题字号量标题、再按歌手字号量歌手；标题全是空白显示「音乐」
            textPaint.textSize = slot.titleSize
            title = TextUtils.ellipsize(
                if (rawTitle.isBlank()) MerchantSlotTable.EMPTY_TITLE else rawTitle, textPaint, slot.maxWidth, TextUtils.TruncateAt.END,
            ).toString()
            textPaint.textSize = slot.artistSize
            artist = TextUtils.ellipsize(rawArtist, textPaint, slot.maxWidth, TextUtils.TruncateAt.END).toString()
        }
        val coverSlot = slot.cover
        if (coverSlot != null && bmp != null) {
            if (shaderFor !== bmp) {
                shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                shaderFor = bmp
            }
            // i64.java:143-146：封面按「填满槽位」裁切，再移到槽位中心
            val scale = MerchantSlotTable.coverScale(coverSlot, bmp.width, bmp.height)
            shaderMatrix.setScale(scale, scale)
            shaderMatrix.postTranslate(
                coverSlot.centerX - (bmp.width * scale) / 2f,
                coverSlot.centerY - (bmp.height * scale) / 2f,
            )
            shader?.setLocalMatrix(shaderMatrix)
            coverPaint.shader = shader
            coverPaint.alpha = 255
            val radius = MerchantSlotTable.coverRadius(hasLyrics)
            canvas.drawRoundRect(RectF(coverSlot.left, coverSlot.top, coverSlot.right, coverSlot.bottom), radius, radius, coverPaint)
            coverPaint.shader = null
        }
        drawText(canvas, title, slot.titleX, slot.titleY, slot.titleSize, slot.align, MerchantSlotTable.TITLE_COLOR)
        drawText(canvas, artist, slot.artistX, slot.artistY, slot.artistSize, slot.align, MerchantSlotTable.ARTIST_COLOR)
    }

    /** i64.c：以 (x, 中心 Y) 为锚画一行，基线 = 中心 Y − (descent + ascent) / 2。 */
    private fun drawText(canvas: Canvas, text: String, x: Float, centerY: Float, size: Float, align: Paint.Align, color: Int) {
        textPaint.textSize = size
        textPaint.textAlign = align
        textPaint.color = color
        canvas.drawText(text, x, centerY - ((textPaint.descent() + textPaint.ascent()) / 2f), textPaint)
    }

    fun release() {
        shader = null
        shaderFor = null
        cachedSlot = null
    }
}
