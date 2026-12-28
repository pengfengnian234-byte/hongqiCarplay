package com.shilapi.xcertplay.ui.ultra

import android.graphics.Paint

/** 参照实现 f64 对应的封面槽位矩形（i64.java:34-45）。 */
internal class MerchantCoverSlot(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

/** 参照实现 g64(封面槽位, 标题 X, 标题中心 Y, 标题字号, 歌手 X, 歌手中心 Y, 歌手字号, 单行最大宽, 对齐)。 */
internal class MerchantCaptionSlot(
    val cover: MerchantCoverSlot?,
    val titleX: Float,
    val titleY: Float,
    val titleSize: Float,
    val artistX: Float,
    val artistY: Float,
    val artistSize: Float,
    val maxWidth: Float,
    val center: Boolean,
) {
    val align: Paint.Align get() = if (center) Paint.Align.CENTER else Paint.Align.LEFT
}

/** 参照实现 i64：歌词下方的小封面与标题 / 歌手槽位，八套按「屏别 × 是否有歌词 × 是否有封面」选。 */
internal object MerchantSlotTable {

    /** i64.java:34-44：四档封面槽位 96 / 128 / 240 / 312 px。 */
    val COVER_LYRICS_INSTRUMENT = MerchantCoverSlot(758f, 520f, 854f, 616f)
    val COVER_LYRICS_MAIN = MerchantCoverSlot(676f, 535f, 804f, 663f)
    val COVER_PANEL_INSTRUMENT = MerchantCoverSlot(840f, 196f, 1080f, 436f)
    val COVER_PANEL_MAIN = MerchantCoverSlot(804f, 150f, 1116f, 462f)

    /** i64.java:47-55。 */
    val LYRICS_INSTRUMENT_COVER = slot(COVER_LYRICS_INSTRUMENT, 884f, 542f, 32f, 884f, 589f, 23f, 450f, center = false)
    val LYRICS_INSTRUMENT_PLAIN = slot(null, 960f, 542f, 32f, 960f, 589f, 23f, 736f, center = true)
    val LYRICS_MAIN_COVER = slot(COVER_LYRICS_MAIN, 842f, 572f, 40f, 844f, 630f, 27f, 820f, center = false)
    val LYRICS_MAIN_PLAIN = slot(null, 960f, 572f, 40f, 960f, 630f, 27f, 1600f, center = true)
    val PANEL_INSTRUMENT_COVER = slot(COVER_PANEL_INSTRUMENT, 960f, 491f, 48f, 960f, 551f, 28f, 736f, center = true)
    val PANEL_INSTRUMENT_PLAIN = slot(null, 960f, 326f, 48f, 960f, 405f, 28f, 736f, center = true)
    val PANEL_MAIN_COVER = slot(COVER_PANEL_MAIN, 960f, 534f, 60f, 960f, 602f, 32f, 1600f, center = true)
    val PANEL_MAIN_PLAIN = slot(null, 960f, 326f, 60f, 960f, 411f, 32f, 1600f, center = true)

    /** i64.java:160-161。 */
    const val TITLE_COLOR = -1249552
    const val ARTIST_COLOR = -5525067

    /** i64.java:126-128：标题为空显示「音乐」。 */
    const val EMPTY_TITLE = "音乐"

    /** i64.java:156：有歌词时封面圆角 14，停车音乐面板 24。 */
    fun coverRadius(hasLyrics: Boolean): Float = if (hasLyrics) 14f else 24f

    /** i64.java:103-113：有歌词用带小封面的四套，没有歌词（停车音乐面板）用大封面的四套。 */
    fun pick(
        side: MerchantLyricMath.Side,
        hasLyrics: Boolean,
        albumEnabled: Boolean,
        hasCover: Boolean,
    ): MerchantCaptionSlot {
        val withCover = albumEnabled && hasCover
        return if (side == MerchantLyricMath.Side.INSTRUMENT) {
            when {
                hasLyrics && withCover -> LYRICS_INSTRUMENT_COVER
                hasLyrics -> LYRICS_INSTRUMENT_PLAIN
                withCover -> PANEL_INSTRUMENT_COVER
                else -> PANEL_INSTRUMENT_PLAIN
            }
        } else {
            when {
                hasLyrics && withCover -> LYRICS_MAIN_COVER
                hasLyrics -> LYRICS_MAIN_PLAIN
                withCover -> PANEL_MAIN_COVER
                else -> PANEL_MAIN_PLAIN
            }
        }
    }

    /** i64.java:143：封面按「填满槽位」的倍数裁切，倍数 = max(槽宽 / 图宽, 槽高 / 图高)。 */
    fun coverScale(slot: MerchantCoverSlot, bmpWidth: Int, bmpHeight: Int): Float =
        maxOf(slot.width / bmpWidth, slot.height / bmpHeight)

    private fun slot(
        cover: MerchantCoverSlot?,
        titleX: Float, titleY: Float, titleSize: Float,
        artistX: Float, artistY: Float, artistSize: Float,
        maxWidth: Float,
        center: Boolean,
    ) = MerchantCaptionSlot(cover, titleX, titleY, titleSize, artistX, artistY, artistSize, maxWidth, center)
}
