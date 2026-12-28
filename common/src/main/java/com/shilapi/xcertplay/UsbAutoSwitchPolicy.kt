package com.shilapi.xcertplay

/**
 * USB 插拔自动切换的纯判定。
 * 对应参照实现 `ay.java:51-117`（`b()`，缺位评估）与 `b00.java:35-56`（状态回调里延长重枚举宽限）。
 * 时间一律是 `SystemClock.elapsedRealtime()`；「没有」用 0 表示（参照实现是 null）。
 */
internal object UsbAutoSwitchPolicy {

    /** 参照实现 ay.java:98、:111：缺位 2500ms 后判定切换。 */
    const val DETACH_DEBOUNCE_MS = 2_500L

    /** 参照实现 b00.java:41：宽限滚动延长到 `uptimeMillis() + 8000`。 */
    const val REENUM_GRACE_MS = 8_000L

    const val NONE = 0L

    /** 首次缺位时刻 g：已在计时中就保持原值，不因之后任何一次缺位评估重新从零算（ay.java:89-93）。 */
    fun firstMissingAt(previous: Long, now: Long): Long = if (previous > NONE) previous else now

    /** 切换判定时刻 = max(g + 2500, h)（ay.java:111、b00.java:47-52）。 */
    fun fireAt(missingSince: Long, reenumGraceUntil: Long): Long =
        maxOf(missingSince + DETACH_DEBOUNCE_MS, reenumGraceUntil)

    /** 重枚举宽限只增不减：h = max(h, now + 8000)（b00.java:41）。 */
    fun extendReenumGrace(current: Long, now: Long): Long = maxOf(current, now + REENUM_GRACE_MS)

    /**
     * iPhone 回到 USB 上时宽限怎么处理（ay.java:73-81）：正在缺位计时中（g 非空），或宽限已过期，才清零；
     * 否则原样留给下一次拔线。改前 v2 一取消计时就把宽限清掉，重枚举期间的 8 秒宽限被随后的 ATTACHED 广播冲掉。
     */
    fun graceAfterReconnected(missingSince: Long, graceUntil: Long, now: Long): Long =
        if (missingSince > NONE || now >= graceUntil) NONE else graceUntil

    /** 是否到点（ay.java:111：`now >= max(g + 2500, h)`）。 */
    fun isDue(missingSince: Long, reenumGraceUntil: Long, now: Long): Boolean =
        now >= fireAt(missingSince, reenumGraceUntil)

    /**
     * 每秒轮询要不要开始缺位计时（参照实现 t9 case 1 → `ay.b` 的不在位分支）。只在「自动模式、当前走有线、
     * 还没在计时中」才需要，其余情况轮询不做任何查询。
     */
    fun shouldStartDetachTimer(autoTransport: Boolean, wirelessActive: Boolean, timerRunning: Boolean): Boolean =
        autoTransport && !wirelessActive && !timerRunning
}
