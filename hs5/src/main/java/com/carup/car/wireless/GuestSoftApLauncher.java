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
    private static final java.util.concurrent.atomic.AtomicBoolean LAUNCHING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final int MAX_CMD_OUT_BYTES = 256 * 1024;

    public static String getApSsid() { return currentSsid; }
    public static String getApPass() { return currentPass; }
    public static int getActiveChannel() { return activeChannel; }
    public static String getLastError() { return lastError; }
    public static boolean isLaunching() { return LAUNCHING.get(); }

    /** 检查当前 hostapd_carup.conf 中的 SSID 是否与本机唯一目标一致（旧版热点升级热切换用）。 */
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
            while ((line = br.readLine()) != null) {
                if (line.startsWith("ssid=")) {
                    confSsid = line.substring(5).trim();
                    break;
                }
            }
            if (confSsid == null || confSsid.isEmpty()) {
                return true;
            }
            if (NativeSoftApLauncher.isLegacySsid(confSsid)) {
                return false;
            }
            String target = NativeSoftApLauncher.ssid(ctx);
            return target == null || target.trim().isEmpty() || target.trim().equals(confSsid);
        } catch (Throwable ignored) {
            return true;
        } finally {
            if (br != null) {
                try { br.close(); } catch (Throwable ignored) { }
            }
        }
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

    /** 建立到 127.0.0.1:22 的 root 会话，依次尝试密码候选。返回 null=全部失败。 */
    public static Object connect(List<String> passwordCandidates, Reporter r) {
        // 2026-11-29: 关键第一步——通过系统属性触发 init 启动 dropbear（init.system.common.rc 为 oneshot service）。
        // 先 0 再 1 翻转，防止属性已停留在 "1" 时不再触发 on property:init.svc.vendor.dropbear=1。
        boolean preOpen = isLocalPortOpen(22, 300);
        if (!preOpen) {
            boolean ready = false;
            boolean triggered = false;
            for (int attempt = 0; attempt < 2 && !ready; attempt++) {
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
                    r.log("↻ 22 端口暂未就绪，再次翻转 init.svc.vendor.dropbear 0->1...");
                }
                ready = waitForLocalPort(22, attempt == 0 ? 4000L : 3000L);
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
        for (int idx = 0; idx < cands.size(); idx++) {
            String pw = cands.get(idx);
            boolean[] modes = "123456".equals(pw) ? new boolean[]{false, true} : new boolean[]{false};
            for (boolean enableAuthNone : modes) {
                StringBuilder authTrace = new StringBuilder();
                try {
                    Object s = tryConnectOnce("root", pw, enableAuthNone, authTrace, serverVerHolder, r);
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
        // Step -1: 动态获取凭据
        if (ctx != null) {
            resolveCredentials(ctx, r);
        }
        // Step 0: 检查驱动和接口（驱动加载后 ifaceconfig_wlan 创建 wlan1 存在异步窗口，轮询最多 5s）
        Cmd link = exec(s, "ip link show wlan1 2>/dev/null", r);
        if (!link.ok() || !link.out.contains("wlan1")) {
            r.log("加载 Wi-Fi 驱动...");
            exec(s, "insmod /vendor/lib/modules/cfg80211.ko 2>/dev/null; "
                    + "insmod /vendor/lib/modules/mac80211.ko 2>/dev/null; "
                    + "insmod /vendor/lib/modules/wlan.ko 2>&1", r);
            long ifDeadline = android.os.SystemClock.elapsedRealtime() + 5000L;
            while (android.os.SystemClock.elapsedRealtime() < ifDeadline) {
                link = exec(s, "ip link 2>/dev/null | grep -iE 'wlan|uap|mlan'", r);
                if (link.ok() && link.out.contains("wlan1")) {
                    break;
                }
                try { Thread.sleep(500L); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (!link.ok() || link.out.isEmpty()) {
                r.log("⚠ 首次 insmod 未出网卡，按原厂 load_modules.sh 重载 wlan.ko...");
                exec(s, "ip link set wlan1 down 2>/dev/null; ip link set wlan0 down 2>/dev/null; "
                        + "insmod /vendor/lib/modules/cfg80211.ko 2>/dev/null; "
                        + "insmod /vendor/lib/modules/mac80211.ko 2>/dev/null; "
                        + "rmmod wlan 2>/dev/null; sleep 1; insmod /vendor/lib/modules/wlan.ko 2>&1", r);
                long retryDeadline = android.os.SystemClock.elapsedRealtime() + 5000L;
                while (android.os.SystemClock.elapsedRealtime() < retryDeadline) {
                    link = exec(s, "ip link 2>/dev/null | grep -iE 'wlan|uap|mlan'", r);
                    if (link.ok() && link.out.contains("wlan1")) {
                        break;
                    }
                    try { Thread.sleep(500L); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (link.ok() && !link.out.contains("wlan1") && link.out.contains("wlan0")) {
                exec(s, "iw dev wlan0 interface add wlan1 type __ap 2>/dev/null", r);
                Cmd w1 = exec(s, "ip link show wlan1 2>/dev/null", r);
                if (w1.ok() && w1.out.contains("wlan1")) {
                    link = w1;
                }
            }
            if (!link.ok() || link.out.isEmpty()) {
                lastError = "Wi-Fi 驱动加载失败";
                r.log("✗ Wi-Fi 接口未出现（" + lastError + "）");
                return false;
            }
            r.log("✓ Wi-Fi 接口已出现");
        } else {
            r.log("✓ wlan1 已存在（跳过驱动加载）");
        }

        String iface = link.out.contains("wlan1") ? "wlan1"
                : link.out.contains("wlan0") ? "wlan0"
                : link.out.contains("uap0") ? "uap0"
                : link.out.contains("mlan0") ? "mlan0" : "wlan0";
        r.log("使用接口：" + iface);

        // Step 1: 解锁 rfkill、杀旧进程并重置接口（若复用主 wlan 接口需先停 wpa_supplicant 才能切 __ap）
        String stopWpa = "wlan1".equals(iface) ? ""
                : "stop wpa_supplicant 2>/dev/null; killall wpa_supplicant 2>/dev/null; ";
        exec(s, stopWpa + "stop hostapd 2>/dev/null; killall -9 hostapd 2>/dev/null; killall dnsmasq 2>/dev/null; sleep 1", r);
        exec(s, "for f in /sys/class/rfkill/rfkill*/state; do [ -w \"$f\" ] && echo 1 > \"$f\" 2>/dev/null; done; "
                + "rfkill unblock wifi 2>/dev/null; rfkill unblock all 2>/dev/null; "
                + "ip link set " + iface + " down 2>/dev/null; sleep 1; "
                + "iw dev " + iface + " set type __ap 2>/dev/null; "
                + "ip link set " + iface + " up", r);
        // 若后台 ifaceconfig_wlan 在驱动刚加载时把接口切成 managed，立即复核并切回 __ap
        Cmd apType = exec(s, "iw dev " + iface + " info 2>/dev/null | grep -i 'type AP'", r);
        if (!apType.ok() || apType.out.isEmpty()) {
            exec(s, "ip link set " + iface + " down 2>/dev/null; "
                    + "iw dev " + iface + " set type __ap 2>/dev/null; "
                    + "ip link set " + iface + " up", r);
        }

        // Step 2 & 3: 先试 5GHz ch149，失败自动回退非 DFS ch36
        lastHostapdErr = "";
        int chosenCh = 149;
        if (!startHostapdWithChannel(s, iface, 149, r)) {
            r.log("⚠ ch149 启动未成，重试 5GHz 非 DFS ch36...");
            exec(s, "killall -9 hostapd 2>/dev/null; ip link set " + iface + " up 2>/dev/null", r);
            if (startHostapdWithChannel(s, iface, 36, r)) {
                chosenCh = 36;
            } else {
                String reason = lastHostapdErr;
                lastError = (reason != null && !reason.isEmpty())
                        ? ("hostapd启动失败: " + reason)
                        : "hostapd 启动失败";
                r.log("✗ " + lastError);
                return false;
            }
        }
        activeChannel = chosenCh;
        r.log("✓ hostapd 已启动（5GHz ch" + chosenCh + "）");

        // Step 4: 设置 IP（ifconfig 后若未生效则用 ip addr replace 兜底）+ Android 9 策略路由与防火墙放行 + 禁用省电模式
        exec(s, "ifconfig " + iface + " " + AP_IP + " netmask 255.255.255.0 up", r);
        Cmd ipPre = exec(s, "ip addr show " + iface + " | grep '" + AP_IP + "'", r);
        if (!ipPre.ok() || !ipPre.out.contains(AP_IP)) {
            exec(s, "ip addr replace " + AP_IP + "/24 dev " + iface + " 2>/dev/null; ip link set " + iface + " up", r);
        }
        configureLocalApRoutingOnSession(s, iface, r);

        // Step 5: 启动 DHCP（无阻塞 stdin 重定向 + --no-daemon；先用 --port=0 避开 netd 53 端口冲突并指定可写 leasefile）
        String dhcpRange = AP_IP.substring(0, AP_IP.lastIndexOf('.')) + ".100,"
                + AP_IP.substring(0, AP_IP.lastIndexOf('.')) + ".200";
        exec2(s, "touch /data/local/tmp/dnsmasq.leases; chmod 644 /data/local/tmp/dnsmasq.leases; "
                + ": > /data/local/tmp/dnsmasq.log; nohup dnsmasq --no-daemon --port=0 --interface=" + iface
                + " --bind-interfaces "
                + "--dhcp-range=" + dhcpRange + ",255.255.255.0,12h "
                + "--dhcp-leasefile=/data/local/tmp/dnsmasq.leases "
                + "--pid-file=/data/local/tmp/dnsmasq.pid "
                + "</dev/null >/data/local/tmp/dnsmasq.log 2>&1 &", null, null);
        try { Thread.sleep(1200L); } catch (InterruptedException ignored) { }
        Cmd dhcp = exec(s, "pidof dnsmasq >/dev/null 2>&1 && echo running || ps -A | grep '[d]nsmasq' | head -1", r);
        if (!dhcp.ok() || dhcp.out.isEmpty()) {
            r.log("⚠ dnsmasq(--port=0) 未常驻，回退标准参数重试一次...");
            exec2(s, "touch /data/local/tmp/dnsmasq.leases; chmod 644 /data/local/tmp/dnsmasq.leases; "
                    + ": > /data/local/tmp/dnsmasq.log; nohup dnsmasq --no-daemon --interface=" + iface
                    + " --bind-interfaces "
                    + "--dhcp-range=" + dhcpRange + ",255.255.255.0,12h "
                    + "--dhcp-leasefile=/data/local/tmp/dnsmasq.leases "
                    + "--pid-file=/data/local/tmp/dnsmasq.pid "
                    + "</dev/null >/data/local/tmp/dnsmasq.log 2>&1 &", null, null);
            try { Thread.sleep(1000L); } catch (InterruptedException ignored) { }
            dhcp = exec(s, "pidof dnsmasq >/dev/null 2>&1 && echo running || ps -A | grep '[d]nsmasq' | head -1", r);
        }
        exec2(s, "chmod 644 /data/local/tmp/dnsmasq.leases 2>/dev/null", null, null);

        // Step 6: 验证（IP + hostapd + dnsmasq 三者均存活，缺一则清理孤儿 IP 防止 isLocalApUp() 误判）
        Cmd ip = exec(s, "ip addr show " + iface + " | grep 'inet '", r);
        Cmd hpAlive = exec(s, "pidof hostapd >/dev/null 2>&1 && echo running || ps -A | grep '[h]ostapd' | head -1", r);
        boolean hpOk = hpAlive.ok() && !hpAlive.out.isEmpty();
        boolean dhcpOk = dhcp.ok() && !dhcp.out.isEmpty();
        if (!ip.out.contains(AP_IP) || !hpOk || !dhcpOk) {
            cleanupLocalApRoutingOnSession(s, iface);
            exec2(s, "killall dnsmasq 2>/dev/null; killall -9 hostapd 2>/dev/null; "
                    + "ip addr del " + AP_IP + "/24 dev " + iface + " 2>/dev/null", null, null);
            if (!ip.out.contains(AP_IP)) {
                lastError = "未获取到热点 IP";
                r.log("✗ " + lastError + ": " + ip.out);
            } else if (!hpOk) {
                String hErr = readLogError(s, "/data/local/tmp/hostapd.log");
                lastError = hErr.isEmpty() ? "hostapd 启动后退出" : ("hostapd启动失败: " + hErr);
                r.log("✗ " + lastError);
            } else {
                String dErr = readLogError(s, "/data/local/tmp/dnsmasq.log");
                lastError = dErr.isEmpty() ? "dnsmasq 启动失败" : ("dnsmasq失败: " + dErr);
                r.log("✗ " + lastError);
            }
            return false;
        }
        Cmd ap = exec(s, "iw dev " + iface + " info 2>/dev/null | grep -E 'ssid|type'", r);
        grantVpnAppOpsOnSession(s, ctx, r);

        // Step 7: 注入凭据到 ApInfoBridge（钉住 + 写本地，0x5703 与下次开机都用它）
        try {
            ApInfoBridge.setLocalAp(ctx, currentSsid, currentPass, chosenCh);
            r.log("✓ AP 凭据已注入 ApInfoBridge 并保存到本地");
        } catch (Throwable t) {
            r.log("⚠ ApInfoBridge 注入失败: " + t.getClass().getSimpleName());
        }

        r.log("== 热点就绪：SSID=" + currentSsid + " 密码=***"
                + " 车机IP=" + AP_IP + " 信道=" + chosenCh + "/5GHz ==");
        r.log("== 验证: " + ip.out + " | " + ap.out.replace("\n", " "));
        return true;
    }

    private static boolean startHostapdWithChannel(Object s, String iface, int channel, Reporter r) {
        if (startHostapdOnce(s, iface, channel, true, r)) {
            return true;
        }
        r.log("⚠ ch" + channel + " 802.11n 参数未成，回退兼容 802.11a...");
        exec2(s, "killall -9 hostapd 2>/dev/null; ip link set " + iface + " up 2>/dev/null", null, null);
        return startHostapdOnce(s, iface, channel, false, r);
    }

    private static boolean startHostapdOnce(
            Object s, String iface, int channel, boolean highThroughput, Reporter r) {
        StringBuilder confSb = new StringBuilder();
        confSb.append("interface=").append(iface).append('\n')
                .append("driver=nl80211\n")
                .append("ssid=").append(currentSsid).append('\n')
                .append("hw_mode=a\n")
                .append("channel=").append(channel).append('\n');
        if (highThroughput) {
            confSb.append("country_code=CN\n")
                    .append("ieee80211d=1\n")
                    .append("ieee80211n=1\n")
                    .append("wmm_enabled=1\n");
        }
        confSb.append("wpa=2\n")
                .append("wpa_pairwise=CCMP\n")
                .append("rsn_pairwise=CCMP\n")
                .append("wpa_passphrase=").append(currentPass).append('\n')
                .append("auth_algs=1\n")
                .append("ignore_broadcast_ssid=0\n")
                .append("beacon_int=100\n");
        String conf = confSb.toString();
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

        exec2(s, ": > /data/local/tmp/hostapd.log; nohup /vendor/bin/hw/hostapd " + confPath
                + " </dev/null >/data/local/tmp/hostapd.log 2>&1 &", null, null);
        try { Thread.sleep(1200L); } catch (InterruptedException ignored) { }
        long deadline = android.os.SystemClock.elapsedRealtime() + 3800L;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            Cmd hp = exec(s, "pidof hostapd >/dev/null 2>&1 && echo running || ps -A | grep '[h]ostapd' | head -1", r);
            if (hp.ok() && !hp.out.isEmpty()) {
                try { Thread.sleep(600L); } catch (InterruptedException ignored) { break; }
                Cmd hpConfirm = exec(s, "pidof hostapd >/dev/null 2>&1 && echo running || ps -A | grep '[h]ostapd' | head -1", r);
                if (hpConfirm.ok() && !hpConfirm.out.isEmpty()) {
                    return true;
                }
                break;
            }
            try { Thread.sleep(500L); } catch (InterruptedException ignored) { break; }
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

    /** 异步关闭本机自建 AP（关闭「车机热点自启」开关时清理 hostapd / dnsmasq 与 192.168.77.1）。 */
    public static void stopLocalApAsync() {
        if (!ApInfoBridge.isLocalApUp()) {
            return;
        }
        new Thread(() -> {
            if (!ApInfoBridge.isLocalApUp()) {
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
                final Reporter r = line -> Log.i(TAG, line);
                s = connect(null, r);
                if (s != null) {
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
     * 配置 Android 9 netd 策略路由（ip rule / table 97 / IPv6）与防火墙放行，
     * 防止非特权 App（mDNS 224.0.0.251/ff02::fb 与 AirPlay 192.168.77.1:7000）被
     * Android 9 默认规则 32000: from all unreachable 或 eth1 默认路由拦截/误路由。
     */
    private static void configureLocalApRoutingOnSession(Object s, String iface, Reporter r) {
        if (s == null) {
            return;
        }
        String safeIface = sanitizeApIface(iface);
        String subnet = AP_IP.substring(0, AP_IP.lastIndexOf('.')) + ".0/24";
        String env = "export PATH=/system/bin:/vendor/bin:/system/xbin:/sbin:$PATH; ";
        exec(s, env
                + "ip route replace " + subnet + " dev " + safeIface + " proto static scope link 2>/dev/null; "
                + "ip route replace 224.0.0.251/32 dev " + safeIface + " proto static scope link 2>/dev/null; "
                + "ip -6 route replace fe80::/64 dev " + safeIface + " proto static metric 1024 2>/dev/null; "
                + "ip -6 route replace ff02::fb/128 dev " + safeIface + " proto static metric 1024 2>/dev/null; "
                + "ip route replace " + subnet + " dev " + safeIface + " proto static scope link table 97 2>/dev/null; "
                + "ip route replace 224.0.0.251/32 dev " + safeIface + " proto static scope link table 97 2>/dev/null; "
                + "ip -6 route replace fe80::/64 dev " + safeIface + " proto static metric 1024 table 97 2>/dev/null; "
                + "ip -6 route replace ff02::fb/128 dev " + safeIface + " proto static metric 1024 table 97 2>/dev/null", r);
        exec(s, env
                + "ip rule del to " + subnet + " lookup main 2>/dev/null; "
                + "ip rule add to " + subnet + " lookup main pref 9000 2>/dev/null; "
                + "ip rule del from " + AP_IP + "/32 lookup main 2>/dev/null; "
                + "ip rule add from " + AP_IP + "/32 lookup main pref 9001 2>/dev/null; "
                + "ip rule del to 224.0.0.251/32 lookup main 2>/dev/null; "
                + "ip rule add to 224.0.0.251/32 lookup main pref 9002 2>/dev/null; "
                + "ip -6 rule del oif " + safeIface + " lookup main 2>/dev/null; "
                + "ip -6 rule add oif " + safeIface + " lookup main pref 9000 2>/dev/null; "
                + "ip -6 rule del to ff02::fb/128 lookup main 2>/dev/null; "
                + "ip -6 rule add to ff02::fb/128 lookup main pref 9001 2>/dev/null", r);
        exec(s, env
                + "echo 0 > /proc/sys/net/ipv4/conf/" + safeIface + "/rp_filter 2>/dev/null; "
                + "iptables -w -C INPUT -i " + safeIface + " -j ACCEPT 2>/dev/null || iptables -w -I INPUT 1 -i " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "iptables -w -C OUTPUT -o " + safeIface + " -j ACCEPT 2>/dev/null || iptables -w -I OUTPUT 1 -o " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "ip6tables -w -C INPUT -i " + safeIface + " -j ACCEPT 2>/dev/null || ip6tables -w -I INPUT 1 -i " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "ip6tables -w -C OUTPUT -o " + safeIface + " -j ACCEPT 2>/dev/null || ip6tables -w -I OUTPUT 1 -o " + safeIface + " -j ACCEPT 2>/dev/null; "
                + "iw dev " + safeIface + " set power_save off 2>/dev/null; "
                + "chmod 644 /data/local/tmp/dnsmasq.leases 2>/dev/null", r);
        exec(s, env + "ip rule 2>/dev/null | grep -E '9000|9001|9002'", r);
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
                .append("ip -6 rule del to ff02::fb/128 lookup main 2>/dev/null; ")
                .append("ip route del 224.0.0.251/32 2>/dev/null; ")
                .append("ip route del ").append(subnet).append(" table 97 2>/dev/null; ")
                .append("ip route del 224.0.0.251/32 table 97 2>/dev/null; ");
        String[] ifaces = (iface != null && !iface.trim().isEmpty())
                ? new String[]{sanitizeApIface(iface)}
                : new String[]{"wlan1", "wlan0"};
        for (String ifn : ifaces) {
            cmd.append("ip -6 rule del oif ").append(ifn).append(" lookup main 2>/dev/null; ")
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
     * 热点已在运行中时（例如覆盖安装未重启车机），不重启 hostapd/dnsmasq，
     * 仅通过 dropbear SSH 幂等补全 Android 9 策略路由与按需授予 ACTIVATE_VPN allow。
     */
    public static void ensureLocalApRoutingAndVpnAsync(final android.content.Context ctx) {
        if (!ApInfoBridge.isLocalApUp()) {
            return;
        }
        boolean needVpn = false;
        if (ctx != null) {
            try {
                needVpn = com.carup.car.hs5.Hs5DevicePolicy.isHs5ExclusiveApDevice(ctx)
                        && android.net.VpnService.prepare(ctx) != null;
            } catch (Throwable ignored) {
            }
        }
        if (sRoutingApplied && !needVpn) {
            return;
        }
        if (!isLocalPortOpen(22, 200) && !new java.io.File("/system/xbin/dropbear").exists()) {
            return;
        }
        final boolean doVpn = needVpn;
        String preIface = null;
        try {
            preIface = com.carup.car.hs5.Hs5DevicePolicy.apIfaceName();
        } catch (Throwable ignored) {
        }
        final String targetIface = sanitizeApIface(preIface);
        Thread t = new Thread(() -> {
            if (!LAUNCHING.compareAndSet(false, true)) {
                return;
            }
            Object s = null;
            try {
                final Reporter r = line -> Log.i(TAG, line);
                s = connect(null, r);
                if (s != null) {
                    configureLocalApRoutingOnSession(s, targetIface, r);
                    if (doVpn) {
                        grantVpnAppOpsOnSession(s, ctx, r);
                    }
                    r.log("✓ 已补全自建 AP Android 9 策略路由（未重启 hostapd/dnsmasq）");
                }
            } catch (Throwable ex) {
                Log.w(TAG, "ensureLocalApRoutingAndVpnAsync: " + ex.getClass().getSimpleName());
            } finally {
                if (s != null) {
                    try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
                }
                LAUNCHING.set(false);
            }
        }, "CarUp-ApRouteFix");
        t.setDaemon(true);
        t.start();
    }

    private GuestSoftApLauncher() {
    }
}
