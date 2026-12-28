package com.shilapi.xcertplay.ui.ultra

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import com.carup.car.ultra.OnlineLyricsClient

/**
 * 参照实现 r64.onDraw 歌词分支的自绘复刻（1920×720 逻辑坐标）：停车歌词 x64.b / Folia n54.c 二选一，
 * 前面铺封面模糊背景（x64.c），后面画标题与歌手小槽位（i64.b）。
 * 判定与算式都在 MerchantLyricMath / MerchantFoliaEffect / MerchantParkedLyrics / MerchantCoverTint（有单测）；
 * 本类只做：换行时重建位图、换封面时取色、每帧重染、按节拍 postInvalidateDelayed。
 */
internal class MerchantLyricsView(context: Context) : View(context) {

    /** 一帧的输入。[positionMs] 是媒体播放位置，配合 [playing] 在 View 内自己往前推。 */
    class State(
        val folia: Boolean = false,
        val side: MerchantLyricMath.Side = MerchantLyricMath.Side.INSTRUMENT,
        val line: OnlineLyricsClient.LyricLine? = null,
        val positionMs: Long = 0L,
        val playing: Boolean = true,
        /**
         * 位置采样：[MerchantLyricsClock.Sample.positionMs] 是在 [MerchantLyricsClock.Sample.atMs] 读到的，
         * 给了就按它往前推（参照实现 q64.d 的采样时刻）；没给时退回「绑定时刻的位置」。
         */
        val sample: MerchantLyricsClock.Sample? = null,
        /** 曲目总时长（毫秒），大于 0 时行内位置封顶到它（参照实现 p64.b）。 */
        val durationMs: Long = 0L,
        /** 歌词联动开（参照实现 x64.b 的 z2）：两屏都排版、背景取半幅、主屏侧画漂浮大词。 */
        val linked: Boolean = false,
        val effect: MerchantFoliaFx = MerchantFoliaFx.FUME,
        val cover: Bitmap? = null,
        val title: String = "",
        val artist: String = "",
        val albumEnabled: Boolean = false,
        /** 是否铺封面背景并画标题槽位；预览卡传 false，只看词。 */
        val decorated: Boolean = true,
    )

    private var state = State()
    private var sample: MerchantLyricsClock.Sample? = null

    private val raster = MerchantGlyphRaster()
    private val tint = MerchantCoverTint.Tint()
    private val bgPaint = Paint(MerchantGlyphRaster.PAINT_FLAGS)
    private val wordPaint = Paint(MerchantGlyphRaster.PAINT_FLAGS)
    private val caption = MerchantCaptionPainter()

    private var bgFull: Bitmap? = null
    private var bgFor: Bitmap? = null
    private var bgBrightest = -16777216

    private var rowKey: Triple<String, Boolean, Boolean>? = null
    private var timingFor: OnlineLyricsClient.LyricLine? = null
    private var rows: List<MerchantLyricRow> = emptyList()
    private var floats: List<Pair<MerchantFloatSlot, MerchantGlyphRaster.Raster>> = emptyList()
    private var scene: MerchantFoliaEffect.Scene? = null
    private var segments: List<MerchantLyricSegment> = emptyList()
    private var timingMap = IntArray(0)

    private val refresh = Runnable { invalidate() }

    fun bind(next: State) {
        val now = SystemClock.elapsedRealtime()
        // 锚点只跟位置采样走。改前换行也会把旧快照重新绑到此刻，行内进度因此滞后。
        sample = next.sample
            ?: if (next.positionMs != sample?.positionMs || next.playing != state.playing) {
                MerchantLyricsClock.Sample(next.positionMs, now)
            } else {
                sample
            }
        state = next
        invalidate()
    }

    /** 参照实现 x64.v / n54.v：歌词行带逐词时间轴。 */
    private val timed: Boolean get() = state.line != null && MerchantWordTiming.hasTiming(timingMap)

    /** 参照实现 r64.d：行内毫秒 = 当前行内播放位置 − 行开始时间，负数取 0；位置按采样时刻外推并封顶到时长。 */
    private fun lineMs(): Long {
        val s = state
        val line = s.line ?: return 0L
        return MerchantLyricsClock.lineMs(sample, SystemClock.elapsedRealtime(), s.playing, s.durationMs, line.timeMs)
    }

    /** 参照实现 x64.b:91-245 / n54.c:193-239、:512-641：文本、联动或模式变了才回收位图重排；歌词行对象变了才重建时间轴。 */
    private fun rebuildIfNeeded() {
        val s = state
        val text = MerchantLyricMath.normalizeText(s.line?.text ?: "")
        val key = Triple(text, s.linked, s.folia)
        if (key != rowKey) {
            rowKey = key
            raster.release()
            // Folia 只排当前这一屏（n54.c 的 z = false）；停车歌词按联动开关排一屏或两屏（e64.c 的 z）
            val plan = if (s.folia) {
                MerchantLyricMath.plan(MerchantLyricMath.units(text), s.side, raster.measurer).glyphs
            } else {
                MerchantLyricMath.planBoth(text, s.linked, raster.measurer)
            }
            rows = plan.filter { it.side == s.side }.map { MerchantLyricRow(it, raster.glyph(it.text, it.size)) }
            floats = if (!s.folia && s.linked && s.side == MerchantLyricMath.Side.MAIN) {
                val texts = MerchantParkedLyrics.floatWordTexts(
                    plan.filter { it.side == MerchantLyricMath.Side.MAIN && it.text.isNotBlank() }.map { it.text },
                )
                MerchantParkedLyrics.FLOAT_SLOTS.zip(texts).map { (slot, word) ->
                    slot to raster.floatWord(word, slot.size, slot.angleDeg)
                }
            } else {
                emptyList()
            }
            scene = if (s.folia && rows.isNotEmpty()) {
                val frameBox = MerchantLyricMath.box(s.side)
                MerchantFoliaEffect.scene(
                    rows.map {
                        MerchantFoliaEffect.WordBox(it.glyph.centerX, it.glyph.y, it.raster.tinted.width.toFloat(), it.raster.tinted.height.toFloat())
                    },
                    MerchantFoliaEffect.Bounds(frameBox.left, frameBox.top, frameBox.right, frameBox.bottom),
                    s.side == MerchantLyricMath.Side.INSTRUMENT,
                )
            } else {
                null
            }
        }
        if (timingFor !== s.line) {
            timingFor = s.line
            segments = s.line?.words?.map { MerchantLyricSegment(it.startMs, it.endMs, it.text) } ?: emptyList()
            val units = rows.map { it.glyph.text }
            timingMap = MerchantWordTiming.mapUnits(units, segments)
        }
    }

    /** 参照实现 x64.c：封面变了才重建 384×72 背景并取色（v54.d）；联动时仪表取左半幅、主屏取右半幅。 */
    private fun drawBackground(canvas: Canvas, now: Long) {
        val src = state.cover
        if (bgFor !== src || bgFull == null) {
            bgFull?.recycle()
            bgFull = buildBlurredAlbumBackground(src)
            bgFor = src
            val bg = bgFull
            if (bg != null) {
                val pixels = IntArray(bg.width * bg.height)
                bg.getPixels(pixels, 0, bg.width, 0, 0, bg.width, bg.height)
                bgBrightest = MerchantCoverTint.brightest(pixels)
                val samples = if (src == null || src.isRecycled) IntArray(0) else MerchantCoverTint.sample32(src.width, src.height) { x, y -> src.getPixel(x, y) }
                MerchantCoverTint.update(tint, samples, bgBrightest, now)
            }
        }
        bgPaint.colorFilter = null
        bgPaint.shader = null
        bgPaint.color = -1
        bgPaint.alpha = 255
        val bg = bgFull ?: return
        val left = if (state.linked && state.side == MerchantLyricMath.Side.MAIN) 192 else 0
        val right = if (state.linked && state.side == MerchantLyricMath.Side.INSTRUMENT) 192 else 384
        canvas.drawBitmap(bg, Rect(left, 0, right, 72), FULL_SCREEN, bgPaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.elapsedRealtime()
        rebuildIfNeeded()
        val save = canvas.save()
        // 参照实现 r64.java:625-627：等比缩放到 1920×720 并居中
        val scale = minOf(width / 1920f, height / 720f)
        canvas.translate((width - 1920f * scale) / 2f, (height - 720f * scale) / 2f)
        canvas.scale(scale, scale)
        if (state.decorated) drawBackground(canvas, now)
        // 参照实现 v54.b 是 c(lerp(...))——过渡的每一帧都按背景最亮色保证对比度 ≥ 4.5，
        // 改前只保证了起点与终点两个颜色。
        raster.tint(MerchantCoverTint.ensureContrast(MerchantCoverTint.current(tint, now), bgBrightest))
        // 参照实现每帧只在开头取一次行内时钟 j，整帧各处共用
        val ms = lineMs()
        val timing = timingMap
        val segs = segments
        val progress: (Int) -> Float? = { MerchantWordTiming.progress(timing, segs, it, ms) }
        val anim = state.playing && rows.isNotEmpty()
        if (state.folia) {
            MerchantLyricsPainter.folia(canvas, rows, scene, MerchantLyricMath.box(state.side), state.effect, state.side, wordPaint, ms, anim, timed, progress)
        } else {
            MerchantLyricsPainter.parked(canvas, rows, floats, state.side, wordPaint, ms, state.line != null, anim, progress)
        }
        if (state.decorated) {
            caption.draw(canvas, state.side, rows.isNotEmpty(), state.albumEnabled, state.cover, state.title, state.artist)
        }
        canvas.restoreToCount(save)
        removeCallbacks(refresh)
        val fading = MerchantCoverTint.fading(tint, now)
        val lyricsAnimating = MerchantParkedLyrics.animating(anim, rows.isNotEmpty(), state.line != null, timed, fading)
        if (isAttachedToWindow && isShown && windowVisibility == VISIBLE) {
            // r64.java:629-633：歌词在动 50ms 一帧，否则 250ms
            postDelayed(refresh, if (lyricsAnimating || fading) 50L else 250L)
        }
    }

    override fun onDetachedFromWindow() {
        // 参照实现 r64.onDetachedFromWindow：停刷新、回收全部位图；重新挂上时由 rowKey / bgFor 为空触发重建
        removeCallbacks(refresh)
        raster.release()
        bgFull?.recycle()
        bgFull = null
        bgFor = null
        caption.release()
        rowKey = null
        timingFor = null
        super.onDetachedFromWindow()
    }

    companion object {
        private val FULL_SCREEN = RectF(0f, 0f, 1920f, 720f)
    }
}
