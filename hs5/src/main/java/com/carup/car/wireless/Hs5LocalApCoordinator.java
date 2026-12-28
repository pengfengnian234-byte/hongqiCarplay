package com.carup.car.wireless;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.hs5.Hs5DevicePolicy;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private static final AtomicBoolean LOCAL_AP_AUTO_RUNNING = new AtomicBoolean(false);
    private static volatile long lastLocalApAutoFailAt = 0L;
    private static volatile String lastError = "";
    private static volatile ApReadyListener readyListener;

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
        autoStartLocalApOnce(context);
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
        boolean localApReady = ApInfoBridge.isLocalApUp() && GuestSoftApLauncher.isRunningApSsidMatched(app);
        boolean nativeApReady = NativeSoftApLauncher.isApEnabled(app) && Hs5DevicePolicy.activeLocalApIface(app) != null;
        if (localApReady || nativeApReady) {
            ApInfoBridge.loadSavedLocalAp(app);
            Log.i(TAG, "local AP already up, skip (no restart) unmanaged=" + localApReady + " native=" + nativeApReady);
            if (localApReady) {
                GuestSoftApLauncher.ensureLocalApRoutingAndVpnAsync(app);
                DirectedBonjour.start(app);
            }
            notifyReady(app);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastLocalApAutoFailAt != 0L && (now - lastLocalApAutoFailAt) < LOCAL_AP_AUTO_COOLDOWN_MS) {
            Log.i(TAG, "auto AP cooldown active, skip trigger");
            return;
        }
        if (!LOCAL_AP_AUTO_RUNNING.compareAndSet(false, true)) {
            Log.i(TAG, "auto AP already running, skip duplicate trigger");
            return;
        }
        Log.i(TAG, "auto-start triggered");
        new Thread(() -> {
            try {
                boolean ok = false;
                boolean aborted = false;
                final long[] backoffMs = {3000L, 6000L};
                for (int attempt = 0; attempt < 3; attempt++) {
                    if (!Hs5DevicePolicy.isAutoApEnabled(app)) {
                        aborted = true;
                        break;
                    }
                    boolean loopLocalReady = ApInfoBridge.isLocalApUp() && GuestSoftApLauncher.isRunningApSsidMatched(app);
                    boolean loopNativeReady = NativeSoftApLauncher.isApEnabled(app) && Hs5DevicePolicy.activeLocalApIface(app) != null;
                    if (loopLocalReady || loopNativeReady) {
                        ApInfoBridge.loadSavedLocalAp(app);
                        ok = true;
                        break;
                    }
                    boolean hasDropbear = new File("/system/xbin/dropbear").exists() || isDropbearPortOpen();
                    if (QisiHotspotClient.isQisiServiceAvailable(app) && !hasDropbear) {
                        Log.i(TAG, "Qisi platform detected; trying Qisi hotspot + eth1 path");
                        QisiHotspotClient.refreshOnce(app);
                        QisiEth1Reuse.prepare(app);
                        QisiApPath.Ap qisiAp = QisiApPath.waitForQisiAp(app);
                        if (QisiApPath.hasCredentials(app) || qisiAp != null) {
                            lastLocalApAutoFailAt = 0L;
                            ok = true;
                            break;
                        }
                    }
                    if (hasDropbear) {
                        Log.i(TAG, "local AP not up, auto-launch dropbear attempt " + (attempt + 1) + "/3");
                        ok = GuestSoftApLauncher.runOnce(null, app, line -> Log.i(TAG, line));
                    }
                    if (!ok) {
                        Log.i(TAG, "trying native SoftAP fallback attempt " + (attempt + 1) + "/3");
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
                    disableAutoApAfterFailure(app);
                    notifyFailed(app, err);
                }
            } catch (Throwable t) {
                Log.w(TAG, "auto-launch: " + t);
                lastLocalApAutoFailAt = SystemClock.elapsedRealtime();
                String err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                lastError = err;
                disableAutoApAfterFailure(app);
                notifyFailed(app, err);
            } finally {
                LOCAL_AP_AUTO_RUNNING.set(false);
            }
        }, "CarUp-LocalApAuto").start();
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
