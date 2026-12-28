package com.shilapi.xcertplay.ui.ultra

import java.text.Normalizer
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 参照实现 v64(x, y, size, angle)：联动态三个漂浮大词的槽位（x64.java:57）。 */
internal class MerchantFloatSlot(val x: Float, val y: Float, val size: Float, val angleDeg: Float)

/** 参照实现 b84(a = 起始毫秒, b = 结束毫秒, c = 文本)：一行里的一个逐词片段。 */
internal class MerchantLyricSegment(val startMs: Long, val endMs: Long, val text: String)

/** 参照实现 t64(offsetY, scale, opacity)：一个词的姿态，跨帧保留。 */
internal class MerchantMotion(var dy: Float = 0f, var scale: Float = 1f, var alpha: Int = 255)

/** 停车歌词 x64 的纯逻辑：漂浮大词槽位与选词、逐词时间轴、入场与漂浮姿态、裁剪矩形。 */
internal object MerchantParkedLyrics {

    /** x64.java:57：(250,145) 88px −2°、(1240,150) 110px +3°、(1750,590) 90px −2°。 */
    val FLOAT_SLOTS = listOf(
        MerchantFloatSlot(250f, 145f, 88f, -2f),
        MerchantFloatSlot(1240f, 150f, 110f, 3f),
        MerchantFloatSlot(1750f, 590f, 90f, -2f),
    )

    /** x64.java:322：漂浮大词透明度 52 / 255。 */
    const val FLOAT_ALPHA = 52

    /** x64.java:327-328：漂浮大词裁掉中间歌词区与下方案位区。 */
    val FLOAT_CUTOUT_LYRICS = floatArrayOf(0f, 220f, 1920f, 494f)
    val FLOAT_CUTOUT_CAPTION = floatArrayOf(410f, 490f, 1450f, 705f)

    /** x64.java:342-344：只有仪表侧把主歌词裁进版心。 */
    val INSTRUMENT_LYRICS_CLIP = floatArrayOf(560f, 220f, 1360f, 500f)

    /** x64.java:313：错峰间隔 min(75, 800 / max(本屏词数, 1))，float 运算。 */
    fun staggerMs(count: Int): Float = min(75f, 800f / max(1, count))

    /**
     * x64.java:192-210：联动时取主屏侧、非空白的字，第 i 个槽位用第 `(词数 × i) / 3` 个。
     * 主屏没有任何可用的字时返回空表（参照实现会因下标越界抛异常，这里降级为不画）。
     */
    fun floatWordTexts(mainWords: List<String>): List<String> {
        if (mainWords.isEmpty()) return emptyList()
        return FLOAT_SLOTS.indices.map { i -> mainWords[(mainWords.size * i) / 3] }
    }

    /**
     * x64.java:345-385：一个词这一帧的姿态。
     * [progress] 非空（该词有逐词时间）→ sin = max(0, sin(πp))：上浮 6px、放大 6%、透明度 p × 145 + 110；
     * 否则有歌词行（只是没有逐词时间）→ 静止；否则 [entryAnim] 时按序号错开入场并漂浮；其余情况保持 [m] 原值。
     */
    fun motion(
        m: MerchantMotion,
        progress: Float?,
        hasLine: Boolean,
        entryAnim: Boolean,
        index: Int,
        lineMs: Long,
        stagger: Float,
    ): MerchantMotion {
        if (progress != null) {
            val sn = max(0f, sin((progress * PI).toDouble()).toFloat())
            m.dy = -6f * sn
            m.scale = sn * 0.06f + 1f
            m.alpha = (progress * 145f + 110f).toInt()
        } else if (hasLine) {
            m.dy = 0f
            m.scale = 1f
            m.alpha = 255
        } else if (entryAnim) {
            val e = MerchantLyricMath.smoothstep((lineMs - index * stagger) / 320f)
            val fl = MerchantLyricMath.parkedFloat(index, lineMs)
            m.dy = (1f - e) * 6f + 7f * fl
            m.scale = (fl * 0.06f + 1f) * (0.05f * e + 0.95f)
            m.alpha = (255f * e).toInt()
        }
        return m
    }

    /** x64.java:405：还在动画 = 在播且有词且（没有歌词行，或歌词行带逐词时间），或封面主色正在过渡。 */
    fun animating(playing: Boolean, hasWords: Boolean, hasLine: Boolean, hasWordTiming: Boolean, tintFading: Boolean): Boolean =
        (playing && hasWords && (!hasLine || hasWordTiming)) || tintFading

    /** 节拍判定（r64.getLyricsAnimating）用：这一行的逐词时间能不能对上显示文本。 */
    fun lineHasTiming(text: String, segments: List<MerchantLyricSegment>): Boolean =
        MerchantWordTiming.hasTiming(MerchantWordTiming.mapUnits(MerchantLyricMath.units(text), segments))
}

/** 参照实现 wo(z74) 构造器与 wo.v：逐词片段 → 显示文本字素簇的对齐，以及逐词进度（词时长来源）。 */
internal object MerchantWordTiming {

    private val EMPTY = IntArray(0)

    /**
     * wo.java:47-165：返回每个字素簇对应的片段序号（−1 = 该簇没有时间）。
     * 任一步对不上（片段时间非法、簇数不等、簇内容不等、簇跨越两个片段）就返回空表 —— 参照实现此时整行不做时间轴动画。
     *
     * @param units 显示文本按字素簇切好的单元（io2.d(io2.H(行文本))，即排版用的同一份）
     * @param segments 该行的逐词片段，按顺序拼接后应等于行文本
     */
    fun mapUnits(units: List<String>, segments: List<MerchantLyricSegment>): IntArray {
        if (segments.isEmpty() || units.isEmpty()) return EMPTY
        // 步骤 1：片段按字符拼接，记下每个字符属于第几个片段
        val joined = StringBuilder()
        val perChar = ArrayList<Int>()
        for (si in segments.indices) {
            val seg = segments[si]
            if (seg.startMs < 0 || seg.endMs < seg.startMs || seg.text.length > 131072 - joined.length) return EMPTY
            joined.append(seg.text)
            repeat(seg.text.length) { perChar.add(si) }
        }
        // 步骤 2-3：去掉首尾空白，连续空白（空格、\t \n \x0B \f \r）压成一个空格，空白字符不记片段
        val start = firstNonBlank(joined)
        val end = lastNonBlank(joined)
        val squeezed = StringBuilder()
        val squeezedOwner = ArrayList<Int>()
        var prevBlank = false
        for (i in start until end) {
            val ch = joined[i]
            val blank = ch == ' ' || (ch in '\t'..'\r')
            if (blank && prevBlank) continue
            squeezed.append(if (blank) ' ' else ch)
            squeezedOwner.add(if (blank) -1 else perChar[i])
            prevBlank = blank
        }
        // 步骤 4：两边的字素簇必须一一对应（NFC 归一化后相等）
        val squeezedUnits = MerchantLyricMath.splitUnits(squeezed.toString())
        if (squeezedUnits.size != units.size) return EMPTY
        val out = IntArray(units.size)
        out.fill(-1)
        var offset = 0
        for (i in units.indices) {
            val su = squeezedUnits[i]
            if (nfc(su) != nfc(units[i])) return EMPTY
            val owner = squeezedOwner[offset]
            if (owner >= 0) {
                var same = true
                for (k in offset until offset + su.length) {
                    if (squeezedOwner[k] != owner) {
                        same = false
                        break
                    }
                }
                if (same) out[i] = owner
            }
            offset += su.length
        }
        return out
    }

    /** wo.Y：任一簇有时间，才算这一行带时间轴。 */
    fun hasTiming(map: IntArray): Boolean = map.any { it >= 0 }

    /**
     * wo.v(j, i)：第 [index] 个簇在行内第 [lineMs] 毫秒的进度。该簇没有时间 → null；
     * 还没开始 → 0，已经唱完 → 1，否则 (j − 起始) / (结束 − 起始) 的浮点除法（wo，字节码 2735-2741）。
     */
    fun progress(map: IntArray, segments: List<MerchantLyricSegment>, index: Int, lineMs: Long): Float? {
        if (index < 0 || index >= map.size || map[index] < 0) return null
        val seg = segments[map[index]]
        if (lineMs < seg.startMs) return 0f
        if (lineMs >= seg.endMs) return 1f
        return ((lineMs - seg.startMs).toDouble() / (seg.endMs - seg.startMs).toDouble()).toFloat()
    }

    private fun firstNonBlank(s: CharSequence): Int {
        var i = 0
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    private fun lastNonBlank(s: CharSequence): Int {
        var i = s.length
        while (i > 0 && s[i - 1].isWhitespace()) i--
        return i
    }

    private fun nfc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC)
}
