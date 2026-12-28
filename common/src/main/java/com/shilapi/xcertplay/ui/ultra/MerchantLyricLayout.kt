package com.shilapi.xcertplay.ui.ultra

import kotlin.math.PI
import kotlin.math.ceil

// ─── 参照实现渲染的纯算术层（e64 / b64 / w54 / x64）：逐词排版与停车歌词姿态 ───
// 常量都是参照实现字面量；判定结构（任一角点出框即 false）对照参照实现 e64（字节码 983-1612）核对过。
// 单测在 MerchantLyricLayoutTest / MerchantParkedLyricsTest。View 只负责量字宽和画位图。
internal object MerchantLyricMath {

    /** 参照实现 w54：X = INSTRUMENT（仪表），Y = MAIN（主屏）。 */
    enum class Side { INSTRUMENT, MAIN }

    /** 参照实现 b64：安全区、基准字号、单行可读宽、单行基线 Y、两行时首行 / 次行基线 Y。 */
    class Box(
        val left: Float, val top: Float, val right: Float, val bottom: Float,
        val cap: Float, val readingWidth: Float, val singleY: Float, val firstY: Float, val secondY: Float,
    )

    /** 参照实现 e64.java:11。 */
    val BOX_INSTRUMENT = Box(560f, 220f, 1360f, 500f, 90f, 680f, 356f, 292f, 419f)

    /** 参照实现 e64.java:12。 */
    val BOX_MAIN = Box(100f, 140f, 1820f, 520f, 130f, 1600f, 350f, 259f, 425f)

    fun box(side: Side): Box = if (side == Side.INSTRUMENT) BOX_INSTRUMENT else BOX_MAIN

    /** 字形度量：实现方用参照实现的 Paint（sans-serif-medium）量；单测里用假的。 */
    interface Measurer {
        fun width(text: String, size: Float): Float
        fun lineHeight(size: Float): Float
    }

    /** 一行：单元区间 [first, last) 与基线 Y。 */
    class LineSpan(val first: Int, val last: Int, val y: Float)

    /** 排好的一个字：中心 X、字号、在整行单元里的序号、基线 Y。 */
    class Glyph(val text: String, val centerX: Float, val size: Float, val index: Int, val y: Float, val side: Side)

    class Plan(val size: Float, val spans: List<LineSpan>, val glyphs: List<Glyph>)

    private const val UNIT_GAP = 0.06666667f     // 字距 = 字号 / 15（这里是字号 1.0 时的值）
    private const val FIT_ANGLE = 0.038397245f   // 角点校验的旋转角（弧度）
    private val WHITESPACE_RUN = Regex("\\s+")

    /** 参照实现 e64.g：标点 / 空白。 */
    private val PUNCT_OR_SPACE = Regex("[\\s\\p{P}]+")

    /** 参照实现 io2.H：trim 后把连续空白压成一个空格。 */
    fun normalizeText(text: String): String = text.trim().replace(WHITESPACE_RUN, " ")

    /** 参照实现 io2.d：整体 trim 后按字素簇逐个切，不过滤、不逐个 trim —— 空格和标点各成一个单元。 */
    fun splitUnits(text: String): List<String> {
        val trimmed = text.trim()
        val out = ArrayList<String>()
        if (trimmed.isEmpty()) return out
        val it = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        it.setText(trimmed)
        var start = it.first()
        while (true) {
            val end = it.next()
            if (end == java.text.BreakIterator.DONE) break
            out.add(trimmed.substring(start, end))
            start = end
        }
        return out
    }

    /** 断点前一单元是不是标点 / 空白。 */
    fun isPunctOrSpace(unit: String): Boolean = PUNCT_OR_SPACE.matches(unit)

    fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v

    /** smoothstep：e 夹到 [0,1] 后 3e² − 2e³。 */
    fun smoothstep(e: Float): Float {
        val s = clamp01(e)
        return (3f - 2f * s) * s * s
    }

    /** 参照实现 x64.java:376：sin(idx × 0.65 + ((行内毫秒 % 16000) / 1000.0f) × π / 2)，括号里是 long / float 的 float 除法。 */
    fun parkedFloat(index: Int, lineMs: Long): Float =
        kotlin.math.sin((index * 0.65 + ((lineMs % 16000L) / 1000.0f).toDouble() * PI / 2.0)).toFloat()

    private fun breakCost(prefix: FloatArray, whole: Float, k: Int): Float =
        kotlin.math.max(prefix[k], whole - prefix[k]) - UNIT_GAP

    /**
     * 参照实现 e64.d：断行。单行条件 `n <= 1 || 探测总宽 <= 可读宽`；否则在 [1, n) 取两行代价最小的断点
     * （代价 = max(prefix[k], prefix[n] - prefix[k]) - 0.06666667，并列取先出现的）；
     * 若「断点前一单元是标点 / 空白」的最小代价断点代价 <= 最优 × 1.4，改用它。
     */
    fun planLines(units: List<String>, box: Box, m: Measurer): List<LineSpan> {
        val n = units.size
        if (n <= 1) return listOf(LineSpan(0, n, box.singleY))
        val probe = 0.88f * box.cap
        var total = 0.0
        for (unit in units) total += (probe / 15f + m.width(unit, probe)).toDouble()
        if (total.toFloat() - probe / 15f <= box.readingWidth) return listOf(LineSpan(0, n, box.singleY))
        val prefix = FloatArray(n + 1)
        for (i in 0 until n) {
            prefix[i + 1] = UNIT_GAP + kotlin.math.max(m.width(units[i], 1f), 0.15f) + prefix[i]
        }
        val whole = prefix[n]
        var best = 1
        var bestCost = breakCost(prefix, whole, 1)
        var punctBest = -1
        var punctCost = 0f
        for (k in 1 until n) {
            val cost = breakCost(prefix, whole, k)
            if (cost < bestCost) {
                bestCost = cost
                best = k
            }
            if (isPunctOrSpace(units[k - 1]) && (punctBest < 0 || cost < punctCost)) {
                punctCost = cost
                punctBest = k
            }
        }
        if (punctBest >= 0 && punctCost <= bestCost * 1.4f) best = punctBest
        return listOf(LineSpan(0, best, box.firstY), LineSpan(best, n, box.secondY))
    }

    /** 参照实现 e64.a：字号 size 下整行能否放进安全区 —— 每个字的两外角点与 8 个旋转角点都要在框内。 */
    fun fits(units: List<String>, spans: List<LineSpan>, size: Float, box: Box, m: Measurer): Boolean {
        val n = units.size
        if (n == 0 || spans.isEmpty()) return false
        val widths = FloatArray(n)
        val slots = FloatArray(n)
        for (i in 0 until n) {
            widths[i] = kotlin.math.max(m.width(units[i], size), 0.15f * size)
            slots[i] = size / 15f + widths[i]
        }
        val halfGlyph = ceil(m.lineHeight(size) + 16f) / 2f
        val halfHeight = 1.25f * halfGlyph
        val padTop = kotlin.math.max(8f + halfHeight, 1.02f * halfGlyph + 14f)
        val padBottom = maxOf(halfHeight, halfGlyph + 26f, 1.34f * halfGlyph + 10f)
        val midY = (spans.first().y + spans.last().y) / 2f
        for (span in spans) {
            var sum = 0f
            for (i in span.first until span.last) sum += slots[i]
            var x = 960f - (sum - size / 15f) / 2f
            for (i in span.first until span.last) {
                val cx = widths[i] / 2f + x
                val halfBmp = ceil(widths[i] + 16f) / 2f
                val padX = maxOf(halfBmp * 1.25f, 0.95f * halfBmp + 60f, 36f + halfBmp)
                if (!inBox(box, cx - padX, span.y - padTop) || !inBox(box, cx + padX, span.y + padBottom)) return false
                for (angle in floatArrayOf(-FIT_ANGLE, FIT_ANGLE)) {
                    val c = kotlin.math.cos(angle.toDouble()).toFloat()
                    val s = kotlin.math.sin(angle.toDouble()).toFloat()
                    for (px in floatArrayOf(cx - halfBmp, cx + halfBmp)) {
                        for (py in floatArrayOf(span.y - halfGlyph - 3f, span.y + halfGlyph + 9f)) {
                            val rx = px - 960f
                            val ry = py - midY
                            if (!inBox(box, 960f + rx * c - ry * s, midY + ry * c + rx * s)) return false
                        }
                    }
                }
                x += slots[i]
            }
        }
        return true
    }

    private fun inBox(box: Box, x: Float, y: Float): Boolean =
        x >= box.left + 1f && x <= box.right - 1f && y >= box.top + 1f && y <= box.bottom - 1f

    /**
     * 参照实现 e64.java:141-176：先按基准字号断行；放不下就把字号二分 20 次（区间固定用第一次的断行，不重断），
     * 最终字号取 lo；再按 w = max(量宽, 0.15 × 字号)、槽宽 = 字号 / 15 + w 居中排字。
     */
    fun plan(units: List<String>, side: Side, m: Measurer): Plan {
        val safe = box(side)
        val spans = planLines(units, safe, m)
        var size = safe.cap
        if (!fits(units, spans, size, safe, m)) {
            var lo = 0f
            var hi = safe.cap
            repeat(20) {
                val mid = (lo + hi) / 2f
                if (fits(units, spans, mid, safe, m)) lo = mid else hi = mid
            }
            size = lo
        }
        val widths = FloatArray(units.size)
        val slots = FloatArray(units.size)
        for (i in units.indices) {
            widths[i] = kotlin.math.max(m.width(units[i], size), 0.15f * size)
            slots[i] = size / 15f + widths[i]
        }
        val glyphs = ArrayList<Glyph>(units.size)
        for (span in spans) {
            var sum = 0f
            for (i in span.first until span.last) sum += slots[i]
            var x = 960f - (sum - size / 15f) / 2f
            for (i in span.first until span.last) {
                glyphs.add(Glyph(units[i], widths[i] / 2f + x, size, i, span.y, side))
                x += slots[i]
            }
        }
        return Plan(size, spans, glyphs)
    }

    /** 参照实现 e64.c：一行文本的单元（io2.H 归一后按字素簇切）。 */
    fun units(text: String): List<String> = splitUnits(normalizeText(text))

    /**
     * 参照实现 e64.c(text, z)：按（归一化文本, 是否双屏）排版。只排仪表版心；[dual]（联动开）时再排一份主屏版心，
     * 两份拼在一起、仪表在前。文本为空返回空表。
     */
    fun planBoth(text: String, dual: Boolean, m: Measurer): List<Glyph> {
        val units = units(text)
        if (units.isEmpty()) return emptyList()
        val out = ArrayList<Glyph>(units.size * 2)
        out.addAll(plan(units, Side.INSTRUMENT, m).glyphs)
        if (dual) out.addAll(plan(units, Side.MAIN, m).glyphs)
        return out
    }
}
