package com.shilapi.xcertplay

/**
 * 视频流状态变化的日志行（参照实现 `xz.java:38-61`）。
 * 参照实现每次流开始 / 停止都写一行「视频流 已开始/已停止 type= mainSurface= clusterSurface=」，
 * 110 开始时再写一行「CarPlay 界面已连接，尺寸=宽x高」；v2 改前这两类日志都没有。
 */
internal object HostStreamStateLog {
    const val TYPE_MAIN = 110
    const val TYPE_CLUSTER = 111

    /** 流开始 / 停止的那一行；两个 Surface 参数是「非空且 isValid」。 */
    fun streamState(started: Boolean, type: Int, mainSurfaceValid: Boolean, clusterSurfaceValid: Boolean): String =
        "视频流 ${if (started) "已开始" else "已停止"} type=$type" +
            " mainSurface=$mainSurfaceValid clusterSurface=$clusterSurfaceValid"

    /** 110 流开始：CarPlay 界面接上了，带上当前生效的显示尺寸（参照实现 N1 的 a x b）。 */
    fun mainConnected(width: Int, height: Int): String = "CarPlay 界面已连接，尺寸=${width}x${height}"

    /**
     * 111 流停止时的分支（参照实现 xz.java:64-80）：Ultra 会话且主屏流还在 → 「Ultra 媒体但没有 111 流」，
     * 参照实现此时清路线并保持仪表覆盖层；否则就是普通的「111 流已停止」。
     */
    fun clusterStoppedBranch(ultraSession: Boolean, mainStreamActive: Boolean): String =
        if (ultraSession && mainStreamActive) "Ultra media without type111" else "type111 stream stopped"
}
