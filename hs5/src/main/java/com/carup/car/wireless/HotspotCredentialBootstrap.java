package com.carup.car.wireless;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.carup.car.hs5.Hs5DevicePolicy;

/**
 * 车机冷启动防崩补齐（移植并修复自 CarUp v603）：
 *
 * CarPlayRuntimeConfig 在 WIRELESS + MANUAL 模式下要求
 * xcertplay_airplay/manual_hotspot_ssid 与 8-63 位 passphrase 非空。
 * 新装/清数据或首启自建 AP 尚未落盘时，在宿主初始化与 startCarPlay 入口前
 * 用设备唯一生成的自建 AP 凭据安全补齐，避免 IllegalArgumentException 循环闪退。
 * 已有合法配置时绝不覆盖。
 */
public final class HotspotCredentialBootstrap {

    private static final String TAG = "CARUP-AP-BOOT";
    private static final String PREFS = "xcertplay_airplay";
    private static final String K_SSID = "manual_hotspot_ssid";
    private static final String K_PASS = "manual_hotspot_passphrase";

    private HotspotCredentialBootstrap() {
    }

    /** 仅当开启自启车机热点时补齐缺失的 manual_hotspot_* 凭据。 */
    public static boolean ensure(Context ctx) {
        return ensure(ctx, false);
    }

    /** 若 manual_hotspot_ssid 缺失且满足自启热点条件（或 force=true），则按设备唯一身份补齐。 */
    public static boolean ensure(Context ctx, boolean force) {
        if (ctx == null) {
            return false;
        }
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) {
                app = ctx;
            }
            if (!force && !Hs5DevicePolicy.isAutoApEnabled(app)) {
                return false;
            }
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String existingSsid = sp.getString(K_SSID, null);
            String existingPass = sp.getString(K_PASS, null);
            if (existingSsid != null && !existingSsid.trim().isEmpty()
                    && existingPass != null && existingPass.length() >= 8 && existingPass.length() <= 63) {
                return false;
            }
            try {
                NativeSoftApLauncher.ensureUniqueIdentity(app);
            } catch (Throwable ignored) {
            }
            String[] cred = ApInfoBridge.resolveLocalApSnapshot(app);
            if (cred == null || cred.length < 2) {
                return false;
            }
            String ssid = cred[0] == null ? "" : cred[0].trim();
            String pass = cred[1] == null ? "" : cred[1];
            if (ssid.isEmpty() || pass.length() < 8 || pass.length() > 63) {
                return false;
            }
            sp.edit()
                    .putString(K_SSID, ssid)
                    .putString(K_PASS, pass)
                    .apply();
            Log.i(TAG, "seeded manual hotspot credentials (ssidLen=" + ssid.length() + ")");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "ensure failed: " + t.getClass().getSimpleName());
            return false;
        }
    }
}
