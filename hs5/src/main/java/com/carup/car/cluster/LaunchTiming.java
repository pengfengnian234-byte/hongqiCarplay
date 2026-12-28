package com.carup.car.cluster;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

/**
 * 仪表 App 启动耗时打点（参照实现 defpackage/I0.java 复刻）：以本类首次使用时刻为基准，
 * 输出「启动耗时 +Nms：标签」，同时写 logcat 与启动恢复日志（参照实现落盘走 E0.a）。
 * 任何异常吞掉，绝不影响启动。
 */
public final class LaunchTiming {

    private static final String TAG = "CARUP-LAUNCH";
    private static final String PREFIX = "启动耗时 ";

    private LaunchTiming() {
    }

    /** 基准时刻取 holder 的类初始化时刻（参照实现 I0.a = I0 类加载时的 elapsedRealtime）。 */
    private static final class Base {
        static final long ELAPSED_MS = SystemClock.elapsedRealtime();
    }

    /** 参照实现 I0.a（I0.java:15）的纯文案拼接。 */
    static String line(long nowMs, long baseMs, String label) {
        return PREFIX + "+" + (nowMs - baseMs) + "ms：" + label;
    }

    public static void point(Context context, String label) {
        try {
            long now = SystemClock.elapsedRealtime();
            String line = line(now, Base.ELAPSED_MS, label);
            Log.i(TAG, line);
            if (context != null) {
                com.carup.car.panel.StartupRecoveryLogStore.append(
                        context.getApplicationContext(), "HS5Launch", line.substring(PREFIX.length()));
            }
        } catch (Throwable ignored) {
        }
    }
}
