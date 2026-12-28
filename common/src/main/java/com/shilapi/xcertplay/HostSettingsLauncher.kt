package com.shilapi.xcertplay

/**
 * 打开系统设置页的候选顺序与兜底。
 *
 * 参照实现依据：
 * - `sz.java:54-70`：悬浮窗授权页依次试 4 个候选（都带 `FLAG_ACTIVITY_NEW_TASK`），成功记
 *   「已打开系统授权页：<action>」并停住；全部失败写日志并 Toast。
 * - `MainActivity.java:51-61`（`j()`）：打开 VPN 设置页，抛异常退到系统设置总页，再失败 Toast。
 *
 * 这里只放纯逻辑与日志原文，Intent 由调用方构造。
 */
internal object HostSettingsLauncher {
    /** 一个候选页：action 加可选 data（`package:<包名>` 这类）。 */
    class Page(val action: String, val data: String? = null)

    const val ACTION_VPN_SETTINGS = "android.settings.VPN_SETTINGS"
    const val ACTION_SETTINGS = "android.settings.SETTINGS"

    private const val ACTION_OVERLAY_PERMISSION = "android.settings.action.MANAGE_OVERLAY_PERMISSION"
    private const val ACTION_APP_DETAILS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    private const val ACTION_MANAGE_APPLICATIONS = "android.settings.MANAGE_APPLICATIONS_SETTINGS"

    /** 参照实现 sz.java:54 的顺序：带包名 → 不带包名的悬浮窗授权页 → 应用详情 → 应用列表。 */
    fun overlayPermissionPages(packageName: String): List<Page> = listOf(
        Page(ACTION_OVERLAY_PERMISSION, "package:$packageName"),
        Page(ACTION_OVERLAY_PERMISSION),
        Page(ACTION_APP_DETAILS, "package:$packageName"),
        Page(ACTION_MANAGE_APPLICATIONS),
    )

    /** VPN 设置两级兜底的候选顺序（参照实现 MainActivity.j()）：VPN 设置页 → 系统设置总页。 */
    val vpnSettingsPages: List<Page> = listOf(Page(ACTION_VPN_SETTINGS), Page(ACTION_SETTINGS))

    /**
     * 依次尝试：[launch] 正常返回算这个候选可用并停在这里，抛异常就换下一个。
     * 参照实现只接 ActivityNotFoundException 与 SecurityException；精简固件上 startActivity 还会抛别的
     * 运行时异常，这里一并当作「这个候选不可用」，否则又会回到点了没反应。
     *
     * @return 第一个可用候选的下标，全失败 -1
     */
    fun launchFirst(count: Int, launch: (index: Int) -> Unit): Int {
        for (index in 0 until count) {
            try {
                launch(index)
                return index
            } catch (_: Exception) {
            }
        }
        return -1
    }

    /** 参照实现 sz.java:64 的成功日志。 */
    fun openedLog(page: Page): String = "已打开系统授权页：${page.action}"

    /** 参照实现 sz.java:69 的全失败日志（含 adb 授权命令）。 */
    fun overlayMissingLog(packageName: String): String =
        "系统设置里找不到悬浮窗开关（固件裁掉了 Settings 页面）；只能一次性 adb 授权：" +
            "appops set $packageName SYSTEM_ALERT_WINDOW allow"
}
