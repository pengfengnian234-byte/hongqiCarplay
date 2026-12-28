package com.shilapi.xcertplay

/**
 * 宿主生命周期里的纯判定。每条对应参照实现 CarPlayHostActivity.java 的一段，抽成纯函数只为能单测；
 * 调用点在 CarPlayHostActivity.kt。文案一律取参照实现原文。
 */
object HostLifecyclePolicy {

    /** 参照实现 onDestroy（:3301-3410）不关 AirPlay 会话 / USB 链路；只有「退出应用」（sz.java:111-134）才拆会话。 */
    fun keepSessionOnHostDestroyed(exitingApplication: Boolean): Boolean = !exitingApplication

    /** 参照实现 G()（:1039-1046）电源挂起中（1 档息屏 / 2 档熄火）暂不重建 CarPlay 会话，解除挂起后再试。 */
    fun powerSuspendBlocksRebuild(powerSuspended: Boolean): Boolean = powerSuspended

    /** 参照实现 k()（:2660-2662）复用后台会话时，有「下次连接生效」的设置且后台已无 CarPlay 连接 → 立即应用。 */
    fun shouldApplySavedSettingsOnAdopt(
        hasPendingNextConnectionSettings: Boolean,
        carPlayConnected: Boolean,
    ): Boolean = hasPendingNextConnectionSettings && !carPlayConnected

    /** 参照实现 pz（字节码 99-141）定位被拒即关闭位置上报并落盘；目标值与设置菜单是否打开无关。 */
    fun locationReportingAfterDeny(menuOpen: Boolean): Boolean = false

    /** 参照实现 P()（:1346-1353）VPN 授权框弹不出来时分两种异常各弹一条 Toast。 */
    enum class VpnConsentFailure { MISSING_DIALOG, LAUNCH_REJECTED }

    const val VPN_CONSENT_MISSING_DIALOG_TOAST = "此车机固件缺少 VPN 授权框，无法弹窗授权"
    const val VPN_CONSENT_LAUNCH_REJECTED_TOAST = "VPN 授权框无法启动"

    fun vpnConsentFailureToast(failure: VpnConsentFailure): String = when (failure) {
        VpnConsentFailure.MISSING_DIALOG -> VPN_CONSENT_MISSING_DIALOG_TOAST
        VpnConsentFailure.LAUNCH_REJECTED -> VPN_CONSENT_LAUNCH_REJECTED_TOAST
    }

    /** D1：悬浮窗权限引导（参照实现 onCreate:3209-3217、onResume:3458-3466）。没有权限且本实例还没显示过才显示。 */
    fun showStartupOverlayGuide(canDrawOverlays: Boolean, shownThisInstance: Boolean): Boolean =
        !canDrawOverlays && !shownThisInstance

    const val OVERLAY_GRANTED_TOAST = "已允许，开机后可自动弹出 CarPlay 界面"
    const val OVERLAY_STILL_MISSING_TOAST = "仍未允许“显示在其他应用上层”"

    fun overlayRequestResultToast(granted: Boolean): String =
        if (granted) OVERLAY_GRANTED_TOAST else OVERLAY_STILL_MISSING_TOAST

    /** 参照实现 i10 + p10.java:24-42 无障碍开启引导轮询：首次 1200ms，之后每 600ms，最多 100 次，变化即回调。 */
    const val ACCESSIBILITY_SETTINGS_MISSING_TOAST = "车机未提供无障碍设置入口"
    const val A11Y_POLL_FIRST_DELAY_MS = 1_200L
    const val A11Y_POLL_INTERVAL_MS = 600L
    const val A11Y_POLL_MAX_TRIES = 100

    fun a11yPollChanged(current: Boolean, baseline: Boolean): Boolean = current != baseline

    /** [unchangedTries] 为已做过的「未变化」读取次数；到 100 次停。 */
    fun a11yPollContinues(unchangedTries: Int): Boolean = unchangedTries < A11Y_POLL_MAX_TRIES

    /** 参照实现 yx.a()（yx.java:14-56）+ t9 case 1：USB 设备清单常驻每 1000ms 刷新一次兜底，宿主销毁即停。 */
    const val USB_INVENTORY_POLL_MS = 1_000L

    fun usbInventoryPollContinues(hostDestroyed: Boolean): Boolean = !hostDestroyed

    /** 连接前权限门控结果（每次发起连接 / 重连前实时核查，缺权先引导授权，避免静默带缺建链导致音频回退手机）。 */
    enum class ConnectPermissionGate {
        READY,
        NEED_MICROPHONE,
        NEED_WIRELESS,
        NEED_VPN,
        NEED_LOCATION,
    }

    fun evaluateConnectPermissions(
        microphoneGranted: Boolean,
        allowConnectWithoutMicrophone: Boolean,
        wirelessEnabled: Boolean,
        wirelessPermissionsGranted: Boolean,
        vpnReady: Boolean,
        locationReportingEnabled: Boolean,
        locationGranted: Boolean,
    ): ConnectPermissionGate {
        if (!microphoneGranted && !allowConnectWithoutMicrophone) {
            return ConnectPermissionGate.NEED_MICROPHONE
        }
        if (wirelessEnabled && !wirelessPermissionsGranted) {
            return ConnectPermissionGate.NEED_WIRELESS
        }
        if (!wirelessEnabled && !vpnReady) {
            return ConnectPermissionGate.NEED_VPN
        }
        if (locationReportingEnabled && !locationGranted) {
            return ConnectPermissionGate.NEED_LOCATION
        }
        return ConnectPermissionGate.READY
    }

    /** 回到前台时若麦克风权限刚由未授权变为已授权且当前会话仍在运行，重建会话让 /info 补报 audioInputFormats 恢复车机声音与 Siri。 */
    fun shouldRestartSessionAfterMicrophoneGrant(
        previousMicrophoneGranted: Boolean,
        currentMicrophoneGranted: Boolean,
        hasActiveController: Boolean,
    ): Boolean = !previousMicrophoneGranted && currentMicrophoneGranted && hasActiveController

    /**
     * 仅当全部连接必需权限都已完整授予时，才允许自动连接；
     * 权限缺失或残缺时一律禁止自动连接，留在首页提示用户点击「连接 CarPlay」现场授权。
     */
    fun canAutoConnect(
        microphoneGranted: Boolean,
        wirelessEnabled: Boolean,
        wirelessPermissionsGranted: Boolean,
        vpnReady: Boolean,
        locationReportingEnabled: Boolean,
        locationGranted: Boolean,
    ): Boolean = evaluateConnectPermissions(
        microphoneGranted = microphoneGranted,
        allowConnectWithoutMicrophone = false,
        wirelessEnabled = wirelessEnabled,
        wirelessPermissionsGranted = wirelessPermissionsGranted,
        vpnReady = vpnReady,
        locationReportingEnabled = locationReportingEnabled,
        locationGranted = locationGranted,
    ) == ConnectPermissionGate.READY

    /** 权限残缺拦截自动连接时在首页展示的明确提示。 */
    fun missingPermissionStatusHint(gate: ConnectPermissionGate): String = when (gate) {
        ConnectPermissionGate.NEED_MICROPHONE -> "缺少麦克风权限，请点击「连接 CarPlay」完成授权"
        ConnectPermissionGate.NEED_WIRELESS -> "缺少蓝牙/定位权限，请点击「连接 CarPlay」完成授权"
        ConnectPermissionGate.NEED_VPN -> "缺少有线 VPN 授权，请点击「连接 CarPlay」完成授权"
        ConnectPermissionGate.NEED_LOCATION -> "缺少定位权限，请点击「连接 CarPlay」完成授权"
        ConnectPermissionGate.READY -> ""
    }

    /** 启动阶段权限残缺且本 Activity 实例尚未弹出过引导框时，主动弹窗引导用户去开启权限（不自动连接）。 */
    fun shouldShowStartupPermissionGuide(canAutoConnect: Boolean, shownThisInstance: Boolean): Boolean =
        !canAutoConnect && !shownThisInstance
}
