package com.shilapi.xcertplay

/**
 * Ultra 娱乐设置各行的联动启用态与前置条件。
 *
 * 参照实现 `UltraSettingsActivity.m()`（UltraSettingsActivity.java:372-409）与 `j74.b()`（j74.java:71-76）：
 * - 「沉浸式歌词」「Folia 歌词」「显示专辑封面」三行：停车音乐没开就禁用并变半透明；
 * - 「联动双屏」「允许 P 挡」「允许 N 挡」：停车音乐没开、或两种歌词都没开就禁用（`h && (e || w)`）；
 * - Folia 效果选择区只在「停车音乐 + Folia 歌词」都开时可见。
 *
 * 参照实现 `uo2.v()`（uo2.java:511-519）是同一组条件的文案：点这些条目时不满足就不动，条目上显示原因
 * （「先开停车音乐」「先开 Folia 歌词」「先开一种歌词」）。v2 的行是禁用态，原因接在说明文字前面。
 */
internal object UltraSettingsGate {
    const val NEED_PARKED_MUSIC = "先开停车音乐"
    const val NEED_FOLIA_LYRICS = "先开 Folia 歌词"
    const val NEED_LYRICS = "先开一种歌词"

    enum class Key { PARKED_LYRICS, FOLIA_LYRICS, ALBUM_ART, FOLIA_EFFECT, LINKED_LYRICS, IMMERSIVE_P, IMMERSIVE_N }

    /** 歌词样式与专辑封面：停车音乐没开就不能改。 */
    fun lyricStyleEnabled(parkedMusic: Boolean): Boolean = parkedMusic

    /** 允许 P / N 挡与联动双屏：停车音乐开着，且至少开了一种歌词。 */
    fun immersiveEnabled(parkedMusic: Boolean, parkedLyrics: Boolean, foliaLyrics: Boolean): Boolean =
        parkedMusic && (parkedLyrics || foliaLyrics)

    fun foliaEffectVisible(parkedMusic: Boolean, foliaLyrics: Boolean): Boolean = parkedMusic && foliaLyrics

    /**
     * 改某一项之前的前置条件。返回 null 表示可以直接改；否则是 [NEED_PARKED_MUSIC]、
     * [NEED_FOLIA_LYRICS]、[NEED_LYRICS] 之一（参照实现 `uo2.v`）。
     */
    fun blockReason(
        key: Key,
        parkedMusic: Boolean,
        parkedLyrics: Boolean,
        foliaLyrics: Boolean,
    ): String? = when (key) {
        Key.PARKED_LYRICS, Key.FOLIA_LYRICS, Key.ALBUM_ART ->
            if (parkedMusic) null else NEED_PARKED_MUSIC
        Key.FOLIA_EFFECT ->
            if (foliaEffectVisible(parkedMusic, foliaLyrics)) null else NEED_FOLIA_LYRICS
        Key.LINKED_LYRICS, Key.IMMERSIVE_P, Key.IMMERSIVE_N ->
            if (immersiveEnabled(parkedMusic, parkedLyrics, foliaLyrics)) null else NEED_LYRICS
    }

    /** 行被前置条件挡住时，把原因接在说明文字前面。 */
    fun supportWithGate(reason: String?, support: String?): String? =
        if (reason == null) support else "$reason。${support.orEmpty()}".trimEnd('。', ' ')
}

/**
 * 预览区的四个演示标签里，「沉浸歌词」「Folia 歌词」两个点了会存成用户的歌词样式
 * （参照实现 `k74.java:70-85` case 8、`:94-108` case 11：两种歌词互斥）；「导航」「专辑」只切预览。
 *
 * @return `驻车歌词 to Folia 歌词` 的新取值；null 表示这个标签不改样式
 */
internal fun UltraSettingsGate.demoLyricsStyle(tabIndex: Int): Pair<Boolean, Boolean>? = when (tabIndex) {
    2 -> true to false
    3 -> false to true
    else -> null
}
