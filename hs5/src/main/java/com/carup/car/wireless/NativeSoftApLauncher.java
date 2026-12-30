package com.carup.car.wireless;

import android.content.Context;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * 原生 SoftAP 开关——逐行复刻参照实现 WiFi 页机制（仪表全屏 App v1.0.65）：
 * 反射 WifiManager.setWifiApConfiguration / setWifiApEnabled / getWifiApState。
 * 零 root、零签名、零 SSH——纯 hidden-API 反射。
 *
 * 参照实现流程（RunnableC0011f0/W.java 实证）：
 *   ① getSystemService("wifi") 拿 WifiManager（null 则该机不支持，直接报告）
 *   ② setWifiApConfiguration(WifiConfiguration: SSID/preSharedKey/KM=4 WPA2)
 *   ③ setWifiApEnabled(true) —— framework 自己走 SoftApManager→HAL→驱动→hostapd
 *   ④ getWifiApState / getWifiApConfiguration 回读状态与 SSID
 *
 * 设计约束：只开不关（与 openAP 同哲学）；SSID/密码按设备硬件特征唯一生成（HS5-xxxxx + 随机 WPA2 密码），严禁固定默认值。
 */
public final class NativeSoftApLauncher {

    private static final String TAG = "CARUP-NATIVE-AP";
    public static final String PREFS = "carup_hotspot_cfg";
    public static final String KEY_SSID = "ssid";
    public static final String KEY_PASS = "pass";
    /** 开机/启动自动开热点开关（用户在面板设置，持久化）。 */
    public static final String KEY_AUTO = "auto_enable";
    /** 是否已完成"按设备生成唯一 HS5-xxxxx SSID/密码"的迁移。 */
    public static final String KEY_ID_MIGRATED = "id_unique_hs5_v2";

    public static boolean isAutoEnabled(android.content.Context c) {
        try {
            return c.getSharedPreferences(PREFS, 0).getBoolean(KEY_AUTO, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();
    private static final String ALNUM_SSID = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String ALNUM_PASS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    private static volatile String memFallbackSsid;
    private static volatile String memFallbackPass;

    /** 进程内唯一兜底 SSID（严禁固定默认值），格式 HS5-xxxxx。 */
    public static synchronized String fallbackSsid() {
        if (memFallbackSsid == null || isLegacySsid(memFallbackSsid)) {
            memFallbackSsid = "HS5-" + randomFrom(ALNUM_SSID, 5);
        }
        return memFallbackSsid;
    }

    /** 进程内唯一兜底 WPA2 密码（严禁固定默认值）。 */
    public static synchronized String fallbackPass() {
        if (memFallbackPass == null || isLegacyPass(memFallbackPass)) {
            memFallbackPass = randomFrom(ALNUM_PASS, 10);
        }
        return memFallbackPass;
    }

    public static boolean isLegacySsid(String ssid) {
        if (ssid == null) {
            return true;
        }
        String s = ssid.trim();
        if (s.isEmpty() || "CarUp".equalsIgnoreCase(s)) {
            return true;
        }
        return s.regionMatches(true, 0, "CarUp-", 0, 6);
    }

    public static boolean isLegacyPass(String pass) {
        if (pass == null || pass.length() < 8) {
            return true;
        }
        if (pass.length() == 10 && pass.startsWith("carup") && pass.endsWith("12345")) {
            return true;
        }
        return pass.startsWith("CarUp-") && pass.endsWith("-direct");
    }

    public static boolean isLegacyCredential(String ssid, String pass) {
        return isLegacySsid(ssid) || isLegacyPass(pass);
    }

    /**
     * 按设备生成唯一 HS5-xxxxx SSID 与随机 10 位 WPA2 密码并持久化，避免多台车串网。
     * 幂等：检测到历史固定/旧格式凭据时自动升级为 HS5-xxxxx；用户手改非旧版自定义后保留。
     */
    public static synchronized void ensureUniqueIdentity(android.content.Context c) {
        if (c == null) {
            return;
        }
        try {
            android.content.SharedPreferences p = c.getSharedPreferences(PREFS, 0);
            String cur = p.getString(KEY_SSID, null);
            String curPass = p.getString(KEY_PASS, null);
            boolean legacy = isLegacyCredential(cur, curPass);
            if (p.getBoolean(KEY_ID_MIGRATED, false) && !legacy) {
                memFallbackSsid = cur.trim();
                memFallbackPass = curPass;
                return;
            }
            if (legacy) {
                String ssid = "HS5-" + deviceTag5(c);
                String pass = devicePass10(c);
                p.edit().putString(KEY_SSID, ssid).putString(KEY_PASS, pass)
                        .putBoolean(KEY_ID_MIGRATED, true).apply();
                memFallbackSsid = ssid;
                memFallbackPass = pass;
                Log.i(TAG, "unique hotspot identity generated: ssid=" + ssid);
                try {
                    boolean legacyPinned = ApInfoBridge.isLocalPinned()
                            && isLegacyCredential(ApInfoBridge.cachedSsid(), ApInfoBridge.cachedPassword());
                    if (com.carup.car.hs5.Hs5DevicePolicy.isAutoMode() || legacyPinned) {
                        ApInfoBridge.setLocalAp(c, ssid, pass, 149);
                    }
                } catch (Throwable ignored) { }
            } else {
                memFallbackSsid = cur.trim();
                memFallbackPass = curPass;
                p.edit().putBoolean(KEY_ID_MIGRATED, true).apply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensureUniqueIdentity failed: " + t);
        }
    }

    /** 设备唯一 5 位短标识：TBOX SN 优先，其次 ANDROID_ID/SERIAL，SHA-256 映射到 32 字符清晰字母数字表。 */
    private static String deviceTag5(android.content.Context c) {
        String src = readDeviceSeed(c);
        if (src == null) {
            return randomFrom(ALNUM_SSID, 5);
        }
        return deriveTag5(src);
    }

    /** 设备唯一 10 位 WPA2 密码：与 SSID 同源确定性派生，避免卸载重装/清数据后同名 SSID 换密码导致 iPhone 无法加入。 */
    private static String devicePass10(android.content.Context c) {
        String src = readDeviceSeed(c);
        if (src == null) {
            return randomFrom(ALNUM_PASS, 10);
        }
        return derivePass10(src);
    }

    private static String readDeviceSeed(android.content.Context c) {
        String src = null;
        // 主线程不做 SN binder（smart_antenna_service）——避免 UI 卡顿/ANR。
        // 后台线程（App 启动预热 / 热点拉起）会优先用 SN，结果持久化后不再变。
        boolean mainThread = false;
        try {
            mainThread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
        } catch (Throwable ignored) { }
        if (!mainThread) {
            try {
                src = com.carup.car.wireless.AlfusTboxCredentialSource.readCleanSn();
            } catch (Throwable ignored) { }
        }
        if (src == null || src.trim().isEmpty()) {
            try {
                src = android.provider.Settings.Secure.getString(
                        c.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
            } catch (Throwable ignored) { }
        }
        if (src == null || src.trim().isEmpty()) {
            try { src = android.os.Build.SERIAL; } catch (Throwable ignored) { }
        }
        return (src == null || src.trim().isEmpty()) ? null : src.trim();
    }

    static String deriveTag5(String seed) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(("hs5-ap:" + seed.trim()).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(5);
            for (int i = 0; i < 5; i++) {
                sb.append(ALNUM_SSID.charAt(d[i] & 31));
            }
            return sb.toString();
        } catch (Throwable t) {
            return randomFrom(ALNUM_SSID, 5);
        }
    }

    static String derivePass10(String seed) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(("hs5-ap-pass-v1:" + seed.trim()).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(10);
            int n = ALNUM_PASS.length();
            for (int i = 0; i < 10; i++) {
                sb.append(ALNUM_PASS.charAt((d[i] & 0xFF) % n));
            }
            return sb.toString();
        } catch (Throwable t) {
            return randomFrom(ALNUM_PASS, 10);
        }
    }

    private static String randomFrom(String alphabet, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /** 自定义 SSID（prefs 覆盖，参照实现校验：非空 ≤32 字节，严禁返回固定默认值）。 */
    public static String ssid(android.content.Context c) {
        ensureUniqueIdentity(c);
        try {
            String v = c.getSharedPreferences(PREFS, 0).getString(KEY_SSID, "");
            if (v != null && !v.trim().isEmpty() && !hasControlChar(v)
                    && v.getBytes("UTF-8").length <= 32
                    && !isLegacySsid(v)) {
                return v.trim();
            }
        } catch (Throwable ignored) {
        }
        return fallbackSsid();
    }

    private static boolean hasControlChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                return true;
            }
        }
        return false;
    }

    /** 自定义密码（prefs 覆盖，参照实现校验：8-63 可打印 ASCII，严禁返回固定默认值）。 */
    public static String pass(android.content.Context c) {
        ensureUniqueIdentity(c);
        try {
            String v = c.getSharedPreferences(PREFS, 0).getString(KEY_PASS, "");
            if (v != null && v.length() >= 8 && v.length() <= 63
                    && v.matches("[\\x20-\\x7e]+")
                    && !isLegacyPass(v)) {
                return v;
            }
        } catch (Throwable ignored) {
        }
        return fallbackPass();
    }

    /** 保存自定义（返回 null=成功，否则错误说明）。 */
    public static String save(android.content.Context c, String ssid, String pass) {
        String s2 = ssid == null ? "" : ssid.trim();
        String p2 = pass == null ? "" : pass.trim();
        if (s2.isEmpty() || hasControlChar(s2) || s2.getBytes().length > 32) {
            return "Wi-Fi 名称需 1-32 个有效字符（不可含换行等控制符）";
        }
        if (p2.length() < 8 || p2.length() > 63 || !p2.matches("[\\x20-\\x7e]+")) {
            return "密码需 8-63 个可打印字符";
        }
        c.getSharedPreferences(PREFS, 0).edit()
                .putString(KEY_SSID, s2).putString(KEY_PASS, p2)
                .putBoolean(KEY_ID_MIGRATED, true).apply();
        return null;
    }

    public interface Reporter {
        void log(String line);
    }

    private static WifiManager mgr(Context c) {
        if (c == null) return null;
        Context app = c.getApplicationContext();
        Object o = app == null ? null : app.getSystemService("wifi");
        return o instanceof WifiManager ? (WifiManager) o : null;
    }

    /** 回读当前 AP 状态：返回人类可读行； WifiManager null 时返回 null。 */
    public static String status(Context c) {
        WifiManager w = mgr(c);
        if (w == null) return null;
        try {
            int sta = w.getWifiState();
            Method m = WifiManager.class.getDeclaredMethod("getWifiApState");
            m.setAccessible(true);
            Object r = m.invoke(w);
            int ap = r instanceof Integer ? ((Integer) r).intValue() : -1;
            String ssid = "";
            WifiConfiguration cfg = apConfig(w);
            if (cfg != null && cfg.SSID != null) {
                String s = cfg.SSID;
                ssid = s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"'
                        ? s.substring(1, s.length() - 1) : s;
            }
            return "Wi-Fi state=" + sta + ", AP state=" + ap
                    + "(1!=WIFI_AP_STATE_DISABLED), AP SSID=" + ssid;
        } catch (Throwable t) {
            return "状态读取失败: " + t;
        }
    }

    private static WifiConfiguration apConfig(WifiManager w) {
        try {
            Method m = WifiManager.class.getDeclaredMethod("getWifiApConfiguration");
            m.setAccessible(true);
            Object r = m.invoke(w);
            return r instanceof WifiConfiguration ? (WifiConfiguration) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读取原生 AP 当前是否已开启（WIFI_AP_STATE_ENABLED == 13）。 */
    public static boolean isApEnabled(Context c) {
        WifiManager w = mgr(c);
        if (w == null) return false;
        try {
            Method m = WifiManager.class.getDeclaredMethod("getWifiApState");
            m.setAccessible(true);
            Object r = m.invoke(w);
            return r instanceof Integer && ((Integer) r).intValue() == 13;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读取原生 AP 当前信道（apChannel 反射字段；不可得返回 0）。 */
    public static int readActiveApChannel(Context c) {
        WifiManager w = mgr(c);
        if (w == null) return 0;
        try {
            WifiConfiguration cfg = apConfig(w);
            if (cfg == null) return 0;
            int ch = WifiConfiguration.class.getField("apChannel").getInt(cfg);
            return ch > 0 ? ch : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean hasActiveApIpv4Interface() {
        String[] names = {"wlan1", "ap0", "softap0", "swlan0", "wlan0"};
        for (String n : names) {
            try {
                java.net.NetworkInterface ni = java.net.NetworkInterface.getByName(n);
                if (ni == null || !ni.isUp()) {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 开启原生 SoftAP 并有界等待 AP 状态就绪且出现可用 IPv4 接口。 */
    public static boolean enableAndAwait(Context c, long timeoutMs, Reporter r) {
        if (!enable(c, r)) {
            return false;
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + Math.max(500L, timeoutMs);
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (isApEnabled(c) && hasActiveApIpv4Interface()) {
                try {
                    ApInfoBridge.setLocalAp(c, ssid(c), pass(c), readActiveApChannel(c));
                } catch (Throwable ignored) {
                }
                r.log("✓ 原生 Wi-Fi AP 已就绪");
                return true;
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        r.log("✗ 等待原生 Wi-Fi AP 就绪超时");
        return false;
    }

    /** 一键开启：配置 + 打开。返回 true=请求已受理（异步生效，需回读状态确认）。 */
    public static boolean enable(Context c, Reporter r) {
        WifiManager w = mgr(c);
        if (w == null) {
            r.log("✗ Context.WIFI_SERVICE 返回 null（本机 WifiManager 不可用）");
            return false;
        }
        try {
            // ① 提交 AP 配置（参照实现同款校验：SSID≤32、密码 8-63、WPA2 KM=4，剥离双引号）
            String cleanSsid = ssid(c).replace("\"", "");
            String cleanPass = pass(c).replace("\"", "");
            WifiConfiguration cfg = apConfig(w);
            if (cfg == null) cfg = new WifiConfiguration();
            cfg.SSID = "\"" + cleanSsid + "\"";
            cfg.preSharedKey = "\"" + cleanPass + "\"";
            cfg.allowedKeyManagement.clear();
            cfg.allowedKeyManagement.set(4);
            Method setCfg = WifiManager.class.getDeclaredMethod("setWifiApConfiguration", WifiConfiguration.class);
            setCfg.setAccessible(true);
            Object rc = setCfg.invoke(w, cfg);
            if (!(rc instanceof Boolean) || !((Boolean) rc).booleanValue()) {
                r.log("✗ setWifiApConfiguration 返回 false（hidden API 被拦截或权限不足）");
                return false;
            }
            r.log("✓ 已提交 AP 配置（SSID=" + cleanSsid + " WPA2）");
            // ② 打开 AP（对齐参照实现 RunnableC0011f0.java:131：传入当前 WifiConfiguration）
            Method setAp = WifiManager.class.getDeclaredMethod("setWifiApEnabled", WifiConfiguration.class, Boolean.TYPE);
            setAp.setAccessible(true);
            WifiConfiguration activeCfg = apConfig(w);
            if (activeCfg == null) activeCfg = cfg;
            Object rc2 = setAp.invoke(w, activeCfg, Boolean.TRUE);
            if (!(rc2 instanceof Boolean) || !((Boolean) rc2).booleanValue()) {
                r.log("✗ setWifiApEnabled 返回 false");
                return false;
            }
            r.log("✓ 已请求打开 Wi-Fi AP（异步生效，等 5-10s 后回读状态）");
            return true;
        } catch (Throwable t) {
            r.log("✗ 原生 AP 调用失败：" + t.getClass().getSimpleName() + ": " + t.getMessage()
                    + (t.getCause() != null ? " / cause: " + t.getCause() : ""));
            return false;
        }
    }

    /** 延迟回读（enable 后调用）。 */
    public static void verifyAfterDelay(final Context c, final long delayMs, final Reporter rep) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ignored) {
                }
                String s = status(c);
                rep.log(s == null ? "回读：WifiManager 仍为 null" : "回读：" + s);
                Log.i(TAG, s == null ? "mgr null" : s);
            }
        }, "CarUp-NativeAp-Verify").start();
    }

    private NativeSoftApLauncher() {
    }
}
