package com.shilapi.xcertplay.ui.ultra

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build

/** 本屏的一个词：排版结果、字形位图、跨帧保留的姿态（参照实现 u64 / i54 + t64）。 */
internal class MerchantLyricRow(val glyph: MerchantLyricMath.Glyph, val raster: MerchantGlyphRaster.Raster) {
    val motion = MerchantMotion()
}

/**
 * 参照实现 x64.b（停车歌词）与 n54.c（Folia）的绘制部分，只认 1920×720 逻辑坐标。
 * 调用方已经画好背景、重染好位图；这里不改裁剪以外的任何状态。
 */
internal object MerchantLyricsPainter {

    /** x64.java:327-328 的 clipOutRect：API 26 以下没有这个调用，用奇偶填充的路径等价替代。 */
    fun clipOut(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            canvas.clipOutRect(left, top, right, bottom)
            return
        }
        val path = Path()
        path.addRect(0f, 0f, 1920f, 720f, Path.Direction.CW)
        path.addRect(left, top, right, bottom, Path.Direction.CW)
        path.fillType = Path.FillType.EVEN_ODD
        canvas.clipPath(path)
    }

    /** n54.f / x64.b:387-393：以 (cx + dx, y + dy) 为中心缩放后画着色位图。 */
    private fun drawWord(canvas: Canvas, row: MerchantLyricRow, paint: Paint, dx: Float, dy: Float, scale: Float, alpha: Int) {
        val bmp = row.raster.tinted
        if (bmp.isRecycled) return
        val save = canvas.save()
        canvas.translate(row.glyph.centerX + dx, row.glyph.y + dy)
        canvas.scale(scale, scale)
        paint.alpha = alpha
        canvas.drawBitmap(bmp, -bmp.width / 2f, -bmp.height / 2f, paint)
        canvas.restoreToCount(save)
    }

    /** n54.java:419-427：DIORAMA 倒影画在词下方「位图高 × 0.42 + y + dy」，纵向压扁一半，透明度 64 × 入场进度。 */
    private fun drawReflection(canvas: Canvas, row: MerchantLyricRow, paint: Paint, dy: Float, entry: Float) {
        val bmp = row.raster.tinted
        if (bmp.isRecycled) return
        val save = canvas.save()
        canvas.translate(row.glyph.centerX, (bmp.height * 0.42f) + row.glyph.y + dy)
        canvas.scale(1f, -0.5f)
        paint.alpha = (64.0f * entry).toInt()
        canvas.drawBitmap(bmp, -bmp.width / 2f, -bmp.height / 2f, paint)
        canvas.restoreToCount(save)
    }

    private fun reset(paint: Paint) {
        paint.colorFilter = null
        paint.shader = null
        paint.alpha = 255
    }

    /**
     * 参照实现 x64.b:314-403。[progress] 给出第 i 个词的逐词进度（没有时间给 null）。
     * 联动态的漂浮大词铺满整屏、透明度 52，并裁掉中间歌词区 (0,220,1920,494) 与下方槽位区 (410,490,1450,705)；
     * 主歌词只有仪表侧裁进版心 (560,220,1360,500)。
     */
    fun parked(
        canvas: Canvas,
        rows: List<MerchantLyricRow>,
        floats: List<Pair<MerchantFloatSlot, MerchantGlyphRaster.Raster>>,
        side: MerchantLyricMath.Side,
        paint: Paint,
        lineMs: Long,
        hasLine: Boolean,
        entryAnim: Boolean,
        progress: (Int) -> Float?,
    ) {
        reset(paint)
        paint.color = -1
        if (rows.isEmpty()) return
        paint.alpha = MerchantParkedLyrics.FLOAT_ALPHA
        val saveFloats = canvas.save()
        clipOut(canvas, 0f, 220f, 1920f, 494f)
        clipOut(canvas, 410f, 490f, 1450f, 705f)
        for ((slot, r) in floats) {
            // 参照实现 x64.java:321-339 画的是着色位图 w64.b，随封面主色重染
            val bmp = r.tinted
            if (!bmp.isRecycled) {
                canvas.drawBitmap(bmp, slot.x - bmp.width / 2f, slot.y - bmp.height / 2f, paint)
            }
        }
        canvas.restoreToCount(saveFloats)

        val saveWords = canvas.save()
        if (side == MerchantLyricMath.Side.INSTRUMENT) {
            canvas.clipRect(560f, 220f, 1360f, 500f)
        }
        val stagger = MerchantParkedLyrics.staggerMs(rows.size)
        for ((i, row) in rows.withIndex()) {
            MerchantParkedLyrics.motion(row.motion, progress(i), hasLine, entryAnim, i, lineMs, stagger)
            drawWord(canvas, row, paint, 0f, row.motion.dy, row.motion.scale, row.motion.alpha)
        }
        canvas.restoreToCount(saveWords)
        reset(paint)
    }

    /**
     * 参照实现 n54.c:240-481。[timed] = 歌词行带逐词时间：此时 LUMI / CAD 走时间轴姿态（n54.d），其余效果照常。
     * [anim] = 在播且有词；PAT 入场完了之后由这里再降成静态。
     */
    fun folia(
        canvas: Canvas,
        rows: List<MerchantLyricRow>,
        scene: MerchantFoliaEffect.Scene?,
        frame: MerchantLyricMath.Box,
        effect: MerchantFoliaFx,
        side: MerchantLyricMath.Side,
        paint: Paint,
        lineMs: Long,
        anim: Boolean,
        timed: Boolean,
        progress: (Int) -> Float?,
    ) {
        reset(paint)
        paint.color = -1
        val saveClip = canvas.save()
        canvas.clipRect(frame.left, frame.top, frame.right, frame.bottom)
        val pivotX = scene?.pivotX ?: 960f
        val pivotY = scene?.pivotY ?: 360f
        if (scene != null) {
            val k = scene.frames[effect.ordinal]
            canvas.translate(k.dx, k.dy)
            canvas.scale(k.scale, k.scale, pivotX, pivotY)
        }
        if (rows.isNotEmpty()) {
            val saveFx = canvas.save()
            canvas.rotate(MerchantFoliaEffect.lineRotation(effect, lineMs, anim), pivotX, pivotY)
            val swing = MerchantFoliaEffect.lineSwing(effect, lineMs, anim)
            val cluster = side == MerchantLyricMath.Side.INSTRUMENT
            val scan = when (effect) {
                MerchantFoliaFx.LUMI -> MerchantFoliaEffect.lumiScan(lineMs, rows.size)
                MerchantFoliaFx.CAD -> MerchantFoliaEffect.cadScan(lineMs, rows.size)
                else -> 0f
            }
            for ((i, row) in rows.withIndex()) {
                val moving = anim && !(effect == MerchantFoliaFx.PAT && MerchantFoliaEffect.entryFinished(rows.size, lineMs))
                val pose = if (timed && (effect == MerchantFoliaFx.LUMI || effect == MerchantFoliaFx.CAD)) {
                    progress(i)?.let { MerchantFoliaEffect.timedPose(it, effect == MerchantFoliaFx.CAD) }
                } else {
                    MerchantFoliaEffect.pose(effect, i, lineMs, moving, cluster, scan)
                }
                if (pose == null) {
                    drawWord(canvas, row, paint, 0f, 0f, 1f, 255)
                } else {
                    drawWord(canvas, row, paint, swing + pose.dx, pose.dy, pose.scale, pose.alpha)
                }
                // 静止时（暂停）倒影照画，透明度 64、不偏移（参照实现 fE5 = 1、波浪 = 0）
                if (effect == MerchantFoliaFx.DIORAMA) {
                    drawReflection(canvas, row, paint, pose?.dy ?: 0f, pose?.entry ?: 1f)
                }
            }
            canvas.restoreToCount(saveFx)
        }
        canvas.restoreToCount(saveClip)
        reset(paint)
    }
}
