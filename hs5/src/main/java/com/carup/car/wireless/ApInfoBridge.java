package com.carup.car.wireless;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * bytecode-facing bridge for cluster-managed hotspot
 * credentials.
 *
 * startHs53110 (ReadOnlyHotspotManager) calls {@link #refresh(Context)}
 * once per wireless bring-up on its own worker thread. The call is bounded by
 * the provider client's 20 s window and returns immediately when the provider
 * is absent (3110 stock firmware ships no com.hs5.clustercontrol), so the
 * wireless flow never blocks on a missing provider.
 *
 * Cache semantics: a successful read is cached in memory for
 * {@link #CACHE_MS} and reported with its age; an expired or failed cache is
 * never presented as a live success — callers treat a miss as "no provider
 * credentials" and fall back to the manual/Qisi/OEM chain. NETWORK_READY is
 * decided exclusively by network evidence, never by this cache.
 */
public final class ApInfoBridge {

    private static final String TAG = "CARUP-APINFO";
    private static final long CACHE_MS = 60_000L;

    /** 本地自建热点凭据的持久化文件（重启后仍能复用）。 */
    private static final String LOCAL_PREFS = "carup_local_ap";
    private static final String K_LOCAL_SSID = "local_ap_ssid";
    private static final String K_LOCAL_PASS = "local_ap_pass";
    private static final String K_LOCAL_CHANNEL = "local_ap_channel";
    private static final String K_LOCAL_DISABLED = "local_ap_disabled";

    /** GuestSoftApLauncher 给 wlan 配的地址；出现它才说明 hostapd/dnsmasq 真起来了。 */
    private static final String LOCAL_AP_IP = "192.168.77.1";
    /** 首次没有本地记录时，等自建 AP 就绪的上限（App 启动时已在拉）。 */
    private static final long LOCAL_AP_WAIT_MS = 25000L;

    private static final Object LOCK = new Object();
    private static String cachedSsid;
    private static String cachedPassword;
    private static int cachedChannel;
    private static long cachedAt;

    /**
     * 2026-11-29: 本地自建 AP 的凭据一旦注入就"钉住"——
     * 不再受 60s TTL 影响，也不允许 Provider/Alfus-TBOX（HONG QI）覆盖，
     * 否则 0x5703 会在 CarPlay 协商前被换成 TBOX 出厂热点。
     */
    private static volatile boolean localPinned;
    private static volatile boolean savedLocalLoaded;
    private static volatile Context appContext;

    private ApInfoBridge() {
    }

    /**
     * 2026-11-29: 本地自建热点凭据注入——GuestSoftApLauncher 拉起热点后调用，
     * 让 ReadOnlyHotspotManager 的 SSID 决策链直接命中我们的 AP 凭据（跳过
     * Provider/Qisi/OEM 回退链），手机 0x5703 收到的就是正确的 SSID/密码。
     */
    public static void setLocalAp(String ssid, String password, int channel) {
        synchronized (LOCK) {
            cachedSsid = ssid;
            cachedPassword = password;
            cachedChannel = channel;
            cachedAt = SystemClockMs();
            localPinned = true;
        }
        Log.i(TAG, "local AP credentials cached (pinned): ssid=" + ssid + " ch=" + channel);
        persistLocalAp(appContext, ssid, password, channel);
    }

    /**
     * 带 Context 的版本：钉住内存缓存的同时把凭据写到本地，
     * 下次开机/重启时即使 Provider/Alfus 不可达也能直接复用。
     */
    public static void setLocalAp(Context context, String ssid, String password, int channel) {
        if (context != null) {
            synchronized (LOCK) {
                if (appContext == null) {
                    appContext = context.getApplicationContext();
                }
            }
        }
        setLocalAp(ssid, password, channel);
    }

    /**
     * 把上一次成功拉起的热点凭据从本地读回缓存（每个进程只读一次）。
     * 读取成功后同样"钉住"，Provider/Alfus-TBOX 不再覆盖。
     */
    public static boolean loadSavedLocalAp(Context context) {
        String uniqueSsid = null;
        String uniquePass = null;
        if (context != null) {
            NativeSoftApLauncher.ensureUniqueIdentity(context);
            uniqueSsid = NativeSoftApLauncher.ssid(context);
            uniquePass = NativeSoftApLauncher.pass(context);
        }
        synchronized (LOCK) {
            if (localPinned && cachedSsid != null
                    && !NativeSoftApLauncher.isLegacyCredential(cachedSsid, cachedPassword)) {
                return true;
            }
            if (savedLocalLoaded) {
                return false;
            }
            if (context == null) {
                return false;
            }
            savedLocalLoaded = true;
            if (appContext == null) {
                appContext = context.getApplicationContext();
            }
            try {
                SharedPreferences p = context.getSharedPreferences(LOCAL_PREFS, 0);
                String ssid = p.getString(K_LOCAL_SSID, null);
                String pass = p.getString(K_LOCAL_PASS, null);
                int channel = p.getInt(K_LOCAL_CHANNEL, 149);
                if (ssid == null || ssid.trim().isEmpty()) {
                    Log.i(TAG, "no saved local AP yet");
                    return false;
                }
                if (pass == null || pass.length() < 8) {
                    Log.i(TAG, "saved local AP passphrase unusable");
                    return false;
                }
                if (NativeSoftApLauncher.isLegacyCredential(ssid, pass)) {
                    ssid = uniqueSsid != null ? uniqueSsid : NativeSoftApLauncher.fallbackSsid();
                    pass = uniquePass != null ? uniquePass : NativeSoftApLauncher.fallbackPass();
                    persistLocalAp(context, ssid, pass, channel);
                    Log.i(TAG, "migrated legacy saved local AP to unique identity: ssid=" + ssid);
                }
                cachedSsid = ssid.trim();
                cachedPassword = pass;
                cachedChannel = channel;
                cachedAt = SystemClockMs();
                localPinned = true;
                Log.i(TAG, "saved local AP restored: ssid=" + cachedSsid + " ch=" + channel);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "restore saved local AP failed: " + t.getClass().getSimpleName());
                return false;
            }
        }
    }

    /** 本地自建 AP 凭据是否已钉住（Hs5CredentialSync 据此跳过 TBOX 同步）。 */
    public static boolean isLocalPinned() {
        synchronized (LOCK) {
            return localPinned && cachedSsid != null;
        }
    }

    /**
     * 自启 AP 模式或本机 5GHz AP 已就绪/钉住时，跳过原版 DiPlay 手动热点门禁，
     * 避免「请先在连接设置中保存热点信息」死锁（凭据独立保存在 carup_local_ap）。
     */
    public static boolean shouldBypassManualHotspotGate(Context context) {
        try {
            if (context != null) {
                com.carup.car.hs5.Hs5DevicePolicy.remember(context);
            }
            if (com.carup.car.hs5.Hs5DevicePolicy.isAutoMode()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return isLocalPinned() || isLocalApUp();
    }

    /**
     * 外部 Wi-Fi 模式：撤销内存中的本地 AP 钉住，但保留已保存的凭据
     * （下次切回 AP 模式时 loadSavedLocalAp 会重新读回）。
     */
    public static void unpinLocalAp() {
        synchronized (LOCK) {
            localPinned = false;
            savedLocalLoaded = false;
            cachedAt = 0L;
        }
        Log.i(TAG, "local AP unpinned (external mode)");
    }

    /** 放弃本地 AP 钉住（切回 TBOX/手动链时调用；此后不再自动种默认凭据）。 */
    public static void clearLocalAp(Context context) {
        synchronized (LOCK) {
            localPinned = false;
            cachedSsid = null;
            cachedPassword = null;
            cachedAt = 0L;
        }
        if (context != null) {
            try {
                context.getSharedPreferences(LOCAL_PREFS, 0).edit().clear()
                        .putBoolean(K_LOCAL_DISABLED, true).apply();
            } catch (Throwable ignored) { }
        }
        Log.i(TAG, "local AP credentials cleared");
    }

    /** 自建热点是否真的起来了（hostapd 已配好 IP）。 */
    public static boolean isLocalApUp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            if (nis == null) {
                return false;
            }
            while (nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                if (!ni.isUp()) {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (LOCAL_AP_IP.equals(a.getHostAddress())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /**
     * 是否已有 wlan 接口拿到非热点地址——外部 WiFi / 手机热点（STA）已连上。
     * 有的话不要再把 wlan 拉成 AP，避免破坏用户选的外部 WiFi 路线。
     */
    public static boolean hasWlanStaAddress() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            if (nis == null) {
                return false;
            }
            while (nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                String name = ni.getName();
                if (name == null || !(name.startsWith("wlan") || name.startsWith("mlan"))) {
                    continue;
                }
                if (!ni.isUp()) {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (a.isLoopbackAddress() || a.isLinkLocalAddress()) {
                        continue;
                    }
                    String ip = a.getHostAddress();
                    if (ip != null && !LOCAL_AP_IP.equals(ip)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** 返回当前本地自建 AP 快照 {ssid, pass}，确保 0x5703 与 hostapd 一致且绝不使用固定默认值。 */
    public static String[] resolveLocalApSnapshot(Context context) {
        if (context != null) {
            com.carup.car.hs5.Hs5DevicePolicy.remember(context);
            NativeSoftApLauncher.ensureUniqueIdentity(context);
            loadSavedLocalAp(context);
        }
        String cSsid = cachedSsid();
        String cPass = cachedPassword();
        if (!NativeSoftApLauncher.isLegacyCredential(cSsid, cPass)) {
            return new String[]{cSsid.trim(), cPass};
        }
        String gSsid = GuestSoftApLauncher.getApSsid();
        String gPass = GuestSoftApLauncher.getApPass();
        if (!NativeSoftApLauncher.isLegacyCredential(gSsid, gPass)) {
            return new String[]{gSsid.trim(), gPass};
        }
        if (context != null) {
            try {
                String nSsid = NativeSoftApLauncher.ssid(context);
                String nPass = NativeSoftApLauncher.pass(context);
                if (!NativeSoftApLauncher.isLegacyCredential(nSsid, nPass)) {
                    return new String[]{nSsid.trim(), nPass};
                }
            } catch (Throwable ignored) { }
        }
        return new String[]{NativeSoftApLauncher.fallbackSsid(), NativeSoftApLauncher.fallbackPass()};
    }

    /** 有界等待自建 AP 就绪（App 启动时已在后台拉起）。 */
    public static boolean waitForLocalAp(long timeoutMs) {
        long deadline = SystemClockMs() + timeoutMs;
        while (SystemClockMs() < deadline) {
            if (isLocalApUp() && !GuestSoftApLauncher.isLaunching()) {
                return true;
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return isLocalApUp() && !GuestSoftApLauncher.isLaunching();
            }
        }
        return isLocalApUp() && !GuestSoftApLauncher.isLaunching();
    }

    private static boolean localApDisabled(Context context) {
        try {
            return context.getSharedPreferences(LOCAL_PREFS, 0)
                    .getBoolean(K_LOCAL_DISABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void persistLocalAp(Context context, String ssid, String password, int channel) {
        if (context == null || ssid == null || ssid.trim().isEmpty()) {
            return;
        }
        try {
            context.getSharedPreferences(LOCAL_PREFS, 0).edit()
                    .putString(K_LOCAL_SSID, ssid.trim())
                    .putString(K_LOCAL_PASS, password == null ? "" : password)
                    .putInt(K_LOCAL_CHANNEL, channel)
                    .putBoolean(K_LOCAL_DISABLED, false)
                    .apply();
            // 自建 AP 凭据严格隔离保存在 carup_local_ap，绝不覆写外部 Wi-Fi/系统热点手动配置。
            Log.i(TAG, "local AP credentials saved for next boot");
        } catch (Throwable t) {
            Log.w(TAG, "save local AP failed: " + t.getClass().getSimpleName());
        }
    }

    /**
     * One bounded provider read (background thread expected, never the main
     * thread). Returns true only when package+signature+bundle validation all
     * passed and the credentials are now cached.
     */
    public static boolean refresh(Context context) {
        try {
            if (context == null) {
                return false;
            }
            com.carup.car.hs5.Hs5DevicePolicy.remember(context);
            synchronized (LOCK) {
                if (appContext == null && context.getApplicationContext() != null) {
                    appContext = context.getApplicationContext();
                }
            }
            // 2026-11-29: 先完成"按设备唯一化"（旧默认值 → 本机专属 SSID/密码），
            // 再读本地缓存，保证第一次协商拿到的就是本机唯一值。
            NativeSoftApLauncher.ensureUniqueIdentity(context);
            // 2026-11-29: 凭据必须跟随用户选择的连接方式。
            boolean autoMode = false;
            try {
                autoMode = com.carup.car.hs5.Hs5DevicePolicy.isAutoMode();
            } catch (Throwable ignored) { }
            if (autoMode) {
                // AP 模式：本地自建 AP 凭据优先且不过期。
                loadSavedLocalAp(context);
                if (!isLocalPinned()) {
                    // 首次运行（还没成功记录）：App 启动时已在后台拉自建 AP，
                    // 这里最多等 15s 让它就绪；真起来了才用它的凭据，
                    // 没起来就走 Provider/Alfus(系统/原厂) → manual 链。
                    if (!localApDisabled(context)) {
                        // 主线程绝不阻塞等待：只查一次；15s 等待只允许后台线程做。
                        boolean onMain = false;
                        try {
                            onMain = android.os.Looper.myLooper()
                                    == android.os.Looper.getMainLooper();
                        } catch (Throwable ignored) { }
                        boolean up = onMain ? isLocalApUp() : waitForLocalAp(LOCAL_AP_WAIT_MS);
                        if (up) {
                            if (!isLocalPinned()) {
                                String[] snap = resolveLocalApSnapshot(context);
                                int ch = GuestSoftApLauncher.getActiveChannel();
                                setLocalAp(context, snap[0], snap[1], ch > 0 ? ch : 149);
                            }
                            Log.i(TAG, "local AP up, credentials pinned");
                        } else {
                            Log.i(TAG, "local AP not up after wait; AP mode will not fall back to provider/alfus");
                        }
                    }
                }
                // AP 模式绝不回退 TBOX/Provider：未就绪时由 CarPlayController 通过快照兜底，不混用外部凭据。
                if (isLocalPinned()) {
                    Log.i(TAG, "local AP pinned, skip provider/alfus");
                    return true;
                }
                Log.i(TAG, "AP mode: local AP not ready; no provider/alfus fallback");
                return false;
            } else {
                // 非自启 AP 模式：始终撤销本地 AP 钉住，严格使用其他模式对应的名称与密码。
                unpinLocalAp();
            }
            synchronized (LOCK) {
                if (localPinned && cachedSsid != null) {
                    Log.i(TAG, "local AP pinned, skip provider/alfus");
                    return true;
                }
                if (SystemClockMs() - cachedAt < CACHE_MS && cachedSsid != null) {
                    Log.i(TAG, "provider cache hit age=" + (SystemClockMs() - cachedAt) + "ms");
                    return true;
                }
            }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                Log.w(TAG, "skip blocking provider retry on main thread");
                return false;
            }
            // 参照实现同款重试预算（20s/次、3s 退避、总 240s）——
            // Provider 已安装但冷启动慢时多等；Provider 未装时 readWithRetry 内部
            // 立即跳出（不烧 240s），裸车 3110 行为与 readOnce 完全一致。
            ClusterManagedHotspotProvider.Result r =
                    ClusterManagedHotspotProvider.readWithRetry(context);
            if (r == null || !r.ok) {
                Log.i(TAG, "provider unavailable: "
                        + (r == null ? "null" : r.reason));
                return alfusFallback(context);
            }
            synchronized (LOCK) {
                cachedSsid = r.ssid;
                cachedPassword = r.password;
                cachedChannel = r.channel;
                cachedAt = SystemClockMs();
            }
            Log.i(TAG, "provider credentials cached ssidLen="
                    + r.ssid.length() + " passLen=" + r.password.length()
                    + " channel=" + r.channel);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "refresh failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Alfus SmartAntenna 凭据链：对齐参照实现 rt3.a()（rt3.java:59-97）：
     * SN 工厂算法（SSID="HONG QI"、密码=SN 后 8 位）优先，getHotspotConfig 实读兜底；
     * 若两者均不可得且手动已配置，则让位给手动链。
     */
    private static boolean alfusFallback(Context context) {
        AlfusTboxCredentialSource.Config cfg = AlfusTboxCredentialSource.factoryCredentials();
        String source = "alfus-factory-sn";
        if (cfg == null) {
            cfg = AlfusTboxCredentialSource.readConfig();
            source = "alfus-config";
        }
        if (cfg == null && AlfusTboxCredentialSource.manualConfigured(context)) {
            Log.i(TAG, "alfus credentials miss; manual configured, deferring to manual");
            return false;
        }
        if (cfg == null) {
            Log.i(TAG, "alfus credentials unavailable");
            return false;
        }
        synchronized (LOCK) {
            cachedSsid = cfg.ssid;
            cachedPassword = cfg.passphrase;
            cachedChannel = 0; // TBOX 无线信道号对 Android 侧不可知（参照实现 rt3 同值 0）
            cachedAt = SystemClockMs();
        }
        Log.i(TAG, "credentials cached source=" + source
                + " ssidLen=" + cfg.ssid.length()
                + " passLen=" + cfg.passphrase.length());
        return true;
    }

    /** Cached SSID or null (miss/expired never fabricates a value). */
    public static String cachedSsid() {
        synchronized (LOCK) {
            if (expired()) {
                return null;
            }
            return cachedSsid;
        }
    }

    /** Cached password or null. */
    public static String cachedPassword() {
        synchronized (LOCK) {
            if (expired()) {
                return null;
            }
            return cachedPassword;
        }
    }

    /**
     * Cached channel when fresh, otherwise the caller's fallback. Used by the
     * bytecode side right after {@code iget expectedChannel} so a provider hit
     * overrides the manual channel without writing any field back.
     */
    public static int cachedChannelOr(int fallback) {
        synchronized (LOCK) {
            if (expired()) {
                return fallback;
            }
            return cachedChannel;
        }
    }

    /**
     * Resolves active 0x5703 Wi-Fi channel on non-HS5 STA interfaces without ever calling WifiManager on HS5.
     */
    public static int resolveNonHs5ChannelOr(Context ctx, String ifaceName, int fallback) {
        if (fallback > 0) {
            return fallback;
        }
        if (isLocalApUp()) {
            return cachedChannelOr(fallback);
        }
        if (ctx == null) {
            return fallback;
        }
        try {
            if (com.carup.car.panel.Hs5FirmwareCheck.detect(ctx).isHs5SosCapable
                    || new java.io.File("/system/xbin/dropbear").exists()) {
                return fallback;
            }
        } catch (Throwable ignored) {
            return fallback;
        }
        if (ifaceName != null && !ifaceName.startsWith("ap")) {
            try {
                Context app = ctx.getApplicationContext();
                android.net.wifi.WifiManager wm = app != null
                        ? (android.net.wifi.WifiManager) app.getSystemService(Context.WIFI_SERVICE)
                        : null;
                if (wm == null) {
                    return fallback;
                }
                android.net.wifi.WifiInfo wi = wm.getConnectionInfo();
                int freq = (wi != null && android.os.Build.VERSION.SDK_INT >= 21) ? wi.getFrequency() : -1;
                int ch = 0;
                if (freq == 2484) {
                    ch = 14;
                } else if (freq >= 2412 && freq <= 2472) {
                    ch = (freq - 2407) / 5;
                } else if (freq >= 5180 && freq <= 5885) {
                    ch = (freq - 5000) / 5;
                }
                if (ch > 0) {
                    return ch;
                }
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    /**
     * 对齐参照实现 EXISTING 主线——当车机装有仪表热点 Provider (com.hs5.clustercontrol)
     * 且未启用本地自建 AP 模式时，在 NetworkReadyGate 选网卡前预热读取凭据；
     * 若返回 channel=149，最多短等 10s 让 wlan1 拿到可用 IPv4，避免冷启动时 eth1
     * 抢先就绪导致首次重连。未装 Provider 的机器 (<1ms 返回) 与本地 AP 模式零阻塞。
     */
    public static void prewarmClusterProviderIfInstalled(Context context) {
        if (context == null) {
            return;
        }
        com.carup.car.hs5.Hs5DevicePolicy.remember(context);
        if (isLocalPinned()) {
            return;
        }
        try {
            if (com.carup.car.hs5.Hs5DevicePolicy.isAutoMode()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (!ClusterManagedHotspotProvider.isAvailable(context)) {
                return;
            }
            boolean ok = refresh(context);
            if (!ok || isLocalPinned() || cachedChannelOr(0) != 149) {
                return;
            }
            if (hasUsableIpv4On("wlan1")) {
                return;
            }
            Log.i(TAG, "cluster provider ch=149 ready; waiting up to 10s for wlan1 IPv4");
            long deadline = SystemClockMs() + 10_000L;
            while (SystemClockMs() < deadline) {
                if (Thread.currentThread().isInterrupted() || hasUsableIpv4On("wlan1")) {
                    break;
                }
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "prewarmClusterProviderIfInstalled failed: " + t.getClass().getSimpleName());
        }
    }

    private static boolean hasUsableIpv4On(String iface) {
        try {
            java.net.NetworkInterface ni = java.net.NetworkInterface.getByName(iface);
            if (ni == null || !ni.isUp()) {
                return false;
            }
            java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
            while (addrs != null && addrs.hasMoreElements()) {
                java.net.InetAddress a = addrs.nextElement();
                if ((a instanceof java.net.Inet4Address)
                        && !a.isLoopbackAddress()
                        && !a.isAnyLocalAddress()
                        && !a.isLinkLocalAddress()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Whether the cache currently holds validated credentials. */
    public static boolean hasCredentials() {
        synchronized (LOCK) {
            return !expired() && cachedSsid != null && cachedPassword != null;
        }
    }

    private static boolean expired() {
        if (localPinned && cachedSsid != null) {
            return false;
        }
        return cachedSsid == null || SystemClockMs() - cachedAt >= CACHE_MS;
    }

    private static long SystemClockMs() {
        return android.os.SystemClock.elapsedRealtime();
    }
}
