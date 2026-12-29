package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.panel.Hs5FirmwareCheck;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Monitors HS5 HQVehicleService power state (TX 209) and automatically stops/restores
 * the system SoftAp on ignition off/on so iPhones disconnect immediately and reconnect smoothly.
 * Matches reference implementation `ie1` / `j20` / `k20` behavior.
 */
public final class Hs5PowerApController {

    private static final String TAG = "CARUP-POWER-AP";
    public static final String PREFS = "hs5_power_ap";
    public static final String KEY_RESTORE = "restore";
    private static final int TX_POWER_STATE = 209;
    private static final int WIFI_AP_STATE_DISABLED = 11;
    private static final int WIFI_AP_STATE_ENABLING = 12;
    private static final int WIFI_AP_STATE_ENABLED = 13;
    private static final String HQ_PKG = "com.faw.hqzl3.hqvehicleservice";
    private static final String HQ_CLS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    private static final String HQ_DESCRIPTOR = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    private static final Pattern BINDER_OK = Pattern.compile("00000000\\s+00000001");

    /**
     * 参照实现 je1.a(Integer, long)（je1.java:9-39，字节码同）：电源接通(1) 立即确认；电源断开(0) 要连续保持 >= 1000 ms 才确认；
     * 两次样本间隔 > 4000 ms 或时间倒退时丢弃候选、从当前样本重新计时；与上次确认值相同则不重复上报。
     * Pure JVM friendly for unit tests.
     */
    public static final class PowerStateDebouncer {
        private static final long MIN_HOLD_MS = 1_000L;
        private static final long SAMPLE_GAP_RESET_MS = 4_000L;
        private Integer confirmedState;
        private long candidateSinceMs = -1L;
        private long lastSampleMs = -1L;

        public synchronized Integer sample(Integer rawValue, long elapsedMs) {
            if (lastSampleMs >= 0 && (elapsedMs < lastSampleMs || elapsedMs - lastSampleMs > SAMPLE_GAP_RESET_MS)) {
                candidateSinceMs = -1L;
            }
            lastSampleMs = elapsedMs;
            if (rawValue == null || (rawValue != 0 && rawValue != 1)) {
                candidateSinceMs = -1L;
                return null;
            }
            int next;
            if (rawValue == 1) {
                candidateSinceMs = -1L;
                next = 1;
            } else {
                long since = candidateSinceMs;
                if (since < 0) {
                    candidateSinceMs = elapsedMs;
                    return null;
                }
                if (elapsedMs - since < MIN_HOLD_MS) {
                    return null;
                }
                next = 0;
            }
            Integer previous = confirmedState;
            if (previous != null && previous == next) {
                return null;
            }
            confirmedState = next;
            return confirmedState;
        }

        public synchronized Integer getConfirmedState() {
            return confirmedState;
        }
    }

    private static final PowerStateDebouncer DEB = new PowerStateDebouncer();
    private static final AtomicLong AP_EPOCH = new AtomicLong(0L);
    private static volatile boolean started;
    private static volatile boolean powerSuspended;
    private static volatile boolean restorePending;
    private static volatile WifiConfiguration savedConfig;
    private static volatile long nextApActionMs;
    private static volatile long nextBindAttemptMs;
    private static volatile IBinder hqBinder;
    private static volatile ServiceConnection hqConn;
    private static volatile ScheduledExecutorService executor;
    private static volatile Context appCtx;
    private static volatile CountDownLatch teardownLatch;
    /** 参照实现 k20.g.d：进程启动后必须见过一次 onPowerOn 才允许恢复 SoftAp。 */
    private static volatile boolean powerOnSeen;
    /** 参照实现 k20.h：stopSoftAp 请求后置位；下个 tick 读到 DISABLED(11) 时打「verified」日志并清位（j20.java:99-105）。 */
    private static volatile boolean stopVerifyPending;
    private static volatile int restoreAttempts;

    private Hs5PowerApController() {
    }

    public static synchronized void ensureStarted(Context ctx) {
        if (ctx == null || started) {
            return;
        }
        Context app = ctx.getApplicationContext();
        appCtx = app;
        if (!Hs5FirmwareCheck.detect(app).hasHqVehicle) {
            return;
        }
        started = true;
        restorePending = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_RESTORE, false);
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "carup-power-ap");
            t.setDaemon(true);
            return t;
        });
        executor = exec;
        exec.scheduleWithFixedDelay(() -> pollTick(app), 0L, 1L, TimeUnit.SECONDS);
        Log.i(TAG, "TX209 power/SoftAp watcher started");
    }

    public static boolean isPowerSuspended() {
        return powerSuspended || restorePending;
    }

    public static boolean isTx209Zero() {
        Integer s = DEB.getConfirmedState();
        return s != null && s == 0;
    }

    public static void beginTeardownBarrierIfNeeded() {
        if (com.carup.car.hs5.Hs5SessionState.hasSession()
                || com.carup.car.hs5.Hs5SessionState.getHostCallbacks() != null) {
            CountDownLatch cur = teardownLatch;
            if (cur == null || cur.getCount() == 0L) {
                teardownLatch = new CountDownLatch(1);
            }
        }
    }

    public static void notifyCarPlayTeardownDone() {
        CountDownLatch latch = teardownLatch;
        if (latch != null) {
            latch.countDown();
        }
        // 参照实现 k20.b：拆除完成即清节流，允许下一 tick 立即停 AP。
        nextApActionMs = 0L;
    }

    public static void onPowerOff(Context ctx) {
        powerSuspended = true;
        // 参照实现 k20.a：断电事件清节流，停 AP 不受上一个恢复动作的 10s 节流影响。
        nextApActionMs = 0L;
        final long epoch = AP_EPOCH.incrementAndGet();
        final Context app = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (app == null) {
            return;
        }
        ScheduledExecutorService exec = executor;
        if (exec != null && !exec.isShutdown()) {
            exec.execute(() -> awaitTeardownThenStopAp(app, epoch));
        } else {
            awaitTeardownThenStopAp(app, epoch);
        }
    }

    private static void awaitTeardownThenStopAp(Context app, long epoch) {
        // 参照实现 st3.b1（st3.java:977-996）/ CarPlayHostActivity.a0（:2327-2332）：断电即 k20.a()（置挂起、清节流 f=0），
        // SoftAp 由下个 tick 直接停，不等 CarPlay 拆完；拆除完成只是 k20.b(epoch) 再清一次节流（notifyCarPlayTeardownDone）。
        // v2 原先在此最多等 teardownLatch 4s 才停 AP，已去掉；latch 仍由 beginTeardownBarrierIfNeeded 维护。
        if (AP_EPOCH.get() == epoch && powerSuspended) {
            handleSoftApOnPowerOff(app);
        }
    }

    public static void onPowerOn(Context ctx) {
        Integer latestTx = DEB.getConfirmedState();
        if (latestTx != null && latestTx.intValue() == 0) {
            Log.i(TAG, "power Wi-Fi: refuse SoftAp restore while TX209 ignition=0");
            return;
        }
        powerSuspended = false;
        powerOnSeen = true;
        restoreAttempts = 0;
        long expectedEpoch = AP_EPOCH.incrementAndGet();
        Context app = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (app == null) {
            return;
        }
        if (restorePending) {
            nextApActionMs = 0L;
            ScheduledExecutorService exec = executor;
            if (exec != null && !exec.isShutdown()) {
                exec.execute(() -> handleSoftApRestore(app, expectedEpoch));
            } else {
                handleSoftApRestore(app, expectedEpoch);
            }
        }
    }

    private static void pollTick(Context ctx) {
        try {
            Integer raw = queryTx209(ctx);
            if (raw == null) {
                unbindHq(ctx);
            }
            Integer confirmed = DEB.sample(raw, SystemClock.elapsedRealtime());
            if (confirmed != null) {
                Log.i(TAG, "HQ power TX209=" + confirmed + " (confirmed)");
                if (confirmed == 0) {
                    powerSuspended = true;
                    long epoch = AP_EPOCH.incrementAndGet();
                    beginTeardownBarrierIfNeeded();
                    Hs5VehicleLifecycleGuard.onVehiclePowerTxState(ctx, 0);
                    awaitTeardownThenStopAp(ctx, epoch);
                } else {
                    onPowerOn(ctx);
                    Hs5VehicleLifecycleGuard.onVehiclePowerTxState(ctx, 1);
                }
            } else if (restorePending && !powerSuspended && powerOnSeen) {
                // 参照实现 j20 恢复门 g.d||TX==1：崩溃重启 + restore 残留时，没见过 onPowerOn 不能自启热点。
                handleSoftApRestore(ctx, AP_EPOCH.get());
            } else if (powerSuspended) {
                handleSoftApOnPowerOff(ctx);
            }
        } catch (Throwable t) {
            Log.w(TAG, "TX209 poll failed: " + t.getClass().getSimpleName());
        }
    }

    private static Integer queryTx209(Context ctx) {
        IBinder binder = hqBinder;
        long now = SystemClock.elapsedRealtime();
        if (binder == null && now >= nextBindAttemptMs) {
            nextBindAttemptMs = now + 10_000L;
            binder = bindHqSync(ctx);
        }
        if (binder == null || !binder.isBinderAlive()) {
            hqBinder = null;
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HQ_DESCRIPTOR);
            if (binder.transact(TX_POWER_STATE, data, reply, 0)) {
                reply.readException();
                if (reply.dataAvail() >= 4) {
                    return reply.readInt();
                }
            }
        } catch (Throwable ignored) {
            hqBinder = null;
        } finally {
            data.recycle();
            reply.recycle();
        }
        return null;
    }

    private static IBinder bindHqSync(Context ctx) {
        try {
            final CountDownLatch latch = new CountDownLatch(1);
            ServiceConnection conn = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    hqBinder = service;
                    latch.countDown();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    hqBinder = null;
                }
            };
            Intent intent = new Intent(HQ_CLS).setComponent(new ComponentName(HQ_PKG, HQ_CLS));
            if (ctx.bindService(intent, conn, Context.BIND_AUTO_CREATE)) {
                hqConn = conn;
                // 参照实现 ke1.b()（ke1.java:55）：c.await(5L, SECONDS)——bind 5s 等待。
                latch.await(5L, TimeUnit.SECONDS);
                return hqBinder;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void unbindHq(Context ctx) {
        ServiceConnection conn = hqConn;
        hqConn = null;
        hqBinder = null;
        if (conn != null) {
            try {
                ctx.unbindService(conn);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void handleSoftApOnPowerOff(Context ctx) {
        long now = SystemClock.elapsedRealtime();
        if (now < nextApActionMs) {
            return;
        }
        nextApActionMs = now + 10_000L;
        WifiManager wm = ctx.getSystemService(WifiManager.class);
        if (wm == null) {
            return;
        }
        Integer state = getWifiApState(wm);
        if (state == null || (state != WIFI_AP_STATE_ENABLED && state != WIFI_AP_STATE_ENABLING)) {
            if (state != null && state == WIFI_AP_STATE_DISABLED) {
                if (stopVerifyPending) {
                    // 参照实现 j20.case0（j20.java:99-105）：k20.h 置位时才打「verified」日志，然后清位。
                    Log.i(TAG, "power Wi-Fi: SoftAp disabled verified; phone association removed");
                    stopVerifyPending = false;
                } else {
                    Log.i(TAG, "power Wi-Fi: SoftAp already disabled");
                }
            }
            return;
        }
        if (!restorePending) {
            final long epochBeforeSave = AP_EPOCH.get();
            savedConfig = getWifiApConfiguration(wm);
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            // 参照实现 j20（字节码 736-741）：commit 失败直接 return，不停 AP——否则热点停了但
            // restore 标志没落盘，下次上电原热点配置丢失。
            if (!prefs.edit().putBoolean(KEY_RESTORE, true).commit()) {
                Log.w(TAG, "power Wi-Fi: persist restore flag failed; keep SoftAp running");
                nextApActionMs = now + 1_000L;
                return;
            }
            restorePending = true;
            // 参照实现 j20（字节码 742-752）：写盘期间若已来电（epoch 变化），不再停 AP。
            if (AP_EPOCH.get() != epochBeforeSave) {
                Log.i(TAG, "power Wi-Fi: power returned during save; skip SoftAp stop");
                return;
            }
        }
        boolean stopped = requestSoftAp(ctx, wm, false);
        if (!stopped) {
            // 非 root 3090 等车机无法由本应用关/开系统热点：立刻清除刚写入的 restore 标志，
            // 防止次日开机/唤醒时 restorePending 永远为 true 把自启动永久锁死。
            clearRestoreFlag(ctx, "power Wi-Fi: SoftAp stop unsupported on this head unit; clearing restore flag");
            return;
        }
        // 参照实现 j20.case0（j20.java:131-133）：k20.f(stop) 后 k20.h = true。
        stopVerifyPending = true;
        nextApActionMs = now + 1_000L;
    }

    private static void handleSoftApRestore(Context ctx, long expectedEpoch) {
        if (AP_EPOCH.get() != expectedEpoch || powerSuspended) {
            return;
        }
        Integer latestTx = DEB.getConfirmedState();
        if (latestTx != null && latestTx.intValue() == 0) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < nextApActionMs) {
            return;
        }
        nextApActionMs = now + 10_000L;
        WifiManager wm = ctx.getSystemService(WifiManager.class);
        if (wm == null) {
            clearRestoreFlag(ctx, "power Wi-Fi: WifiManager unavailable; clearing restore flag");
            notifyKeepAlivePowerReady();
            return;
        }
        Integer state = getWifiApState(wm);
        if (shouldClearRestoreFlag(state)) {
            clearRestoreFlag(ctx, "power Wi-Fi: original SoftAp restored and verified (state=" + state + ")");
            notifyKeepAlivePowerReady();
            return;
        }
        if (state != null && state == WIFI_AP_STATE_ENABLING) {
            nextApActionMs = now + 1_000L;
            return;
        }
        boolean accepted = requestSoftAp(ctx, wm, true);
        int attempts = ++restoreAttempts;
        if (shouldGiveUpRestoreOnFailure(accepted, attempts)) {
            clearRestoreFlag(ctx, "power Wi-Fi: SoftAp restore unavailable (accepted=" + accepted
                    + ", attempts=" + attempts + "); clearing restore flag so auto-start proceeds");
            notifyKeepAlivePowerReady();
            return;
        }
        nextApActionMs = now + 1_000L;
    }

    /** 非 root 车机请求 startSoftAp 立即被拒或连续 2 次重试仍未拉起时放弃阻塞 restorePending，避免永久卡死开机自启。 */
    public static boolean shouldGiveUpRestoreOnFailure(boolean requestAccepted, int consecutiveAttempts) {
        return !requestAccepted || consecutiveAttempts >= 2;
    }

    private static void clearRestoreFlag(Context ctx, String logMsg) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit().remove(KEY_RESTORE).commit();
        restorePending = false;
        restoreAttempts = 0;
        savedConfig = null;
        Log.i(TAG, logMsg);
    }

    private static void notifyKeepAlivePowerReady() {
        try {
            com.carup.car.keepalive.CarUpKeepAliveService.onVehiclePowerOn();
        } catch (Throwable ignored) {
        }
    }

    /** 参照实现 j20.java:76-82：仅在 SoftAp 确认进入 WIFI_AP_STATE_ENABLED(13) 后才清除 restore 标志。 */
    public static boolean shouldClearRestoreFlag(Integer apState) {
        return apState != null && apState.intValue() == WIFI_AP_STATE_ENABLED;
    }

    private static Integer getWifiApState(WifiManager wm) {
        try {
            Object val = WifiManager.class.getMethod("getWifiApState").invoke(wm);
            return val instanceof Integer ? (Integer) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static WifiConfiguration getWifiApConfiguration(WifiManager wm) {
        try {
            Object val = WifiManager.class.getMethod("getWifiApConfiguration").invoke(wm);
            return val instanceof WifiConfiguration ? (WifiConfiguration) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean requestSoftAp(Context ctx, WifiManager wm, boolean enable) {
        try {
            Object ret = enable
                    ? WifiManager.class.getMethod("startSoftAp", WifiConfiguration.class).invoke(wm, savedConfig)
                    : WifiManager.class.getMethod("stopSoftAp").invoke(wm);
            if (!Boolean.FALSE.equals(ret)) {
                Log.i(TAG, "power Wi-Fi: " + (enable ? "start" : "stop") + "SoftAp requested");
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> stub = Class.forName("android.net.wifi.IWifiManager$Stub");
            Field f = stub.getDeclaredField(enable ? "TRANSACTION_startSoftAp" : "TRANSACTION_stopSoftAp");
            f.setAccessible(true);
            int code = f.getInt(null);
            if (code >= 1 && code < 501) {
                String cmd = "su 0 service call wifi " + code + (enable ? " i32 0" : "");
                Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
                final java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                Thread drainer = new Thread(() -> {
                    byte[] buf = new byte[1024];
                    try (java.io.InputStream in = p.getInputStream()) {
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            synchronized (baos) {
                                if (baos.size() < 16_384) {
                                    baos.write(buf, 0, n);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }, "carup-power-ap-su");
                drainer.setDaemon(true);
                drainer.start();
                try {
                    boolean finished = p.waitFor(3L, TimeUnit.SECONDS);
                    if (!finished) {
                        p.destroyForcibly();
                        Log.w(TAG, "power Wi-Fi: root SoftAp call timed out after 3s");
                        return false;
                    }
                    drainer.join(200L);
                    String out;
                    synchronized (baos) {
                        out = new String(baos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                    }
                    boolean ok = BINDER_OK.matcher(out).find();
                    Log.i(TAG, "power Wi-Fi: root Binder " + (enable ? "start" : "stop") + " accepted=" + ok);
                    return ok;
                } finally {
                    try { p.destroyForcibly(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "power Wi-Fi: root SoftAp call failed: " + t.getClass().getSimpleName());
        }
        return false;
    }
}
