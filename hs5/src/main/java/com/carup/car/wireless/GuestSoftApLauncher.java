package com.carup.car.wireless;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * 通过 Guest（Android 域）本机 dropbear SSH root 拉起原厂 Wi-Fi SoftAP（wlan1）。
 *
 * SSH 栈由 hs5/build.gradle.kts 声明的 com.github.mwiede:jsch 依赖提供，
 * 本类用反射调用，运行时通过应用 ClassLoader 解析。
 *
 * 机制（固件实证 2026-11-27）：
 *  - /system/xbin/dropbear（init service，setprop init.svc.vendor.dropbear=1 开关）
 *  - /vendor/lib/modules/{cfg80211,mac80211,wlan}.ko（原厂驱动，未加载）
 *  - hostapd 二进制在 Guest；22hs5play 等 wlan1 —— 本类把 wlan1 拉起来后与参照实现同构。
 *
 * 只做运行时拉起（不落盘、不改分区、重启还原）。日志 TAG=CARUP-GUEST-AP。
 */
public final class GuestSoftApLauncher {

    private static final String TAG = "CARUP-GUEST-AP";
    private static final String AP_IP = "192.168.77.1";
    private static final int SSH_TIMEOUT_MS = 10000;
    /** exec 通道打开超时：参照实现 B0.a:78 / B0.d:110 channelExec.connect(5000)。SSH_TIMEOUT_MS 只剩本机 dropbear 会话建连在用。 */
    static final int CHANNEL_CONNECT_TIMEOUT_MS = 5000;
    /** 参照实现 B0.java:84（a）、:116（d）：通用命令通道的轮询间隔 50ms。 */
    static final long CMD_POLL_INTERVAL_MS = 50L;
    /** 参照实现 P.java:72（gdbus 专用通道 P.d）：轮询 40ms；P.java:67：等待上限 8000ms。 */
    public static final long GDBUS_POLL_INTERVAL_MS = 40L;
    public static final long GDBUS_TIMEOUT_MS = 8000L;
    /** 超时诊断里 stdout / stderr 各保留的末尾字符数：参照实现 B0.c:59、:64 substring(len - 3000)。 */
    static final int TAIL_CHARS = 3000;

    /** 当前生效的 SSID/密码/信道（按设备唯一生成或来自面板自定义，严禁固定默认值）。 */
    private static volatile String currentSsid = null;
    private static volatile String currentPass = null;
    private static volatile int activeChannel = 149;
    private static volatile String lastError = "";
    private static volatile String lastHostapdErr = "";
    private static volatile boolean sRoutingApplied = false;
    private static volatile boolean sA11yEnabledAttempted = false;
    private static final long HARD_RESET_COOLDOWN_MS = 10L * 60_000L;
    private static volatile long lastHardResetAt = 0L;
    private static final long VERIFY_HEALTHY_CACHE_MS = 15_000L;
    private static volatile long lastVerifiedHealthyAt = 0L;
    private static final java.util.concurrent.atomic.AtomicBoolean LAUNCHING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 每次启动/验活递增，防止休眠→快速唤醒时排队中的 stopLocalApAsync 反杀刚拉起的新热点。 */
    private static final java.util.concurrent.atomic.AtomicLong AP_EPOCH =
            new java.util.concurrent.atomic.AtomicLong(0L);
    /** 缓存本机最近一次成功登录 dropbear 的口令与 authNone 模式，省去每次先试错 2 次 123456 的 ~0.5~2s 开销。 */
    private static volatile String lastWorkingSshPassword = null;
    private static volatile boolean lastWorkingSshAuthNone = false;
    private static final int MAX_CMD_OUT_BYTES = 256 * 1024;

    /** 纯判定：限制 QCA6174 wlan.ko 卸载重载频率（至少间隔 10 分钟），防止老内核驱动内存泄漏或网卡假死。 */
    static boolean canHardResetDriver(long nowMs, long lastResetMs) {
        return lastResetMs == 0L || (nowMs - lastResetMs) >= HARD_RESET_COOLDOWN_MS;
    }

    /** 纯判定：iw dev <iface> info 必须同时确认 type AP 且正在广播目标 SSID，杜绝残缺 AP 蒙混过关。 */
    static boolean isIwApInfoHealthy(String iwOutput, String expectedSsid) {
        if (iwOutput == null || iwOutput.trim().isEmpty()) {
            return false;
        }
        boolean hasApType = false;
        String liveSsid = null;
        for (String raw : iwOutput.split("\\r?\\n")) {
            String line = raw.trim();
            String low = line.toLowerCase(java.util.Locale.US);
            if (low.equals("type ap") || low.startsWith("type ap ")) {
                hasApType = true;
            } else if (low.startsWith("ssid ")) {
                liveSsid = line.substring(5).trim();
            }
        }
        if (!hasApType || liveSsid == null || liveSsid.isEmpty()) {
            return false;
        }
        if (expectedSsid != null && !expectedSsid.trim().isEmpty()) {
            return expectedSsid.trim().equals(liveSsid);
        }
        return true;
    }

    /** 纯判定：/proc/net/udp(6) 必须真实监听 UDP 67 (0x0043) DHCP 端口，防止 dnsmasq 假活。 */
    static boolean isDhcpPort67Listening(String procNetUdp) {
        if (procNetUdp == null || procNetUdp.trim().isEmpty()) {
            return false;
        }
        for (String raw : procNetUdp.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("sl")) {
                continue;
            }
            String[] cols = line.split("\\s+");
            if (cols.length >= 2 && cols[1].toUpperCase(java.util.Locale.US).endsWith(":0043")) {
                return true;
            }
        }
        return false;
    }

    /** 纯判定：Android 9 策略路由规则（8998/9000）必须已生效。 */
    static boolean isApRoutingInstalled(String ipRuleOutput) {
        if (ipRuleOutput == null || ipRuleOutput.trim().isEmpty()) {
            return false;
        }
        return ipRuleOutput.contains("8998:") || ipRuleOutput.contains("9000:");
    }

    /** 使健康缓存失效（唤醒/手动重试时强制重新做一次 5 项全检）。 */
    static void invalidateHealthCache() {
        lastVerifiedHealthyAt = 0L;
    }

    public static String getApSsid() { return currentSsid; }
    public static String getApPass() { return currentPass; }
    public static int getActiveChannel() { return activeChannel; }
    public static String getLastError() { return lastError; }
    public static boolean isLaunching() { return LAUNCHING.get(); }

    /** 检查当前 hostapd_carup.conf 中的 SSID 与 WPA2 密码是否同时与本机目标一致（防止重装/改密后热点仍跑旧密码导致 iPhone 无法加入）。 */
    public static boolean isRunningApSsidMatched(android.content.Context ctx) {
        if (ctx == null) {
            return true;
        }
        java.io.BufferedReader br = null;
        try {
            java.io.File conf = new java.io.File("/data/local/tmp/hostapd_carup.conf");
            if (!conf.isFile() || !conf.canRead()) {
                return true;
            }
            br = new java.io.BufferedReader(new java.io.FileReader(conf));
            String line;
            String confSsid = null;
            String confPass = null;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("ssid=")) {
                    confSsid = line.substring(5).trim();
                } else if (line.startsWith("wpa_passphrase=")) {
                    confPass = line.substring(15);
                    if (confPass.endsWith("\r")) {
                        confPass = confPass.substring(0, confPass.length() - 1);
                    }
                }
            }
            String targetSsid = NativeSoftApLauncher.ssid(ctx);
            String targetPass = NativeSoftApLauncher.pass(ctx);
            return isHostapdConfMatched(confSsid, confPass, targetSsid, targetPass);
        } catch (Throwable ignored) {
            return true;
        } finally {
            if (br != null) {
                try { br.close(); } catch (Throwable ignored) { }
            }
        }
    }

    /** 纯判定：运行中 hostapd 配置的 SSID 与密码是否同时与目标凭据一致（供 JVM 单测）。 */
    static boolean isHostapdConfMatched(String confSsid, String confPass, String targetSsid, String targetPass) {
        if (confSsid == null || confSsid.isEmpty()) {
            return true;
        }
        if (NativeSoftApLauncher.isLegacySsid(confSsid)) {
            return false;
        }
        if (targetSsid != null && !targetSsid.trim().isEmpty() && !targetSsid.trim().equals(confSsid)) {
            return false;
        }
        if (confPass != null && !confPass.isEmpty() && targetPass != null && !targetPass.isEmpty()) {
            if (NativeSoftApLauncher.isLegacyPass(confPass) || !targetPass.equals(confPass)) {
                return false;
            }
        }
        return true;
    }

    public interface Reporter {
        void log(String line);
    }

    public static final class Cmd {
        public final String cmd;
        public final int exit;
        public final String out;

        Cmd(String cmd, int exit, String out) {
            this.cmd = cmd;
            this.exit = exit;
            this.out = out == null ? "" : out;
        }

        public boolean ok() {
            return exit == 0;
        }
    }

    /**
     * 取热点凭据——以面板上「Wi-Fi 名称 / 密码」为准（NativeSoftApLauncher prefs）。
     * 面板显示什么，hostapd 就用什么，手机照着填就能连。
     *
     * 2026-11-29: 不再读取系统/原厂热点配置（ConfigurationCompat →
     * WifiManager.getWifiApConfiguration）——那会把 SSID/密码换成 TBOX 出厂热点
     * （HONG QI），0x5703 下发后手机会被顶到 TBOX 上。
     */
    private static void resolveCredentials(android.content.Context ctx, Reporter r) {
        String ssid = null;
        String pass = null;
        if (ctx != null) {
            try {
                NativeSoftApLauncher.ensureUniqueIdentity(ctx);
                ssid = NativeSoftApLauncher.ssid(ctx);
                pass = NativeSoftApLauncher.pass(ctx);
            } catch (Throwable t) {
                r.log("面板凭据读取: " + t.getClass().getSimpleName());
            }
        }
        if (NativeSoftApLauncher.isLegacyCredential(ssid, pass)) {
            try {
                if (ApInfoBridge.loadSavedLocalAp(ctx)) {
                    String cs = ApInfoBridge.cachedSsid();
                    String cp = ApInfoBridge.cachedPassword();
                    if (!NativeSoftApLauncher.isLegacyCredential(cs, cp)) {
                        ssid = cs;
                        pass = cp;
                    }
                }
            } catch (Throwable ignored) { }
        }
        if (NativeSoftApLauncher.isLegacySsid(ssid)) {
            ssid = NativeSoftApLauncher.fallbackSsid();
        }
        if (NativeSoftApLauncher.isLegacyPass(pass)) {
            pass = NativeSoftApLauncher.fallbackPass();
        }
        currentSsid = sanitizeLine(ssid).trim();
        currentPass = sanitizeLine(pass);
        if (NativeSoftApLauncher.isLegacySsid(currentSsid)) {
            currentSsid = NativeSoftApLauncher.fallbackSsid();
        }
        if (NativeSoftApLauncher.isLegacyPass(currentPass)) {
            currentPass = NativeSoftApLauncher.fallbackPass();
        }
        r.log("✓ 热点凭据（本机唯一）: SSID=" + currentSsid);
    }

    private static String sanitizeLine(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != 0x7f) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ---------------- 反射 SSH 层 ----------------

    private static Object invoke(Object target, String method, Object... args) throws Exception {
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(method)) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length != args.length) continue;
            boolean match = true;
            for (int i = 0; i < pts.length; i++) {
                if (args[i] != null && !wrap(pts[i]).isInstance(args[i])) {
                    match = false;
                    break;
                }
            }
            if (match) return m.invoke(target, args);
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + method);
    }

    private static Class<?> wrap(Class<?> c) {
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        return c;
    }

    private static boolean isLocalPortOpen(int port, int timeoutMs) {
        java.net.Socket sock = null;
        try {
            sock = new java.net.Socket();
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", port), timeoutMs);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (sock != null) {
                try { sock.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean waitForLocalPort(int port, long maxWaitMs) {
        long deadline = android.os.SystemClock.elapsedRealtime() + maxWaitMs;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (isLocalPortOpen(port, 300)) {
                return true;
            }
            try {
                Thread.sleep(250L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return isLocalPortOpen(port, 200);
            }
        }
        return isLocalPortOpen(port, 200);
    }

    private static String runLocalCmd(String... cmd) {
        Process proc = null;
        try {
            proc = Runtime.getRuntime().exec(cmd);
            try { proc.getOutputStream().close(); } catch (Throwable ignored) {}
            InputStream in = proc.getInputStream();
            InputStream err = proc.getErrorStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] scratch = new byte[1024];
            long deadline = android.os.SystemClock.elapsedRealtime() + 3000L;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                drain(in, buf, scratch);
                drain(err, buf, scratch);
                try {
                    proc.exitValue();
                    break;
                } catch (IllegalThreadStateException notDone) {
                    try { Thread.sleep(30L); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            drain(in, buf, scratch);
            drain(err, buf, scratch);
            return new String(buf.toByteArray(), "UTF-8").trim();
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean setPropDropbear(String val) {
        Process proc = null;
        boolean ok = false;
        try {
            proc = Runtime.getRuntime().exec(new String[]{"setprop", "init.svc.vendor.dropbear", val});
            try { proc.getOutputStream().close(); } catch (Throwable ignored) {}
            try { proc.getInputStream().close(); } catch (Throwable ignored) {}
            try { proc.getErrorStream().close(); } catch (Throwable ignored) {}
            long deadline = android.os.SystemClock.elapsedRealtime() + 2000L;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                try {
                    ok = (proc.exitValue() == 0);
                    break;
                } catch (IllegalThreadStateException notDone) {
                    try { Thread.sleep(30L); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
            ok = false;
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
        }
        if (!ok) {
            try {
                Class<?> spCls = Class.forName("android.os.SystemProperties");
                Method setM = spCls.getMethod("set", String.class, String.class);
                setM.invoke(null, "init.svc.vendor.dropbear", val);
                ok = true;
            } catch (Throwable ignored) {
                ok = false;
            }
        }
        return ok;
    }

    private static Object createJschLoggerProxy(final StringBuilder authTrace, final Reporter r) {
        try {
            Class<?> loggerCls = Class.forName("com.jcraft.jsch.Logger");
            return java.lang.reflect.Proxy.newProxyInstance(
                    loggerCls.getClassLoader(),
                    new Class<?>[]{loggerCls},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("isEnabled".equals(name)) {
                                int lvl = (args != null && args.length > 0 && args[0] instanceof Integer)
                                        ? ((Integer) args[0]).intValue() : 0;
                                return Boolean.valueOf(lvl >= 1);
                            }
                            if ("log".equals(name) && args != null && args.length >= 2) {
                                String msg = args[1] == null ? "" : String.valueOf(args[1]);
                                Throwable err = (args.length >= 3 && args[2] instanceof Throwable)
                                        ? (Throwable) args[2] : null;
                                if (!msg.isEmpty()) {
                                    Log.i(TAG, "[jsch] " + msg + (err != null ? " (" + err + ")" : ""));
                                    if (r != null && (msg.contains("auth") || msg.contains("Auth")
                                            || msg.contains("failed to load") || msg.contains("Login trials"))) {
                                        r.log("  [jsch] " + msg);
                                    }
                                    if (msg.contains("failed to load")
                                            || msg.contains("exception during authentication")
                                            || msg.contains("Next authentication method")
                                            || msg.contains("Authentications that can continue")
                                            || msg.contains("Login trials")) {
                                        String entry = msg.replace('\r', ' ').replace('\n', ' ').trim();
                                        if (err != null) {
                                            String em = err.getMessage();
                                            entry = entry + " {" + err.getClass().getSimpleName()
                                                    + (em != null && !em.isEmpty() ? ": " + em : "") + "}";
                                        }
                                        if (authTrace.length() < 160) {
                                            if (authTrace.length() > 0) authTrace.append(" | ");
                                            int rem = 160 - authTrace.length();
                                            authTrace.append(entry.length() > rem ? entry.substring(0, rem) : entry);
                                        }
                                    }
                                }
                            }
                            return null;
                        }
                    });
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object createJschUserInfoProxy(final String pw) {
        try {
            Class<?> uiCls = Class.forName("com.jcraft.jsch.UserInfo");
            Class<?> kbiCls = Class.forName("com.jcraft.jsch.UIKeyboardInteractive");
            final java.util.concurrent.atomic.AtomicBoolean supplied =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            return java.lang.reflect.Proxy.newProxyInstance(
                    uiCls.getClassLoader(),
                    new Class<?>[]{uiCls, kbiCls},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("getPassword".equals(name)) {
                                return pw;
                            }
                            if ("promptPassword".equals(name)) {
                                return Boolean.valueOf(supplied.compareAndSet(false, true));
                            }
                            if ("promptYesNo".equals(name)) {
                                return Boolean.TRUE;
                            }
                            if ("promptPassphrase".equals(name)) {
                                return Boolean.FALSE;
                            }
                            if ("getPassphrase".equals(name) || "showMessage".equals(name)) {
                                return null;
                            }
                            if ("promptKeyboardInteractive".equals(name)) {
                                if (!supplied.compareAndSet(false, true)) {
                                    return null;
                                }
                                String[] prompts = (args != null && args.length >= 4 && args[3] instanceof String[])
                                        ? (String[]) args[3] : null;
                                int len = prompts != null ? prompts.length : 1;
                                String[] resp = new String[len];
                                for (int i = 0; i < len; i++) {
                                    resp[i] = pw;
                                }
                                return resp;
                            }
                            return null;
                        }
                    });
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object tryConnectOnce(String user, String pw, boolean enableAuthNone,
                                         StringBuilder authTrace, String[] outServerVer,
                                         Reporter r) throws Throwable {
        Object s = null;
        try {
            Object jsch = Class.forName("com.jcraft.jsch.JSch").newInstance();
            s = invoke(jsch, "getSession", user, "127.0.0.1", Integer.valueOf(22));
            Object loggerProxy = createJschLoggerProxy(authTrace, r);
            if (loggerProxy != null) {
                try { invoke(s, "setLogger", loggerProxy); } catch (Throwable ignored) { }
            }
            invoke(s, "setPassword", pw);
            Object uiProxy = createJschUserInfoProxy(pw);
            if (uiProxy != null) {
                try { invoke(s, "setUserInfo", uiProxy); } catch (Throwable ignored) { }
            }
            Properties cfg = new Properties();
            cfg.put("StrictHostKeyChecking", "no");
            cfg.put("PreferredAuthentications",
                    enableAuthNone ? "password,keyboard-interactive,none" : "password,keyboard-interactive");
            cfg.put("enable_auth_none", enableAuthNone ? "yes" : "no");
            cfg.put("kex", "diffie-hellman-group1-sha1,diffie-hellman-group14-sha1,diffie-hellman-group-exchange-sha1,diffie-hellman-group14-sha256,diffie-hellman-group-exchange-sha256,ecdh-sha2-nistp256,ecdh-sha2-nistp384");
            cfg.put("server_host_key", "ssh-rsa,ssh-dss,rsa-sha2-256,rsa-sha2-512,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384");
            cfg.put("PubkeyAcceptedAlgorithms", "ssh-rsa,ssh-dss,rsa-sha2-256,rsa-sha2-512,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384");
            cfg.put("ssh-dss", "com.jcraft.jsch.jce.SignatureDSA");
            cfg.put("cipher.s2c", "aes128-ctr,aes256-ctr,3des-ctr,aes128-cbc,aes256-cbc,3des-cbc,aes192-ctr");
            cfg.put("cipher.c2s", "aes128-ctr,aes256-ctr,3des-ctr,aes128-cbc,aes256-cbc,3des-cbc,aes192-ctr");
            cfg.put("mac.s2c", "hmac-sha1,hmac-sha1-96,hmac-md5,hmac-sha2-256,hmac-sha2-512");
            cfg.put("mac.c2s", "hmac-sha1,hmac-sha1-96,hmac-md5,hmac-sha2-256,hmac-sha2-512");
            cfg.put("CheckKexes", "");
            cfg.put("CheckSignatures", "");
            cfg.put("CheckCiphers", "");
            cfg.put("CheckMacs", "");
            cfg.put("enable_strict_kex", "no");
            cfg.put("enable_server_sig_algs", "no");
            cfg.put("enable_ext_info_in_auth", "no");
            invoke(s, "setConfig", cfg);
            invoke(s, "connect", Integer.valueOf(SSH_TIMEOUT_MS));
            return s;
        } catch (Throwable t) {
            if (s != null) {
                if (outServerVer != null && (outServerVer[0] == null || outServerVer[0].isEmpty())) {
                    try {
                        Object sv = invoke(s, "getServerVersion");
                        if (sv != null) {
                            outServerVer[0] = String.valueOf(sv).trim();
                        }
                    } catch (Throwable ignored) { }
                }
                try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
            }
            throw t;
        }
    }

    private static void addUniqueCandidate(List<String> list, String v) {
        if (v != null && !list.contains(v)) {
            list.add(v);
        }
    }

    /** 识别 dropbear 冷启动期的传输层瞬态异常（非口令错误），避免一口气刷空所有密码候选。 */
    static boolean isTransientSshTransportError(Throwable root, String msg) {
        if (root instanceof java.net.SocketException
                || root instanceof java.io.EOFException
                || root instanceof java.net.SocketTimeoutException) {
            return true;
        }
        if (msg == null || msg.isEmpty()) {
            return false;
        }
        String low = msg.toLowerCase(java.util.Locale.US);
        if (low.contains("auth fail") || low.contains("auth cancel")) {
            return false;
        }
        return low.contains("connection refused")
                || low.contains("connection reset")
                || low.contains("end of io stream")
                || low.contains("connection is closed")
                || low.contains("socket is not established")
                || low.contains("broken pipe")
                || low.contains("timed out")
                || low.contains("timeout");
    }

    /** 建立到 127.0.0.1:22 的 root 会话，依次尝试密码候选。返回 null=全部失败。 */
    public static Object connect(List<String> passwordCandidates, Reporter r) {
        // 2026-11-29: 关键第一步——通过系统属性触发 init 启动 dropbear（init.system.common.rc 为 oneshot service）。
        // 先 0 再 1 翻转，防止属性已停留在 "1" 时不再触发 on property:init.svc.vendor.dropbear=1。
        boolean preOpen = isLocalPortOpen(22, 300);
        if (!preOpen) {
            boolean ready = false;
            boolean triggered = false;
            for (int attempt = 0; attempt < 3 && !ready; attempt++) {
                setPropDropbear("0");
                try { Thread.sleep(200L); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                triggered = setPropDropbear("1");
                if (attempt == 0) {
                    r.log(triggered
                            ? "已请求启动 dropbear（setprop init.svc.vendor.dropbear 0->1）"
                            : "setprop 触发失败（尝试探测 22 端口）");
                } else {
                    r.log("↻ 22 端口暂未就绪，第 " + (attempt + 1) + " 次翻转 init.svc.vendor.dropbear 0->1...");
                }
                ready = waitForLocalPort(22, 4000L);
            }
            if (!ready) {
                String prop = runLocalCmd("getprop", "init.svc.vendor.dropbear");
                String se = runLocalCmd("getenforce");
                lastError = "dropbear(22)未响应[prop=" + (prop.isEmpty() ? "?" : prop)
                        + ",se=" + (se.isEmpty() ? "?" : se) + "]";
                r.log("✗ " + lastError);
                return null;
            }
        } else {
            r.log("✓ dropbear 端口(22)已在监听");
        }
        List<String> cands = new ArrayList<>();
        final String cachedPw = lastWorkingSshPassword;
        final boolean cachedAuthNone = lastWorkingSshAuthNone;
        if (cachedPw != null) {
            addUniqueCandidate(cands, cachedPw);
        }
        if (passwordCandidates != null) {
            for (String p : passwordCandidates) {
                if (p != null && !p.isEmpty()) addUniqueCandidate(cands, p);
            }
        }
        addUniqueCandidate(cands, "123456"); // 魔改 dropbear 二进制内硬编码（"client wants to change password."+"123456"）
        // 参照实现内置口令（libhs5guard nativeSecret(1)/(2)）：zhangtao1123 → 1qaz!QAZ（是 !Q，不是 qQ）
        addUniqueCandidate(cands, "zhangtao1123");
        addUniqueCandidate(cands, "1qaz!QAZ");
        addUniqueCandidate(cands, "1qazqQAZ"); // v2 保留的兜底（参照实现没有）
        addUniqueCandidate(cands, "root");
        addUniqueCandidate(cands, "12345678");
        addUniqueCandidate(cands, "hongqi");
        addUniqueCandidate(cands, "neusoft");
        addUniqueCandidate(cands, ""); // 空密码兜底
        String firstDiag = null;
        String firstTrace = null;
        String lastDiag = null;
        String[] serverVerHolder = new String[]{null};
        int transportRetries = 0;
        for (int idx = 0; idx < cands.size(); idx++) {
            String pw = cands.get(idx);
            boolean[] modes;
            if (cachedPw != null && cachedPw.equals(pw)) {
                modes = "123456".equals(pw)
                        ? new boolean[]{cachedAuthNone, !cachedAuthNone}
                        : new boolean[]{cachedAuthNone};
            } else {
                modes = "123456".equals(pw) ? new boolean[]{false, true} : new boolean[]{false};
            }
            for (boolean enableAuthNone : modes) {
                StringBuilder authTrace = new StringBuilder();
                try {
                    Object s = tryConnectOnce("root", pw, enableAuthNone, authTrace, serverVerHolder, r);
                    lastWorkingSshPassword = pw;
                    lastWorkingSshAuthNone = enableAuthNone;
                    r.log("dropbear 登录成功（密码=*" + pw.length() + "位, authNone=" + enableAuthNone + "）");
                    return s;
                } catch (Throwable t) {
                    Throwable root = (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null)
                            ? t.getCause() : t;
                    String msg = root.getMessage();
                    if (msg != null) {
                        msg = msg.replace('\r', ' ').replace('\n', ' ').trim();
                        if (msg.length() > 96) {
                            msg = msg.substring(0, 96);
                        }
                    }
                    String diag = (msg != null && !msg.isEmpty()) ? msg : root.getClass().getSimpleName();
                    lastDiag = diag;
                    if (firstDiag == null) {
                        firstDiag = diag;
                    }
                    if (firstTrace == null && authTrace.length() > 0) {
                        firstTrace = authTrace.toString();
                    }
                    r.log("密码候选失败（" + (pw.isEmpty() ? "空密码" : "*" + pw.length() + "位")
                            + (enableAuthNone ? "+none" : "") + "）: "
                            + root.getClass().getSimpleName()
                            + (msg != null && !msg.isEmpty() ? ": " + msg : ""));
                    if (transportRetries < 2 && isTransientSshTransportError(root, msg)) {
                        transportRetries++;
                        r.log("⚠ dropbear 传输层瞬态断开（" + diag + "），等待端口恢复后重试同一口令...");
                        try { Thread.sleep(600L); } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                        if (!isLocalPortOpen(22, 300)) {
                            setPropDropbear("0");
                            try { Thread.sleep(200L); } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                            }
                            setPropDropbear("1");
                            waitForLocalPort(22, 4000L);
                        }
                        idx--;
                        break;
                    }
                }
            }
        }
        String rawBanner = serverVerHolder[0] == null ? "" : serverVerHolder[0].trim();
        String bannerShort = rawBanner;
        if (bannerShort.startsWith("SSH-2.0-")) {
            bannerShort = bannerShort.substring("SSH-2.0-".length());
        } else if (bannerShort.startsWith("SSH-1.99-")) {
            bannerShort = bannerShort.substring("SSH-1.99-".length());
        }
        if (bannerShort.isEmpty()) {
            bannerShort = "no-banner";
        } else if (bannerShort.length() > 32) {
            bannerShort = bannerShort.substring(0, 32);
        }
        String tag = "[" + bannerShort + ",pre=" + (preOpen ? "1" : "0") + "]";
        String detail = (firstTrace != null && !firstTrace.isEmpty())
                ? firstTrace
                : ((firstDiag != null && !firstDiag.isEmpty()) ? firstDiag : lastDiag);
        if (detail != null && detail.length() > 120) {
            detail = detail.substring(0, 120);
        }
        lastError = (detail != null && !detail.isEmpty())
                ? ("dropbear SSH失败" + tag + ": " + detail)
                : ("dropbear SSH 认证失败" + tag);
        return null;
    }

    /** 在会话上执行一条命令，收集 stdout（stderr 只进日志）与退出码；等待超时返回 exit=-1。 */
    public static Cmd exec(Object s, String cmd, Reporter r) {
        Object ch = null;
        try {
            ch = invoke(s, "openChannel", "exec");
            invoke(ch, "setCommand", cmd);
            // 参照实现 B0.a:71-76：stdout / stderr 分开缓冲，调用方只拿 stdout；stderr 非空时以「错误：」附在日志里
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            byte[] scratch = new byte[4096];
            InputStream in = (InputStream) invoke(ch, "getInputStream");
            InputStream err = (InputStream) invoke(ch, "getErrStream");
            invoke(ch, "connect", Integer.valueOf(CHANNEL_CONNECT_TIMEOUT_MS));
            final long timeoutMs = 30000L;
            long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
            while (!((Boolean) invoke(ch, "isClosed")).booleanValue()
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                drain(in, buf, scratch);
                drain(err, errBuf, scratch);
                Thread.sleep(CMD_POLL_INTERVAL_MS);
            }
            drain(in, buf, scratch);
            drain(err, errBuf, scratch);
            String out = new String(buf.toByteArray(), "UTF-8").trim();
            String errOut = new String(errBuf.toByteArray(), "UTF-8").trim();
            if (!((Boolean) invoke(ch, "isClosed")).booleanValue()) {
                // 参照实现 B0.a:81-82 超时抛「命令等待超过 N 秒」+ 两路末尾 3000 字符；
                // v2 调用方按退出码判断成败，这里保持 exit=-1 并在 out / 日志给出同款诊断
                String msg = timeoutMessage(timeoutMs, out, errOut);
                r.log("$ " + cmd + "\n!! " + msg);
                return new Cmd(cmd, -1, msg);
            }
            int exit = ((Integer) invoke(ch, "getExitStatus")).intValue();
            r.log("$ " + cmd + "\n" + (out.isEmpty() ? "(exit=" + exit + ", 无输出)" : out)
                    + (errOut.isEmpty() ? "" : "\n错误：" + errOut)
                    + "\n[exit=" + exit + "]");
            return new Cmd(cmd, exit, out);
        } catch (Throwable t) {
            r.log("$ " + cmd + "\n!! 异常: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            return new Cmd(cmd, -1, "exception: " + t);
        } finally {
            if (ch != null) {
                try { invoke(ch, "disconnect"); } catch (Throwable ignored) { }
            }
        }
    }

    /** 静默 exec：不写 Reporter，返回 exit code，输出收集到 sb（可为 null）。 */
    public static int exec2(Object s, String cmd, StringBuilder sb, com.carup.car.wireless.GuestSoftApLauncher.Reporter r) {
        return exec2(s, cmd, sb, r, 120000L);
    }

    public static int exec2(Object s, String cmd, StringBuilder sb, com.carup.car.wireless.GuestSoftApLauncher.Reporter r, long timeoutMs) {
        return exec2(s, cmd, sb, r, timeoutMs, CMD_POLL_INTERVAL_MS);
    }

    /** pollIntervalMs：通用命令 50ms（参照实现 B0.a），gdbus 40ms（参照实现 P.d）。 */
    public static int exec2(Object s, String cmd, StringBuilder sb, com.carup.car.wireless.GuestSoftApLauncher.Reporter r,
                            long timeoutMs, long pollIntervalMs) {
        Object ch = null;
        try {
            ch = invoke(s, "openChannel", "exec");
            invoke(ch, "setCommand", cmd);
            // 参照实现 B0.a:71-76、:88：stdout / stderr 分开缓冲，sb 只拿 stdout（A0.b）；stderr 非空时以「错误：」附在日志里
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            byte[] scratch = new byte[4096];
            InputStream in = (InputStream) invoke(ch, "getInputStream");
            InputStream err = (InputStream) invoke(ch, "getErrStream");
            invoke(ch, "connect", Integer.valueOf(CHANNEL_CONNECT_TIMEOUT_MS));
            final long waitMs = timeoutMs > 0L ? timeoutMs : 120000L;
            long deadline = android.os.SystemClock.elapsedRealtime() + waitMs;
            while (!((Boolean) invoke(ch, "isClosed")).booleanValue()
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                drain(in, buf, scratch);
                drain(err, errBuf, scratch);
                Thread.sleep(pollIntervalMs);
            }
            drain(in, buf, scratch);
            drain(err, errBuf, scratch);
            boolean timedOut = !((Boolean) invoke(ch, "isClosed")).booleanValue();
            int code = timedOut ? -1 : ((Integer) invoke(ch, "getExitStatus")).intValue();
            String out = new String(buf.toByteArray(), "UTF-8").trim();
            String errOut = new String(errBuf.toByteArray(), "UTF-8").trim();
            if (sb != null) {
                sb.append(out);
            }
            if (r != null) {
                if (timedOut) {
                    // 参照实现 B0.a:81-82 超时抛「命令等待超过 N 秒」+ 两路末尾 3000 字符；
                    // v2 调用方按返回码判断成败，这里保持 -1 并给出同款诊断
                    r.log("!! " + timeoutMessage(waitMs, out, errOut));
                } else {
                    r.log("$ " + (cmd.length() > 160 ? cmd.substring(0, 160) + "…" : cmd)
                            + "\n" + (out.isEmpty() ? "(exit=" + code + ")" : out)
                            + (errOut.isEmpty() ? "" : "\n错误：" + errOut) + "\n[exit=" + code + "]");
                }
            }
            return code;
        } catch (Throwable t) {
            if (r != null) {
                r.log("!! " + t);
            }
            return -1;
        } finally {
            if (ch != null) {
                try { invoke(ch, "disconnect"); } catch (Throwable ignored) { }
            }
        }
    }

    public static int exec2(Object s, String cmd, StringBuilder sb) {
        return exec2(s, cmd, sb, null, 120000L);
    }

    /** 参照实现 B0.c(stdout, stderr)：stderr 在前（「错误：」）、stdout 在后（「输出：」），各取 trim 后的末尾 TAIL_CHARS 字符；空路省略。 */
    static String merchantTailDiagnostic(String stdout, String stderr) {
        StringBuilder sb = new StringBuilder();
        if (stderr != null && !stderr.trim().isEmpty()) {
            String t = stderr.trim();
            sb.append("\n错误：").append(t.substring(Math.max(0, t.length() - TAIL_CHARS)));
        }
        if (stdout != null && !stdout.trim().isEmpty()) {
            String t = stdout.trim();
            sb.append("\n输出：").append(t.substring(Math.max(0, t.length() - TAIL_CHARS)));
        }
        return sb.toString();
    }

    /** 参照实现 B0.a:81-82：等待超过 timeoutMs → 「命令等待超过 N 秒」+ 两路末尾诊断（N = timeoutMs / 1000）。 */
    static String timeoutMessage(long timeoutMs, String stdout, String stderr) {
        return "命令等待超过 " + (timeoutMs / 1000L) + " 秒" + merchantTailDiagnostic(stdout, stderr);
    }

    private static void drain(InputStream in, ByteArrayOutputStream buf, byte[] scratch) throws Exception {
        int n;
        while (in.available() > 0 && (n = in.read(scratch)) > 0) {
            int rem = MAX_CMD_OUT_BYTES - buf.size();
            if (rem > 0) {
                buf.write(scratch, 0, Math.min(n, rem));
            }
        }
    }

    /** 完整拉起序列（2026-11-29 实车验证通过的命令序列）。 */
    public static boolean launch(Object s, android.content.Context ctx, Reporter r) {
        AP_EPOCH.incrementAndGet();
        // Step -1: 动态获取凭据
        if (ctx != null) {
            resolveCredentials(ctx, r);
        }
        // Step 0: 检查驱动和接口（3110/3092 固件实证：
        // - ifaceconfig_wlan 会每隔 3s 抢建 managed 模式的 wlan1，且 qcom_cfg.ini gInterfaceChangeWait=5000；
        // - 先 stop ifaceconfig_wlan，以 country_code=CN 加载 qcacld-3.0 wlan.ko（因固件无 regulatory.db/crda，iw reg set CN 无效）；
        // - wlan0 一出现（通常 <500ms）立刻直接创建 wlan1 type __ap 并拉起，既零竞态又避开 5s 自动关机窗口。）
        Cmd link = exec(s, "ip link show wlan1 2>/dev/null", r);
        if (!link.ok() || !link.out.contains("wlan1")) {
            r.log("停 ifaceconfig_wlan 并加载 Wi-Fi 驱动（country_code=CN）...");
            exec(s, "stop ifaceconfig_wlan 2>/dev/null; " + buildWlanInsmodCommand(), r);
            link = waitForWlanAndEnsureApIface(s, r);
            if (!link.ok() || link.out.isEmpty()) {
                r.log("⚠ 首次 insmod 未出网卡，重载 wlan.ko（country_code=CN）...");
                exec(s, "stop ifaceconfig_wlan 2>/dev/null; "
                        + "ip link set wlan1 down 2>/dev/null; ip link set wlan0 down 2>/dev/null; "
                        + "rmmod wlan 2>/dev/null; sleep 1; " + buildWlanInsmodCommand(), r);
                link = waitForWlanAndEnsureApIface(s, r);
            }
            if (!link.ok() || link.out.isEmpty()) {
                lastError = "Wi-Fi 驱动加载失败";
                r.log("✗ Wi-Fi 接口未出现（" + lastError + "）");
                return false;
            }
            r.log("✓ Wi-Fi 接口已出现");
        } else {
            exec2(s, "stop ifaceconfig_wlan 2>/dev/null", null, null);
            r.log("✓ wlan1 已存在（跳过驱动加载）");
        }

        String iface = link.out.contains("wlan1") ? "wlan1"
                : link.out.contains("wlan0") ? "wlan0"
                : link.out.contains("uap0") ? "uap0"
                : link.out.contains("mlan0") ? "mlan0" : "wlan0";
        r.log("使用接口：" + iface);

        // Step 1: 解锁 rfkill、切 CN 管制域、强杀旧进程并重置接口（若复用主 wlan 接口需先停 wpa_supplicant 才能切 __ap）
        prepareApInterfaceOnSession(s, iface, r);

        // Step 2 & 3: 先试 5GHz 非 DFS 信道（ch149 → ch36 → ch44）；
        // 若休眠唤醒或残留状态导致 QCA6174 驱动/VIF 僵死，原地硬重载 wlan.ko + 重建 wlan1 后再试一轮。
        lastHostapdErr = "";
        int chosenCh = tryStartHostapdChannels(s, iface, r);
        if (chosenCh <= 0) {
            long resetNow = android.os.SystemClock.elapsedRealtime();
            if (canHardResetDriver(resetNow, lastHardResetAt)) {
                lastHardResetAt = resetNow;
                r.log("⚠ 首轮 hostapd 全信道失败，执行 Wi-Fi 驱动/接口硬复位（10 分钟冷却）后重试...");
                String recoveredIface = hardResetWifiDriverAndIface(s, r);
                if (recoveredIface != null && !recoveredIface.isEmpty()) {
                    iface = recoveredIface;
                    r.log("硬复位后使用接口：" + iface);
                    prepareApInterfaceOnSession(s, iface, r);
                    chosenCh = tryStartHostapdChannels(s, iface, r);
                }
            } else {
                r.log("⚠ Wi-Fi 驱动硬复位冷却中（10 分钟内仅允许一次 rmmod/insmod），跳过重载以保护网卡稳定");
            }
        }
        if (chosenCh <= 0) {
            String reason = lastHostapdErr;
            lastError = (reason != null && !reason.isEmpty())
                    ? ("hostapd启动失败: " + reason)
                    : "hostapd 启动失败";
            r.log("✗ " + lastError);
            return false;
        }
        activeChannel = chosenCh;
        r.log("✓ hostapd 已启动（5GHz ch" + chosenCh + "）");

        // Step 4: 设置 IP（ifconfig 失败自动 ip addr replace 兜底）+ 单条复合命令下发 Android 9 策略路由与防火墙放行
        exec(s, "ifconfig " + iface + " " + AP_IP + " netmask 255.255.255.0 up 2>/dev/null; "
                + "ip addr show " + iface + " | grep -q '" + AP_IP + "' || "
                + "(ip addr replace " + AP_IP + "/24 dev " + iface + " 2>/dev/null; ip link set " + iface + " up)", r);
        configureLocalApRoutingOnSession(s, iface, r);

        // Step 5: 启动 DHCP（对齐 3110/3092 固件 dnsmasq 2.51 实证：--dhcp-option=3/6、--dhcp-authoritative、--user=root）
        // 用 150ms 轮询替代 1200ms 死等，既验进程存活又验 UDP 67 (:0043) 端口就绪
        exec2(s, buildDnsmasqCommand(iface, true), null, null);
        boolean dhcpReady = pollDnsmasqReadyOnSession(s, 2000L);
        if (!dhcpReady) {
            r.log("⚠ dnsmasq(--port=0) 未常驻或 UDP 67 未监听，强清残留后回退标准端口重试一次...");
            exec2(s, "killall -9 dnsmasq 2>/dev/null; rm -f /data/local/tmp/dnsmasq.pid", null, null);
            exec2(s, buildDnsmasqCommand(iface, false), null, null);
            pollDnsmasqReadyOnSession(s, 1800L);
        }

        // Step 6: 单条复合命令严格执行 5 项端到端验活（IP + hostapd + iw type AP/目标SSID + dnsmasq/UDP67 + 策略路由）；
        // 缺任何一项都视为失败，立即彻底清理残缺 AP 与孤儿 192.168.77.1，绝不把残缺 AP 当成正常 AP。
        String failReason = verifyApLiveAndCompleteOnSession(s, iface, currentSsid, true, r);
        if (failReason != null) {
            teardownCrippledApOnSession(s, iface);
            lastError = failReason;
            r.log("✗ AP 验活未通过，已彻底清理残缺状态: " + lastError);
            return false;
        }

        // Step 7: 立刻注入凭据并标记健康（先放行 CarPlay 建链，VPN appops 与无障碍开机拉活放到后台异步执行，省 1–2 秒冷启动）
        try {
            ApInfoBridge.setLocalAp(ctx, currentSsid, currentPass, chosenCh);
            r.log("✓ AP 凭据已注入 ApInfoBridge 并保存到本地");
        } catch (Throwable t) {
            r.log("⚠ ApInfoBridge 注入失败: " + t.getClass().getSimpleName());
        }
        lastVerifiedHealthyAt = android.os.SystemClock.elapsedRealtime();
        schedulePostReadyPermissionsAsync(ctx);

        r.log("== 热点 5 项全检通过：SSID=" + currentSsid + " 密码=***"
                + " 车机IP=" + AP_IP + " 信道=" + chosenCh + "/5GHz ==");
        return true;
    }

    /** 轮询等待 dnsmasq 存活且 /proc/net/udp(6) 真实监听 UDP 67 (:0043)，避免固定 1.2s 盲等。 */
    private static boolean pollDnsmasqReadyOnSession(Object s, long maxWaitMs) {
        try { Thread.sleep(150L); } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + maxWaitMs;
        while (true) {
            StringBuilder out = new StringBuilder();
            exec2(s, "(pidof dnsmasq >/dev/null 2>&1 || ps -A | grep -q '[d]nsmasq') && "
                    + "cat /proc/net/udp /proc/net/udp6 2>/dev/null | grep -i ':0043 '", out, null);
            if (isDhcpPort67Listening(out.toString())) {
                return true;
            }
            if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                return false;
            }
            try { Thread.sleep(150L); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /** 彻底拆除残缺 AP（清路由 + 强杀 hostapd/dnsmasq + 删 192.168.77.1），杜绝残缺 AP 欺骗上层。 */
    private static void teardownCrippledApOnSession(Object s, String iface) {
        lastVerifiedHealthyAt = 0L;
        cleanupLocalApRoutingOnSession(s, iface);
        String safeIface = sanitizeApIface(iface);
        exec2(s, "killall -9 dnsmasq hostapd 2>/dev/null; rm -f /data/local/tmp/dnsmasq.pid; "
                + "ip addr del " + AP_IP + "/24 dev " + safeIface + " 2>/dev/null", null, null);
    }

    /** 纯解析：从单条复合 SSH 验活输出中同时校验 5 项健康条件，返回 null 表示全通过，否则返回缺项码。 */
    static String evaluateTaggedApHealth(String taggedOutput, String expectedSsid) {
        if (taggedOutput == null || taggedOutput.trim().isEmpty()) {
            return "IP";
        }
        String ipSec = extractTaggedSection(taggedOutput, "===IP===", "===HP===");
        String hpSec = extractTaggedSection(taggedOutput, "===HP===", "===IW===");
        String iwSec = extractTaggedSection(taggedOutput, "===IW===", "===DHCP===");
        String dhcpSec = extractTaggedSection(taggedOutput, "===DHCP===", "===UDP67===");
        String udpSec = extractTaggedSection(taggedOutput, "===UDP67===", "===RULE===");
        String ruleSec = extractTaggedSection(taggedOutput, "===RULE===", "===END===");
        if (!ipSec.contains(AP_IP)) return "IP";
        if (hpSec.isEmpty()) return "HP";
        if (!isIwApInfoHealthy(iwSec, expectedSsid)) return "IW";
        if (dhcpSec.isEmpty()) return "DHCP";
        if (!isDhcpPort67Listening(udpSec)) return "UDP67";
        if (!isApRoutingInstalled(ruleSec)) return "RULE";
        return null;
    }

    private static String extractTaggedSection(String src, String startTag, String endTag) {
        int a = src.indexOf(startTag);
        if (a < 0) return "";
        int from = a + startTag.length();
        int b = src.indexOf(endTag, from);
        String sub = b < 0 ? src.substring(from) : src.substring(from, b);
        return sub.trim();
    }

    /**
     * 单条复合 SSH 命令完成 5 项端到端健康校验（原 6 次串行 SSH 合并为 1 次）：
     * 1) 接口 UP 且绑定 192.168.77.1；
     * 2) hostapd 进程存活；
     * 3) iw dev <iface> info 确认处于 type AP 且广播目标 SSID；
     * 4) dnsmasq 存活且 /proc/net/udp(6) 真实监听 UDP 67 (:0043)；
     * 5) Android 9 策略路由规则（8998/9000）已生效。
     */
    private static String verifyApLiveAndCompleteOnSession(
            Object s, String iface, String expectedSsid, boolean waitForBeacon, Reporter r) {
        String safeIface = sanitizeApIface(iface);
        String probeCmd = "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH; "
                + "echo '===IP==='; ip addr show " + safeIface + " 2>/dev/null | grep 'inet '; "
                + "echo '===HP==='; pidof hostapd >/dev/null 2>&1 && echo running || ps -A | grep '[h]ostapd' | head -1; "
                + "echo '===IW==='; iw dev " + safeIface + " info 2>/dev/null | grep -iE 'ssid|type'; "
                + "echo '===DHCP==='; pidof dnsmasq >/dev/null 2>&1 && echo running || ps -A | grep '[d]nsmasq' | head -1; "
                + "echo '===UDP67==='; cat /proc/net/udp /proc/net/udp6 2>/dev/null | grep -i ':0043 '; "
                + "echo '===RULE==='; ip rule 2>/dev/null | grep -E '8998:|9000:'; "
                + "echo '===END==='";
        long iwDeadline = android.os.SystemClock.elapsedRealtime() + (waitForBeacon ? 2400L : 0L);
        String code;
        while (true) {
            StringBuilder out = new StringBuilder();
            exec2(s, probeCmd, out, null);
            code = evaluateTaggedApHealth(out.toString(), expectedSsid);
            if (code == null) {
                return null;
            }
            if (!"IW".equals(code) || !waitForBeacon || android.os.SystemClock.elapsedRealtime() >= iwDeadline) {
                break;
            }
            try { Thread.sleep(250L); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if ("IP".equals(code)) return "未获取到热点 IP";
        if ("HP".equals(code)) {
            String hErr = readLogError(s, "/data/local/tmp/hostapd.log");
            return hErr.isEmpty() ? "hostapd 启动后退出" : ("hostapd启动失败: " + hErr);
        }
        if ("IW".equals(code)) {
            String hErr = readLogError(s, "/data/local/tmp/hostapd.log");
            return hErr.isEmpty() ? "无线接口未进入 AP 广播状态" : ("hostapd未广播: " + hErr);
        }
        if ("DHCP".equals(code)) {
            String dErr = readLogError(s, "/data/local/tmp/dnsmasq.log");
            return dErr.isEmpty() ? "dnsmasq(DHCP) 未运行" : ("dnsmasq失败: " + dErr);
        }
        if ("UDP67".equals(code)) {
            String dErr = readLogError(s, "/data/local/tmp/dnsmasq.log");
            return dErr.isEmpty() ? "DHCP(UDP 67) 端口未监听" : ("DHCP端口未监听: " + dErr);
        }
        return "策略路由规则未生效";
    }

    private static void prepareApInterfaceOnSession(Object s, String iface, Reporter r) {
        String stopWpa = "wlan1".equals(iface) ? ""
                : "stop wpa_supplicant 2>/dev/null; killall -9 wpa_supplicant 2>/dev/null; ";
        // 仅当旧 hostapd/dnsmasq 确实在运行时才杀进程并等 0.3s；冷启动首次加载无需白等 0.7s
        exec(s, stopWpa
                + "if pidof hostapd dnsmasq >/dev/null 2>&1; then "
                + "stop hostapd 2>/dev/null; killall -9 hostapd 2>/dev/null; "
                + "killall dnsmasq 2>/dev/null; sleep 0.2; killall -9 dnsmasq 2>/dev/null; sleep 0.3; "
                + "fi; rm -f /data/local/tmp/dnsmasq.pid; "
                + "for f in /sys/class/rfkill/rfkill*/state; do [ -w \"$f\" ] && echo 1 > \"$f\" 2>/dev/null; done; "
                + "rfkill unblock wifi 2>/dev/null; rfkill unblock all 2>/dev/null; "
                + "if ! iw dev " + iface + " info 2>/dev/null | grep -iq 'type AP'; then "
                + "ip link set " + iface + " down 2>/dev/null; sleep 0.2; "
                + "iw dev " + iface + " set type __ap 2>/dev/null; "
                + "fi; ip link set " + iface + " up 2>/dev/null", r);
    }

    /** 构造 3110/3092 qcacld-3.0 驱动加载命令（显式传 country_code=CN 解锁 5GHz 非 DFS 信道，供 JVM 单测校验）。 */
    static String buildWlanInsmodCommand() {
        return "insmod /vendor/lib/modules/cfg80211.ko 2>/dev/null; "
                + "insmod /vendor/lib/modules/mac80211.ko 2>/dev/null; "
                + "insmod /vendor/lib/modules/wlan.ko country_code=CN 2>&1";
    }

    /** 轮询等待 wlan0/wlan1 出现；wlan0 一就绪立即建 wlan1 type __ap 并拉起，避免 5s gInterfaceChangeWait 关机。 */
    private static Cmd waitForWlanAndEnsureApIface(Object s, Reporter r) {
        Cmd link = new Cmd("", -1, "");
        long deadline = android.os.SystemClock.elapsedRealtime() + 4000L;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            link = exec(s, "ip link 2>/dev/null | grep -iE 'wlan|uap|mlan'", r);
            if (link.ok() && (link.out.contains("wlan1") || link.out.contains("wlan0"))) {
                break;
            }
            try { Thread.sleep(250L); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (link.ok() && !link.out.contains("wlan1") && link.out.contains("wlan0")) {
            exec(s, "iw dev wlan0 interface add wlan1 type __ap 2>/dev/null; ip link set wlan1 up 2>/dev/null", r);
            Cmd w1 = exec(s, "ip link show wlan1 2>/dev/null", r);
            if (w1.ok() && w1.out.contains("wlan1")) {
                return w1;
            }
        }
        return link;
    }

    private static int tryStartHostapdChannels(Object s, String iface, Reporter r) {
        final int[] channels = {149, 36, 44};
        for (int i = 0; i < channels.length; i++) {
            int ch = channels[i];
            if (i > 0) {
                r.log("⚠ 上一信道启动未成，重试 5GHz 非 DFS ch" + ch + "...");
                // 3110/3092 hostapd 每次启动都会向 hwservicemanager 注册 HIDL default，杀进程后留 0.3s 避免注册竞态退出
                exec(s, "killall -9 hostapd 2>/dev/null; sleep 0.3; ip link set " + iface + " up 2>/dev/null", r);
            }
            if (startHostapdWithChannel(s, iface, ch, r)) {
                return ch;
            }
        }
        return -1;
    }

    private static String hardResetWifiDriverAndIface(Object s, Reporter r) {
        if (ApInfoBridge.hasWlanStaAddress()) {
            r.log("⚠ 检测到 wlan0 存在外部 STA 连接，跳过 rmmod wlan.ko 避免影响车机联网");
            return null;
        }
        exec(s, "stop ifaceconfig_wlan 2>/dev/null; stop hostapd 2>/dev/null; "
                + "killall -9 hostapd dnsmasq 2>/dev/null; "
                + "ip link set wlan1 down 2>/dev/null; ip link set wlan0 down 2>/dev/null; "
                + "iw dev wlan1 del 2>/dev/null; "
                + "rmmod wlan 2>/dev/null; sleep 1; "
                + buildWlanInsmodCommand(), r);
        Cmd link = waitForWlanAndEnsureApIface(s, r);
        if (!link.ok() || link.out.isEmpty()) {
            return null;
        }
        if (link.out.contains("wlan1")) return "wlan1";
        if (link.out.contains("wlan0")) return "wlan0";
        if (link.out.contains("uap0")) return "uap0";
        if (link.out.contains("mlan0")) return "mlan0";
        return "wlan0";
    }

    private static boolean startHostapdWithChannel(Object s, String iface, int channel, Reporter r) {
        if (startHostapdOnce(s, iface, channel, true, r)) {
            return true;
        }
        r.log("⚠ ch" + channel + " 802.11n 参数未成，回退兼容 802.11a...");
        exec2(s, "killall -9 hostapd 2>/dev/null; sleep 0.3; ip link set " + iface + " up 2>/dev/null", null, null);
        return startHostapdOnce(s, iface, channel, false, r);
    }

    /** 构造对齐 3110/3092 固件 dnsmasq 2.51 的 DHCP 启动命令（供 JVM 单测校验参数）。 */
    static String buildDnsmasqCommand(String iface, boolean disableDnsPort) {
        String safeIface = sanitizeApIface(iface);
        String dhcpRange = AP_IP.substring(0, AP_IP.lastIndexOf('.')) + ".100,"
                + AP_IP.substring(0, AP_IP.lastIndexOf('.')) + ".200";
        return "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH; "
                + "rm -f /data/local/tmp/dnsmasq.pid; "
                + ": > /data/local/tmp/dnsmasq.leases; chmod 666 /data/local/tmp/dnsmasq.leases; "
                + ": > /data/local/tmp/dnsmasq.log; nohup dnsmasq --no-daemon "
                + (disableDnsPort ? "--port=0 " : "")
                + "--user=root --no-resolv --no-poll --no-hosts "
                + "--dhcp-authoritative --dhcp-option=3 --dhcp-option=6 "
                + "--interface=" + safeIface + " --bind-interfaces "
                + "--dhcp-range=" + dhcpRange + ",255.255.255.0,12h "
                + "--dhcp-leasefile=/data/local/tmp/dnsmasq.leases "
                + "--pid-file=/data/local/tmp/dnsmasq.pid "
                + "</dev/null >/data/local/tmp/dnsmasq.log 2>&1 &";
    }

    /** 构造对齐 3110 固件 /vendor/bin/hw/hostapd 内置模板的 5GHz CarPlay 热点配置（供 JVM 单测校验）。 */
    static String buildHostapdConfig(String iface, String ssid, String pass, int channel, boolean highThroughput) {
        StringBuilder confSb = new StringBuilder();
        confSb.append("interface=").append(sanitizeApIface(iface)).append('\n')
                .append("driver=nl80211\n")
                .append("ssid=").append(ssid).append('\n')
                .append("hw_mode=a\n")
                .append("channel=").append(channel).append('\n');
        if (highThroughput) {
            // 3110/3092/3212 /vendor/bin/hw/hostapd 二进制 hostapd_config_fill() 实证：
            // country_code / ieee80211n / wmm_enabled / vendor_elements 均已编入解析表；
            // interworking / access_network_type / internet 未编入 CONFIG_INTERWORKING，写入会报 unknown configuration item 退出。
            confSb.append("country_code=CN\n")
                    .append("ieee80211n=1\n")
                    .append("wmm_enabled=1\n");
        }
        // Apple CarPlay IE 无论 802.11n 还是 802.11a 兼容回退都保留，避免 iOS 误判为普通断网 Wi-Fi
        confSb.append("vendor_elements=dd0800A0400000020022\n");
        confSb.append("wpa=2\n")
                .append("wpa_key_mgmt=WPA-PSK\n")
                .append("rsn_pairwise=CCMP\n")
                .append("wpa_passphrase=").append(pass).append('\n')
                .append("auth_algs=1\n")
                .append("ignore_broadcast_ssid=0\n")
                .append("beacon_int=100\n");
        return confSb.toString();
    }

    private static boolean startHostapdOnce(
            Object s, String iface, int channel, boolean highThroughput, Reporter r) {
        String conf = buildHostapdConfig(iface, currentSsid, currentPass, channel, highThroughput);
        String confPath = "/data/local/tmp/hostapd_carup.conf";
        StringBuilder sc = new StringBuilder("printf '");
        for (int i = 0; i < conf.length(); i++) {
            char c = conf.charAt(i);
            if (c == '\n') sc.append("\\n");
            else if (c == '\'') sc.append("'\\''");
            else if (c == '%') sc.append("%%");
            else if (c == '\\') sc.append("\\\\");
            else sc.append(c);
        }
        sc.append("' > ").append(confPath).append("; chmod 644 ").append(confPath);
        // 静默写入 hostapd 配置（644 权限对齐实测版，严禁明文密码进 logcat）
        int confRc = exec2(s, sc.toString(), null, null);
        r.log((confRc == 0 ? "✓ hostapd 配置已写入（ch" : "⚠ hostapd 配置写入异常 exit=" + confRc + " ch")
                + channel + (highThroughput ? " 802.11n" : " 802.11a") + "）");

        exec2(s, "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH; "
                + "HP=$(command -v /vendor/bin/hw/hostapd || command -v /vendor/bin/hostapd "
                + "|| command -v /system/bin/hostapd || command -v hostapd); "
                + ": > /data/local/tmp/hostapd.log; nohup \"$HP\" " + confPath
                + " </dev/null >/data/local/tmp/hostapd.log 2>&1 &", null, null);
        // 用 200ms 快速轮询替代 1200ms+600ms 固定死等，同时核查 hostapd 存活 + iw 真实 AP 广播
        try { Thread.sleep(250L); } catch (InterruptedException ignored) { }
        long deadline = android.os.SystemClock.elapsedRealtime() + 4250L;
        String safeIface = sanitizeApIface(iface);
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            StringBuilder checkOut = new StringBuilder();
            exec2(s, "(pidof hostapd >/dev/null 2>&1 || ps -A | grep -q '[h]ostapd') && "
                    + "echo HP_OK && iw dev " + safeIface + " info 2>/dev/null | grep -iE 'ssid|type'", checkOut, null);
            String outStr = checkOut.toString();
            if (outStr.contains("HP_OK") && isIwApInfoHealthy(outStr, currentSsid)) {
                return true;
            }
            if (!outStr.contains("HP_OK")
                    && android.os.SystemClock.elapsedRealtime() > deadline - 3300L) {
                // 启动超过 ~1s 仍无 hostapd 进程，说明已快速退出，无需再傻等到 4.5s
                break;
            }
            try { Thread.sleep(200L); } catch (InterruptedException ignored) { break; }
        }
        String rawLog = readRawLog(s, "/data/local/tmp/hostapd.log");
        if (!rawLog.isEmpty()) {
            r.log("hostapd.log:\n" + rawLog);
            String errLine = pickErrorLine(rawLog);
            if (!errLine.isEmpty()) {
                lastHostapdErr = errLine;
            }
        }
        return false;
    }

    private static String readRawLog(Object s, String path) {
        StringBuilder hlog = new StringBuilder();
        exec2(s, "head -25 " + path + " 2>/dev/null || cat " + path + " | head -25", hlog, null);
        String raw = hlog.toString();
        if (currentPass != null && !currentPass.isEmpty()) {
            raw = raw.replace(currentPass, "***");
        }
        return raw.trim();
    }

    private static String readLogError(Object s, String path) {
        String raw = readRawLog(s, path);
        return raw.isEmpty() ? "" : pickErrorLine(raw);
    }

    private static String pickErrorLine(String rawLog) {
        String fallback = "";
        for (String ln : rawLog.split("\\r?\\n")) {
            String t = ln.trim();
            if (t.isEmpty() || t.contains("wpa_passphrase")) continue;
            if (t.startsWith("Configuration file:") || t.startsWith("Using interface")
                    || t.startsWith("Random:") || t.startsWith("Line ")) {
                continue;
            }
            String low = t.toLowerCase(java.util.Locale.US);
            if (low.contains("fail") || low.contains("error") || low.contains("unable")
                    || low.contains("invalid") || low.contains("not allowed")
                    || low.contains("could not") || low.contains("denied")
                    || low.contains("no such") || low.contains("busy")) {
                return t.length() > 60 ? t.substring(0, 60) : t;
            }
            fallback = t;
        }
        return fallback.length() > 60 ? fallback.substring(0, 60) : fallback;
    }

    /** 一键入口：连接 + 拉起 + 断开。回调在调用线程。 */
    public static boolean runOnce(List<String> extraPasswords, final Reporter reporter) {
        return runOnce(extraPasswords, null, reporter);
    }

    /** 一键入口（带 Context 用于动态凭据获取）。 */
    public static boolean runOnce(List<String> extraPasswords, android.content.Context ctx,
                                   final Reporter reporter) {
        final Reporter r = reporter == null ? new Reporter() {
            @Override
            public void log(String line) {
                Log.i(TAG, line);
            }
        } : reporter;
        if (!LAUNCHING.compareAndSet(false, true)) {
            r.log("⚠ 热点拉起正在进行中，等待当前流程完成...");
            long waitDeadline = android.os.SystemClock.elapsedRealtime() + 25000L;
            while (LAUNCHING.get() && android.os.SystemClock.elapsedRealtime() < waitDeadline) {
                try { Thread.sleep(250L); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (ApInfoBridge.isLocalApUp()) {
                r.log("✓ 进行中的热点拉起已就绪");
                return true;
            }
            if (!LAUNCHING.compareAndSet(false, true)) {
                if (lastError == null || lastError.isEmpty()) {
                    lastError = "热点拉起超时";
                }
                return false;
            }
        }
        lastError = "";
        try {
            Object s = connect(extraPasswords, r);
            if (s == null) {
                if (lastError == null || lastError.isEmpty()) {
                    lastError = "无法登录车机本地 SSH(dropbear)";
                }
                r.log("✗ 无法登录 Guest dropbear（127.0.0.1:22）");
                return false;
            }
            try {
                return launch(s, ctx, r);
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName()
                        + (t.getMessage() != null && !t.getMessage().trim().isEmpty()
                                ? ": " + t.getMessage().trim() : "");
                r.log("✗ launch 异常: " + lastError);
                return false;
            } finally {
                try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
            }
        } finally {
            LAUNCHING.set(false);
        }
    }

    /** 异步关闭本机自建 AP（关闭「车机热点自启」开关或熄火时清理 hostapd / dnsmasq、mDNS 组播与 192.168.77.1）。 */
    public static void stopLocalApAsync() {
        final long stopEpoch = AP_EPOCH.get();
        DirectedBonjour.stop();
        lastVerifiedHealthyAt = 0L;
        if (!ApInfoBridge.isLocalApUp()) {
            return;
        }
        new Thread(() -> {
            if (AP_EPOCH.get() != stopEpoch || !ApInfoBridge.isLocalApUp()) {
                return;
            }
            if (!isLocalPortOpen(22, 200) && !new java.io.File("/system/xbin/dropbear").exists()) {
                return;
            }
            if (!LAUNCHING.compareAndSet(false, true)) {
                return;
            }
            Object s = null;
            try {
                if (AP_EPOCH.get() != stopEpoch) {
                    return;
                }
                final Reporter r = line -> Log.i(TAG, line);
                s = connect(null, r);
                if (s != null && AP_EPOCH.get() == stopEpoch) {
                    cleanupLocalApRoutingOnSession(s, null);
                    exec2(s, "killall dnsmasq 2>/dev/null; killall -9 hostapd 2>/dev/null; "
                            + "ip addr del " + AP_IP + "/24 dev wlan1 2>/dev/null; "
                            + "ip addr del " + AP_IP + "/24 dev wlan0 2>/dev/null", null, null);
                    r.log("✓ 已停止本地自建热点并清理接口地址");
                }
            } catch (Throwable t) {
                Log.w(TAG, "stopLocalApAsync: " + t.getClass().getSimpleName());
            } finally {
                if (s != null) {
                    try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
                }
                LAUNCHING.set(false);
            }
        }, "CarUp-ApStop").start();
    }

    private static void grantVpnAppOpsOnSession(Object sshSession, android.content.Context ctx, Reporter r) {
        if (sshSession == null) {
            return;
        }
        String pkg = "com.carup.car";
        try {
            if (ctx != null && ctx.getPackageName() != null) {
                String p = ctx.getPackageName().trim();
                if (p.matches("[a-zA-Z0-9._]+")) {
                    pkg = p;
                }
            }
        } catch (Throwable ignored) {
        }
        StringBuilder out = new StringBuilder();
        String env = "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH ANDROID_ROOT=/system ANDROID_DATA=/data; ";
        exec2(sshSession,
                env
                        + "/system/bin/cmd appops set --user 0 " + pkg + " ACTIVATE_VPN allow 2>&1; "
                        + "/system/bin/cmd appops set " + pkg + " ACTIVATE_VPN allow 2>&1; "
                        + "/system/bin/cmd appops set --user 0 " + pkg + " 47 allow 2>&1; "
                        + "/system/bin/appops set " + pkg + " ACTIVATE_VPN allow 2>&1",
                out, null);
        String outStr = out.toString().trim();
        if (!outStr.isEmpty()) {
            Log.i(TAG, "grantVpnAppOps output: " + outStr);
            if (r != null) {
                r.log("appops output: " + outStr);
            }
        }
        if (r != null) {
            r.log("✓ 已授予 " + pkg + " ACTIVATE_VPN allow");
        }
        enableAutoStartAccessibilityOnSession(sshSession, ctx, r);
    }

    /** 构造安全追加启用 AutoStartAccessibilityService 的命令（保留系统既有无障碍服务不覆盖，供单测校验）。 */
    static String buildEnableAccessibilityCommand(String pkg) {
        String safePkg = (pkg != null && pkg.trim().matches("[a-zA-Z0-9._]+"))
                ? pkg.trim() : "com.carup.car";
        String svc = safePkg + "/com.carup.car.panel.AutoStartAccessibilityService";
        return "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH ANDROID_ROOT=/system ANDROID_DATA=/data; "
                + "SVC='" + svc + "'; "
                + "CUR=$(settings get secure enabled_accessibility_services 2>/dev/null); "
                + "case \"$CUR\" in "
                + "*\"$SVC\"*) ;; "
                + "\"\"|null) settings put secure enabled_accessibility_services \"$SVC\" 2>/dev/null ;; "
                + "*) settings put secure enabled_accessibility_services \"$CUR:$SVC\" 2>/dev/null ;; "
                + "esac; "
                + "settings put secure accessibility_enabled 1 2>/dev/null";
    }

    private static void enableAutoStartAccessibilityOnSession(Object sshSession, android.content.Context ctx, Reporter r) {
        if (sshSession == null || sA11yEnabledAttempted) {
            return;
        }
        if (ctx != null && !com.carup.car.keepalive.KeepAliveBoot.isAutoStartAllowed(ctx)) {
            return;
        }
        sA11yEnabledAttempted = true;
        String pkg = (ctx != null && ctx.getPackageName() != null) ? ctx.getPackageName().trim() : "com.carup.car";
        exec2(sshSession, buildEnableAccessibilityCommand(pkg), null, null);
        if (r != null) {
            r.log("✓ 已追加启用开机恢复无障碍服务（保留既有服务不覆盖）");
        }
    }

    private static String shellSingleQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /** 构造 HS5 底层 root 静默覆盖安装命令（nohup 脱离进程，避免 pm install 杀进程时中断，装完自动重启红旗车联）。 */
    static String buildRootOtaInstallCommand(String pkg, String stagePath) {
        String safePkg = (pkg != null && pkg.trim().matches("[a-zA-Z0-9._]+"))
                ? pkg.trim() : "com.carup.car";
        String safeStage = (stagePath != null && stagePath.trim().matches("/[a-zA-Z0-9._/-]+\\.apk"))
                ? stagePath.trim() : "/data/local/tmp/carup_ota_update.apk";
        String inner = "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH ANDROID_ROOT=/system ANDROID_DATA=/data; "
                + "sleep 1; "
                + "pm install -r -d " + safeStage + " > /data/local/tmp/carup_ota_install.log 2>&1; "
                + "rc=$?; "
                + "if [ \"$rc\" -ne 0 ]; then pm install -r " + safeStage + " >> /data/local/tmp/carup_ota_install.log 2>&1; rc=$?; fi; "
                + "if [ \"$rc\" -eq 0 ]; then rm -f " + safeStage + "; "
                + "am start -n " + safePkg + "/com.shilapi.xcertplay.CarPlayHostActivity >> /data/local/tmp/carup_ota_install.log 2>&1; fi";
        return "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH ANDROID_ROOT=/system ANDROID_DATA=/data; "
                + "nohup /system/bin/sh -c " + shellSingleQuote(inner) + " </dev/null >/dev/null 2>&1 &";
    }

    /**
     * 红旗 HS5（3110/3092/3090）绕过系统残缺安装包管理器，通过本机 dropbear root 静默覆盖安装已通过 SHA-256 校验的 APK，
     * 并在安装完成后自动拉起红旗车联主界面。
     */
    public static boolean installApkViaDropbearRoot(final android.content.Context ctx, final java.io.File apkFile) {
        if (ctx == null || apkFile == null || !apkFile.isFile() || apkFile.length() <= 0L) {
            return false;
        }
        if (!isLocalPortOpen(22, 200) && !new java.io.File("/system/xbin/dropbear").exists()) {
            return false;
        }
        final String srcPath = apkFile.getAbsolutePath();
        final long expectedBytes = apkFile.length();
        final String stagePath = "/data/local/tmp/carup_ota_update.apk";
        Object s = null;
        try {
            final Reporter r = line -> Log.i(TAG, line);
            s = connect(null, r);
            if (s == null) {
                return false;
            }
            Cmd cp = exec(s, "cp -f " + shellSingleQuote(srcPath) + " " + stagePath
                    + " && chmod 644 " + stagePath
                    + " && wc -c < " + stagePath, r);
            long stagedBytes = -1L;
            try {
                stagedBytes = Long.parseLong(cp.out.trim().split("\\s+")[0]);
            } catch (Throwable ignored) {
            }
            if (!cp.ok() || stagedBytes != expectedBytes) {
                r.log("✗ OTA APK 复制到 /data/local/tmp 校验失败（expected=" + expectedBytes + ", got=" + stagedBytes + "）");
                exec2(s, "rm -f " + stagePath, null, null);
                return false;
            }
            String pkg = ctx.getPackageName() != null ? ctx.getPackageName().trim() : "com.carup.car";
            int rc = exec2(s, buildRootOtaInstallCommand(pkg, stagePath), null, r);
            if (rc == 0) {
                r.log("✓ 已触发 HS5 底层静默安装（pm install -r），完成后将自动重启红旗车联");
                return true;
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "installApkViaDropbearRoot failed: " + t.getClass().getSimpleName());
            return false;
        } finally {
            if (s != null) {
                try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
            }
        }
    }

    /** 释放红旗原厂 AppleServiceNative 对 USB iAP2 设备的占用，便于有线 USB 模式重枚举识别 iPhone（绝不碰 adbd 或系统分区）。 */
    public static void releaseHs5OemUsbAsync(final Runnable onDone) {
        releaseHs5OemUsbAsync(null, onDone);
    }

    public static void releaseHs5OemUsbAsync(final android.content.Context ctx, final Runnable onDone) {
        Thread t = new Thread(() -> {
            Object s = null;
            try {
                if (!isLocalPortOpen(22, 200) && !new java.io.File("/system/xbin/dropbear").exists()) {
                    return;
                }
                if (!LAUNCHING.compareAndSet(false, true)) {
                    return;
                }
                try {
                    final Reporter r = line -> Log.i(TAG, line);
                    s = connect(null, r);
                    if (s != null) {
                        exec2(s, "stop AppleService 2>/dev/null; killall AppleServiceNative 2>/dev/null", null, null);
                        grantVpnAppOpsOnSession(s, ctx, r);
                        r.log("✓ 已尝试释放原厂 AppleServiceNative USB 占用");
                    }
                } finally {
                    if (s != null) {
                        try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
                    }
                    LAUNCHING.set(false);
                }
                if (s != null) {
                    try { Thread.sleep(1200L); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            } catch (Throwable ex) {
                Log.w(TAG, "releaseHs5OemUsbAsync: " + ex.getClass().getSimpleName());
            } finally {
                if (onDone != null) {
                    try { onDone.run(); } catch (Throwable ignored) { }
                }
            }
        }, "CarUp-Hs5UsbRelease");
        t.setDaemon(true);
        t.start();
    }

    /** HS5 缺省 VpnDialogs.apk 时，通过本地 dropbear root SSH 同步授予 ACTIVATE_VPN allow。 */
    public static boolean grantHs5VpnConsentSync(final android.content.Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            if (android.net.VpnService.prepare(ctx) == null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        if (!isLocalPortOpen(22, 200) && !new java.io.File("/system/xbin/dropbear").exists()) {
            return false;
        }
        Object s = null;
        boolean acquired = false;
        boolean prepared = false;
        try {
            long waitEnd = android.os.SystemClock.elapsedRealtime() + 8000L;
            while (!(acquired = LAUNCHING.compareAndSet(false, true))
                    && android.os.SystemClock.elapsedRealtime() < waitEnd) {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (!acquired) {
                try {
                    return android.net.VpnService.prepare(ctx) == null;
                } catch (Throwable ignored) {
                    return false;
                }
            }
            final Reporter r = line -> Log.i(TAG, line);
            s = connect(null, r);
            if (s != null) {
                grantVpnAppOpsOnSession(s, ctx, r);
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                try {
                    prepared = android.net.VpnService.prepare(ctx) == null;
                } catch (Throwable ignored) {
                }
                if (!prepared) {
                    grantVpnAppOpsOnSession(s, ctx, r);
                    try {
                        Thread.sleep(150L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    try {
                        prepared = android.net.VpnService.prepare(ctx) == null;
                    } catch (Throwable ignored) {
                    }
                }
                r.log("✓ HS5 VPN 自动授权后 prepare==null: " + prepared);
            }
            return prepared;
        } catch (Throwable ex) {
            Log.w(TAG, "grantHs5VpnConsentSync: " + ex.getClass().getSimpleName());
            return false;
        } finally {
            if (s != null) {
                try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
            }
            if (acquired) {
                LAUNCHING.set(false);
            }
        }
    }

    /** HS5 缺省 VpnDialogs.apk 时，通过本地 dropbear root SSH 自动授予 ACTIVATE_VPN allow。 */
    public static void grantHs5VpnConsentAsync(final android.content.Context ctx, final Runnable onDone) {
        if (ctx == null) {
            if (onDone != null) {
                try { onDone.run(); } catch (Throwable ignored) { }
            }
            return;
        }
        try {
            if (android.net.VpnService.prepare(ctx) == null) {
                if (onDone != null) {
                    try { onDone.run(); } catch (Throwable ignored) { }
                }
                return;
            }
        } catch (Throwable ignored) {
        }
        Thread t = new Thread(() -> {
            try {
                grantHs5VpnConsentSync(ctx);
            } finally {
                if (onDone != null) {
                    try { onDone.run(); } catch (Throwable ignored) { }
                }
            }
        }, "CarUp-Hs5VpnGrant");
        t.setDaemon(true);
        t.start();
    }

    private static String sanitizeApIface(String iface) {
        if (iface == null || iface.trim().isEmpty() || !iface.trim().matches("[a-zA-Z0-9._-]+")) {
            return "wlan1";
        }
        return iface.trim();
    }

    /**
     * 配置 Android 9 netd 策略路由（table 77 严格隔离 oif <iface> 广播 + table 97 / main 热点网段与 mDNS）与防火墙放行：
     * - 255.255.255.255/32 只写进专用 table 77 且仅由 `oif <iface> lookup 77 pref 8998` 命中，
     *   绝不写入全局 main/table 97 或全局 ip rule，避免影响车机 eth0/eth1(T-BOX/SOME-IP/AVB) 正常通信。
     */
    /** AP 已就绪后在后台异步补齐 VPN appops 与开机恢复无障碍权限，不阻塞 CarPlay 建链首帧。 */
    private static void schedulePostReadyPermissionsAsync(final android.content.Context ctx) {
        if (ctx == null) {
            return;
        }
        final android.content.Context app = ctx.getApplicationContext();
        try {
            if (sA11yEnabledAttempted && android.net.VpnService.prepare(app) == null) {
                return;
            }
        } catch (Throwable ignored) {
        }
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(200L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
            Object s = null;
            try {
                final Reporter r = line -> Log.i(TAG, line);
                s = connect(null, r);
                if (s != null) {
                    grantVpnAppOpsOnSession(s, app, r);
                }
            } catch (Throwable ignored) {
            } finally {
                if (s != null) {
                    try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
                }
            }
        }, "CarUp-PostApPerms");
        t.setDaemon(true);
        t.start();
    }

    private static void configureLocalApRoutingOnSession(Object s, String iface, Reporter r) {
        if (s == null) {
            return;
        }
        String safeIface = sanitizeApIface(iface);
        String subnet = AP_IP.substring(0, AP_IP.lastIndexOf('.')) + ".0/24";
        String env = "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH; ";
        // 合并为单条复合 SSH 命令（原 4 次串行 SSH → 1 次），省 ~300–500ms 且零额外诊断开销
        exec(s, env
                + "ip route replace " + subnet + " dev " + safeIface + " proto static scope link table 77 2>/dev/null; "
                + "ip route replace 224.0.0.251/32 dev " + safeIface + " proto static scope link table 77 2>/dev/null; "
                + "ip route replace 255.255.255.255/32 dev " + safeIface + " proto static scope link table 77 2>/dev/null; "
                + "ip route replace " + subnet + " dev " + safeIface + " proto static scope link 2>/dev/null; "
                + "ip route replace 224.0.0.251/32 dev " + safeIface + " proto static scope link 2>/dev/null; "
                + "ip route del 255.255.255.255/32 2>/dev/null; "
                + "ip -6 route replace fe80::/64 dev " + safeIface + " proto static metric 1024 2>/dev/null; "
                + "ip -6 route replace ff02::fb/128 dev " + safeIface + " proto static metric 1024 2>/dev/null; "
                + "ip route replace " + subnet + " dev " + safeIface + " proto static scope link table 97 2>/dev/null; "
                + "ip route replace 224.0.0.251/32 dev " + safeIface + " proto static scope link table 97 2>/dev/null; "
                + "ip route del 255.255.255.255/32 table 97 2>/dev/null; "
                + "ip -6 route replace fe80::/64 dev " + safeIface + " proto static metric 1024 table 97 2>/dev/null; "
                + "ip -6 route replace ff02::fb/128 dev " + safeIface + " proto static metric 1024 table 97 2>/dev/null; "
                + "ip rule del oif " + safeIface + " lookup 77 2>/dev/null; "
                + "ip rule add oif " + safeIface + " lookup 77 pref 8998 2>/dev/null; "
                + "ip rule del oif " + safeIface + " lookup main 2>/dev/null; "
                + "ip rule del to 255.255.255.255/32 lookup main 2>/dev/null; "
                + "ip rule del to " + subnet + " lookup main 2>/dev/null; "
                + "ip rule add to " + subnet + " lookup main pref 9000 2>/dev/null; "
                + "ip rule del from " + AP_IP + "/32 lookup main 2>/dev/null; "
                + "ip rule add from " + AP_IP + "/32 lookup main pref 9001 2>/dev/null; "
                + "ip rule del to 224.0.0.251/32 lookup main 2>/dev/null; "
                + "ip rule add to 224.0.0.251/32 lookup main pref 9002 2>/dev/null; "
                + "ip -6 rule del oif " + safeIface + " lookup main 2>/dev/null; "
                + "ip -6 rule add oif " + safeIface + " lookup main pref 9000 2>/dev/null; "
                + "ip -6 rule del to ff02::fb/128 lookup main 2>/dev/null; "
                + "ip -6 rule add to ff02::fb/128 lookup main pref 9001 2>/dev/null; "
                + "echo 0 > /proc/sys/net/ipv4/conf/all/rp_filter 2>/dev/null; "
                + "echo 0 > /proc/sys/net/ipv4/conf/" + safeIface + "/rp_filter 2>/dev/null; "
                + "iptables -w -C INPUT -i " + safeIface + " -j ACCEPT 2>/dev/null || iptables -w -I INPUT 1 -i " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "iptables -w -C OUTPUT -o " + safeIface + " -j ACCEPT 2>/dev/null || iptables -w -I OUTPUT 1 -o " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "ip6tables -w -C INPUT -i " + safeIface + " -j ACCEPT 2>/dev/null || ip6tables -w -I INPUT 1 -i " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "ip6tables -w -C OUTPUT -o " + safeIface + " -j ACCEPT 2>/dev/null || ip6tables -w -I OUTPUT 1 -o " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "iw dev " + safeIface + " set power_save off 2>/dev/null; "
                + "chmod 666 /data/local/tmp/dnsmasq.leases 2>/dev/null", r);
        sRoutingApplied = true;
    }

    private static void cleanupLocalApRoutingOnSession(Object s, String iface) {
        sRoutingApplied = false;
        if (s == null) {
            return;
        }
        String subnet = AP_IP.substring(0, AP_IP.lastIndexOf('.')) + ".0/24";
        String env = "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH; ";
        StringBuilder cmd = new StringBuilder(env);
        cmd.append("ip rule del to ").append(subnet).append(" lookup main 2>/dev/null; ")
                .append("ip rule del from ").append(AP_IP).append("/32 lookup main 2>/dev/null; ")
                .append("ip rule del to 224.0.0.251/32 lookup main 2>/dev/null; ")
                .append("ip rule del to 255.255.255.255/32 lookup main 2>/dev/null; ")
                .append("ip -6 rule del to ff02::fb/128 lookup main 2>/dev/null; ")
                .append("ip route flush table 77 2>/dev/null; ")
                .append("ip route del 224.0.0.251/32 2>/dev/null; ")
                .append("ip route del 255.255.255.255/32 2>/dev/null; ")
                .append("ip route del ").append(subnet).append(" table 97 2>/dev/null; ")
                .append("ip route del 224.0.0.251/32 table 97 2>/dev/null; ")
                .append("ip route del 255.255.255.255/32 table 97 2>/dev/null; ");
        String[] ifaces = (iface != null && !iface.trim().isEmpty())
                ? new String[]{sanitizeApIface(iface)}
                : new String[]{"wlan1", "wlan0"};
        for (String ifn : ifaces) {
            cmd.append("ip rule del oif ").append(ifn).append(" lookup 77 2>/dev/null; ")
                    .append("ip rule del oif ").append(ifn).append(" lookup main 2>/dev/null; ")
                    .append("ip -6 rule del oif ").append(ifn).append(" lookup main 2>/dev/null; ")
                    .append("ip -6 route del ff02::fb/128 dev ").append(ifn).append(" 2>/dev/null; ")
                    .append("ip -6 route del fe80::/64 dev ").append(ifn).append(" table 97 2>/dev/null; ")
                    .append("ip -6 route del ff02::fb/128 dev ").append(ifn).append(" table 97 2>/dev/null; ")
                    .append("iptables -w -D INPUT -i ").append(ifn).append(" -j ACCEPT 2>/dev/null; ")
                    .append("iptables -w -D OUTPUT -o ").append(ifn).append(" -j ACCEPT 2>/dev/null; ")
                    .append("ip6tables -w -D INPUT -i ").append(ifn).append(" -j ACCEPT 2>/dev/null; ")
                    .append("ip6tables -w -D OUTPUT -o ").append(ifn).append(" -j ACCEPT 2>/dev/null; ");
        }
        exec2(s, cmd.toString(), null, null);
    }

    /**
     * 复用既有 192.168.77.1 前的同步 5 项全检：
     * 绝不把只剩孤儿 IP 或 dnsmasq/hostapd 假死的残缺 AP 当成正常 AP；
     * 发现残缺时立即清理 192.168.77.1 并返回 false，交给上层做完整重拉。
     */
    public static boolean verifyExistingApHealthySync(final android.content.Context ctx) {
        if (!ApInfoBridge.isLocalApUp()) {
            return false;
        }
        boolean needVpn = false;
        if (ctx != null) {
            try {
                needVpn = com.carup.car.hs5.Hs5DevicePolicy.isHs5ExclusiveApDevice(ctx)
                        && android.net.VpnService.prepare(ctx) != null;
            } catch (Throwable ignored) {
            }
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (sRoutingApplied && !needVpn && lastVerifiedHealthyAt != 0L
                && (now - lastVerifiedHealthyAt) < VERIFY_HEALTHY_CACHE_MS
                && isRunningApSsidMatched(ctx)) {
            return true;
        }
        if (!isLocalPortOpen(22, 200) && !new java.io.File("/system/xbin/dropbear").exists()) {
            return false;
        }
        String preIface = null;
        try {
            preIface = com.carup.car.hs5.Hs5DevicePolicy.apIfaceName();
        } catch (Throwable ignored) {
        }
        final String targetIface = sanitizeApIface(preIface);
        if (!LAUNCHING.compareAndSet(false, true)) {
            return false;
        }
        Object s = null;
        try {
            final Reporter r = line -> Log.i(TAG, line);
            s = connect(null, r);
            if (s == null) {
                return false;
            }
            String targetSsid = null;
            String targetPass = null;
            if (ctx != null) {
                NativeSoftApLauncher.ensureUniqueIdentity(ctx);
                targetSsid = NativeSoftApLauncher.ssid(ctx);
                targetPass = NativeSoftApLauncher.pass(ctx);
            }
            StringBuilder confOut = new StringBuilder();
            exec2(s, "grep -E '^(ssid|wpa_passphrase)=' /data/local/tmp/hostapd_carup.conf 2>/dev/null", confOut, null);
            String confSsid = null;
            String confPass = null;
            for (String ln : confOut.toString().split("\\r?\\n")) {
                if (ln.startsWith("ssid=")) {
                    confSsid = ln.substring(5).trim();
                } else if (ln.startsWith("wpa_passphrase=")) {
                    confPass = ln.substring(15);
                    if (confPass.endsWith("\r")) {
                        confPass = confPass.substring(0, confPass.length() - 1);
                    }
                }
            }
            if (!isHostapdConfMatched(confSsid, confPass, targetSsid, targetPass)) {
                r.log("⚠ 复用核检发现 hostapd 凭据失配，彻底清理残缺 AP 并重拉");
                teardownCrippledApOnSession(s, targetIface);
                return false;
            }
            // 先执行单条 5 项全检；仅当策略路由缺失时才补下路由，避免每次热启动多跑 4 条冗余路由命令
            String failReason = verifyApLiveAndCompleteOnSession(s, targetIface, targetSsid, false, r);
            if ("策略路由规则未生效".equals(failReason)) {
                configureLocalApRoutingOnSession(s, targetIface, r);
                failReason = verifyApLiveAndCompleteOnSession(s, targetIface, targetSsid, false, r);
            } else if (failReason == null) {
                sRoutingApplied = true;
            }
            if (failReason != null && (failReason.contains("dnsmasq") || failReason.contains("DHCP"))) {
                r.log("⚠ 复用核检发现仅 DHCP 异常（" + failReason + "），尝试原地恢复 dnsmasq 并复核...");
                exec2(s, "killall -9 dnsmasq 2>/dev/null; rm -f /data/local/tmp/dnsmasq.pid", null, null);
                exec2(s, buildDnsmasqCommand(targetIface, true), null, null);
                pollDnsmasqReadyOnSession(s, 1500L);
                failReason = verifyApLiveAndCompleteOnSession(s, targetIface, targetSsid, false, r);
                if (failReason != null && (failReason.contains("dnsmasq") || failReason.contains("DHCP"))) {
                    exec2(s, "killall -9 dnsmasq 2>/dev/null; rm -f /data/local/tmp/dnsmasq.pid", null, null);
                    exec2(s, buildDnsmasqCommand(targetIface, false), null, null);
                    pollDnsmasqReadyOnSession(s, 1500L);
                    failReason = verifyApLiveAndCompleteOnSession(s, targetIface, targetSsid, false, r);
                }
            }
            if (failReason != null) {
                r.log("⚠ 复用核检未通过（" + failReason + "），彻底清理残缺 AP 并触发完整重拉");
                teardownCrippledApOnSession(s, targetIface);
                return false;
            }
            lastVerifiedHealthyAt = android.os.SystemClock.elapsedRealtime();
            if (needVpn || !sA11yEnabledAttempted) {
                schedulePostReadyPermissionsAsync(ctx);
            }
            r.log("✓ 既有 AP 5 项全检通过（IP/hostapd/AP广播/DHCP67/策略路由全部正常）");
            return true;
        } catch (Throwable ex) {
            Log.w(TAG, "verifyExistingApHealthySync: " + ex.getClass().getSimpleName());
            return false;
        } finally {
            if (s != null) {
                try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
            }
            LAUNCHING.set(false);
        }
    }

    /** 兼容旧调用入口：在后台执行与 verifyExistingApHealthySync 一致的 5 项核检，发现残缺则触发重拉。 */
    public static void ensureLocalApRoutingAndVpnAsync(final android.content.Context ctx) {
        if (!ApInfoBridge.isLocalApUp()) {
            return;
        }
        Thread t = new Thread(() -> {
            if (!verifyExistingApHealthySync(ctx) && ctx != null) {
                Hs5LocalApCoordinator.forceRetryLocalAp(ctx);
            }
        }, "CarUp-ApRouteFix");
        t.setDaemon(true);
        t.start();
    }

    private GuestSoftApLauncher() {
    }
}
