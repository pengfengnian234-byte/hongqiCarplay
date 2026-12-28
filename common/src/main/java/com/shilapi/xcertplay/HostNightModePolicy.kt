package com.shilapi.xcertplay

/**
 * 日夜模式同步的纯判定。不依赖 Android，单测直接跑。
 * 参照实现原文：`d00（字节码 56-256）`（排期与发送）、`CarPlayHostActivity.java:460`（`t4`）、
 * `CarPlayHostActivity.java:2682-2709`（`m(src, z)`）、`yz.java:87-98`（`ui_night_mode` 观察者）。
 */
internal object HostNightModePolicy {

    /**
     * 相邻两次发送的间隔。参照实现 `t4 = {1000, 2000, 3000}`，d00（字节码 241-253）只取 `t4[i]`（i = 已发次数，`i < 2` 才再排），
     * 所以用到前两个：第 1 次发完隔 1000ms 发第 2 次，第 2 次发完隔 2000ms 发第 3 次。
     */
    val RETRY_GAPS_MS = longArrayOf(1_000L, 2_000L)

    /** 固定发满 3 次，不看发送结果（参照实现 d00 case 0 没有 `if (sent) break`）。 */
    const val SEND_COUNT = 3

    /** 参照实现 `m(src, z)` 与 f00 会话激活回调都是 `postDelayed(yz case 0, 300)`，首次发送在 300ms 后。 */
    const val INITIAL_DELAY_MS = 300L

    /** 参照实现 d00（字节码 234）：微触在发送成功后 600ms。 */
    const val NUDGE_DELAY_MS = 600L

    /** 第 [attempt] 次（0 起）发完后的下一次间隔；已经是最后一次返回 null。 */
    fun nextGapMs(attempt: Int): Long? = RETRY_GAPS_MS.getOrNull(attempt)

    /** 地图微触的条件（参照实现 d00，字节码 216-224：`zG && o3 && m3`，m3 只在构造时置真）。 */
    fun shouldNudgeMap(dayNightChanged: Boolean, sendAccepted: Boolean): Boolean =
        dayNightChanged && sendAccepted

    /**
     * `Settings.System` 的 `ui_night_mode`：参照实现 k00 缺省 -1，yz case 8 只有 1（日）/ 2（夜）才调 `m("settings", …)`，
     * 其余值不覆盖当前日夜。返回 null 表示「不覆盖」。
     */
    fun systemNightOverride(value: Int): Boolean? = when (value) {
        1 -> false
        2 -> true
        else -> null
    }
}
