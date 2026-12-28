package com.shilapi.xcertplay

/**
 * 「自动确认 USB 权限」的无障碍引导。
 *
 * 参照实现依据：
 * - `d10.java:49-88`、`d10（字节码 161-201）`：开关打开而无障碍服务还没开时，开关先弹回，再弹三按钮说明对话框；
 *   关闭直接走本地 ADB。
 * - `d10.java:49-51`、`ye（字节码 1338-1367）`：启用判定是把 `enabled_accessibility_services` 按 `:` 拆开后
 *   与完整组件名全等。
 * - `j10（字节码 166）`、`ye（字节码 1290-1318）`：进行中与结束后的文案。
 *
 * 这里只放文案与纯判定，界面在 [com.shilapi.xcertplay.ui.UsbAutoConfirmGuideDialog]。
 */
internal object UsbAutoConfirmPolicy {
    const val SERVICE_CLASS = "com.carup.car.usb.UsbAutoConfirmService"

    const val DIALOG_TITLE = "自动确认 USB 权限"
    const val DIALOG_MESSAGE =
        "开启自动确认需要无障碍服务支持。\n" +
            "\n" +
            "「前往系统设置」：在无障碍列表中打开\"红旗智联 USB 自动授权\"，返回后自动生效；\n" +
            "「通过本地 ADB 申请」：由 App 自行开启，部分车机本机 adbd 未开放，可能失败。"
    const val BUTTON_CANCEL = "取消"
    const val BUTTON_OPEN_SETTINGS = "前往系统设置开启"
    const val BUTTON_APPLY_VIA_ADB = "通过本地 ADB 申请"

    const val ENABLING = "正在通过车机本机 adb 启用…"
    const val DISABLING = "正在通过车机本机 adb 关闭…"

    /** 这次写入生效。 */
    const val RESULT_ENABLED = "已启用：插线时 USB 授权弹窗将自动确认"

    /** 进入前就已启用。 */
    const val RESULT_ALREADY_ENABLED = "已处于启用状态"
    const val RESULT_DISABLED = "已关闭 USB 自动确认"
    const val RESULT_DISABLE_INEFFECTIVE = "关闭未生效：回读仍包含本服务"

    /** 失败原因后面统一接的下一步指引。 */
    const val FAILURE_SUFFIX = "——可再点开关选「前往系统设置」手动开启"

    /** 完整组件名：`<包名>/com.carup.car.usb.UsbAutoConfirmService`。 */
    fun component(packageName: String): String = "$packageName/$SERVICE_CLASS"

    /**
     * 无障碍服务是否已启用。按 `:` 拆开后与完整组件名全等，装了名字里带同样片段的别的服务不算。
     *
     * @param enabledServices `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` 的原值，可能为 null
     */
    fun serviceEnabled(enabledServices: String?, component: String): Boolean {
        if (enabledServices == null || component.isEmpty()) return false
        return enabledServices.split(':').any { it.trim() == component }
    }

    fun progressNotice(enable: Boolean): String = if (enable) ENABLING else DISABLING

    /**
     * 本地 ADB 切换结束后的提示。
     *
     * @param enable 这次要开还是关
     * @param wasEnabled 进入前是否已启用
     * @param refreshed 结束后回读到的状态
     * @param failure 写入过程抛出的原因，没有就是 null
     */
    fun resultNotice(enable: Boolean, wasEnabled: Boolean, refreshed: Boolean, failure: String?): String {
        if (enable) {
            if (failure != null) return "失败：$failure$FAILURE_SUFFIX"
            return if (wasEnabled) RESULT_ALREADY_ENABLED else RESULT_ENABLED
        }
        return if (refreshed) RESULT_DISABLE_INEFFECTIVE else RESULT_DISABLED
    }
}
