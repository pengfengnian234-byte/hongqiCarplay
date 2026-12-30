package com.carup.car.cluster;

import android.app.Activity;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.carup.car.hs5.Hs5DevicePolicy;
import com.carup.car.hs5.Hs5SessionState;
import com.carup.car.panel.HongqiHomePage;
import com.carup.car.wireless.GuestSoftApLauncher;
import com.carup.car.wireless.Hs5LocalApCoordinator;

import java.lang.ref.WeakReference;
import java.util.Set;

/**
 * HS5 runtime lifecycle guard:
 * 1) Headlight / Settings.System("ui_night_mode") appearance sync + 2s poll;
 * 2) FAW power/screen-off 8s grace suspend & wake resume;
 * 3) Optional BT A2DP/HFP anti-hijack guard (off by default, aligned with reference implementation) + drop auto-restore.
 */
public final class Hs5VehicleLifecycleGuard {

    private static final String TAG = "CARUP-HS5-GUARD";
    private static final String PREFS_DISPLAY = "diplay";
    private static final String KEY_APPEARANCE = "appearance";
    private static final String PREFS_CP = "xcertplay_airplay";
    private static final String KEY_BT_AUTO_TOGGLE = "bt_auto_toggle_v1";
    static final String KEY_BT_DISABLED_BY_GUARD = "bt_disabled_by_guard_v1";

    private static final String ACTION_FAW_POWER = "com.faw.hqzl3.hqvehicleproxy.power.action.powerState";
    private static final String ACTION_POWER_IGN = "com.power.action.POWER_IGN";
    private static final String ACTION_QISI_POWER_IGN = "ltd.qisi.action.POWER_IGN";
    private static final String ACTION_POWER_MODE = "com.power.action.POWER_MODE";
    private static final String ACTION_POWER_STATE = "com.power.action.POWER_STATE";

    private static final long SCREEN_OFF_GRACE_MS = 1_000L;
    private static final long NIGHT_POLL_MS = 2_000L;
    private static final long OEM_SCREEN_POLL_MS = 2_000L;
    private static final long BT_DISABLE_DELAY_MS = 10_000L;
    private static final long BT_DISABLE_DEDUP_MS = 5_000L;
    private static final long BT_DISABLE_RETRY_MS = 1_500L;

    public static final int SUSPEND_NONE = 0;
    public static final int SUSPEND_SCREEN_OFF = 1;
    public static final int SUSPEND_IGNITION_OFF = 2;

    /**
     * Pure-JVM testable two-tier power suspension state machine:
     * SCREEN_ON cancels SCREEN_OFF suspension (level 1),
     * but does NOT cancel IGNITION_OFF suspension (level 2) until confirmed ignition ON.
     */
    public static final class SuspendStateMachine {
        private int level = SUSPEND_NONE;

        public synchronized int getLevel() {
            return level;
        }

        public synchronized boolean isSuspended() {
            return level != SUSPEND_NONE;
        }

        public synchronized boolean onScreenOffGraceElapsed() {
            if (level < SUSPEND_SCREEN_OFF) {
                level = SUSPEND_SCREEN_OFF;
                return true;
            }
            return false;
        }

        public synchronized boolean onScreenOn() {
            if (level == SUSPEND_SCREEN_OFF) {
                level = SUSPEND_NONE;
                return true;
            }
            return false;
        }

        public synchronized boolean onIgnitionOff() {
            boolean wasOff = level >= SUSPEND_IGNITION_OFF;
            level = SUSPEND_IGNITION_OFF;
            return !wasOff;
        }

        public synchronized boolean onIgnitionOn() {
            if (level != SUSPEND_NONE) {
                level = SUSPEND_NONE;
                return true;
            }
            return false;
        }
    }

    private static final SuspendStateMachine SUSPEND_MACHINE = new SuspendStateMachine();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Context appCtx;
    private static volatile WeakReference<Activity> hostRef;
    private static volatile boolean hostVisible = false;
    private static volatile int vehicleNightState = -1; // -1=unknown, 0=day, 1=night
    private static volatile boolean lastResolvedDark = false;
    private static volatile boolean hasLastResolvedDark = false;
    private static volatile int suspendLevel = SUSPEND_NONE;
    private static volatile boolean powerSuspended = false;
    private static volatile boolean resumeCarPlayOnWake = false;
    private static volatile boolean btDisabledByGuard = false;
    /** 10 秒关蓝牙任务的排期状态（参照实现 h2 / f2），见 {@link BtStabilizeTimer}。 */
    private static final BtStabilizeTimer BT_STABILIZE = new BtStabilizeTimer();
    private static long lastBtDisableMs = 0L;
    private static volatile boolean oemScreenPollStarted = false;
    private static volatile boolean oemScreenOffPending = false;
    /** 正在计时的熄屏 / 熄火宽限的目标档（0 = 没有宽限在计时）；对应参照实现 x3（宽限 Runnable）+ z3（挂起档）。 */
    private static volatile int gracePendingLevel = SUSPEND_NONE;

    private static BroadcastReceiver uiNightObserverPlaceholder; // unused
    private static ContentObserver uiNightObserver;
    private static BroadcastReceiver globalPowerReceiver;
    private static BroadcastReceiver sessionBtReceiver;
    private static BroadcastReceiver bootAclReceiver;
    private static WeakReference<Activity> bootGraceHostRef;
    private static volatile boolean bootGraceCancelled = false;

    private Hs5VehicleLifecycleGuard() {
    }

    private static final Runnable NIGHT_POLL_TASK = new Runnable() {
        @Override
        public void run() {
            Activity act = hostRef != null ? hostRef.get() : null;
            if (act == null || act.isFinishing()) {
                return;
            }
            if (btDisabledByGuard && !powerSuspended
                    && (!Hs5SessionState.hasSession() || !Hs5SessionState.isSessionActive())) {
                setBtDisabledByGuard(act, false);
                enableBtIfOff(act, "session-dropped-restore");
            }
            boolean autoNight = act.getSharedPreferences(PREFS_DISPLAY, Context.MODE_PRIVATE)
                    .getBoolean(HongqiHomePage.KEY_AUTO_NIGHT, false);
            if (autoNight) {
                HongqiHomePage.applyScheduledNightModeIfEnabled(act);
            }
            boolean autoMode = isAutoAppearanceMode(act);
            if (!autoNight && !autoMode && hasLastResolvedDark) {
                boolean fixedDark = "dark".equalsIgnoreCase(readAppearancePref(act));
                if (fixedDark != lastResolvedDark) {
                    lastResolvedDark = fixedDark;
                    Hs5SessionState.requestRefreshAppearance();
                }
                MAIN.postDelayed(this, 10_000L);
                return;
            }
            boolean dark = resolveDarkMode(act);
            if (!hasLastResolvedDark || dark != lastResolvedDark || autoNight) {
                if (!hasLastResolvedDark || dark != lastResolvedDark) {
                    lastResolvedDark = dark;
                    hasLastResolvedDark = true;
                    Hs5SessionState.requestRefreshAppearance();
                } else {
                    hasLastResolvedDark = true;
                }
            }
            MAIN.postDelayed(this, NIGHT_POLL_MS);
        }
    };

    private static final Runnable DEBOUNCED_APPEARANCE = Hs5SessionState::requestRefreshAppearance;

    private static final Runnable SCREEN_OFF_TASK = () -> {
        gracePendingLevel = SUSPEND_NONE;
        Context c = appCtx;
        if (c == null) {
            return;
        }
        if (!shouldSuspendOnScreenOff(Hs5DevicePolicy.isHs5ExclusiveApDevice(c))) {
            return;
        }
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isInteractive()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        suspendForVehiclePowerOff(SUSPEND_SCREEN_OFF, "screen-off-grace");
    };

    private static final Runnable IGNITION_OFF_GRACE_TASK = () -> suspendForVehiclePowerOff(SUSPEND_IGNITION_OFF, "ignition-off-grace");

    private static final Runnable BT_STABILIZE_DISABLE_TASK = new Runnable() {
        @Override
        public void run() {
            // 参照实现 yz case 9（yz.java:99-123）到点只看「还是同一次会话」与 bt_auto_toggle，
            // 不等工作会话激活（v2 原先会话没激活就每 2 秒重检、最多 60 次）。
            if (!BT_STABILIZE.expire(Hs5SessionState.hasSession(), Hs5SessionState.isSessionActive())) {
                return;
            }
            Context c = appCtx;
            if (c == null || !isBtAutoToggleEnabled(c)) {
                return;
            }
            disableBtIfOn(c, "carplay-session-active");
        }
    };

    /**
     * 参照实现 b00.java:57-67 与 yz case 9 的排期状态，就是 h2（会话到达「控制运行中 / 无线已激活」）
     * 加 f2（排着的 10 秒任务）：
     * <ul>
     *   <li>到达 d30 / l30 且 bt_auto_toggle 开：没有任务在排（f2 == null）才排一次 10 秒，再次到达不重新计时；</li>
     *   <li>到点：会话还在（代际没变）才关蓝牙，不等工作会话激活；</li>
     *   <li>宿主销毁、电源挂起时取消（参照实现 o34.w、X() 里 removeCallbacks(f2)）。</li>
     * </ul>
     * 包内可见，供 JVM 单测。
     */
    static final class BtStabilizeTimer {
        private boolean armed;

        /** @return 这次要不要排任务：开关开着、且没有任务在排才排。 */
        synchronized boolean arm(boolean btAutoToggle) {
            if (!btAutoToggle || armed) {
                return false;
            }
            armed = true;
            return true;
        }

        /**
         * 任务到点。@return 要不要关蓝牙（参照实现：会话还是排任务时的那一个，没被拆掉；到点时还没跑起来也不关。
         * 蓝牙开着这一条由 disableBtIfOn 自己判）。
         */
        synchronized boolean expire(boolean hasSession, boolean sessionActive) {
            armed = false;
            return hasSession && sessionActive;
        }

        synchronized void cancel() {
            armed = false;
        }

        synchronized boolean isArmed() {
            return armed;
        }
    }

    private static final Runnable BOOT_GRACE_TASK = () -> {
        unregisterBootAclReceiver();
        if (bootGraceCancelled) {
            return;
        }
        Activity act = bootGraceHostRef != null ? bootGraceHostRef.get() : null;
        if (act == null || act.isFinishing()) {
            return;
        }
        if (Hs5SessionState.isSessionActive() || hasAnyConnectedBtDevice(act)
                || Hs5DevicePolicy.detectUsbIphone(act) != null) {
            Log.i(TAG, "开机宽限到点：蓝牙已连或 USB/会话在位，留在前台");
            return;
        }
        Log.i(TAG, "开机宽限到点（5s 无蓝牙连接）：退回后台，等蓝牙连接后再拉起");
        try {
            act.moveTaskToBack(true);
        } catch (Throwable ignored) {
        }
    };

    public static void onVehicleNightMode(int nightFlag) {
        if (nightFlag != 0 && nightFlag != 1) {
            return;
        }
        int prev = vehicleNightState;
        vehicleNightState = nightFlag;
        if (prev != nightFlag) {
            Activity act = hostRef != null ? hostRef.get() : null;
            if (act != null && !act.isFinishing()) {
                MAIN.removeCallbacks(DEBOUNCED_APPEARANCE);
                MAIN.postDelayed(DEBOUNCED_APPEARANCE, 300L);
            }
        }
    }

    public static boolean resolveDarkMode(Context ctx) {
        if (ctx == null) {
            return false;
        }
        String mode = readAppearancePref(ctx);
        if ("dark".equalsIgnoreCase(mode)) {
            return true;
        }
        if ("light".equalsIgnoreCase(mode)) {
            return false;
        }
        int vNight = vehicleNightState;
        if (vNight == 1) {
            return true;
        }
        if (vNight == 0) {
            return false;
        }
        try {
            int sysNight = Settings.System.getInt(ctx.getContentResolver(), "ui_night_mode", -1);
            if (sysNight == 2) return true;
            if (sysNight == 1) return false;
        } catch (Throwable ignored) {
        }
        return (ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    public static boolean isPowerSuspended() {
        return powerSuspended || suspendLevel != SUSPEND_NONE || Hs5PowerApController.isPowerSuspended();
    }

    private static boolean isOemScreenVisiblyOn(Context c) {
        if (c == null) {
            return true;
        }
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) {
                android.view.Display d = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
                if (d != null && d.getState() != android.view.Display.STATE_ON) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            int br = Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
            if (br == 0) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static final Runnable OEM_SCREEN_POLL_TASK = new Runnable() {
        @Override
        public void run() {
            Context c = appCtx;
            if (c == null) {
                MAIN.postDelayed(this, OEM_SCREEN_POLL_MS);
                return;
            }
            boolean on = isOemScreenVisiblyOn(c);
            if (!on) {
                if (shouldSuspendOnScreenOff(Hs5DevicePolicy.isHs5ExclusiveApDevice(c))
                        && !oemScreenOffPending && suspendLevel == SUSPEND_NONE && !powerSuspended
                        && !ignoreRepeatedPowerOffSignal(gracePendingLevel, SUSPEND_SCREEN_OFF)) {
                    oemScreenOffPending = true;
                    long graceMs = Hs5DevicePolicy.readScreenOffGraceSeconds(c) * 1000L;
                    gracePendingLevel = SUSPEND_SCREEN_OFF;
                    MAIN.removeCallbacks(SCREEN_OFF_TASK);
                    MAIN.postDelayed(SCREEN_OFF_TASK, graceMs);
                }
            } else {
                if (oemScreenOffPending) {
                    oemScreenOffPending = false;
                    MAIN.removeCallbacks(SCREEN_OFF_TASK);
                    if (gracePendingLevel == SUSPEND_SCREEN_OFF) {
                        gracePendingLevel = SUSPEND_NONE;
                    }
                }
                if (suspendLevel == SUSPEND_SCREEN_OFF && (powerSuspended || SUSPEND_MACHINE.isSuspended())) {
                    resumeAfterVehiclePowerOn(c, false, "oem-screen-poll");
                }
            }
            MAIN.postDelayed(this, OEM_SCREEN_POLL_MS);
        }
    };

    public static void onVehiclePowerTxState(Context ctx, int status) {
        if (ctx != null) {
            appCtx = ctx.getApplicationContext();
        }
        if (status == 0) {
            MAIN.removeCallbacks(SCREEN_OFF_TASK);
            MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
            oemScreenOffPending = false;
            gracePendingLevel = SUSPEND_NONE;
            suspendForVehiclePowerOff(SUSPEND_IGNITION_OFF, "hq-tx209-0");
        } else if (status == 1) {
            MAIN.removeCallbacks(SCREEN_OFF_TASK);
            MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
            oemScreenOffPending = false;
            gracePendingLevel = SUSPEND_NONE;
            // 参照实现 uz.java:40-64 —— TX209 回非 0 时只有熄火挂起（z3==2）才解除，
            // 息屏挂起（z3==1）不动，等亮屏 / 显示轮询来解除（改前不分档，黑屏上就重建了会话）。
            boolean resumed = powerOnResumes(suspendLevel, true);
            if (resumed) {
                resumeAfterVehiclePowerOn(ctx, true, "hq-tx209-1");
            }
            // 参照实现电源回调（CarPlayKeepAliveService.java:404-417；s10，字节码 59 起）：来电且屏幕未灭时，
            // 清节流与用户停用标志、g0=false，并立即重跑传输切换轮询与唤醒探测。唤醒探测在宿主确认前台后会停，
            // 没有这一步，来电后它不会自己恢复。放在恢复挂起之后（挂起中不做）；这次顺带解除了挂起的话，
            // resumeAfterVehiclePowerOn 末尾已经通知过，不重复。
            if (!resumed) {
                com.carup.car.keepalive.CarUpKeepAliveService.onVehiclePowerOn();
            }
        }
    }

    /**
     * 电源「运行中」的信号（TX209 回 1、faw status 1/2）要不要解除挂起。
     * 参照实现 uz.java:56-61、h00.java:159-172 与 CarPlayHostActivity.T():1401-1404：
     * 只有熄火挂起（档 2）才恢复，息屏挂起（档 1）只由亮屏 / 显示轮询恢复；T() 开头还会再看一次 TX209，为 0 就不恢复。
     * 所以 faw 信号也不能越过 TX209 直接恢复（「不再要求 TX209≠0」的改动建议与参照实现源码不符，未照改）。
     *
     * @param level 当前挂起档（{@link #SUSPEND_NONE} / {@link #SUSPEND_SCREEN_OFF} / {@link #SUSPEND_IGNITION_OFF}）
     * @param txOn  TX209 是否不为 0
     */
    static boolean powerOnResumes(int level, boolean txOn) {
        return level == SUSPEND_IGNITION_OFF && txOn;
    }

    public static void ensurePowerObserver(Context ctx) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        appCtx = app;
        Hs5PowerApController.ensureStarted(app);
        if (!oemScreenPollStarted) {
            oemScreenPollStarted = true;
            MAIN.postDelayed(OEM_SCREEN_POLL_TASK, OEM_SCREEN_POLL_MS);
        }
        if (globalPowerReceiver != null) {
            return;
        }
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent != null) {
                    handlePowerBroadcast(context != null ? context : app, intent);
                }
            }
        };
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(ACTION_FAW_POWER);
            f.addAction(ACTION_POWER_IGN);
            f.addAction(ACTION_QISI_POWER_IGN);
            f.addAction(ACTION_POWER_MODE);
            f.addAction(ACTION_POWER_STATE);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SHUTDOWN);
            registerReceiverCompat(app, rx, f);
            globalPowerReceiver = rx;
            Log.i(TAG, "FAW power/screen observer registered");
        } catch (Throwable t) {
            Log.w(TAG, "register globalPowerReceiver failed: " + t.getClass().getSimpleName());
        }
    }

    public static void attach(Activity activity) {
        if (activity == null) {
            return;
        }
        Context app = activity.getApplicationContext();
        appCtx = app;
        hostRef = new WeakReference<>(activity);
        if (suspendLevel == SUSPEND_NONE && !Hs5PowerApController.isTx209Zero()) {
            powerSuspended = false;
        }
        MAIN.removeCallbacks(BOOT_GRACE_TASK);
        unregisterBootAclReceiver();
        ensurePowerObserver(app);
        registerUiNightObserver(app);
        registerBtProfileGuard(app);

        MAIN.removeCallbacks(NIGHT_POLL_TASK);
        hasLastResolvedDark = false;
        MAIN.postDelayed(NIGHT_POLL_TASK, NIGHT_POLL_MS);

        // 这里不再排 10 秒关蓝牙任务。参照实现是会话到达「控制运行中 / 无线已激活」才排
        // （b00.java:57-67），宿主刚创建、还在等手机时就关蓝牙会把无线连接掐掉。排期入口见 onControlChannelRunning()
        // 与 onAirPlaySessionActive()。
    }

    /**
     * 参照实现 onDestroy:3354-3362「界面正在关闭」：finish 且非「退出应用」时，无线 且 bt_auto_toggle_v1 且
     * 非电源挂起 且 电源提供者不再报熄火（ie1.a()）→ 恢复蓝牙（o34.H）。有线模式关页不恢复蓝牙。
     */
    public static boolean shouldRestoreBtOnHostFinish(
            boolean finishing, boolean wireless, boolean btAutoToggle, boolean powerSuspended,
            boolean ignitionStillOff) {
        return finishing && wireless && btAutoToggle && !powerSuspended && !ignitionStillOff;
    }

    /** 宿主因系统返回键 finish（会话按参照实现保留，见 CarPlayHostActivity.onDestroy）。 */
    public static void onHostFinishing(Activity act, boolean wireless) {
        if (act == null) {
            return;
        }
        Context app = act.getApplicationContext();
        if (!shouldRestoreBtOnHostFinish(true, wireless, Hs5DevicePolicy.isBtAutoToggleEnabled(app),
                isPowerSuspended(), Hs5PowerApController.isTx209Zero())) {
            return;
        }
        setBtDisabledByGuard(app, false);
        enableBtIfOff(app, "host-closing-restore-bt");
    }

    public static void detach(Activity activity) {
        Activity cur = hostRef != null ? hostRef.get() : null;
        if (cur != null && cur != activity) {
            return;
        }
        hostRef = null;
        hostVisible = false;
        MAIN.removeCallbacks(NIGHT_POLL_TASK);
        MAIN.removeCallbacks(DEBOUNCED_APPEARANCE);
        cancelBtStabilize();
        MAIN.removeCallbacks(BOOT_GRACE_TASK);
        unregisterBootAclReceiver();

        Context app = appCtx;
        if (app != null) {
            if (uiNightObserver != null) {
                try {
                    app.getContentResolver().unregisterContentObserver(uiNightObserver);
                } catch (Throwable ignored) {
                }
                uiNightObserver = null;
            }
            if (sessionBtReceiver != null) {
                try {
                    app.unregisterReceiver(sessionBtReceiver);
                } catch (Throwable ignored) {
                }
                sessionBtReceiver = null;
            }
            // finish（返回键关页）时的蓝牙恢复按参照实现条件由 onHostFinishing() 处理，这里只管宿主被系统回收的情况
            if (btDisabledByGuard && !powerSuspended && (activity == null || !activity.isFinishing())) {
                setBtDisabledByGuard(app, false);
                enableBtIfOff(app, "carplay-ended");
            }
        }
    }

    public static void onHostResume(Activity activity) {
        if (activity != null) {
            appCtx = activity.getApplicationContext();
            hostRef = new WeakReference<>(activity);
            hostVisible = true;
            ensureBtProfileGuard(appCtx);
        }
        if (suspendLevel == SUSPEND_IGNITION_OFF) {
            return;
        }
        MAIN.removeCallbacks(SCREEN_OFF_TASK);
        MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
        gracePendingLevel = SUSPEND_NONE;
        if (resumeCarPlayOnWake || powerSuspended) {
            resumeCarPlayOnWake = false;
            powerSuspended = false;
            suspendLevel = SUSPEND_NONE;
            SUSPEND_MACHINE.onIgnitionOn();
            Hs5SessionState.requestRestart("host-wake-resume");
        }
    }

    /** True only while the host Activity itself is resumed; the keep-alive service uses this instead of a process-level foreground probe. */
    public static boolean isHostVisible() {
        return hostVisible;
    }

    /**
     * Keep-alive relaunch gate. The reference implementation's c() checks power/AP state, a confirm lock and a 10 s
     * dedup window before launching the host; v2 adds the user's explicit opt-outs and session
     * re-entry guards. The only "host is up" signal is the host Activity's own visibility.
     */
    public static final long RELAUNCH_DEDUP_MS = 10_000L;

    public static boolean shouldRelaunchHost(
            boolean powerSuspended, boolean autoStartEnabled, boolean userDisabled, boolean hostVisible,
            boolean hasSession, boolean connecting, boolean userStopped, boolean awaitingConfirm,
            long msSinceLastLaunch) {
        return !powerSuspended && autoStartEnabled && !userDisabled && !hostVisible
                && !hasSession && !connecting && !userStopped && !awaitingConfirm
                && msSinceLastLaunch >= RELAUNCH_DEDUP_MS;
    }

    public static void onHostStop(Activity activity) {
        Activity cur = hostRef != null ? hostRef.get() : null;
        if (cur == null || cur == activity) {
            hostVisible = false;
        }
    }

    public static void scheduleBootGraceIfNeeded(Activity activity) {
        // 对齐商家 CarPlayKeepAliveService：开启「开机自动启动」后开机拉起即保持在前台待连，
        // 不再 5 秒无蓝牙就 moveTaskToBack(true) 把自己退回后台（否则 3s 确认已停掉 wakeProbe，
        // 车机冷启蓝牙慢于 5s 时应用退回后台永不再弹回，表现为「没自启」）。
        MAIN.removeCallbacks(BOOT_GRACE_TASK);
        unregisterBootAclReceiver();
    }

    private static void registerBootAclReceiver(final Context app) {
        if (app == null || bootAclReceiver != null) {
            return;
        }
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent != null && BluetoothDevice.ACTION_ACL_CONNECTED.equals(intent.getAction())) {
                    bootGraceCancelled = true;
                    MAIN.removeCallbacks(BOOT_GRACE_TASK);
                    unregisterBootAclReceiver();
                    Log.i(TAG, "开机宽限：蓝牙设备已连接，取消退后台");
                }
            }
        };
        try {
            registerReceiverCompat(app, rx, new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED));
            bootAclReceiver = rx;
        } catch (Throwable ignored) {
        }
    }

    private static void unregisterBootAclReceiver() {
        BroadcastReceiver rx = bootAclReceiver;
        bootAclReceiver = null;
        Context app = appCtx;
        if (rx != null && app != null) {
            try {
                app.unregisterReceiver(rx);
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isBtHoldActive() {
        Context c = appCtx;
        return btDisabledByGuard && c != null && isBtAutoToggleEnabled(c) && Hs5SessionState.isSessionActive();
    }

    /**
     * 收到 CarPlay 主屏视频流（110 流活跃）时 0 延迟立刻生效：
     * 无线/自动模式下此时 Wi-Fi 投屏已完全接管，蓝牙 RFCOMM 使命彻底结束，立即关闭整机蓝牙
     * 消除原先 10 秒倒计时的抢占窗口；显式有线模式仍不关整机蓝牙（只靠 CarBtAudioRoleGuard 断 HFP/A2DP）。
     */
    public static void onMainStreamActive(Context ctx) {
        if (ctx != null) {
            appCtx = ctx.getApplicationContext();
        }
        Context c = appCtx;
        if (c == null || !isBtAutoToggleEnabled(c)) {
            return;
        }
        if (!Hs5SessionState.hasSession() || !Hs5SessionState.isSessionActive()) {
            return;
        }
        cancelBtStabilize();
        disableBtIfOn(c, "carplay-main-stream-active");
    }

    /** 兼容入口：不再在 RECORD 阶段启动 10 秒盲等，统一等 110 主屏流实际就绪由 {@link #onMainStreamActive} 立刻关闭蓝牙。 */
    public static void onAirPlaySessionActive(Context ctx) {
        if (ctx != null) {
            appCtx = ctx.getApplicationContext();
        }
    }

    /** 兼容入口：不再在控制通道刚建链时盲等 10 秒（避免慢握手期间误掐蓝牙），统一由 {@link #onMainStreamActive} 触发。 */
    public static void onControlChannelRunning(Context ctx) {
        if (ctx != null) {
            appCtx = ctx.getApplicationContext();
        }
    }

    public static void cancelBtDisablePending() {
        cancelBtStabilize();
    }

    /** 取消排着的关蓝牙任务（参照实现 o34.w、X() 里 removeCallbacks(f2)）。 */
    private static void cancelBtStabilize() {
        MAIN.removeCallbacks(BT_STABILIZE_DISABLE_TASK);
        BT_STABILIZE.cancel();
    }

    public static void reEnableBtForWireless(Context ctx, String reason) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null || !btDisabledByGuard || isPowerSuspended()) {
            return;
        }
        setBtDisabledByGuard(c, false);
        lastBtDisableMs = 0L;
        enableBtIfOff(c, reason);
    }

    /** 进程冷启恢复：若上一进程在蓝牙关闭期间崩溃 / 被杀 / 在线更新覆盖安装，启动时立即自动恢复蓝牙。 */
    public static void restoreBtOnStartupIfNeeded(Context ctx) {
        if (ctx == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        boolean wasDisabledByGuard = false;
        try {
            wasDisabledByGuard = app.getSharedPreferences(PREFS_CP, Context.MODE_PRIVATE)
                    .getBoolean(KEY_BT_DISABLED_BY_GUARD, false);
        } catch (Throwable ignored) {
        }
        if (!wasDisabledByGuard) {
            return;
        }
        setBtDisabledByGuard(app, false);
        if (!Hs5PowerApController.isTx209Zero()) {
            enableBtIfOff(app, "startup-recover-bt");
        }
    }

    private static void setBtDisabledByGuard(Context ctx, boolean disabled) {
        btDisabledByGuard = disabled;
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return;
        }
        try {
            c.getSharedPreferences(PREFS_CP, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_BT_DISABLED_BY_GUARD, disabled)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static void ensureBtProfileGuard(Context ctx) {
        if (ctx != null) {
            registerBtProfileGuard(ctx.getApplicationContext());
        }
    }

    /**
     * 关蓝牙侧使能（方案 A：无线/自动模式默认全自动生效，忽略旧版可能留存的 false 偏好）。
     * 显式「有线」模式不关整机蓝牙（该模式下拔线后无蓝牙重连恢复入口，仅通过 CarBtAudioRoleGuard 拦截对端 HFP/A2DP）。
     */
    public static boolean isBtAutoToggleEnabled(Context ctx) {
        if (ctx == null) {
            return true;
        }
        return shouldAutoDisableBtOnSession(Hs5DevicePolicy.readTransportMode(ctx), true);
    }

    static boolean shouldAutoDisableBtOnSession(String transportMode, boolean btAutoTogglePref) {
        return btAutoTogglePref && !Hs5DevicePolicy.TRANSPORT_WIRED.equalsIgnoreCase(transportMode);
    }

    private static boolean readBtAutoTogglePref(Context ctx) {
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_CP, Context.MODE_PRIVATE)
                    .getBoolean(KEY_BT_AUTO_TOGGLE, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static String readAppearancePref(Context ctx) {
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_DISPLAY, Context.MODE_PRIVATE)
                    .getString(KEY_APPEARANCE, "auto");
        } catch (Throwable ignored) {
            return "auto";
        }
    }

    private static boolean isAutoAppearanceMode(Context ctx) {
        String mode = readAppearancePref(ctx);
        return !"dark".equalsIgnoreCase(mode) && !"light".equalsIgnoreCase(mode);
    }

    private static void registerUiNightObserver(final Context app) {
        if (uiNightObserver != null || app == null) {
            return;
        }
        try {
            ContentObserver obs = new ContentObserver(MAIN) {
                @Override
                public void onChange(boolean selfChange) {
                    MAIN.removeCallbacks(DEBOUNCED_APPEARANCE);
                    MAIN.postDelayed(DEBOUNCED_APPEARANCE, 300L);
                }
            };
            app.getContentResolver().registerContentObserver(
                    Settings.System.getUriFor("ui_night_mode"), false, obs);
            uiNightObserver = obs;
        } catch (Throwable ignored) {
        }
    }

    private static final String ACTION_A2DP_SINK_STATE =
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED";
    private static final String ACTION_HEADSET_CLIENT_STATE =
            "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";

    static boolean isBtAudioProfileStateAction(String action) {
        return BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                || BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                || ACTION_A2DP_SINK_STATE.equals(action)
                || ACTION_HEADSET_CLIENT_STATE.equals(action);
    }

    private static void registerBtProfileGuard(final Context app) {
        if (app == null || !isBtAutoToggleEnabled(app) || sessionBtReceiver != null) {
            return;
        }
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String action = intent.getAction();
                if (!isBtAudioProfileStateAction(action)) {
                    return;
                }
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                // 参照实现 h00.java:206-211 还要求 h2 —— 蓝牙是本应用在会话稳定后关掉的才再关一次。
                // 改前没有这一条：会话期间用户自己连上耳机，v2 会把整个蓝牙关掉。（参照实现不看会话是否活跃，v2 保留这两条。）
                if (shouldDisableBtOnProfileReconnect(
                        state == BluetoothProfile.STATE_CONNECTED, isBtAutoToggleEnabled(app), btDisabledByGuard)
                        && Hs5SessionState.hasSession()
                        && Hs5SessionState.isSessionActive()) {
                    disableBtIfOn(app, "a2dp-hfp-reconnect-anti-hijack");
                }
            }
        };
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
            f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
            f.addAction(ACTION_A2DP_SINK_STATE);
            f.addAction(ACTION_HEADSET_CLIENT_STATE);
            registerReceiverCompat(app, rx, f);
            sessionBtReceiver = rx;
        } catch (Throwable ignored) {
        }
    }

    /**
     * 参照实现 h00.java:206-211 —— A2DP 或 HFP 连上、bt_auto_toggle 开、且 h2（蓝牙是本应用在
     * 会话稳定后关掉的，对应 {@link #btDisabledByGuard}）为真，才调 o34.u0(…, false, "… reconnect while CarPlay active") 再关一次。
     *
     * @param connected 广播里的状态是不是 STATE_CONNECTED
     * @param btAutoToggle bt_auto_toggle_v1（含 v2 自有的「显式有线模式不关」规则）
     * @param btDisabledByGuard 蓝牙是不是本应用关的
     */
    static boolean shouldDisableBtOnProfileReconnect(boolean connected, boolean btAutoToggle,
                                                     boolean btDisabledByGuard) {
        return connected && btAutoToggle && btDisabledByGuard;
    }

    /**
     * 参照实现 X(str, z)（CarPlayHostActivity.java:1617-1623）：已有宽限在计时时，同档或更低的熄屏 / 熄火信号
     * 直接忽略、不重新计时；只有升档（1 档息屏 → 2 档熄火）才重新计时。
     *
     * @param pendingLevel  正在计时的宽限目标档，{@link #SUSPEND_NONE} 表示没有宽限在计时
     * @param incomingLevel 这次信号的档位（{@link #SUSPEND_SCREEN_OFF} / {@link #SUSPEND_IGNITION_OFF}）
     */
    public static boolean ignoreRepeatedPowerOffSignal(int pendingLevel, int incomingLevel) {
        return pendingLevel != SUSPEND_NONE && pendingLevel >= incomingLevel;
    }

    /**
     * 是否在普通熄屏（ACTION_SCREEN_OFF / 屏幕亮度归零轮询）时触发 1 档挂起断流：
     * 仅红旗 HS5 车机（{@link Hs5DevicePolicy#isHs5ExclusiveApDevice}）启用，用于兜底熄火锁车黑屏休眠；
     * 平板 / 手机等非 HS5 设备锁屏只是日常息屏（不会关热点，若单方面拆流会导致 iPhone 留在 CarPlay 模式、
     * 解锁后被迫整套重连），因此跳过 1 档熄屏拆流，保持会话后台保活，解锁后 Surface 重绑立即请求关键帧恢复。
     */
    static boolean shouldSuspendOnScreenOff(boolean isHs5Device) {
        return isHs5Device;
    }

    /** 排一次熄屏宽限（1 档）；宽限计时期间重复的熄屏信号不重排。 */
    private static void scheduleScreenOffGrace(Context ctx) {
        Context c = ctx != null ? ctx : appCtx;
        if (!shouldSuspendOnScreenOff(Hs5DevicePolicy.isHs5ExclusiveApDevice(c))) {
            return;
        }
        if (ignoreRepeatedPowerOffSignal(gracePendingLevel, SUSPEND_SCREEN_OFF)) {
            return;
        }
        MAIN.removeCallbacks(SCREEN_OFF_TASK);
        long graceMs = Hs5DevicePolicy.readScreenOffGraceSeconds(c) * 1000L;
        gracePendingLevel = SUSPEND_SCREEN_OFF;
        MAIN.postDelayed(SCREEN_OFF_TASK, graceMs);
    }

    private static void handlePowerBroadcast(Context ctx, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;
        if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            scheduleScreenOffGrace(ctx);
            return;
        }
        if (Intent.ACTION_SCREEN_ON.equals(action)) {
            MAIN.removeCallbacks(SCREEN_OFF_TASK);
            if (gracePendingLevel == SUSPEND_SCREEN_OFF) {
                gracePendingLevel = SUSPEND_NONE;
            }
            // Only SCREEN_OFF (level 1) cancels on SCREEN_ON; IGNITION_OFF (level 2) stays suspended until ignition ON
            if (suspendLevel == SUSPEND_SCREEN_OFF && (powerSuspended || SUSPEND_MACHINE.isSuspended())) {
                resumeAfterVehiclePowerOn(ctx, false, "screen-on");
            }
            return;
        }
        if (Intent.ACTION_SHUTDOWN.equals(action)) {
            MAIN.removeCallbacks(SCREEN_OFF_TASK);
            MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
            suspendForVehiclePowerOff(SUSPEND_IGNITION_OFF, "system-shutdown");
            return;
        }
        if (ACTION_FAW_POWER.equals(action)) {
            Bundle extras = intent.getExtras();
            Integer status = parsePowerStatus(extras != null ? extras.get("status") : null);
            int mapped = mapFawPowerStatus(status);
            if (mapped == FAW_POWER_IGNITION_OFF) {
                // 3110 固件实证（Constants.java:61,169-170 & HQCarSystemStatusManager.java:30-55）：
                // status==2 为真正 ACC_OFF（熄火/休眠），挂入 2 档熄火宽限，绝不能误当通电恢复！
                if (ignoreRepeatedPowerOffSignal(gracePendingLevel, SUSPEND_IGNITION_OFF)) {
                    return;
                }
                MAIN.removeCallbacks(SCREEN_OFF_TASK);
                MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
                long graceMs = Hs5DevicePolicy.readScreenOffGraceSeconds(ctx != null ? ctx : appCtx) * 1000L;
                suspendLevel = SUSPEND_IGNITION_OFF;
                SUSPEND_MACHINE.onIgnitionOff();
                gracePendingLevel = SUSPEND_IGNITION_OFF;
                MAIN.postDelayed(IGNITION_OFF_GRACE_TASK, graceMs);
                return;
            } else if (mapped == FAW_POWER_SCREEN_OFF) {
                // 3110 固件实证：status==0 为行车中手动息屏（CLOSE_SCREEN），只挂 1 档息屏宽限，
                // 亮屏或 status==1（OPEN_SCREEN）即可恢复，不再错锁 2 档熄火导致唤不醒。
                scheduleScreenOffGrace(ctx);
                return;
            } else if (mapped == FAW_POWER_OPEN_SCREEN) {
                // status==1 为 OPEN_SCREEN（亮屏/运行中）：TX209 不为 0 时取消宽限；
                // 若此前处于 1 档息屏挂起则直接亮屏恢复，若处于 2 档熄火挂起则按 powerOnResumes(suspendLevel, txOn) 恢复。
                boolean txOn = !Hs5PowerApController.isTx209Zero();
                if (txOn) {
                    MAIN.removeCallbacks(SCREEN_OFF_TASK);
                    MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
                    gracePendingLevel = SUSPEND_NONE;
                    oemScreenOffPending = false;
                }
                if (suspendLevel == SUSPEND_SCREEN_OFF && (powerSuspended || SUSPEND_MACHINE.isSuspended())) {
                    resumeAfterVehiclePowerOn(ctx, false, "faw-status-1-screen-on");
                } else if (powerOnResumes(suspendLevel, txOn)) {
                    resumeAfterVehiclePowerOn(ctx, true, "faw-status-1");
                }
                return;
            }
        }
        if (ACTION_QISI_POWER_IGN.equals(action) || ACTION_POWER_IGN.equals(action)) {
            Bundle extras = intent.getExtras();
            Integer vign = parsePowerStatus(extras != null ? extras.get("vign") : null);
            int ignAction = mapQisiIgnVign(vign);
            if (ignAction == FAW_POWER_IGNITION_OFF) {
                // 3092 固件实证（QISICarSystemStatusManager.sendIgStatusBroadcast）：vign==0 为 IG OFF（2 档熄火）
                if (ignoreRepeatedPowerOffSignal(gracePendingLevel, SUSPEND_IGNITION_OFF)) {
                    return;
                }
                MAIN.removeCallbacks(SCREEN_OFF_TASK);
                MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
                long graceMs = Hs5DevicePolicy.readScreenOffGraceSeconds(ctx != null ? ctx : appCtx) * 1000L;
                suspendLevel = SUSPEND_IGNITION_OFF;
                SUSPEND_MACHINE.onIgnitionOff();
                gracePendingLevel = SUSPEND_IGNITION_OFF;
                MAIN.postDelayed(IGNITION_OFF_GRACE_TASK, graceMs);
                return;
            } else if (ignAction == FAW_POWER_OPEN_SCREEN) {
                // 3092 固件实证：vign==1 为 IG ON（确认点火唤醒）
                MAIN.removeCallbacks(SCREEN_OFF_TASK);
                MAIN.removeCallbacks(IGNITION_OFF_GRACE_TASK);
                gracePendingLevel = SUSPEND_NONE;
                oemScreenOffPending = false;
                if (suspendLevel != SUSPEND_NONE || powerSuspended || SUSPEND_MACHINE.isSuspended()) {
                    resumeAfterVehiclePowerOn(ctx, true, "qisi-vign-1");
                } else {
                    com.carup.car.keepalive.CarUpKeepAliveService.onVehiclePowerOn();
                }
                return;
            }
        }
        if (ACTION_FAW_POWER.equals(action)
                || ACTION_POWER_IGN.equals(action)
                || ACTION_QISI_POWER_IGN.equals(action)
                || ACTION_POWER_MODE.equals(action)
                || ACTION_POWER_STATE.equals(action)) {
            // 参照实现 h00.java:129-136：没被上面的 faw 分支消费掉的车厂电源信号，在这里记「车厂电源信号：…」（面板日志 + HSPower）
            try {
                Bundle extras = intent.getExtras();
                String keys = extras == null || extras.keySet() == null ? "（无附加信息）"
                        : android.text.TextUtils.join(" ", extras.keySet());
                Log.i(TAG, "车厂电源信号：" + action + " " + keys);
            } catch (Throwable ignored) {
            }
            PowerManager pm = null;
            try {
                Context c = ctx != null ? ctx : appCtx;
                if (c != null) {
                    pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                }
            } catch (Throwable ignored) {
            }
            if (pm != null && !pm.isInteractive()) {
                scheduleScreenOffGrace(ctx);
            } else if (pm != null && pm.isInteractive() && suspendLevel == SUSPEND_SCREEN_OFF) {
                MAIN.removeCallbacks(SCREEN_OFF_TASK);
                gracePendingLevel = SUSPEND_NONE;
                resumeAfterVehiclePowerOn(ctx, false, "oem-power-" + action);
            }
        }
    }

    static final int FAW_POWER_UNKNOWN = -1;
    static final int FAW_POWER_SCREEN_OFF = 0;
    static final int FAW_POWER_OPEN_SCREEN = 1;
    static final int FAW_POWER_IGNITION_OFF = 2;

    /**
     * 3110 固件实证映射（Constants.java:19,61,169-170 & HQCarSystemStatusManager.java:30-55）：
     * 0 = CLOSE_SCREEN（手动息屏，1 档）、1 = OPEN_SCREEN（亮屏/恢复）、2 = ACC_OFF（真正熄火，2 档）。
     */
    static int mapFawPowerStatus(Integer status) {
        if (status == null) return FAW_POWER_UNKNOWN;
        if (status == 0) return FAW_POWER_SCREEN_OFF;
        if (status == 1) return FAW_POWER_OPEN_SCREEN;
        if (status == 2) return FAW_POWER_IGNITION_OFF;
        return FAW_POWER_UNKNOWN;
    }

    /**
     * 3092 固件实证映射（QISICarSystemStatusManager.sendIgStatusBroadcast，extra="vign"）：
     * 0 = IG OFF（2 档熄火）、1 = IG ON（确认点火唤醒）。
     */
    static int mapQisiIgnVign(Integer vign) {
        if (vign == null) return FAW_POWER_UNKNOWN;
        if (vign == 0) return FAW_POWER_IGNITION_OFF;
        if (vign == 1) return FAW_POWER_OPEN_SCREEN;
        return FAW_POWER_UNKNOWN;
    }

    private static Integer parsePowerStatus(Object raw) {
        if (raw instanceof Integer) return (Integer) raw;
        if (raw instanceof String) {
            try {
                return Integer.valueOf(((String) raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static void suspendForVehiclePowerOff(int targetLevel, String reason) {
        // 走到这里时宽限要么已到点、要么已被调用方取消（参照实现 yz case 1 到点后清 x3）
        gracePendingLevel = SUSPEND_NONE;
        if (powerSuspended && suspendLevel >= targetLevel) return;
        suspendLevel = Math.max(suspendLevel, targetLevel);
        if (targetLevel >= SUSPEND_IGNITION_OFF) {
            SUSPEND_MACHINE.onIgnitionOff();
        } else {
            SUSPEND_MACHINE.onScreenOffGraceElapsed();
        }
        if (powerSuspended) {
            return;
        }
        powerSuspended = true;
        Log.i(TAG, "vehicle power off -> suspending CarPlay & SoftAp (" + reason + ", level=" + suspendLevel + ")");
        IncidentArchiveManager.recordEvent(
                IncidentArchiveManager.CAT_CONNECTION,
                "power off suspend (" + reason + ") level=" + suspendLevel);
        cancelBtStabilize();
        try {
            HqViewFocusHold.release(appCtx);
        } catch (Throwable ignored) {
        }
        if (targetLevel >= SUSPEND_IGNITION_OFF && appCtx != null) {
            // 车辆熄火自动恢复原车蓝牙开关与 HFP/A2DP 优先级，避免下次不开 CarPlay 或卸载后原车蓝牙不可用。
            // 此时 powerSuspended 已为 true，CarUpKeepAliveService 不会因重开蓝牙误拉起宿主。
            if (btDisabledByGuard) {
                setBtDisabledByGuard(appCtx, false);
                enableBtIfOff(appCtx, "ignition-off-restore-bt");
            }
            try {
                com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(appCtx, "ignition-off", false);
            } catch (Throwable ignored) {
            }
        }
        Activity act = hostRef != null ? hostRef.get() : null;
        if ((act != null && !act.isFinishing()) || Hs5SessionState.hasSession()) {
            resumeCarPlayOnWake = true;
        }
        Hs5PowerApController.beginTeardownBarrierIfNeeded();
        MAIN.post(() -> Hs5SessionState.requestShutdown(reason));
        try {
            com.carup.car.ultra.AmbientRhythmController.get().scheduleRestore();
        } catch (Throwable ignored) {
        }
        try {
            if (Hs5DevicePolicy.isHs5ExclusiveApDevice(appCtx)) {
                // 3110 熄火最先触发 hq-tx209-0（1s 防抖快于 ACTION_FAW_POWER 8s 宽限），
                // 必须无条件停掉本机 dropbear 自建 AP，避免熄火后手机仍粘连死热点或次日唤醒成半残态。
                GuestSoftApLauncher.stopLocalApAsync();
                if (!"hq-tx209-0".equals(reason)) {
                    Hs5PowerApController.onPowerOff(appCtx);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void resumeAfterVehiclePowerOn(Context ctx, boolean confirmedIgnitionOn, String reason) {
        if (suspendLevel == SUSPEND_IGNITION_OFF && !confirmedIgnitionOn) {
            Log.i(TAG, "ignoring wake (" + reason + "): ignition still OFF");
            return;
        }
        if (confirmedIgnitionOn) {
            SUSPEND_MACHINE.onIgnitionOn();
        } else {
            SUSPEND_MACHINE.onScreenOn();
        }
        suspendLevel = SUSPEND_NONE;
        powerSuspended = false;
        Log.i(TAG, "vehicle power wake -> resuming AP & CarPlay (" + reason + ")");
        IncidentArchiveManager.recordEvent(
                IncidentArchiveManager.CAT_CONNECTION,
                "power wake resume (" + reason + ") ign=" + confirmedIgnitionOn);
        final Context app = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (app == null) return;
        Hs5PowerApController.onPowerOn(app);
        if (btDisabledByGuard) {
            setBtDisabledByGuard(app, false);
            enableBtIfOff(app, "power-wake");
        }
        try {
            com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(app, "power-wake", false);
        } catch (Throwable ignored) {
        }
        Hs5LocalApCoordinator.forceRetryLocalAp(app);
        // 传输切换轮询改成事件驱动后，靠亮屏 / 来电重新起跑。亮屏广播先到保活服务、
        // 这边还没解除挂起时，它会空手返回；这里解除后补一次通知，免得轮询停在「电源挂起」上不再起来。
        try {
            com.carup.car.keepalive.CarUpKeepAliveService.onVehiclePowerOn();
        } catch (Throwable ignored) {
        }
        final boolean needReconnect = resumeCarPlayOnWake;
        resumeCarPlayOnWake = false;
        final boolean autoStartOnWake = confirmedIgnitionOn
                && app.getSharedPreferences(PREFS_CP, Context.MODE_PRIVATE).getBoolean("auto_start_on_boot", true)
                && !app.getSharedPreferences(com.carup.car.keepalive.CarUpKeepAliveService.PREFS, Context.MODE_PRIVATE)
                        .getBoolean("user_disabled", false);
        MAIN.postDelayed(() -> {
            if (needReconnect) {
                if (Hs5SessionState.getHostCallbacks() != null) {
                    Hs5SessionState.requestRestart(reason);
                } else {
                    launchHostFromPowerWake(app, "vehicle power wake -> relaunched headless host activity");
                }
            } else if (autoStartOnWake && !hostVisible) {
                // 车机过夜休眠（STR，TX209 0->1）唤醒且开启「开机自启」时，即使熄火前已断开/退后台也自动拉回前台
                launchHostFromPowerWake(app, "vehicle ignition wake -> auto-launched host activity");
            }
        }, 600L);
    }

    private static void launchHostFromPowerWake(Context app, String logMessage) {
        try {
            Intent launch = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                app.startActivity(launch);
                Log.i(TAG, logMessage);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void disableBtIfOn(Context ctx, String reason) {
        disableBtIfOn(ctx, reason, true);
    }

    private static void disableBtIfOn(final Context ctx, final String reason, boolean allowRetry) {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return;
            long now = System.currentTimeMillis();
            if (now - lastBtDisableMs < BT_DISABLE_DEDUP_MS) return;
            lastBtDisableMs = now;
            Object ret = adapter.getClass().getMethod("disable").invoke(adapter);
            boolean accepted = shouldMarkBtDisabled(ret, adapter.isEnabled());
            if (accepted) {
                setBtDisabledByGuard(ctx, true);
                Log.i(TAG, "CarPlay active; BT disable requested=" + ret + " (" + reason + ")");
            } else {
                Log.w(TAG, "BT disable rejected by adapter ret=" + ret + " (" + reason + "), retry=" + allowRetry);
                if (allowRetry) {
                    lastBtDisableMs = 0L;
                    MAIN.postDelayed(() -> {
                        if (!powerSuspended && Hs5SessionState.hasSession()
                                && Hs5SessionState.isSessionActive() && isBtAutoToggleEnabled(ctx)) {
                            disableBtIfOn(ctx, reason + "-retry", false);
                        }
                    }, BT_DISABLE_RETRY_MS);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** adapter.disable() 明确返回 true 或适配器已处于关闭状态才记 btDisabledByGuard。 */
    static boolean shouldMarkBtDisabled(Object disableReturn, boolean stillEnabledAfterCall) {
        return Boolean.TRUE.equals(disableReturn) || !stillEnabledAfterCall;
    }

    /**
     * 恢复蓝牙前要不要拦：参照实现 :2321 只在无线时由界面恢复蓝牙，有线稳态下蓝牙关闭是常态（CarPlayKeepAliveService.g()）。
     * v2 自有的显式「有线」模式现在也会在会话稳定后关蓝牙，所以改成「iPhone 还插着（有线稳态）不重开，拔线后才重开」——
     * 保活探测在宿主确认后停轮询，宿主存活时没有别的入口会重开；改前这里在有线模式一律直接返回，蓝牙会一直关着。
     */
    static boolean btRestoreBlockedByWiredSteady(String transportMode, boolean usbIphoneAttached) {
        return Hs5DevicePolicy.TRANSPORT_WIRED.equalsIgnoreCase(transportMode) && usbIphoneAttached;
    }

    private static void enableBtIfOff(Context ctx, String reason) {
        if (btRestoreBlockedByWiredSteady(Hs5DevicePolicy.readTransportMode(ctx),
                Hs5DevicePolicy.detectUsbIphone(ctx) != null)) {
            return;
        }
        lastBtDisableMs = 0L;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || adapter.isEnabled()) return;
            Object ret = adapter.getClass().getMethod("enable").invoke(adapter);
            Log.i(TAG, "BT restore enable requested=" + ret + " (" + reason + ")");
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasAnyConnectedBtDevice(Context ctx) {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return false;
            if (adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED
                    || adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED) {
                return true;
            }
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d == null) continue;
                    try {
                        Object conn = d.getClass().getMethod("isConnected").invoke(d);
                        if (Boolean.TRUE.equals(conn)) return true;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void registerReceiverCompat(Context ctx, BroadcastReceiver rx, IntentFilter filter) {
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
        } else {
            ctx.registerReceiver(rx, filter);
        }
    }

    public static void exitToHeadUnit(final Activity activity) {
        if (activity == null) {
            return;
        }
        MAIN.post(() -> {
            if (Hs5DevicePolicy.isReturnBallEnabled(activity)
                    && Build.VERSION.SDK_INT >= 23
                    && !Settings.canDrawOverlays(activity)) {
                Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted; return floating ball unavailable");
                SharedPreferences sp = activity.getSharedPreferences("floating_ball", 0);
                if (sp.getBoolean("overlay_permission_requested", false)) {
                    Toast.makeText(
                            activity,
                            "悬浮球需要悬浮窗权限，请在系统设置的应用权限里允许",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                sp.edit().putBoolean("overlay_permission_requested", true).apply();
                Toast.makeText(
                        activity,
                        "先在接下来的页面允许“显示悬浮窗”，再点一次 CarPlay 里的应用图标即可回原车",
                        Toast.LENGTH_LONG).show();
                try {
                    activity.startActivity(new Intent(
                            "android.settings.action.MANAGE_OVERLAY_PERMISSION",
                            Uri.parse("package:" + activity.getPackageName()))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (android.content.ActivityNotFoundException e) {
                    // 参照实现 o34.J:437-439：l("悬浮窗授权页无法打开：" + e2)
                    Log.w(TAG, "悬浮窗授权页无法打开：" + e);
                } catch (Throwable ignored) {
                }
                return;
            }
            com.carup.car.panel.CarUpReturnBall.showAfterExit(activity);
            try {
                Intent i = new Intent(Intent.ACTION_MAIN)
                        .setClassName("com.faw.hqzl3.launcherapp",
                                "com.faw.hqzl3.launcherapp.HomeActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
            try {
                Intent home = new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(home);
            } catch (Throwable t) {
                try {
                    activity.moveTaskToBack(true);
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
