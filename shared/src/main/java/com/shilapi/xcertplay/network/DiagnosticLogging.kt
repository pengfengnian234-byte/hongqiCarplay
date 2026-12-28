package com.shilapi.xcertplay.network

import android.content.Context

/**
 * 参照实现日志总开关 `vr0.b`（`vr0.java:8`，volatile）：偏好文件 `xcertplay_airplay` 的
 * `diagnostic_logging_enabled`，默认关；读取失败按关处理。
 *
 * `hy` / `CarPlayVpnService` / `fy` / `dz` 的日志全部包在 `if (vr0.b)` 里
 * v2 侧对应文件统一走这里。
 */
internal fun isDiagnosticLoggingEnabled(context: Context): Boolean = isDiagnosticLoggingEnabled {
    context.applicationContext
        .getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        .getBoolean("diagnostic_logging_enabled", false)
}

/** 读取开关的动作本身抛异常时按「关」处理：日志门控不能成为调用方的新的失败点。 */
internal fun isDiagnosticLoggingEnabled(read: () -> Boolean): Boolean = runCatching(read).getOrDefault(false)
