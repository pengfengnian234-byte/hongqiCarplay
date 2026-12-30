package com.carup.car.wireless;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.hs5.Hs5DevicePolicy;

import java.util.Locale;

/**
 * CarUp v603 reconnect backoff, Bluetooth self-heal, and first-connect persistence.
 */
public final class ReconnectBackoffPolicy {

    private static final String TAG = "CARUP-RECONN";
    private static final long BT_ENSURE_THROTTLE_MS = 30_000L;

    public static final long NORMAL_RECONNECT_DELAY_MS = 2_000L;
    public static final long IAP_TUNNEL_DELAY_MS = 15_000L;

    private static long lastBtEnsureMs = 0L;
    private static volatile boolean markedConnectedOnce = false;

    private ReconnectBackoffPolicy() {
    }

    /**
     * Exact 22hs5play CarPlayHostActivity.java L1252 reconnect timing:
     * 15,000ms for AirPlay iAP tunnel drops; 2,000ms for all other disconnects,
     * giving iPhone time to tear down prior sockets without long backoff stalls.
     */
    public static long computeReconnectDelayMs(
            int attempts,
            boolean isIapTunnel,
            boolean wireless,
            boolean screenOffOrLocked) {
        if (attempts <= 0) {
            return 0L;
        }
        return isIapTunnel ? IAP_TUNNEL_DELAY_MS : NORMAL_RECONNECT_DELAY_MS;
    }

    public static long delayMillis(boolean wireless, int attemptIndex, String reason) {
        return delayMillis(wireless, attemptIndex, reason, false);
    }

    public static long delayMillis(
            boolean wireless,
            int attemptIndex,
            String reason,
            boolean screenOffOrLocked) {
        boolean isIapTunnel = reason != null
                && reason.toLowerCase(Locale.ROOT).contains("airplay iap tunnel");
        // Reference implementation CarPlayHostActivity.java:1252: delay = contains("AirPlay iAP tunnel") ? 15000 : 2000,
        // independent of attempt count or failure reason (fixed cadence; no 3rd-attempt 15s
        // long backoff -- reference implementation ny.java has no backoff logic at all).
        return computeReconnectDelayMs(attemptIndex, isIapTunnel, wireless, screenOffOrLocked);
    }

    public static boolean ensureBtForReconnect(Context ctx, boolean wiredOnly) {
        // Reference implementation CarPlayHostActivity.java:2321-2323: BT auto-enable only runs when
        // wireless && bt_auto_toggle_v1 (o34.H "session start"); wired mode never auto-toggles BT.
        // This is the single read point for every ensureBtForReconnect caller (reconnect path,
        // controller wireless start, UI "enable bluetooth" button) so the switch cannot be bypassed.
        if (ctx == null || wiredOnly || !Hs5DevicePolicy.isBtAutoToggleEnabled(ctx)) {
            return false;
        }
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || adapter.isEnabled()) {
                return false;
            }
            long now = SystemClock.elapsedRealtime();
            if (lastBtEnsureMs != 0L && (now - lastBtEnsureMs) < BT_ENSURE_THROTTLE_MS) {
                return false;
            }
            Object ret = adapter.getClass().getMethod("enable").invoke(adapter);
            boolean accepted = Boolean.TRUE.equals(ret);
            if (accepted) {
                lastBtEnsureMs = now;
            }
            Log.i(TAG, "reconnect: bluetooth off -> enable requested=" + ret);
            return accepted;
        } catch (Throwable t) {
            Log.w(TAG, "reconnect: bt enable failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    public static void markConnectedOnce(Context ctx) {
        if (markedConnectedOnce || ctx == null) {
            return;
        }
        markedConnectedOnce = true;
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences("diplay", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("carup_has_connected_once", true)
                    .apply();
        } catch (Throwable ignored) {
        }
        try {
            com.carup.car.keepalive.KeepAliveBoot.ensureGuardRunning(ctx);
        } catch (Throwable ignored) {
        }
    }
}
