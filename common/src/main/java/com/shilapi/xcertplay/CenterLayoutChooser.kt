package com.shilapi.xcertplay

/**
 * 「主屏背景」单选对话框的选项与点击判定。
 *
 * 参照实现 `l9（字节码 540-688）`：当前主题没有主屏布局就不弹；否则首项是「跟随 iPhone」（id 为空串），其后每个
 * centerLayout 一项，名字是 `Wallpaper` 时显示「内置图案」，不展开壁纸；选中项是当前 `center_layout` 在
 * id 列表里的位置（为空就选中「跟随 iPhone」）。
 *
 * 参照实现 `j10（字节码 51-157）`（点击）：先刷新按钮；当前主题必须还是对话框打开时的那一个，否则什么都不写；
 * 非空 id 必须在当前主题的 centerLayouts 里；写入后没有 Toast。
 */
internal object CenterLayoutChooser {
    const val FOLLOW_IPHONE = "跟随 iPhone"
    const val BUILTIN_WALLPAPER = "内置图案"
    private const val WALLPAPER_LAYOUT = "Wallpaper"

    data class Option(val id: String, val label: String)

    fun displayName(layoutName: String): String =
        if (layoutName == WALLPAPER_LAYOUT) BUILTIN_WALLPAPER else layoutName

    /** @param layouts 当前主题的 centerLayouts，元素是 `id to name` */
    fun options(layouts: List<Pair<String, String>>): List<Option> =
        listOf(Option("", FOLLOW_IPHONE)) + layouts.map { (id, name) -> Option(id, displayName(name)) }

    /**
     * 对话框的选项与选中下标。返回 null 表示不弹（参照实现 `l9，字节码 546-548`：当前主题没有主屏布局）。
     *
     * @param currentLayoutId 当前 `center_layout` 偏好值；空串或不在主题里都选中「跟随 iPhone」
     */
    fun selection(layouts: List<Pair<String, String>>, currentLayoutId: String?): Pair<List<Option>, Int>? {
        if (layouts.isEmpty()) return null
        val options = options(layouts)
        val checked = options.indexOfFirst { it.id == currentLayoutId.orEmpty() }.coerceAtLeast(0)
        return options to checked
    }

    /** 对话框开着的时候主题有没有被切走（参照实现 `j10，字节码 83-89`）。 */
    fun themeUnchanged(currentThemeId: String?, openedThemeId: String): Boolean =
        currentThemeId == openedThemeId

    sealed interface Choice {
        /** 把 `center_layout` 写成空串，回到跟随手机。 */
        data object FollowIphone : Choice

        /** 写入这个主屏布局。 */
        data class Layout(val id: String) : Choice

        /** 这次点击什么都不写。 */
        data object Ignore : Choice
    }

    /**
     * 点击第 [which] 项之后做什么。
     *
     * @param currentThemeId 点击时刻重新读到的当前主题 id
     * @param currentLayoutIds 点击时刻当前主题的 centerLayout id
     */
    fun resolve(
        options: List<Option>,
        which: Int,
        openedThemeId: String,
        currentThemeId: String?,
        currentLayoutIds: List<String>,
    ): Choice {
        if (!themeUnchanged(currentThemeId, openedThemeId)) return Choice.Ignore
        val chosen = options.getOrNull(which) ?: return Choice.Ignore
        if (chosen.id.isEmpty()) return Choice.FollowIphone
        return if (currentLayoutIds.contains(chosen.id)) Choice.Layout(chosen.id) else Choice.Ignore
    }
}
