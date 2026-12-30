package com.carup.car.wireless;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.cluster.Hs5VehicleLifecycleGuard;
import com.carup.car.hs5.Hs5DevicePolicy;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Single-flight coordinator for HS5 3110/3090/3092 local 5GHz self-start AP.
 */
public final class Hs5LocalApCoordinator {

    public interface ApReadyListener {
        void onLocalApReady(String ssid, String password, int channel);
        default void onLocalApFailed(String error) {}
    }

    private static final String TAG = "CARUP-GUEST-AP";
    private static final long LOCAL_AP_AUTO_COOLDOWN_MS = 60_000L;
    private static final long LOCAL_AP_AUTO_COOLDOWN_HS5_MS = 15_000L;
    private static final long LOCAL_AP_FORCE_RESTART_COOLDOWN_MS = 180_000L;
    private static final int MAX_FORCE_RESTART_PER_DISCONNECT = 2;
    private static final int MAX_HS5_RETRY_ROUNDS = 3;
    private static final AtomicBoolean LOCAL_AP_AUTO_RUNNING = new AtomicBoolean(false);
    private static final AtomicBoolean HS5_RETRY_SCHEDULED = new AtomicBoolean(false);
    private static final AtomicInteger HS5_RETRY_ROUND = new AtomicInteger(0);
    private static final AtomicInteger FORCE_RESTART_STREAK = new AtomicInteger(0);
    private static volatile long lastLocalApAutoFailAt = 0L;
    private static volatile long lastLocalApForceRestartAt = 0L;
    private static volatile String lastError = "";
    private static volatile ApReadyListener readyListener;

    /** 纯判定：3090/3092/3110 红旗车机绝不因拉起失败而永久关闭「自启 AP」开关。 */
    static boolean shouldDisableAutoApOnFailure(boolean isHs5ExclusiveDevice) {
        return !isHs5ExclusiveDevice;
    }

    /** 纯判定：HS5 后台自愈重试间隔（20s -> 30s -> 60s，最多追试 3 轮）。 */
    static long hs5RetryDelayMs(int round) {
        if (round <= 0) {
            return 20_000L;
        }
        if (round == 1) {
            return 30_000L;
        }
        return 60_000L;
    }

    /** 纯判定：HS5 后台自动重试是否仍在安全轮次预算内（最多 3 轮，防止异常车机无限循环刷驱动）。 */
    static boolean canScheduleHs5Retry(int completedRounds) {
        return completedRounds >= 0 && completedRounds < MAX_HS5_RETRY_ROUNDS;
    }

    /** 纯判定：CarPlay 握手看门狗触发强拆重建 AP 的安全闸（单次断连期间最多 2 次，且至少间隔 3 分钟）。 */
    static boolean canForceRestartOnWatchdog(int streakCount, long elapsedSinceLastMs) {
        if (streakCount >= MAX_FORCE_RESTART_PER_DISCONNECT) {
            return false;
        }
        return elapsedSinceLastMs < 0L || elapsedSinceLastMs >= LOCAL_AP_FORCE_RESTART_COOLDOWN_MS;
    }

    /** CarPlay 会话连上后清零自愈计数，恢复下一轮完整保护预算。 */
    public static void onCarPlayConnected() {
        FORCE_RESTART_STREAK.set(0);
        HS5_RETRY_ROUND.set(0);
    }

    private Hs5LocalApCoordinator() {
    }

    public static void setApReadyListener(ApReadyListener listener) {
        readyListener = listener;
    }

    public static boolean isLocalApAutoRunning() {
        return LOCAL_AP_AUTO_RUNNING.get();
    }

    public static String getLastError() {
        return lastError;
    }

    public static void forceRetryLocalAp(final Context context) {
        lastLocalApAutoFailAt = 0L;
        lastError = "";
        HS5_RETRY_ROUND.set(0);
        GuestSoftApLauncher.invalidateHealthCache();
        autoStartLocalApOnce(context);
    }

    /**
     * 握手看门狗多次超时（蓝牙下发凭据成功但 iPhone 无法加入自建 Wi-Fi 热点）时的自愈重拉：
     * 即使 192.168.77.1 仍在网卡上，也通过 dropbear 重新拉起 hostapd + dnsmasq；
     * 严格限制单次未连上期间最多 2 次、间隔至少 3 分钟，避免手机端锁屏/未开 Wi-Fi 时误伤正常热点。
     */
    public static void forceRestartLocalApIfStale(final Context context, final String reason) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        if (!Hs5DevicePolicy.isAutoApEnabled(app)) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long elapsed = lastLocalApForceRestartAt == 0L ? -1L : (now - lastLocalApForceRestartAt);
        int streak = FORCE_RESTART_STREAK.get();
        if (!canForceRestartOnWatchdog(streak, elapsed)) {
            Log.i(TAG, "forceRestartLocalAp skipped (streak=" + streak + ", cooldown/limit active): " + reason);
            return;
        }
        if (!LOCAL_AP_AUTO_RUNNING.compareAndSet(false, true)) {
            return;
        }
        lastLocalApForceRestartAt = now;
        int attemptNum = FORCE_RESTART_STREAK.incrementAndGet();
        Log.i(TAG, "forceRestartLocalAp triggered (" + reason + ", " + attemptNum + "/" + MAX_FORCE_RESTART_PER_DISCONNECT
                + "): rebuilding hostapd + dnsmasq");
        new Thread(() -> {
            try {
                boolean hasDropbear = new File("/system/xbin/dropbear").exists() || isDropbearPortOpen();
                boolean ok;
                if (hasDropbear) {
                    // 3090 / 3092 / 3110 全部通过 root (dropbear) 自起 AP，不切其他未验证路径。
                    ok = GuestSoftApLauncher.runOnce(null, app, line -> Log.i(TAG, line));
                } else {
                    ok = NativeSoftApLauncher.enableAndAwait(app, 10_000L, line -> Log.i(TAG, line));
                }
                Log.i(TAG, "forceRestartLocalAp result: " + (ok ? "OK" : "FAILED"));
                if (ok) {
                    lastError = "";
                    if (ApInfoBridge.isLocalApUp()) {
                        DirectedBonjour.start(app);
                    }
                    notifyReady(app);
                }
            } catch (Throwable t) {
                Log.w(TAG, "forceRestartLocalAp failed: " + t.getClass().getSimpleName());
            } finally {
                LOCAL_AP_AUTO_RUNNING.set(false);
            }
        }, "CarUp-LocalApHeal").start();
    }

    public static void autoStartLocalApOnce(final Context context) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        Hs5DevicePolicy.remember(app);
        try {
            NativeSoftApLauncher.ensureUniqueIdentity(app);
        } catch (Throwable ignored) {
        }
        if (!Hs5DevicePolicy.isAutoApEnabled(app)) {
            Log.i(TAG, "auto AP disabled by policy");
            return;
        }
        boolean nativeApReady = NativeSoftApLauncher.isApEnabled(app) && Hs5DevicePolicy.activeLocalApIface(app) != null;
        boolean hasDropbearHost = new File("/system/xbin/dropbear").exists() || isDropbearPortOpen();
        if (nativeApReady && !hasDropbearHost) {
            ApInfoBridge.loadSavedLocalAp(app);
            Log.i(TAG, "native AP already up, skip (no restart)");
            notifyReady(app);
            return;
        }
        boolean isHs5Exclusive = Hs5DevicePolicy.isHs5ExclusiveApDevice(app) || hasDropbearHost;
        long cooldownMs = isHs5Exclusive ? LOCAL_AP_AUTO_COOLDOWN_HS5_MS : LOCAL_AP_AUTO_COOLDOWN_MS;
        long now = SystemClock.elapsedRealtime();
        if (!ApInfoBridge.isLocalApUp()
                && lastLocalApAutoFailAt != 0L
                && (now - lastLocalApAutoFailAt) < cooldownMs) {
            Log.i(TAG, "auto AP cooldown active, skip trigger");
            return;
        }
        if (!LOCAL_AP_AUTO_RUNNING.compareAndSet(false, true)) {
            Log.i(TAG, "auto AP already running, skip duplicate trigger");
            return;
        }
        Log.i(TAG, "auto-start triggered (hs5Exclusive=" + isHs5Exclusive + ")");
        new Thread(() -> {
            boolean scheduleHs5Retry = false;
            try {
                boolean ok = false;
                boolean aborted = false;
                // 绝不凭孤儿 192.168.77.1 直接放行：复用前先同步通过 5 项全检（IP/hostapd/AP广播/DHCP67/策略路由）；
                // 若残缺则 verifyExistingApHealthySync 已立即清理 192.168.77.1，紧接着进入完整重拉循环。
                if (hasDropbearHost && ApInfoBridge.isLocalApUp()
                        && GuestSoftApLauncher.verifyExistingApHealthySync(app)) {
                    ApInfoBridge.loadSavedLocalAp(app);
                    Log.i(TAG, "existing local AP verified healthy (5/5), skip restart");
                    ok = true;
                }
                final long[] backoffMs = isHs5Exclusive
                        ? new long[]{2000L, 5000L}
                        : new long[]{3000L, 6000L};
                final int maxAttempts = backoffMs.length + 1;
                for (int attempt = 0; !ok && attempt < maxAttempts; attempt++) {
                    if (!Hs5DevicePolicy.isAutoApEnabled(app)) {
                        aborted = true;
                        break;
                    }
                    boolean loopNativeReady = !hasDropbearHost
                            && NativeSoftApLauncher.isApEnabled(app)
                            && Hs5DevicePolicy.activeLocalApIface(app) != null;
                    if (loopNativeReady) {
                        ApInfoBridge.loadSavedLocalAp(app);
                        ok = true;
                        break;
                    }
                    boolean hasDropbear = new File("/system/xbin/dropbear").exists() || isDropbearPortOpen();
                    if (hasDropbear) {
                        if (ApInfoBridge.isLocalApUp() && GuestSoftApLauncher.verifyExistingApHealthySync(app)) {
                            ApInfoBridge.loadSavedLocalAp(app);
                            ok = true;
                            break;
                        }
                        // 3090 / 3092 / 3110 全部通过 root (dropbear) 自起 5GHz AP，不使用未实车验证的 Qisi/T-BOX 路径。
                        Log.i(TAG, "local AP not up, auto-launch dropbear attempt " + (attempt + 1) + "/" + maxAttempts);
                        ok = GuestSoftApLauncher.runOnce(null, app, line -> Log.i(TAG, line));
                    } else {
                        Log.i(TAG, "trying native SoftAP fallback attempt " + (attempt + 1) + "/" + maxAttempts);
                        ok = NativeSoftApLauncher.enableAndAwait(app, 10_000L, line -> Log.i(TAG, line));
                    }
                    if (ok) {
                        lastLocalApAutoFailAt = 0L;
                        break;
                    }
                    if (attempt < backoffMs.length) {
                        try {
                            Thread.sleep(backoffMs[attempt]);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                Log.i(TAG, "auto-launch result: " + (ok ? "OK" : (aborted ? "ABORTED" : "FAILED")));
                if (ok) {
                    lastError = "";
                    HS5_RETRY_ROUND.set(0);
                    if (ApInfoBridge.isLocalApUp()) {
                        DirectedBonjour.start(app);
                    }
                    notifyReady(app);
                } else if (!aborted) {
                    lastLocalApAutoFailAt = SystemClock.elapsedRealtime();
                    String err = GuestSoftApLauncher.getLastError();
                    if (err == null || err.trim().isEmpty()) {
                        err = "车机 5GHz 热点开启失败，请重试";
                    }
                    lastError = err;
                    if (shouldDisableAutoApOnFailure(isHs5Exclusive)) {
                        disableAutoApAfterFailure(app);
                    } else {
                        scheduleHs5Retry = true;
                    }
                    notifyFailed(app, err);
                }
            } catch (Throwable t) {
                Log.w(TAG, "auto-launch: " + t);
                lastLocalApAutoFailAt = SystemClock.elapsedRealtime();
                String err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                lastError = err;
                if (shouldDisableAutoApOnFailure(isHs5Exclusive)) {
                    disableAutoApAfterFailure(app);
                } else {
                    scheduleHs5Retry = true;
                }
                notifyFailed(app, err);
            } finally {
                LOCAL_AP_AUTO_RUNNING.set(false);
            }
            if (scheduleHs5Retry) {
                scheduleHs5RetryIfStillNeeded(app);
            }
        }, "CarUp-LocalApAuto").start();
    }

    /** 红旗车机（3090/3092/3110）冷启动偶发拉起失败时的有限后台自愈重试（最多 3 轮：20s/30s/60s），不关闭自启开关。 */
    private static void scheduleHs5RetryIfStillNeeded(final Context app) {
        if (app == null || !Hs5DevicePolicy.isAutoApEnabled(app)) {
            return;
        }
        if (ApInfoBridge.isLocalApUp() && GuestSoftApLauncher.verifyExistingApHealthySync(app)) {
            HS5_RETRY_ROUND.set(0);
            return;
        }
        int currentRound = HS5_RETRY_ROUND.get();
        if (!canScheduleHs5Retry(currentRound)) {
            Log.i(TAG, "HS5 AP auto-retry budget exhausted (" + currentRound + "/" + MAX_HS5_RETRY_ROUNDS
                    + "), pausing until next wake/reconnect (auto-AP remains enabled)");
            return;
        }
        if (!HS5_RETRY_SCHEDULED.compareAndSet(false, true)) {
            return;
        }
        final int round = HS5_RETRY_ROUND.getAndIncrement();
        final long delayMs = hs5RetryDelayMs(round);
        Log.i(TAG, "HS5 AP auto-retry scheduled in " + (delayMs / 1000L) + "s (round=" + (round + 1)
                + "/" + MAX_HS5_RETRY_ROUNDS + ")");
        Thread retryThread = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                HS5_RETRY_SCHEDULED.set(false);
            }
            if (!Hs5DevicePolicy.isAutoApEnabled(app)) {
                return;
            }
            if (Hs5VehicleLifecycleGuard.isPowerSuspended()) {
                Log.i(TAG, "HS5 AP auto-retry skipped: power suspended");
                return;
            }
            if (ApInfoBridge.isLocalApUp() && GuestSoftApLauncher.verifyExistingApHealthySync(app)) {
                HS5_RETRY_ROUND.set(0);
                notifyReady(app);
                return;
            }
            lastLocalApAutoFailAt = 0L;
            autoStartLocalApOnce(app);
        }, "CarUp-LocalApRetry");
        retryThread.setDaemon(true);
        retryThread.start();
    }

    private static boolean isDropbearPortOpen() {
        java.net.Socket sock = null;
        try {
            sock = new java.net.Socket();
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", 22), 200);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (sock != null) {
                try {
                    sock.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void disableAutoApAfterFailure(Context app) {
        try {
            Hs5DevicePolicy.setAutoApEnabled(app, false);
            SharedPreferences prefs = app.getSharedPreferences(Hs5DevicePolicy.PREFS, Context.MODE_PRIVATE);
            String storedMode = prefs.getString("wireless_hotspot_mode", null);
            String storedSsid = prefs.getString("manual_hotspot_ssid", null);
            if ("MANUAL".equals(storedMode) && (storedSsid == null || storedSsid.trim().isEmpty())) {
                prefs.edit().remove("wireless_hotspot_mode").apply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "could not persist auto AP failure state", t);
        }
    }

    private static void notifyFailed(Context app, String error) {
        CarUpManagedHotspotProvider.broadcastState(app, false, "", 0, null, error);
        ApReadyListener l = readyListener;
        if (l != null) {
            try {
                l.onLocalApFailed(error);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void notifyStopped(Context context) {
        if (context == null) {
            return;
        }
        CarUpManagedHotspotProvider.broadcastState(context.getApplicationContext(), false, "", 0, null, null);
    }

    private static void notifyReady(Context app) {
        ApInfoBridge.loadSavedLocalAp(app);
        String[] snap = ApInfoBridge.resolveLocalApSnapshot(app);
        int ch = ApInfoBridge.cachedChannelOr(0);
        if (ch <= 0 && ApInfoBridge.isLocalApUp()) {
            ch = GuestSoftApLauncher.getActiveChannel();
        }
        String iface = Hs5DevicePolicy.activeLocalApIface(app);
        ApReadyListener l = readyListener;
        if (snap != null && snap.length >= 2) {
            String ssid = snap[0];
            String password = snap[1];
            if (ssid != null && !ssid.trim().isEmpty()
                    && password != null && password.length() >= 8 && password.length() <= 63) {
                CarUpManagedHotspotProvider.broadcastState(app, true, ssid.trim(), ch, iface, null);
                // 提速：唤醒正在等热点 ready 的连接线程（ConnectWakeup），不必等下一个 500ms 轮询
                ConnectWakeup.signalApReady();
                if (l != null) {
                    l.onLocalApReady(ssid, password, ch);
                }
            } else {
                Log.w(TAG, "local AP ready snapshot invalid, skip notifying ready");
            }
        }
    }
}
