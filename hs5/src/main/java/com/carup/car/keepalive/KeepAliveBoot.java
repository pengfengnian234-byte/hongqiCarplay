package com.carup.car.keepalive;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import com.carup.car.cluster.TurnAvmEngine;
import com.carup.car.cluster.TurnAvmService;
import com.carup.car.panel.HdDisplaySwitcher;

/**
 * 开机自启聚合钩子：BootReceiver 在 onReceive 开头 invoke-static 调用
 * {@link #onBoot(Context)}。任何异常全部吞掉，绝不影响原版开机链。
 *
 * 读取两个持久化开关：
 *  - carup_keepalive/enabled        → CarUpKeepAliveService
 *  - turn_avm_settings/enabled      → TurnAvmService
 */
public final class KeepAliveBoot {

    private static final String TAG = "CARUP-BOOT";
    private static final String KEY_USER_DISABLED = "user_disabled";

    private KeepAliveBoot() {
    }

    public static void onBoot(Context context) {
        onBoot(context, null);
    }

    /**
     * @param bootAction 参照实现 BootReceiver.onReceive 传入 onReceive 的 intent.getAction()：
     *   MY_PACKAGE_REPLACED → Toast "CarPlay 保活已随更新重启"；其它 → "CarPlay 已随开机启动"（BootReceiver，字节码 43-61）。
     *   null 时跳过 Toast（非开机路径调用）。
     */
    public static void onBoot(Context context, String bootAction) {
        if (context == null) {
            return;
        }
        try {
            Context app = context.getApplicationContext();
            SharedPreferences kaPrefs = app.getSharedPreferences(CarUpKeepAliveService.PREFS, 0);
            boolean userDisabled = kaPrefs.getBoolean(KEY_USER_DISABLED, false);
            // 参照实现 D0.d()（D0.java:176-187）：开机先重置实验开关并停掉对应服务，再启动常驻链。
            resetExperimentalServices(app);
            // 参照实现 BootReceiver（BootReceiver.java:29-45）：D0.d → KeepAliveService.a → DisplayStartupService.e
            // → D0.c() ? StartupRecoveryService.d : log "未开启后台功能，跳过开机恢复"。
            boolean autoStartOnBoot = app.getSharedPreferences("xcertplay_airplay", 0)
                    .getBoolean("auto_start_on_boot", true);
            boolean explicitOn = kaPrefs.getBoolean(CarUpKeepAliveService.KEY_ENABLED, false);
            if (autoStartOnBoot && !userDisabled) {
                Intent kaIntent = new Intent(app, CarUpKeepAliveService.class);
                kaIntent.putExtra(CarUpKeepAliveService.EXTRA_FROM_BOOT, true);
                // 参照实现 BootReceiver（字节码 220-240）：startForegroundService 成功后才 a(ctx, action) 弹 Toast；抛异常则不弹
                if (startServiceForResult(app, kaIntent) && bootAction != null) {
                    showAutoStartToast(app, bootAction);
                }
                try {
                    com.carup.car.wireless.Hs5LocalApCoordinator.autoStartLocalApOnce(app);
                } catch (Throwable ignored) {}
                Log.i(TAG, "onBoot: started CarUpKeepAliveService + AP pre-warm (auto_start_on_boot="
                        + autoStartOnBoot + ", explicit=" + explicitOn + ")");
            }
            SharedPreferences turnPrefs = app.getSharedPreferences(TurnAvmEngine.PREFS, 0);
            boolean turnAvmOn = turnPrefs.getBoolean(TurnAvmEngine.KEY_ENABLED, false);
            if (turnAvmOn) {
                startService(app, new Intent(app, TurnAvmService.class));
            }
            if (isAutoHdOn(app)) {
                // 参照实现 DisplayStartupService.e()：仅 reapply_on_boot 为真时启动前台服务，120s 窗口内每 5s 只读检查
                startService(app, new Intent(app,
                        com.carup.car.panel.ClusterDisplayStartupService.class));
            }
            // 参照实现 D0.c()：turn_avm_settings/enabled；为真 → StartupRecoveryService.d()，否则跳过开机恢复
            if (turnAvmOn) {
                // 参照实现 StartupRecoveryService 同款：前台服务重试 360 就绪（5s，最长 120s）
                startService(app, new Intent(app,
                        com.carup.car.panel.ClusterStartupRecoveryService.class));
            } else {
                Log.i(TAG, "未开启后台功能，跳过开机恢复");
            }
        } catch (Throwable t) {
            Log.w(TAG, "onBoot failed: " + t.getClass().getSimpleName());
        }
    }

    private static void startService(Context app, Intent intent) {
        startServiceForResult(app, intent);
    }

    /**
     * 参照实现 IntegrityApplication.onCreate → D0.d(this)：进程每次启动都复位一次实验开关。
     * 参照实现共三处触发：进程启动、MainActivity.onDestroy(isFinishing)、BootReceiver.onReceive。
     * v2 对应：本方法（进程启动）、CarPlayHostActivity.onDestroy（主界面退出）、{@link #onBoot}。
     * 与 {@link #onBoot} 同约定：任何异常全部吞掉，绝不影响应用启动。
     */
    public static void onProcessStart(Context context) {
        if (context == null) {
            return;
        }
        try {
            resetExperimentalServices(context.getApplicationContext());
        } catch (Throwable t) {
            Log.w(TAG, "onProcessStart reset failed: " + t.getClass().getSimpleName());
        }
    }

    /** 参照实现 D0.d()：复位实验开关（automap / vehicle_read_only）并停掉对应服务。开机与进程启动两处调用。 */
    static void resetExperimentalServices(Context app) {
        app.getSharedPreferences(com.carup.car.cluster.AutoNaviLinkService.PREFS, 0)
                .edit()
                .putBoolean(com.carup.car.cluster.AutoNaviLinkService.KEY_ENABLED, false)
                .apply();
        try { app.stopService(new Intent(app, com.carup.car.cluster.AutoNaviLinkService.class)); } catch (Throwable ignored) {}
        app.getSharedPreferences(com.carup.car.cluster.VehicleReadOnlyService.PREFS, 0)
                .edit()
                .putBoolean(com.carup.car.cluster.VehicleReadOnlyService.KEY_ENABLED, false)
                .apply();
        try { app.stopService(new Intent(app, com.carup.car.cluster.VehicleReadOnlyService.class)); } catch (Throwable ignored) {}
    }

    /** 同 {@link #startService}，但返回是否真的成功（参照实现 BootReceiver 的 try/catch 语义）。 */
    private static boolean startServiceForResult(Context app, Intent intent) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(intent);
            } else {
                app.startService(intent);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "startService failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 参照实现 BootReceiver.a(ctx, action)（BootReceiver，字节码 43-122）：
     *   action == MY_PACKAGE_REPLACED → "CarPlay 保活已随更新重启"；否则 "CarPlay 已随开机启动"；
     *   Toast.makeText(appCtx ?: ctx, msg, LENGTH_LONG=1).show()；catchall → cs1.a(ctx, "auto-start toast failed: " + simpleName)。
     * 文案与字节码 54/59 的字符串逐字一致。
     */
    static void showAutoStartToast(Context context, String action) {
        String msg = autoStartToastText(action);
        try {
            Context app = context.getApplicationContext();
            android.widget.Toast.makeText(app != null ? app : context, msg, 1).show();
        } catch (Throwable t) {
            Log.w(TAG, "auto-start toast failed: " + t.getClass().getSimpleName());
        }
    }

    /** 参照实现 BootReceiver（字节码 46-61）的纯文案选择（供单测）：MY_PACKAGE_REPLACED → 更新重启文案；否则开机启动文案。 */
    static String autoStartToastText(String action) {
        return Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                ? "CarPlay \u4fdd\u6d3b\u5df2\u968f\u66f4\u65b0\u91cd\u542f"
                : "CarPlay \u5df2\u968f\u5f00\u673a\u542f\u52a8";
    }

    /** 只要曾连接过或保活已开启（且未被用户手动关闭），确保持续蓝牙监听守护服务已在运行。 */
    public static void ensureGuardRunning(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences sp = app.getSharedPreferences(CarUpKeepAliveService.PREFS, 0);
            if (sp.getBoolean(KEY_USER_DISABLED, false)) {
                return;
            }
            if (sp.getBoolean(CarUpKeepAliveService.KEY_ENABLED, false)
                    || com.carup.car.hs5.Hs5DevicePolicy.isHs5ExclusiveApDevice(app)) {
                startService(app, new Intent(app, CarUpKeepAliveService.class));
            }
        } catch (Throwable ignored) {}
    }

    /** 面板开关直接调用：true=启动并持久化，false=停止。 */
    public static void setKeepAlive(Context ctx, boolean enabled) {
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(CarUpKeepAliveService.PREFS, 0)
                .edit()
                .putBoolean(CarUpKeepAliveService.KEY_ENABLED, enabled)
                .putBoolean(KEY_USER_DISABLED, !enabled)
                .apply();
        Intent i = new Intent(app, CarUpKeepAliveService.class);
        if (enabled) {
            startService(app, i);
        } else {
            app.stopService(i);
        }
    }

    public static boolean isKeepAliveOn(Context ctx) {
        return ctx.getSharedPreferences(CarUpKeepAliveService.PREFS, 0)
                .getBoolean(CarUpKeepAliveService.KEY_ENABLED, false);
    }

    /** 是否允许开机/无障碍/STR 唤醒自启（读取 auto_start_on_boot 且未被用户禁用）。 */
    public static boolean isAutoStartAllowed(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) {
                app = ctx;
            }
            SharedPreferences kaPrefs = app.getSharedPreferences(CarUpKeepAliveService.PREFS, 0);
            if (kaPrefs.getBoolean(KEY_USER_DISABLED, false)) {
                return false;
            }
            return app.getSharedPreferences("xcertplay_airplay", 0)
                    .getBoolean("auto_start_on_boot", true);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 360 联动开关（面板调用）。 */
    public static void setTurnAvm(Context ctx, boolean enabled) {
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(TurnAvmEngine.PREFS, 0)
                .edit().putBoolean(TurnAvmEngine.KEY_ENABLED, enabled).apply();
        Intent i = new Intent(app, TurnAvmService.class);
        if (enabled) {
            startService(app, i);
        } else {
            try {
                app.stopService(i);
            } catch (Throwable ignored) {}
            TurnAvmEngine.stop();
        }
    }

    public static boolean isTurnAvmOn(Context ctx) {
        return ctx.getSharedPreferences(TurnAvmEngine.PREFS, 0)
                .getBoolean(TurnAvmEngine.KEY_ENABLED, false);
    }

    /** 360 低速备选开关（低于 12 km/h 唤起，对齐参照实现 panel_avm）。 */
    public static void setLowSpeedAvm(Context ctx, boolean enabled) {
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(TurnAvmEngine.PREFS, 0)
                .edit().putBoolean(TurnAvmEngine.KEY_LOW_SPEED, enabled).apply();
        // 若 360 服务正在运行，重启使其立即读取最新低速备选配置
        if (isTurnAvmOn(app)) {
            TurnAvmEngine.stop();
            startService(app, new Intent(app, TurnAvmService.class));
        }
    }

    public static boolean isLowSpeedAvmOn(Context ctx) {
        return ctx.getSharedPreferences(TurnAvmEngine.PREFS, 0)
                .getBoolean(TurnAvmEngine.KEY_LOW_SPEED, false);
    }

    /** 开机自动应用 1920×720 高清显示开关（同时写入 auto_apply_hd 与参照实现 reapply_on_boot）。 */
    public static void setAutoHd(Context ctx, boolean enabled) {
        ctx.getApplicationContext()
                .getSharedPreferences(HdDisplaySwitcher.PREFS, 0)
                .edit()
                .putBoolean(HdDisplaySwitcher.KEY_AUTO_HD, enabled)
                .putBoolean(HdDisplaySwitcher.KEY_REAPPLY_BOOT, enabled)
                .apply();
    }

    public static boolean isAutoHdOn(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(HdDisplaySwitcher.PREFS, 0);
        return sp.getBoolean(HdDisplaySwitcher.KEY_AUTO_HD, false)
                || sp.getBoolean(HdDisplaySwitcher.KEY_REAPPLY_BOOT, false);
    }
}
