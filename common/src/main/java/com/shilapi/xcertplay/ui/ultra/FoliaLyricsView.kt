package com.shilapi.xcertplay.ui.ultra

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.carup.car.ultra.OnlineLyricsClient

/**
 * 参照实现 n54.c（Folia 逐词）的 v2 入口：实际绘制在 [MerchantLyricsView]（1920×720 逻辑坐标自绘）。
 * 字号不再由调用方给 —— 参照实现由 e64 排版器按版心自适应；
 * [fontSizeSp] 只为兼容既有调用点保留，不参与绘制。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun FoliaWordLyricsStage(
    line: OnlineLyricsClient.LyricLine?,
    elapsedMs: Long,
    effectId: Int,
    isClusterSide: Boolean,
    fontSizeSp: Float = 27f,
    animating: Boolean = true,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx -> MerchantLyricsView(ctx) },
        update = { view ->
            // 仪表侧按仪表版心、中控侧按主屏版心；预览卡不铺封面背景与标题槽位
            view.bind(
                MerchantLyricsView.State(
                    folia = true,
                    side = if (isClusterSide) MerchantLyricMath.Side.INSTRUMENT else MerchantLyricMath.Side.MAIN,
                    line = line,
                    positionMs = elapsedMs,
                    playing = animating,
                    effect = MerchantFoliaFx.of(effectId) ?: MerchantFoliaFx.FUME,
                    decorated = false,
                ),
            )
        },
    )
}

/**
 * Exact reference implementation `n54.java:148-166` + `zp2.java:39-86` blurred split album background:
 *   96x24 mutable ARGB_8888 -> 2-pass separable box blur (radius=5) -> 384x72 black canvas
 *   + -1207959552 dark scrim -> cropped left half (cluster) or right half (center).
 */
fun buildBlurredSplitAlbumBitmap(source: Bitmap?, leftHalf: Boolean): Bitmap? {
    if (source == null || source.isRecycled || source.width < 4 || source.height < 4) {
        return null
    }
    return try {
        val fullBg = buildBlurredAlbumBackground(source)
        val halfW = 192
        val xStart = if (leftHalf) 0 else halfW
        val out = Bitmap.createBitmap(fullBg, xStart, 0, halfW, 72)
        if (out != fullBg && !fullBg.isRecycled) {
            fullBg.recycle()
        }
        out
    } catch (_: Throwable) {
        null
    }
}

/**
 * 参照实现 x64.java:253-309 / n54.java:148-166：整幅 384×72 的封面模糊背景。
 * 没有封面（或封面过小、出错）时是纯黑 + 蒙版 `0xB8000000`，参照实现同样拿这张图去取背景最亮像素。
 */
internal fun buildBlurredAlbumBackground(source: Bitmap?): Bitmap {
    val fullBg = Bitmap.createBitmap(384, 72, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(fullBg)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    c.drawColor(AndroidColor.BLACK)
    val blurred = blurCover(source)
    if (blurred != null) {
        c.drawBitmap(blurred, null, RectF(0f, 0f, 384f, 72f), paint)
        if (!blurred.isRecycled) blurred.recycle()
    }
    paint.color = -1207959552 // Exact reference implementation 0xB8000000 scrim
    c.drawRect(Rect(0, 0, 384, 72), paint)
    return fullBg
}

/** 封面缩到 96×24 后做两遍半径 5 的可分离盒式模糊（zp2.java:39-86）；不可用时返回 null。 */
private fun blurCover(source: Bitmap?): Bitmap? {
    if (source == null || source.isRecycled || source.width < 4 || source.height < 4) return null
    return try {
        val scaled = Bitmap.createScaledBitmap(source, 96, 24, true)
        val blurBmp = if (scaled.config == Bitmap.Config.ARGB_8888 && scaled.isMutable) {
            scaled
        } else {
            val copy = scaled.copy(Bitmap.Config.ARGB_8888, true)
            if (scaled != source && !scaled.isRecycled) scaled.recycle()
            copy
        }
        applySeparableBoxBlur(blurBmp, radius = 5, passes = 2)
        blurBmp
    } catch (_: Throwable) {
        null
    }
}

private fun applySeparableBoxBlur(bitmap: Bitmap, radius: Int, passes: Int) {
    val w = bitmap.width
    val h = bitmap.height
    var src = IntArray(w * h)
    bitmap.getPixels(src, 0, w, 0, 0, w, h)
    val kernel = radius * 2 + 1
    for (pass in 0 until passes) {
        // Horizontal pass
        val horiz = IntArray(w * h)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var r = 0; var g = 0; var b = 0
                for (dx in -radius..radius) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    val px = src[rowOff + sx]
                    r += AndroidColor.red(px)
                    g += AndroidColor.green(px)
                    b += AndroidColor.blue(px)
                }
                horiz[rowOff + x] = AndroidColor.rgb(r / kernel, g / kernel, b / kernel)
            }
        }
        // Vertical pass
        val vert = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0; var g = 0; var b = 0
                for (dy in -radius..radius) {
                    val sy = (y + dy).coerceIn(0, h - 1)
                    val px = horiz[sy * w + x]
                    r += AndroidColor.red(px)
                    g += AndroidColor.green(px)
                    b += AndroidColor.blue(px)
                }
                vert[y * w + x] = AndroidColor.rgb(r / kernel, g / kernel, b / kernel)
            }
        }
        src = vert
    }
    bitmap.setPixels(src, 0, w, 0, 0, w, h)
}
