package com.carup.car.wireless;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Log;

/**
 * 系统热点凭据的只读兜底守卫（移植自 CarUp v603）：
 *
 * Android 13/14 部分 ROM 的 SoftAp 配置可能返回被脱敏或为空的 SSID/密码，
 * 直接传入 Iap2WirelessIdentification 会触发 "Wireless SSID must not be blank"。
 * 本守卫按「系统 SoftAp -> xcertplay_airplay 已存 -> Qisi AP -> 占位兜底」顺序补全，
 * 确保无线建链绝不因空 SSID 崩溃。
 */
public final class HotspotCredentialGuard {
    private static final String TAG = "CARUP-HOTSPOT";
    public static final String FALLBACK_PLACEHOLDER_SSID = "CarUp-External";

    private HotspotCredentialGuard() {
    }

    public static String resolveSsid(Context context, String ssid) {
        if (!isBlank(ssid)) {
            return ssid.trim();
        }
        String system = readSystemSoftApSsid(context);
        if (!isBlank(system)) {
            Log.i(TAG, "SSID blank; using system SoftAp SSID");
            return system.trim();
        }
        String saved = readPref(context, "manual_hotspot_ssid");
        if (!isBlank(saved)) {
            Log.i(TAG, "SSID blank; using saved manual_hotspot_ssid");
            return saved.trim();
        }
        try {
            String qisi = QisiApPath.ssid(context);
            if (!isBlank(qisi)) {
                Log.i(TAG, "SSID blank; using Qisi AP SSID");
                return qisi.trim();
            }
        } catch (Throwable ignored) {
        }
        Log.w(TAG, "SSID blank; using placeholder " + FALLBACK_PLACEHOLDER_SSID);
        return FALLBACK_PLACEHOLDER_SSID;
    }

    public static String resolvePassphrase(Context context, String passphrase) {
        if (!isBlank(passphrase)) {
            return passphrase;
        }
        String system = readSystemSoftApPassphrase(context);
        if (!isBlank(system)) {
            Log.i(TAG, "passphrase blank; using system SoftAp passphrase");
            return system;
        }
        String saved = readPref(context, "manual_hotspot_passphrase");
        if (!isBlank(saved)) {
            Log.i(TAG, "passphrase blank; using saved manual_hotspot_passphrase");
            return saved;
        }
        try {
            String qisi = QisiApPath.passphrase(context);
            if (!isBlank(qisi)) {
                Log.i(TAG, "passphrase blank; using Qisi AP passphrase");
                return qisi;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    @SuppressLint("NewApi")
    private static String readSystemSoftApSsid(Context context) {
        SoftApConfiguration config = readSystemSoftApConfiguration(context);
        if (config == null) {
            return null;
        }
        try {
            return config.getSsid();
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressLint("NewApi")
    private static String readSystemSoftApPassphrase(Context context) {
        SoftApConfiguration config = readSystemSoftApConfiguration(context);
        if (config == null) {
            return null;
        }
        try {
            return config.getPassphrase();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SoftApConfiguration readSystemSoftApConfiguration(Context context) {
        if (Build.VERSION.SDK_INT < 30 || context == null) {
            return null;
        }
        try {
            Context app = context.getApplicationContext();
            WifiManager manager = (WifiManager) (app != null ? app : context)
                    .getSystemService(Context.WIFI_SERVICE);
            if (manager == null) {
                return null;
            }
            java.lang.reflect.Method method = WifiManager.class.getMethod("getSoftApConfiguration");
            Object value = method.invoke(manager);
            return value instanceof SoftApConfiguration ? (SoftApConfiguration) value : null;
        } catch (Throwable failure) {
            Log.w(TAG, "SoftApConfiguration read failed: " + failure.getClass().getSimpleName());
            return null;
        }
    }

    private static String readPref(Context context, String key) {
        if (context == null) {
            return null;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(
                    "xcertplay_airplay", Context.MODE_PRIVATE);
            return prefs.getString(key, null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
