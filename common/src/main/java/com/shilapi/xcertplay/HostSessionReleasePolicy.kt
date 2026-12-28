package com.shilapi.xcertplay

import java.util.function.BooleanSupplier

/**
 * 宿主会话停止路径的纯判定。
 * 不依赖 Android，单测直接跑；[CarPlayHostActivity] 只做薄接线。
 */
internal object HostSessionReleasePolicy {

    /** 参照实现 wz case 0（wz，字节码 221-249）：关旧控制器后先等 4000ms。 */
    const val FIRST_WAIT_MS = 4_000L

    /** 没关完：界面提示后每 1000ms 再查一次（wz，字节码 260-293 的 `hz.d(1000)`）。 */
    const val POLL_MS = 1_000L

    /** 参照实现 yz case 4（yz.java:54-61）的状态文案；日志「旧会话尚未释放；等待关闭完成后再握手」。 */
    const val WAITING_STATUS = "等待旧 CarPlay 会话释放"
    const val WAITING_LOG = "旧会话尚未释放；等待关闭完成后再握手"

    /**
     * 旧会话的迟到回调是否整体忽略。参照实现 c00.java:39-51、f00.java:38-57、yz.java:78-84：任务第一句就是会话序号守卫，
     * 不是当前会话立即返回，不动任何状态。
     */
    fun isStaleCallback(listenerGeneration: Int, currentGeneration: Int): Boolean =
        listenerGeneration != currentGeneration

    /**
     * 等旧控制器释放，须在非主线程调用（会阻塞）。参照实现 wz case 0：先等 [FIRST_WAIT_MS]；没关完就回界面提示
     * 「等待旧 CarPlay 会话释放」，之后每 [POLL_MS] 再等一次，直到真的关完。只有宿主在关机 / 用户点了退出应用
     * （参照实现 P3），或等待线程被中断才放弃。
     *
     * @param shuttingDown 宿主是否在关机。
     * @param awaitOnce 阻塞等待一次，返回是否已释放；实参是等待上限（毫秒）。
     * @param onWaiting 第一次 4000ms 没等到时的回调（切界面线程提示由调用方决定）。
     * @return true = 已释放，可以继续握手；false = 放弃。
     */
    fun awaitRelease(
        shuttingDown: BooleanSupplier,
        awaitOnce: (Long) -> Boolean,
        onWaiting: () -> Unit,
    ): Boolean {
        if (awaitOnce(FIRST_WAIT_MS)) return true
        onWaiting()
        while (!shuttingDown.asBoolean) {
            if (awaitOnce(POLL_MS)) return true
            if (Thread.currentThread().isInterrupted()) return false
        }
        return false
    }
}
