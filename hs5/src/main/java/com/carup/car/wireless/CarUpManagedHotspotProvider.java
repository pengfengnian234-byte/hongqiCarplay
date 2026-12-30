package com.carup.car.wireless;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import com.carup.car.hs5.Hs5DevicePolicy;

import java.nio.charset.StandardCharsets;

/**
 * In-app managed hotspot ContentProvider mirroring the reference implementation
 * {@code com.hs5.clustercontrol.hotspot} contract inside this app
 * ({@code ${applicationId}.hotspot}, {@code exported=false}), avoiding
 * {@code INSTALL_FAILED_CONFLICTING_PROVIDER} while keeping the exact same
 * {@code getManagedHotspot} RPC protocol and package-scoped state broadcasts.
 *
 * Security invariant: Wi-Fi passphrases are NEVER placed in broadcast Intent
 * extras; they are returned exclusively through {@link #call(String, String, Bundle)}
 * (or in-process {@link ApInfoBridge}).
 */
public final class CarUpManagedHotspotProvider extends ContentProvider {

    private static final String TAG = "CARUP-HOTSPOT-PROV";

    public static final String METHOD_GET_MANAGED_HOTSPOT = "getManagedHotspot";
    public static final String ACTION_HOTSPOT_STATE_CHANGED =
            "com.carup.car.action.MANAGED_HOTSPOT_STATE_CHANGED";

    public static final String EXTRA_MANAGED = "managed";
    public static final String EXTRA_READY = "ready";
    public static final String EXTRA_SSID = "ssid";
    public static final String EXTRA_CHANNEL = "channel";
    public static final String EXTRA_IFACE = "iface";
    public static final String EXTRA_ERROR = "error";

    public static String authorityFor(Context context) {
        if (context == null) {
            return "";
        }
        return context.getPackageName() + ".hotspot";
    }

    public static Uri uriFor(Context context) {
        return Uri.parse("content://" + authorityFor(context));
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!METHOD_GET_MANAGED_HOTSPOT.equals(method)) {
            return null;
        }
        return buildSnapshotBundle(getContext());
    }

    public static Bundle buildSnapshotBundle(Context context) {
        Bundle bundle = new Bundle();
        bundle.putInt("version", 1);
        if (context == null) {
            bundle.putBoolean("managed", false);
            bundle.putBoolean("ready", false);
            return bundle;
        }
        Context app = context.getApplicationContext();
        Context ctx = app != null ? app : context;
        boolean managed = Hs5DevicePolicy.isAutoApEnabled(ctx);
        bundle.putBoolean("managed", managed);
        if (!managed) {
            bundle.putBoolean("ready", false);
            return bundle;
        }
        String liveIface = Hs5DevicePolicy.activeLocalApIface(ctx);
        boolean allowQisiFallback = !GuestSoftApLauncher.isLaunching()
                && !(Hs5DevicePolicy.isHs5ExclusiveApDevice(ctx) && managed);
        if (liveIface == null && allowQisiFallback) {
            try {
                QisiApPath.Ap qisiAp = QisiApPath.findAp();
                if (qisiAp != null) {
                    liveIface = qisiAp.name;
                }
            } catch (Throwable ignored) {
            }
        }
        String[] snap = ApInfoBridge.resolveLocalApSnapshot(ctx);
        String ssid = (snap != null && snap.length >= 1 && snap[0] != null) ? snap[0].trim() : "";
        String password = (snap != null && snap.length >= 2 && snap[1] != null) ? snap[1] : "";
        boolean ready = liveIface != null && isValidSsid(ssid) && isValidPassphrase(password);
        bundle.putBoolean("ready", ready);
        if (ready) {
            int channel = ApInfoBridge.cachedChannelOr(0);
            if (channel <= 0 && ApInfoBridge.isLocalApUp()) {
                channel = GuestSoftApLauncher.getActiveChannel();
            }
            if (channel <= 0) {
                channel = NativeSoftApLauncher.readActiveApChannel(ctx);
            }
            if (channel < 0 || channel > 196) {
                channel = 0;
            }
            bundle.putString("ssid", ssid);
            bundle.putString("password", password);
            bundle.putInt("channel", channel);
            bundle.putString("iface", liveIface);
        }
        return bundle;
    }

    public static Intent buildStateBroadcastIntent(
            String packageName,
            boolean managed,
            boolean ready,
            String ssid,
            int channel,
            String iface,
            String error) {
        Intent intent = new Intent(ACTION_HOTSPOT_STATE_CHANGED);
        if (packageName != null && !packageName.trim().isEmpty()) {
            intent.setPackage(packageName);
        }
        intent.putExtra(EXTRA_MANAGED, managed);
        intent.putExtra(EXTRA_READY, ready);
        intent.putExtra(EXTRA_SSID, ssid != null ? ssid : "");
        intent.putExtra(EXTRA_CHANNEL, Math.max(0, Math.min(196, channel)));
        if (iface != null && !iface.trim().isEmpty()) {
            intent.putExtra(EXTRA_IFACE, iface.trim());
        }
        if (error != null && !error.trim().isEmpty()) {
            intent.putExtra(EXTRA_ERROR, error.trim());
        }
        return intent;
    }

    public static void broadcastState(
            Context context,
            boolean ready,
            String ssid,
            int channel,
            String iface,
            String error) {
        if (context == null) {
            return;
        }
        try {
            Context app = context.getApplicationContext();
            Context ctx = app != null ? app : context;
            boolean managed = Hs5DevicePolicy.isAutoApEnabled(ctx);
            Intent intent = buildStateBroadcastIntent(
                    ctx.getPackageName(), managed, ready, ssid, channel, iface, error);
            ctx.sendBroadcast(intent);
        } catch (Throwable t) {
            Log.w(TAG, "broadcastState failed: " + t.getClass().getSimpleName());
        }
    }

    private static boolean isValidSsid(String ssid) {
        if (ssid == null || ssid.isEmpty() || ssid.indexOf('\0') >= 0) {
            return false;
        }
        return ssid.getBytes(StandardCharsets.UTF_8).length <= 32;
    }

    private static boolean isValidPassphrase(String password) {
        if (password == null || password.length() < 8 || password.length() >= 64) {
            return false;
        }
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c < 0x20 || c >= 0x7f) {
                return false;
            }
        }
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
