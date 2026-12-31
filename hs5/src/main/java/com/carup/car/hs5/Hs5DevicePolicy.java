package com.carup.car.hs5;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import com.carup.car.panel.Hs5FirmwareCheck;
import com.carup.car.wireless.GuestSoftApLauncher;

import java.io.File;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.Map;

/**
 * Unified device, transport, AP, and charge-current policy for CarUp v2.
 */
public final class Hs5DevicePolicy {

    public static final String PREFS = "xcertplay_airplay";
    public static final String PREFS_DIPLAY = "diplay";
    public static final String KEY_AUTO_LOCAL_AP = "carup_auto_local_ap";
    public static final String KEY_AUTO_CONNECT_OPEN = "carup_auto_connect_on_open";
    public static final String KEY_PREFERRED_BT_MAC = "carup_preferred_bt_mac";
    public static final String KEY_APPEARANCE_MODE = "appearance_mode";
    public static final String KEY_CLUSTER_ENABLED = "cluster_enabled";
    public static final String KEY_CLUSTER_MIRROR_MAIN = "cluster_mirror_main";
    public static final String KEY_CLUSTER_FPS = "cluster_fps";
    public static final String KEY_HUD_FORWARDING = "hud_forwarding_enabled";
    public static final String KEY_HUD_CALL_FORWARDING = "hud_call_forwarding_enabled";
    public static final String KEY_SCREEN_OFF_GRACE_SEC = "screen_off_grace_seconds_v1";
    public static final String KEY_BT_AUTO_TOGGLE = "bt_auto_toggle_v1";
    public static final String KEY_RETURN_BALL = "carup_return_ball";
    public static final String KEY_TRANSPORT_MODE = "carup_transport_mode";
    public static final String KEY_WIRED_CURRENT_MA = "carup_wired_charge_ma";
    public static final String KEY_USB_CHARGING_CURRENT = "usb_charging_current";
    public static final String KEY_CLUSTER_SIZE_OVERRIDE = "cluster_size_override";
    public static final String KEY_CLUSTER_SAFE_INSETS = "cluster_safe_insets";
    public static final String KEY_CLUSTER_VIEW_INSETS = "cluster_view_insets";
    public static final String TRANSPORT_AUTO = "AUTO";
    public static final String TRANSPORT_WIRELESS = "WIRELESS";
    public static final String TRANSPORT_WIRED = "WIRED";
    private static final String AP_IP = "192.168.77.1";
    private static final int APPLE_VENDOR_ID = 0x05ac;

    private static volatile Context appCtx;

    private Hs5DevicePolicy() {
    }

    public static void remember(Context ctx) {
        if (ctx != null) {
            appCtx = ctx.getApplicationContext();
        }
    }

    public static Context context() {
        return appCtx;
    }

    public static boolean isHs5ExclusiveApDevice(Context ctx) {
        if (ctx != null) {
            remember(ctx);
            try {
                if (Hs5FirmwareCheck.detect(ctx).isHs5SosCapable) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return new File("/system/xbin/dropbear").exists();
    }

    public static boolean isAutoApEnabled(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return false;
        }
        remember(c);
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp.contains(KEY_AUTO_LOCAL_AP)) {
                return sp.getBoolean(KEY_AUTO_LOCAL_AP, false);
            }
            return isHs5ExclusiveApDevice(c);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setAutoApEnabled(Context ctx, boolean enabled) {
        if (ctx == null) {
            return;
        }
        remember(ctx);
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_LOCAL_AP, enabled)
                .apply();
    }

    public static boolean isAutoMode() {
        return isAutoApEnabled(appCtx);
    }

    public static boolean isAutoMode(Context ctx) {
        return isAutoApEnabled(ctx);
    }

    public static String apIfaceName() {
        if (!isAutoMode() || GuestSoftApLauncher.isLaunching()) {
            return null;
        }
        String[] names = {"wlan1", "ap0", "softap0", "swlan0", "wlan0", "mlan0"};
        for (String n : names) {
            try {
                NetworkInterface ni = NetworkInterface.getByName(n);
                if (ni == null || !ni.isUp()) {
                    continue;
                }
                Enumeration<InetAddress> es = ni.getInetAddresses();
                while (es != null && es.hasMoreElements()) {
                    InetAddress a = es.nextElement();
                    if (AP_IP.equals(a.getHostAddress())) {
                        return n;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static String[] apIfaceAddr() {
        String iface = apIfaceName();
        return iface == null ? null : new String[]{iface, AP_IP};
    }

    public static String activeLocalApIface(Context ctx) {
        String unmanaged = apIfaceName();
        if (unmanaged != null) {
            return unmanaged;
        }
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null || !isAutoApEnabled(c)
                || !com.carup.car.wireless.NativeSoftApLauncher.isApEnabled(c)) {
            return null;
        }
        String[] names = {"wlan1", "ap0", "softap0", "swlan0", "wlan0", "mlan0"};
        for (String n : names) {
            try {
                NetworkInterface ni = NetworkInterface.getByName(n);
                if (ni == null || !ni.isUp()) {
                    continue;
                }
                Enumeration<InetAddress> es = ni.getInetAddresses();
                while (es != null && es.hasMoreElements()) {
                    InetAddress a = es.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        return n;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static UsbDevice detectUsbIphone(Context ctx) {
        if (ctx == null) {
            return null;
        }
        try {
            UsbManager um = (UsbManager) ctx.getApplicationContext().getSystemService(Context.USB_SERVICE);
            if (um == null) {
                return null;
            }
            Map<String, UsbDevice> map = um.getDeviceList();
            if (map == null || map.isEmpty()) {
                return null;
            }
            for (UsbDevice dev : map.values()) {
                if (dev != null && dev.getVendorId() == APPLE_VENDOR_ID) {
                    return dev;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String formatUsbIphoneName(UsbDevice dev) {
        if (dev != null && android.os.Build.VERSION.SDK_INT >= 21) {
            try {
                String pn = dev.getProductName();
                if (pn != null && !pn.trim().isEmpty()) {
                    return pn.trim();
                }
            } catch (Throwable ignored) {
            }
        }
        return "iPhone (USB)";
    }

    public static String readTransportMode(Context ctx) {
        if (ctx == null) {
            return TRANSPORT_AUTO;
        }
        try {
            String m = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_TRANSPORT_MODE, TRANSPORT_AUTO);
            if (TRANSPORT_WIRED.equalsIgnoreCase(m)) {
                return TRANSPORT_WIRED;
            }
            if (TRANSPORT_WIRELESS.equalsIgnoreCase(m)) {
                return TRANSPORT_WIRELESS;
            }
        } catch (Throwable ignored) {
        }
        return TRANSPORT_AUTO;
    }

    public static void saveTransportMode(Context ctx, String mode) {
        if (ctx == null) {
            return;
        }
        String norm = TRANSPORT_WIRED.equalsIgnoreCase(mode) ? TRANSPORT_WIRED
                : (TRANSPORT_WIRELESS.equalsIgnoreCase(mode) ? TRANSPORT_WIRELESS : TRANSPORT_AUTO);
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TRANSPORT_MODE, norm)
                .apply();
    }

    public static int readWiredChargeCurrentMa(Context ctx) {
        if (ctx == null) {
            return 500;
        }
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String keyVal = sp.getString(KEY_USB_CHARGING_CURRENT, null);
            int mapped = chargeKeyToMa(keyVal);
            if (mapped > 0) {
                return mapped;
            }
            if (sp.contains(KEY_WIRED_CURRENT_MA)) {
                int val = sp.getInt(KEY_WIRED_CURRENT_MA, 500);
                if (val == 500 || val == 1000 || val == 1500 || val == 2000 || val == 2400) {
                    return val;
                }
            }
        } catch (Throwable ignored) {
        }
        return 500;
    }

    public static void saveWiredChargeCurrentMa(Context ctx, int ma) {
        if (ctx == null) {
            return;
        }
        int clamped = (ma == 500 || ma == 1000 || ma == 1500 || ma == 2000 || ma == 2400) ? ma : 500;
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_WIRED_CURRENT_MA, clamped)
                .putString(KEY_USB_CHARGING_CURRENT, chargeMaToKey(clamped))
                .apply();
    }

    public static int chargeKeyToMa(String key) {
        if (key == null) return -1;
        switch (key.trim()) {
            case "low": return 500;
            case "one_amp": return 1000;
            case "reduced": return 1500;
            case "two_amps": return 2000;
            case "normal": return 2400;
            default: return -1;
        }
    }

    public static String chargeMaToKey(int ma) {
        switch (ma) {
            case 1000: return "one_amp";
            case 1500: return "reduced";
            case 2000: return "two_amps";
            case 2400: return "normal";
            default: return "low";
        }
    }

    public static boolean isAutoConnectOnOpen(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return true;
        }
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_AUTO_CONNECT_OPEN, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setAutoConnectOnOpen(Context ctx, boolean enabled) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_CONNECT_OPEN, enabled)
                .apply();
    }

    public static String readPreferredBtMac(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return "";
        }
        try {
            String v = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_PREFERRED_BT_MAC, "");
            return v != null ? v.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void savePreferredBtMac(Context ctx, String mac) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PREFERRED_BT_MAC, mac != null ? mac.trim() : "")
                .apply();
    }

    public static String readAppearanceMode(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return "light";
        }
        try {
            String m = c.getSharedPreferences(PREFS_DIPLAY, Context.MODE_PRIVATE)
                    .getString(KEY_APPEARANCE_MODE, null);
            if (m == null) {
                m = c.getSharedPreferences(PREFS_DIPLAY, Context.MODE_PRIVATE)
                        .getString("appearance", null);
            }
            if (m == null) {
                m = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getString(KEY_APPEARANCE_MODE, "light");
            }
            return normalizeAppearanceMode(m);
        } catch (Throwable ignored) {
        }
        return "light";
    }

    /** 将外观模式归一化为宿主三态：dark / system（含 Ultra 事件里的 auto）/ light。 */
    public static String normalizeAppearanceMode(String raw) {
        if ("dark".equalsIgnoreCase(raw)) {
            return "dark";
        }
        if ("system".equalsIgnoreCase(raw) || "auto".equalsIgnoreCase(raw)) {
            return "system";
        }
        return "light";
    }

    public static void saveAppearanceMode(Context ctx, String mode) {
        if (ctx == null) {
            return;
        }
        String norm = normalizeAppearanceMode(mode);
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_APPEARANCE_MODE, norm)
                .apply();
        app.getSharedPreferences(PREFS_DIPLAY, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_APPEARANCE_MODE)
                .putString("appearance", norm)
                .apply();
    }

    public static void setClusterEnabled(Context ctx, boolean enabled) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_CLUSTER_ENABLED, enabled)
                .apply();
    }

    public static boolean isClusterMirrorMain(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_CLUSTER_MIRROR_MAIN, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setClusterMirrorMain(Context ctx, boolean mirrorMain) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_CLUSTER_MIRROR_MAIN, mirrorMain)
                .apply();
    }

    public static int readClusterFps(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return 60;
        }
        try {
            int v = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_CLUSTER_FPS, 60);
            return (v == 30) ? 30 : 60;
        } catch (Throwable ignored) {
            return 60;
        }
    }

    public static void saveClusterFps(Context ctx, int fps) {
        if (ctx == null) {
            return;
        }
        int normalized = (fps == 30) ? 30 : 60;
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_CLUSTER_FPS, normalized)
                .apply();
    }

    public static boolean isClusterEnabled(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            Context app = ctx.getApplicationContext();
            boolean prefOn = app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
                    .getBoolean("cluster_enabled", true);
            if (prefOn) {
                return true;
            }
            return com.carup.car.mode.ConnectionModeStore.read(app)
                    == com.carup.car.mode.ConnectionMode.CARPLAY_ULTRA;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean shouldEnableUltraCluster(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            Context app = ctx.getApplicationContext();
            return com.carup.car.mode.ConnectionModeStore.read(app)
                    == com.carup.car.mode.ConnectionMode.CARPLAY_ULTRA
                    || isClusterEnabled(app);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void tuneLowLatency(java.net.Socket sock) {
        if (sock == null) {
            return;
        }
        try {
            sock.setTcpNoDelay(true);
        } catch (Throwable ignored) {
        }
        try {
            sock.setTrafficClass(0xB8);
        } catch (Throwable ignored) {
        }
    }

    public static boolean isHudForwardingEnabled(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return true;
        }
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_HUD_FORWARDING, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setHudForwardingEnabled(Context ctx, boolean enabled) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HUD_FORWARDING, enabled)
                .apply();
    }

    public static boolean isHudCallForwardingEnabled(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return true;
        }
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_HUD_CALL_FORWARDING, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setHudCallForwardingEnabled(Context ctx, boolean enabled) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HUD_CALL_FORWARDING, enabled)
                .apply();
    }

    public static int readScreenOffGraceSeconds(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return 1;
        }
        try {
            int sec = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(KEY_SCREEN_OFF_GRACE_SEC, 1);
            return Math.max(1, Math.min(1800, sec));
        } catch (Throwable ignored) {
            return 1;
        }
    }

    public static void saveScreenOffGraceSeconds(Context ctx, int seconds) {
        if (ctx == null) {
            return;
        }
        int clamped = Math.max(1, Math.min(1800, seconds));
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_SCREEN_OFF_GRACE_SEC, clamped)
                .apply();
    }

    public static boolean isBtAutoToggleEnabled(Context ctx) {
        // 方案 A：全自动生效（出画即刻关蓝牙/拦截原车 HFP/A2DP 抢占，断链/退出自动恢复），
        // 忽略旧版可能留存的 false 偏好，避免误关导致来电抢屏或媒体无声。
        return true;
    }

    public static void setBtAutoToggleEnabled(Context ctx, boolean enabled) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_BT_AUTO_TOGGLE, enabled)
                .apply();
    }

    public static boolean isReturnBallEnabled(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            return true;
        }
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_RETURN_BALL, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setReturnBallEnabled(Context ctx, boolean enabled) {
        if (ctx == null) {
            return;
        }
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_RETURN_BALL, enabled)
                .apply();
    }

    public static boolean defaultHevcEnabled(Context ctx) {
        // 参照实现 s5 无 HEVC 字段、固定 H.264（s5.java:112），默认关闭
        return false;
    }

    public static String resolveCarPlayDeviceName(Context ctx) {
        try {
            if (ctx != null) {
                SharedPreferences ap = ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String oem = ap.getString("oem_label", null);
                if (oem != null) {
                    String clean = oem.replace("\u0000", "").replace("\uFFFD", "").trim();
                    if (!clean.isEmpty()
                            && !"Car".equalsIgnoreCase(clean)
                            && !"CarUp".equalsIgnoreCase(clean)
                            && !"FreeAuto".equalsIgnoreCase(clean)
                            && !"Default".equalsIgnoreCase(clean)
                            && !"默认".equals(clean)) {
                        if ("红旗".equals(clean)) {
                            // 对外 CarPlay 设备名统一为「红旗车联」（iAP2 0x1d01、AirPlay /info 与 Bonjour 一致）。
                            return "红旗车联";
                        }
                        return clean;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "红旗车联";
    }

    public static String resolveManufacturer(Context ctx) {
        try {
            if (ctx != null) {
                SharedPreferences ap = ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String v = ap.getString("manufacturer", null);
                if (v != null) {
                    String clean = v.replace("\u0000", "").trim();
                    if (!clean.isEmpty() && !"FreeAuto".equalsIgnoreCase(clean)) {
                        return clean;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "HONGQI";
    }

    public static String resolveModel(Context ctx) {
        try {
            if (ctx != null) {
                SharedPreferences ap = ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String v = ap.getString("model", null);
                if (v != null) {
                    String clean = v.replace("\u0000", "").trim();
                    if (!clean.isEmpty() && !"FreeAuto".equalsIgnoreCase(clean)) {
                        return clean;
                    }
                }
                if (Hs5FirmwareCheck.detect(ctx).isHs5SosCapable) {
                    return "HS5";
                }
            }
        } catch (Throwable ignored) {
        }
        return "HongqiLink";
    }

    public static boolean isUltraUiEnabled(Context ctx) {
        if (ctx == null) {
            return true;
        }
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences("hs5_ultra_v2", Context.MODE_PRIVATE)
                    .getBoolean("enabled", true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static int[] resolveClusterSize(Context ctx, boolean hasPhysicalCluster) {
        boolean hasClusterCap = hasPhysicalCluster;
        if (ctx != null && !hasClusterCap) {
            try {
                Hs5FirmwareCheck.Result fw = Hs5FirmwareCheck.detect(ctx);
                hasClusterCap = fw.hasClusterDisplay || fw.isHs5SosCapable;
            } catch (Throwable ignored) {
            }
        }
        // v2 自有扩展（参照实现无此分支，恒为 1920x720）：无仪表能力且未写 cluster_size_override 时按 800x480 上报。
        int w = hasClusterCap ? 1920 : 800;
        int h = hasClusterCap ? 720 : 480;
        if (ctx != null) {
            try {
                SharedPreferences sp = ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                if (hasClusterCap || sp.contains("cluster_size_override")) {
                    // 参照实现 mn.O（mn.java:533-564）同款解析；返回 null（解析失败）时保持上面的默认值。
                    int[] parsed = parseClusterSize(
                            sp.getString("cluster_size_override", hasClusterCap ? "1920x720" : "800x480"));
                    if (parsed != null) {
                        w = parsed[0];
                        h = parsed[1];
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return new int[]{w, h};
    }

    /**
     * 参照实现 mn.O（mn.java:533-564）：按 x / X / * / 空格切分，逐段 trim 后丢弃空段，恰好两段、
     * 都是整数且都大于 0 才生效，宽高不夹取。其余情况返回 null，调用处保持原有默认值。
     */
    static int[] parseClusterSize(String raw) {
        if (raw == null) {
            return null;
        }
        String first = null;
        String second = null;
        int count = 0;
        for (String part : raw.split("[xX* ]")) {
            String t = part.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (count == 0) {
                first = t;
            } else if (count == 1) {
                second = t;
            }
            count++;
        }
        if (count != 2) {
            return null;
        }
        try {
            int pw = Integer.parseInt(first);
            int ph = Integer.parseInt(second);
            if (pw <= 0 || ph <= 0) {
                return null;
            }
            return new int[]{pw, ph};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static int[] resolveClusterSafeInsets(Context ctx, boolean ultraCluster) {
        if (ctx != null) {
            try {
                SharedPreferences sp = ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                if (sp.contains(KEY_CLUSTER_SAFE_INSETS)) {
                    int[] parsed = parseInsetsFourMerchant(sp.getString(KEY_CLUSTER_SAFE_INSETS, ""));
                    if (parsed != null) {
                        return parsed;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (ultraCluster) {
            return new int[]{0, 0, 0, 0};
        }
        return new int[]{100, 100, 250, 250};
    }

    public static boolean hasExplicitClusterSizeOverride(Context ctx) {
        if (ctx == null) return false;
        try {
            String raw = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_CLUSTER_SIZE_OVERRIDE, "");
            return raw != null && !raw.trim().isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String readClusterSizeOverrideRaw(Context ctx) {
        if (ctx == null) return "";
        try {
            String v = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_CLUSTER_SIZE_OVERRIDE, "");
            return v != null ? v.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void saveClusterSizeOverride(Context ctx, String raw) {
        if (ctx == null) return;
        String clean = raw == null ? "" : raw.trim();
        SharedPreferences.Editor ed = ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit();
        if (clean.isEmpty()) {
            ed.remove(KEY_CLUSTER_SIZE_OVERRIDE);
        } else {
            ed.putString(KEY_CLUSTER_SIZE_OVERRIDE, clean);
        }
        ed.apply();
    }

    public static String readClusterSafeInsetsRaw(Context ctx) {
        if (ctx == null) return "";
        try {
            String v = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_CLUSTER_SAFE_INSETS, "");
            return v != null ? v.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void saveClusterSafeInsets(Context ctx, String raw) {
        if (ctx == null) return;
        String clean = raw == null ? "" : raw.trim();
        // 参照实现 CarPlayHostActivity.java:1555-1559 保存时原样 putString（trim 后的文本），
        // 留空存的就是空串，之后解析为 null = 不声明安全区。改前留空是删键，读的一方会退回默认 100,100,250,250。
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CLUSTER_SAFE_INSETS, clean)
                .apply();
    }

    public static String readClusterViewInsetsRaw(Context ctx) {
        if (ctx == null) return "";
        try {
            String v = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_CLUSTER_VIEW_INSETS, "");
            return v != null ? v.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void saveClusterViewInsets(Context ctx, String raw) {
        if (ctx == null) return;
        String clean = raw == null ? "" : raw.trim();
        SharedPreferences.Editor ed = ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit();
        if (clean.isEmpty()) {
            ed.remove(KEY_CLUSTER_VIEW_INSETS);
        } else {
            ed.putString(KEY_CLUSTER_VIEW_INSETS, clean);
        }
        ed.apply();
    }

    public static int[] resolveClusterViewInsets(Context ctx) {
        if (ctx == null) return null;
        try {
            String raw = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_CLUSTER_VIEW_INSETS, "");
            if (raw != null && !raw.trim().isEmpty()) {
                return parseInsetsFourMerchant(raw);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 参照实现 mn.P（mn.java:566-604）：按逗号切分（切分上限 6 段，同 Kotlin split 的 limit）、逐段 trim、
     * 丢弃空段后必须恰好 4 段、每段是 10 进制整数（同 Kotlin toIntOrNull：只认 ASCII 数字与正负号）、
     * 任一段为负则整条无效；其余情况返回 null。
     * 改前 split(",") 不丢空段、负数夹到 0。
     */
    static int[] parseInsetsFourMerchant(String raw) {
        if (raw == null) return null;
        int[] vals = new int[4];
        int count = 0;
        for (String part : raw.split(",", 6)) {
            String t = part.trim();
            if (t.isEmpty()) continue;
            Integer v = asciiIntOrNull(t);
            if (v == null) return null;
            if (count == 4) return null;
            vals[count] = v;
            count++;
        }
        if (count != 4) return null;
        if (vals[0] < 0 || vals[1] < 0 || vals[2] < 0 || vals[3] < 0) return null;
        return vals;
    }

    /** Kotlin String.toIntOrNull 的等价实现：可选正负号 + ASCII 数字，溢出或其它字符返回 null。 */
    private static Integer asciiIntOrNull(String s) {
        int i = 0;
        boolean negative = false;
        if (s.length() > 0 && (s.charAt(0) == '+' || s.charAt(0) == '-')) {
            negative = s.charAt(0) == '-';
            i = 1;
        }
        if (i >= s.length()) return null;
        long value = 0;
        for (; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return null;
            value = value * 10 + (c - '0');
            if (value > 4000000000L) return null;
        }
        if (negative) value = -value;
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) return null;
        return (int) value;
    }

    /**
     * 参照实现 CarPlayHostActivity.java:3682-3683 读默认 "100,100,250,250" 后交给 mn.P，
     * 解析失败（用户清空后存的是空串、乱填、含负数）就是 null，:3689 原样传给 y5 —— 不声明安全区。
     * 返回 null 即「未声明」；只有键不存在时才用参照实现默认值。
     * 调用处在 CarPlayHostActivity.kt（握手配置构建），接入前仍走按默认值兜底的旧重载。
     */
    public static int[] resolveClusterSafeInsetsDeclared(Context ctx) {
        String raw = null;
        if (ctx != null) {
            try {
                raw = ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getString(KEY_CLUSTER_SAFE_INSETS, "100,100,250,250");
            } catch (Throwable ignored) {
            }
        }
        return parseInsetsFourMerchant(raw != null ? raw : "100,100,250,250");
    }

    /**
     * One-time v603 defaults migration + HS5 兼容预置锁定：
     * 1) CarPlay Medium 300mm physical size (fixes oversized sidebar & bell-icon alignment)
     * 2) Immersive bars hidden by default
     * 3) HS5 hardware H.264 default
     * 4) HS5 固定项按参照实现 22hs5play 默认值预置（界面已不再开放这些入口）
     */
    public static void applyOneTimeV603DefaultsMigration(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!sp.getBoolean("carup_v603_defaults_v1", false)) {
                SharedPreferences.Editor ed = sp.edit();
                if (!sp.contains("display_width_physical_mm")
                        || sp.getInt("display_width_physical_mm", 300) == 200) {
                    ed.putInt("display_width_physical_mm", 300);
                }
                if (!sp.getBoolean("carup_force_immersive_v1", false)) {
                    ed.putBoolean("hide_top_bar", true)
                            .putBoolean("hide_bottom_bar", true)
                            .putBoolean("carup_force_immersive_v1", true);
                }
                if (isHs5ExclusiveApDevice(app) && !sp.getBoolean("hs5_h264_default_v1", false)) {
                    ed.putBoolean("hevc_enabled", false)
                            .putBoolean("hs5_h264_default_v1", true);
                }
                ed.putBoolean("carup_v603_defaults_v1", true);
                ed.apply();
            }
            applyHs5FixedPresetIfNeeded(app);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 红旗 HS5 兼容预置锁定（对应参照实现 22hs5play 的固定默认值）。
     * 只写受影响的 SharedPreferences 配置键，不改变协议、服务与已有配对/热点凭据；
     * 完成后界面只保留普通用户日常开关，其余固定项不再开放入口。
     */
    public static void applyHs5FixedPresetIfNeeded(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            Context app = ctx.getApplicationContext();
            if (!isHs5ExclusiveApDevice(app)) {
                return;
            }
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp.getBoolean("carup_hs5_fixed_preset_v1", false)) {
                return;
            }
            writeHs5FixedPreset(app);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 用户主动点击「还原 HS5 预设」时调用：跳过设备与一次性标记限制，
     * 强制用同一套固定预设值覆盖对应的 SharedPreferences，不清理配对/热点凭据。
     */
    public static void forceResetHs5FixedPreset(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            writeHs5FixedPreset(ctx.getApplicationContext());
        } catch (Throwable ignored) {
        }
    }

    private static void writeHs5FixedPreset(Context app) {
        SharedPreferences.Editor ed = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        // 画面规格（参照实现 F() 默认值：1.0x / 60fps / 隐藏系统栏 / 硬件 H.264；物理宽沿用既有迁移）
        ed.putInt("display_scale_tenths", 10)
                .putInt("display_fps", 60)
                .putBoolean("hide_top_bar", true)
                .putBoolean("hide_bottom_bar", true)
                .putBoolean("hevc_enabled", false)
                .putBoolean("hevc_software_decoder", false)
                .putBoolean("video_playback_enabled_v1", false);
        // 音频通道与缓冲（参照实现 F() 默认值）
        ed.putBoolean("advanced_audio_channel_mapping_v2", true)
                .putBoolean("audio_focus_enabled_v1", true)
                .putBoolean("audio_duck_enabled_v1", true)
                .putInt("audio_duck_percent_v1", 80)
                .putInt("speech_output_trim_db_v1", -3)
                .putInt("microphone_gain_percent", 100)
                .putBoolean("hs5_music_clock_correction", true)
                .putInt("hs5_navigation_trim_db", 0)
                .putInt("hs5_wired_music_buffer_ms", 500)
                .putInt("hs5_wireless_music_buffer_ms", 500);
        // 车标 / 车型
        ed.putString("manufacturer", "HONGQI")
                .putString("model", "HS5")
                .putString("oem_label", "红旗");
        // 仪表与连接参数（参照实现 F() 默认值；副屏尺寸/安全区清空后走 HS5 默认 1920x720 / 100,100,250,250）
        ed.putBoolean("cluster_enabled", true)
                .putBoolean("cluster_mirror_main", false)
                .putInt("cluster_fps", 60)
                .putBoolean("hud_forwarding_enabled", true)
                .putBoolean("auto_start_on_boot", true)
                .putBoolean("location_reporting_enabled", true)
                .putBoolean("wifi_high_performance_enabled", false)
                .putBoolean("bt_auto_toggle_v1", true)
                .putInt("screen_off_grace_seconds_v1", 1)
                .putString("usb_charging_current", "low")
                .putInt("carup_wired_charge_ma", 500)
                .putBoolean(KEY_AUTO_LOCAL_AP, true)
                .putString("mfi_target", "LOCAL_FILES")
                .putString("mfi_i2c_path", "/dev/i2c-1")
                .putString("remote_mfi_server", "")
                .putString("remote_mfi_token", "");
        ed.remove(KEY_CLUSTER_SIZE_OVERRIDE)
                .remove(KEY_CLUSTER_SAFE_INSETS)
                .remove(KEY_CLUSTER_VIEW_INSETS);
        // 诊断与调试（默认关闭）
        ed.putBoolean("diagnostic_logging_enabled", false)
                .putBoolean("debug_logs_enabled", false)
                .putBoolean("video_frame_logs_enabled", false)
                .putBoolean("media_metrics_enabled", false)
                .putBoolean("audio_packet_capture_enabled", false)
                .putBoolean("more_gestures_to_settings", false)
                .putBoolean("carup_hs5_fixed_preset_v1", true);
        ed.apply();
    }
}
