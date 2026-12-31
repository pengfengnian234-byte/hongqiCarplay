package com.carup.car.panel;

import com.carup.car.wireless.GuestSoftApLauncher;

import java.lang.reflect.Method;
import java.util.Properties;

/**
 * SOS 域 SSH root 通道 + 仪表四文件刷入（恢复自 v418/v419 复刻，去授权）。
 * 素材 assets/hs5flash/（取自参照APK，六组 SHA256 已验证）。
 */
public final class SosFlashChannel {

    public static final String SOS_HOST = "172.30.100.11";
    private static final int MAX_CACHE_CLEANUP = 4;

    // ---- SSH 时序参数（对齐参照实现，包内可见供单测断言） ----
    /** 端口探测 connect 超时：参照实现 D0.b:51 socket.connect(addr, 1000)。 */
    static final int PROBE_CONNECT_TIMEOUT_MS = 1000;
    /** banner 读取总预算：参照实现 D0.b:52-65（connect 之后起算，逐次读共用 1000ms；行缓冲 255、最多读 1024 字节）。
     *  连同 connect，端口探测最坏 2000ms，与参照实现及改前一致。 */
    static final long PROBE_BUDGET_MS = 1000L;
    /** 会话建连超时：参照实现 D0.java:99 session.connect(8000)。 */
    static final int SESSION_CONNECT_TIMEOUT_MS = 8000;
    /** exec / 上传通道打开超时：参照实现 B0.java:78、:110 channelExec.connect(5000)。 */
    static final int CHANNEL_CONNECT_TIMEOUT_MS = 5000;
    /** 远端脚本各步与单条命令的超时：参照实现 AbstractC0042x 各步 b0.a(cmd, 60000L)
     *  （status / prepare-input / seal-input / apply-input / apply-original / backup / skip / maintain /
     *  clean-input / maintain-report、生成全屏配置、上传后校验）。服务重启仍为 180_000L（参照实现 :409、:460）。 */
    static final long STEP_TIMEOUT_MS = 60_000L;

    public static String sanitizeLog(String msg) {
        if (msg == null) return "";
        String s = msg.replace(SOS_HOST, "[SOS]")
                .replace("1qazqQAZ", "***")
                .replace("zhangtao1123", "***")
                .replace("123456", "***")
                .replace("1qaz!QAZ", "***")
                .replace("com.jcraft.jsch.", "ssh.");
        return s;
    }

    public static boolean isSystemdActive(String output) {
        if (output == null) return false;
        String[] lines = output.split("\\r?\\n");
        String lastNonEmpty = "";
        for (String line : lines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                lastNonEmpty = trimmed;
            }
        }
        return "active".equals(lastNonEmpty);
    }

    public static boolean isSessionAlive(Object s) {
        if (s == null) return false;
        try {
            Object res = invoke(s, "isConnected");
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean probeSshPort(GuestSoftApLauncher.Reporter r) {
        try (java.net.Socket sock = new java.net.Socket()) {
            // 参照实现 D0.b:51-53：connect 1000ms；banner 读取另有 1000ms 总预算（connect 之后起算），见 readSshBanner。
            // 改前是 setSoTimeout(1000) + readLine()：超时按「每次读」算，对端慢速滴入可一直拖长，且行长无上限。
            sock.connect(new java.net.InetSocketAddress(SOS_HOST, 22), PROBE_CONNECT_TIMEOUT_MS);
            if (readSshBanner(sock)) {
                return true;
            }
            if (r != null) r.log("SOS SSH 端口握手异常（非标准 SSH banner）");
            return false;
        } catch (Throwable t) {
            if (r != null) r.log("SOS SSH 端口 22 不可达：" + sanitizeLog(t.getClass().getSimpleName()));
            return false;
        }
    }

    /** 参照实现 D0.b:61-65：本次读的超时 = 预算剩余毫秒数（最少 1ms）；预算已用尽返回 0。 */
    static int probeReadTimeoutMs(long deadlineNanos) {
        long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
        return remainingMs <= 0L ? 0 : (int) Math.min(Integer.MAX_VALUE, Math.max(1L, remainingMs));
    }

    /**
     * 参照实现 D0.b:52-156 的 banner 读取：总预算 PROBE_BUDGET_MS，逐字节读，每次读的超时取剩余预算；
     * 行缓冲 255 字节、最多读 1024 字节；首个以 SSH- 开头的行即通过，不匹配的行清空后继续。
     * 预算用尽、EOF、超长行都返回 false（参照实现对应抛「仪表连接服务暂未响应，稍后重试」）。
     */
    static boolean readSshBanner(java.net.Socket sock) throws java.io.IOException {
        long deadlineNanos = System.nanoTime() + PROBE_BUDGET_MS * 1_000_000L;
        java.io.InputStream in = sock.getInputStream();
        byte[] line = new byte[255];
        int total = 0;
        int len = 0;
        while (total < 1024) {
            int readTimeoutMs = probeReadTimeoutMs(deadlineNanos);
            if (readTimeoutMs <= 0) {
                break;
            }
            sock.setSoTimeout(readTimeoutMs);
            int b;
            try {
                b = in.read();
            } catch (java.net.SocketTimeoutException budgetExhausted) {
                break;
            }
            if (b < 0) {
                break;
            }
            if (b != '\n') {
                if (len == 255) {
                    break;
                }
                line[len] = (byte) b;
                len++;
            } else {
                String text = new String(line, 0, len, java.nio.charset.StandardCharsets.US_ASCII).trim();
                if (text.startsWith("SSH-2.0-") || text.startsWith("SSH-1.99-")) {
                    return true;
                }
                len = 0;
            }
            total++;
        }
        return false;
    }

    private static Object invoke(Object target, String method, Object... args) throws Exception {
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(method)) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length != args.length) continue;
            boolean ok = true;
            for (int i = 0; i < pts.length; i++) {
                if (args[i] != null) {
                    Class<?> w = pts[i] == int.class ? Integer.class
                            : pts[i] == long.class ? Long.class
                            : pts[i] == boolean.class ? Boolean.class : pts[i];
                    if (!w.isInstance(args[i])) { ok = false; break; }
                }
            }
            if (ok) return m.invoke(target, args);
        }
        throw new NoSuchMethodException(method);
    }

    /** 参照实现 D0.b 的默认保活次数（刷写 B0.java:36、D-Bus P.java:46 都传 2）。 */
    public static final int DEFAULT_ALIVE_COUNT = 2;
    /** 转向灯监听的保活次数（参照实现 N0.java:49：D0.b(3, …)），间隔 15s，45s 无应答才断。 */
    public static final int TURN_WATCH_ALIVE_COUNT = 3;

    public static Object connect(GuestSoftApLauncher.Reporter r) {
        return connect(r, DEFAULT_ALIVE_COUNT);
    }

    /** 保活次数下限保护：参照实现 D0.b 把首参原样交给 setServerAliveCountMax，0 会让长连接不再发保活包。 */
    static int normalizeAliveCount(int aliveCount) {
        return aliveCount < 1 ? DEFAULT_ALIVE_COUNT : aliveCount;
    }

    /**
     * 参照实现 D0.b(str, i6, …) 的首参 i6 原样传给 session.setServerAliveCountMax(i6)
     * （D0.java:96），间隔固定 15000ms。转向灯监听 N0.java:49 传 3（45s 无响应才断），
     * 刷写与 D-Bus 传 2。v2 改前写死 2，转向灯长连接 30s 无响应即被 JSch 判死。
     */
    public static Object connect(GuestSoftApLauncher.Reporter r, int aliveCount) {
        if (Thread.currentThread().isInterrupted() || !probeSshPort(r)) {
            return null;
        }
        // 参照实现 libhs5guard nativeSecret 的两处立即数（0x55bcf / 0x55be3）：
        // 内置口令 nativeSecret(1)="zhangtao1123"、nativeSecret(2)="1qaz!QAZ"（是 !Q，不是 qQ）。
        // 参照实现 D0.b 的顺序：已保存 → 调用方传入 → zhangtao1123 → 1qaz!QAZ。
        // 1qazqQAZ、123456 是 v2 保留的兜底候选（参照实现没有），排在参照实现两个之后。
        String[] cands = {"zhangtao1123", "1qaz!QAZ", "123456", "1qazqQAZ"};
        for (String pw : cands) {
            if (Thread.currentThread().isInterrupted()) {
                return null;
            }
            Object s = null;
            try {
                Object jsch = Class.forName("com.jcraft.jsch.JSch").newInstance();
                s = invoke(jsch, "getSession", "root", SOS_HOST, Integer.valueOf(22));
                invoke(s, "setPassword", pw);
                Properties cfg = new Properties();
                cfg.put("StrictHostKeyChecking", "no");
                cfg.put("PreferredAuthentications", "password,keyboard-interactive");
                cfg.put("kex", "ecdh-sha2-nistp256,ecdh-sha2-nistp384,diffie-hellman-group14-sha256,diffie-hellman-group-exchange-sha256,diffie-hellman-group14-sha1,diffie-hellman-group1-sha1");
                cfg.put("server_host_key", "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,rsa-sha2-512,rsa-sha2-256,ssh-rsa,ssh-dss");
                cfg.put("PubkeyAcceptedAlgorithms", "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,rsa-sha2-512,rsa-sha2-256,ssh-rsa,ssh-dss");
                cfg.put("ssh-dss", "com.jcraft.jsch.jce.SignatureDSA");
                cfg.put("cipher.s2c", "aes128-ctr,aes256-ctr,aes192-ctr,aes128-gcm@openssh.com,aes256-gcm@openssh.com,aes128-cbc,aes256-cbc");
                cfg.put("cipher.c2s", "aes128-ctr,aes256-ctr,aes192-ctr,aes128-gcm@openssh.com,aes256-gcm@openssh.com,aes128-cbc,aes256-cbc");
                cfg.put("mac.s2c", "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha2-256,hmac-sha2-512,hmac-sha1");
                cfg.put("mac.c2s", "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha2-256,hmac-sha2-512,hmac-sha1");
                cfg.put("CheckKexes", "");
                cfg.put("CheckSignatures", "");
                cfg.put("CheckCiphers", "");
                cfg.put("CheckMacs", "");
                cfg.put("TCPNoDelay", "yes");
                invoke(s, "setConfig", cfg);
                try { invoke(s, "setServerAliveInterval", Integer.valueOf(15000)); } catch (Throwable ignored) {}
                try { invoke(s, "setServerAliveCountMax", Integer.valueOf(normalizeAliveCount(aliveCount))); } catch (Throwable ignored) {}
                // 参照实现 D0.java:99：session.connect(8000)
                invoke(s, "connect", Integer.valueOf(SESSION_CONNECT_TIMEOUT_MS));
                if (r != null) r.log("SOS 登录成功（密码=*" + pw.length() + "位）");
                return s;
            } catch (Throwable t) {
                String errMsg = String.valueOf(t.getMessage());
                if (r != null) r.log("SOS 密码候选失败（*" + pw.length() + "位）: " + sanitizeLog(t.getClass().getSimpleName() + " " + errMsg));
                if (s != null) {
                    try { invoke(s, "disconnect"); } catch (Throwable ignored) { }
                }
                if (!errMsg.toLowerCase(java.util.Locale.US).contains("auth fail")) {
                    // 非认证错误（网络/连接中断等）立即中止，避免无意义重试剩余口令
                    return null;
                }
            }
        }
        return null;
    }

    // ---------------- 仪表探针（严格对齐参照实现 AbstractC0042x.f / V.java） ----------------

    public static final class ProbeResult {
        public final String iasHash;
        public final String kzbHash;
        public final String vmdHash;
        public final String kzbMd5;
        public final String geometry;
        public final String services;
        public final int fps;
        public final String backupStatus; // USER / BUNDLED / ASK / INVALID / UNKNOWN
        public final String profileName;
        public final boolean v14Compatible;
        public final boolean fpsCompatible;
        public final boolean is3092MultiKzb;
        public final boolean isAlreadyV14;
        public final long probedAtMs;
        public final String summary;

        ProbeResult(String iasHash, String kzbHash, String vmdHash, String kzbMd5,
                    String geometry, String services, int fps, String backupStatus,
                    String profileName, boolean v14Compatible, boolean fpsCompatible,
                    boolean is3092MultiKzb, boolean isAlreadyV14, String summary) {
            this.iasHash = iasHash;
            this.kzbHash = kzbHash;
            this.vmdHash = vmdHash;
            this.kzbMd5 = kzbMd5;
            this.geometry = geometry;
            this.services = services;
            this.fps = fps;
            this.backupStatus = backupStatus;
            this.profileName = profileName;
            this.v14Compatible = v14Compatible;
            this.fpsCompatible = fpsCompatible;
            this.is3092MultiKzb = is3092MultiKzb;
            this.isAlreadyV14 = isAlreadyV14;
            this.probedAtMs = android.os.SystemClock.elapsedRealtime();
            this.summary = summary;
        }
    }

    private static volatile ProbeResult lastProbe;

    public static ProbeResult getLastProbe() {
        return lastProbe;
    }

    public static void clearLastProbe() {
        lastProbe = null;
    }

    /**
     * 兼容 3110 与 3092/3090 双架构的 SOS 完整探针（对齐参照实现 AbstractC0042x.f()）：
     * - 安全逐项读取 ias-shell.so / DashBoard_Main.kzb / vmdisplay-wayland 的 SHA-256、
     *   3092 新版多 KZB 标志（c100_master.kzb）、wayland_vm.service 分辨率与帧率、
     *   4 项 systemd 服务状态，以及用户初始备份状态；
     * - 3092 下即使不存在 DashBoard_Main.kzb 也能完整识别并放行 30/12 FPS 帧率修改，同时精准拦截 V14 四文件硬刷！
     */
    public static ProbeResult probeCluster(Object s, android.content.Context ctx,
                                           GuestSoftApLauncher.Reporter r) {
        // 兼容 3110 单 KZB 与 3090/3092 博泰多 KZB：固定 9 行输出；
        // 当 DashBoard_Main.kzb 不存在（3092/多 KZB 3090）时输出 MISSING 而非中止探针。
        String merchantCmd = "set -e; sha256sum /usr/lib64/ias/ias-shell.so; "
                + "if [ -f /usr/bin/cluster-hmi/DashBoard_Main.kzb ]; then sha256sum /usr/bin/cluster-hmi/DashBoard_Main.kzb; else echo MISSING; fi; "
                + "sha256sum /usr/libexec/vmdisplay-wayland; "
                + "if [ -f /usr/bin/cluster-hmi/DashBoard_Main.kzb ]; then md5sum /usr/bin/cluster-hmi/DashBoard_Main.kzb; else echo MISSING; fi; "
                + "geometry=$(sed -n 's/.*-W[[:space:]]*\\([0-9][0-9]*\\)[[:space:]]*-H[[:space:]]*\\([0-9][0-9]*\\).*/\\1x\\2/p' "
                + "/usr/lib/systemd/system/wayland_vm.service | head -n 1); "
                + "test -n \"$geometry\" || geometry=unknown; echo \"$geometry\"; "
                + "systemctl is-active weston.service cluster-hmi.service connect-hmi.service wayland_vm.service "
                + "|| { hs5_service_status=$?; test \"$hs5_service_status\" -eq 3; }";
        GuestSoftApLauncher.Cmd core = GuestSoftApLauncher.exec(s, merchantCmd, r);
        if (!core.ok() || core.out == null) {
            if (r != null) r.log("✗ 未能确认当前仪表配置（SOS 探针命令失败）");
            return null;
        }
        String[] coreLines = core.out.replace("\r", "").split("\n");
        if (coreLines.length != 9) {
            if (r != null) r.log("✗ 未能确认当前仪表配置（实得 " + coreLines.length + " 行）");
            return null;
        }
        for (int i = 0; i < coreLines.length; i++) {
            coreLines[i] = coreLines[i].trim();
        }
        if (!firstTok(coreLines[0]).matches("[a-f0-9]{64}") || !firstTok(coreLines[2]).matches("[a-f0-9]{64}")) {
            if (r != null) r.log("✗ 仪表核心文件校验值未读完整");
            return null;
        }
        String kzbTok = firstTok(coreLines[1]);
        String kzbMd5Tok = firstTok(coreLines[3]);
        boolean kzbPresent = kzbTok.matches("[a-f0-9]{64}") && kzbMd5Tok.matches("[a-f0-9]{32}");
        boolean kzbMissing = "MISSING".equals(kzbTok) && "MISSING".equals(kzbMd5Tok);
        if ((!kzbPresent && !kzbMissing) || !coreLines[4].matches("[0-9]+x[0-9]+")) {
            if (r != null) r.log("✗ 仪表文件或尺寸配置未读完整");
            return null;
        }
        for (int i = 5; i < 9; i++) {
            if (!coreLines[i].matches("[a-z-]+")) {
                if (r != null) r.log("✗ 仪表服务状态未读完整");
                return null;
            }
        }

        // 扩展探测（3090/3092 多 KZB：c100_master.kzb + fullmap.kzb + *.kzb 清单 + 帧率）
        boolean hasC100 = false;
        boolean hasFullMap = false;
        String kzbFiles = "";
        int fps = 12;
        try {
            GuestSoftApLauncher.Cmd extra = GuestSoftApLauncher.exec(s,
                    "test -f /usr/bin/cluster-hmi/c100_master.kzb && echo PRESENT || echo MISSING; "
                            + "test -f /usr/bin/cluster-hmi/fullmap.kzb && echo PRESENT || echo MISSING; "
                            + "sed -nE '/^ExecStart=\\/usr\\/libexec\\/vmdisplay-wayland/ s/.*-l[[:space:]]+([0-9]+).*/\\1/p' "
                            + "/usr/lib/systemd/system/wayland_vm.service 2>/dev/null | head -n 1; "
                            + "ls /usr/bin/cluster-hmi/*.kzb 2>/dev/null | sed 's#.*/##' | tr '\\n' ','", r);
            if (extra.ok() && extra.out != null) {
                String[] extraLines = extra.out.replace("\r", "").split("\n");
                hasC100 = extraLines.length > 0 && "PRESENT".equalsIgnoreCase(extraLines[0].trim());
                hasFullMap = extraLines.length > 1 && "PRESENT".equalsIgnoreCase(extraLines[1].trim());
                if (extraLines.length > 2 && extraLines[2].trim().matches("[0-9]+")) {
                    fps = Integer.parseInt(extraLines[2].trim());
                }
                if (extraLines.length > 3) {
                    kzbFiles = extraLines[3].trim().replaceAll(",+$", "");
                }
            }
        } catch (Throwable ignored) {
        }

        // 查询用户初始备份档案状态（仅当存在 DashBoard_Main.kzb 时才有意义）
        String backupStatus = "UNKNOWN";
        if (ctx != null && kzbPresent) {
            try {
                StringBuilder stOut = new StringBuilder();
                int src = runL6Out(s, ctx, "status", stOut, null);
                if (src == 0) {
                    String st = stOut.toString().trim();
                    if (!st.isEmpty()) backupStatus = st;
                }
            } catch (Throwable ignored) {
            }
        } else if (hasC100 || hasFullMap) {
            backupStatus = "N/A_3092";
        }

        ProbeResult res = buildProbeResult(coreLines, hasC100, hasFullMap, kzbFiles, fps, backupStatus);
        lastProbe = res;
        return res;
    }

    static ProbeResult buildProbeResult(String[] coreLines, boolean hasC100, boolean hasFullMap,
                                        String kzbFiles, int fps, String backupStatus) {
        String iasH = firstTok(coreLines[0]);
        String kzbH = firstTok(coreLines[1]);
        String vmdH = firstTok(coreLines[2]);
        String kzbMd5 = firstTok(coreLines[3]);
        String geom = coreLines[4];
        String services = String.join(",", coreLines[5], coreLines[6], coreLines[7], coreLines[8]);

        boolean hasDashKzb = kzbH.matches("[a-fA-F0-9]{64}");
        boolean vmdOk = H_VMD.equalsIgnoreCase(vmdH);
        boolean iasOrg = H_IAS_ORG.equalsIgnoreCase(iasH);
        boolean iasFs = H_IAS_FS.equalsIgnoreCase(iasH);
        boolean geomValid = geom.matches("[0-9]+x[0-9]+");
        boolean is3092MultiKzb = (hasC100 || hasFullMap) && !hasDashKzb;
        boolean alreadyV14 = hasDashKzb && iasFs && H_KZB_V14.equalsIgnoreCase(kzbH) && vmdOk && "1920x720".equals(geom);
        boolean isFactory3110 = hasDashKzb && iasOrg && H_KZB_ORG.equalsIgnoreCase(kzbH) && vmdOk && "1030x509".equals(geom);
        // 30/12 FPS 帧率修改：3110 / 3092 / 3090 共用同一 vmdisplay-wayland 与 wayland_vm.service！
        boolean fpsCompatible = vmdOk && geomValid;
        // V14 四文件刷入：必须存在 DashBoard_Main.kzb、非 3092 多 KZB 架构、且核心指纹匹配 3110 基线！
        boolean v14Compatible = hasDashKzb && !is3092MultiKzb && vmdOk && (iasOrg || iasFs);

        String profileName;
        if (is3092MultiKzb) {
            profileName = "3090/3092 博泰多 KZB 仪表（原厂 " + geom
                    + (hasFullMap ? " · 含 fullmap.kzb" : "") + "）";
        } else if (alreadyV14) {
            profileName = "一键全屏 V14（1920×720）";
        } else if (isFactory3110) {
            profileName = "3110/3090 东软单 KZB 原厂（1030×509）";
        } else if (hasDashKzb && iasFs && "985f3be64e16ec29b6018797c391b3c14dc6a7a79427a40936d1a781eb5dd804".equalsIgnoreCase(kzbH) && vmdOk) {
            profileName = "Sport 地图增强样式（" + geom + "）";
        } else if ("5f34bd1a7db68b3b061791855058e4fba4475487b6de45533783a4b3ba4c539b".equalsIgnoreCase(kzbH)) {
            profileName = "V12 样式（" + geom + "）";
        } else if (H_KZB_V14.equalsIgnoreCase(kzbH)) {
            profileName = "V14 KZB（基础配置 " + geom + "）";
        } else if (v14Compatible) {
            profileName = "3110 兼容单 KZB 基线（" + geom + "）";
        } else {
            profileName = "未识别仪表版本（" + geom + "）";
        }

        String backupLabel;
        if ("USER".equals(backupStatus)) {
            backupLabel = "已保存用户初始档案";
        } else if ("BUNDLED".equals(backupStatus)) {
            backupLabel = "已选不备份（还原用内置原厂档）";
        } else if ("ASK".equals(backupStatus)) {
            backupLabel = "首次刷入时将询问是否备份";
        } else if ("INVALID".equals(backupStatus)) {
            backupLabel = "初始档案异常（还原用内置原厂档）";
        } else if ("N/A_3092".equals(backupStatus)) {
            backupLabel = "博泰多 KZB 无需四文件备份";
        } else {
            backupLabel = "未读取";
        }

        StringBuilder sum = new StringBuilder();
        sum.append((v14Compatible || fpsCompatible) ? "✓ " : "⚠ ")
                .append("仪表状态：").append(profileName)
                .append(" ｜ 推流 ").append(fps).append(" FPS ｜ 备份：").append(backupLabel)
                .append("\n服务（weston/cluster/connect/wayland）：").append(services);
        if (kzbFiles != null && !kzbFiles.isEmpty()) {
            sum.append("\n仪表 KZB 文件：").append(kzbFiles);
        }
        if (v14Compatible) {
            sum.append("\n✓ 核心指纹校验通过：支持一键全屏 V14 与 30/12 FPS 推流帧率");
        } else if (is3092MultiKzb && fpsCompatible) {
            sum.append("\n✓ 博泰多 KZB 通道校验通过：原厂已是 ").append(geom)
                    .append(" 全屏（无需刷 V14），已开放 30/12 FPS 推流帧率修改");
        } else if (fpsCompatible) {
            sum.append("\n✓ 探针通过：30/12 FPS 推流可用（未检测到 3110 单 KZB 基线，不建议盲刷 V14）");
        } else {
            sum.append("\n⚠ 未识别的仪表版本：请核对 KZB 清单与固件版本");
        }

        return new ProbeResult(iasH, kzbH, vmdH, kzbMd5, geom, services,
                fps, backupStatus, profileName, v14Compatible, fpsCompatible,
                is3092MultiKzb, alreadyV14, sum.toString());
    }

    private static String firstTok(String line) {
        if (line == null) return "";
        String t = line.trim();
        int sp = t.indexOf(' ');
        if (sp > 0) return t.substring(0, sp).trim();
        int tb = t.indexOf('\t');
        return tb > 0 ? t.substring(0, tb).trim() : t;
    }

    public static String checkConnection(Object s, GuestSoftApLauncher.Reporter r) {
        return checkConnection(null, s, r);
    }

    public static String checkConnection(android.content.Context ctx, Object s, GuestSoftApLauncher.Reporter r) {
        ProbeResult p = probeCluster(s, ctx, r);
        if (p != null) {
            // 参照实现 V.java:40 探针成功后 I0.a(mainActivity, "仪表连接与版本检查完成")，
            // 打「启动耗时 +Nms：…」并落启动恢复日志。ctx 为空的旧重载（非工具页入口）不记。
            if (ctx != null) {
                try {
                    com.carup.car.cluster.LaunchTiming.point(ctx, "仪表连接与版本检查完成");
                } catch (Throwable ignored) {
                }
            }
            return p.summary;
        }
        return "✗ 已登录 SOS，但无法读取完整仪表配置（可能非红旗 HS5 仪表环境）";
    }

    public static String setFrameRate(Object s, int fps, GuestSoftApLauncher.Reporter r) {
        return setFrameRate(null, s, fps, r);
    }

    /**
     * 修改仪表推流帧率上限（12 / 30 FPS）：
     * 3110、3092、3090 实证共用同一 /usr/libexec/vmdisplay-wayland 与 /usr/lib/systemd/system/wayland_vm.service
     * （仅改 -l 参数，不改动 -W/-H 分辨率，3092 原厂 1920×720 保持不变！）。
     */
    /** 参照实现 AbstractC0042x.java:232,447：刷写与帧率修改类级互斥。 */
    private static final Object RIG_LOCK = new Object();

    public static String setFrameRate(android.content.Context ctx, Object s, int fps, GuestSoftApLauncher.Reporter r) {
        synchronized (RIG_LOCK) {
            return setFrameRateLocked(ctx, s, fps, r);
        }
    }

    private static String setFrameRateLocked(android.content.Context ctx, Object s, int fps, GuestSoftApLauncher.Reporter r) {
        if (ctx != null) {
            Hs5FirmwareCheck.Result fw = Hs5FirmwareCheck.detect(ctx);
            if (!fw.isHs5SosCapable) {
                return "✗ 安全拦截：" + fw.nonSosBlockMessage("仪表推流帧率修改");
            }
        }
        if (fps != 12 && fps != 30) {
            return "仅支持 12 FPS（原厂）或 30 FPS（推荐）";
        }
        // 写入前校验 wayland_vm.service 存在且 ExecStart 指向 vmdisplay-wayland（不破坏分辨率）
        GuestSoftApLauncher.Cmd pre = GuestSoftApLauncher.exec(s,
                "grep -q '^ExecStart=/usr/libexec/vmdisplay-wayland' /usr/lib/systemd/system/wayland_vm.service", r);
        if (!pre.ok()) {
            return "✗ 安全拦截：未找到匹配的 wayland_vm.service 推流配置，尚未修改任何文件";
        }
        // 参照实现 t() 第一步：生成（去旧 -l + 追加新 -l + grep 验证）
        GuestSoftApLauncher.Cmd gen = GuestSoftApLauncher.exec(s,
                "set -e; sed -E '/^ExecStart=\\/usr\\/libexec\\/vmdisplay-wayland/ "
                        + "s/[[:space:]]+-l[[:space:]]+[0-9]+//g' "
                        + "/usr/lib/systemd/system/wayland_vm.service > /tmp/wayland_vm.frame-rate.service; "
                        + "sed -E '/^ExecStart=\\/usr\\/libexec\\/vmdisplay-wayland/ "
                        + "s/[[:space:]]*$/ -l " + fps + "/' /tmp/wayland_vm.frame-rate.service "
                        + "> /tmp/wayland_vm.frame-rate.service.new; "
                        + "grep -q -- '-l " + fps + "' /tmp/wayland_vm.frame-rate.service.new", r);
        if (!gen.ok()) {
            cleanupFps(s, r);
            return "✗ 生成 " + fps + " FPS 配置失败";
        }
        // 第二步：应用（参照实现 AbstractC0042x.n 同款：install → 哈希校验 → mv → 再校验 → sync）
        GuestSoftApLauncher.Cmd apply = GuestSoftApLauncher.exec(s,
                "set -e; "
                        + "expected=$(sha256sum < /tmp/wayland_vm.frame-rate.service.new | awk '{print $1}'); "
                        + "case \"$expected\" in ''|*[!0-9a-fA-F]*) echo bad-hash >&2; exit 1;; esac; "
                        + "install -m 644 /tmp/wayland_vm.frame-rate.service.new "
                        + "/usr/lib/systemd/system/wayland_vm.service.hs5-new; "
                        + "actual=$(sha256sum < /usr/lib/systemd/system/wayland_vm.service.hs5-new | awk '{print $1}'); "
                        + "test \"$actual\" = \"$expected\"; "
                        + "mv -f /usr/lib/systemd/system/wayland_vm.service.hs5-new "
                        + "/usr/lib/systemd/system/wayland_vm.service; "
                        + "actual2=$(sha256sum < /usr/lib/systemd/system/wayland_vm.service | awk '{print $1}'); "
                        + "test \"$actual2\" = \"$expected\"; sync", r);
        if (!apply.ok()) {
            cleanupFps(s, r);
            return "✗ 应用失败";
        }
        // 第三步：重启推流服务 + is-active 验证（180s 超时对齐参照实现 AbstractC0042x.t）
        StringBuilder sbFps = new StringBuilder();
        int rrc = GuestSoftApLauncher.exec2(s,
                "set -e; systemctl daemon-reload; systemctl restart wayland_vm.service; "
                        + "systemctl is-active wayland_vm.service",
                sbFps, r, 180_000L);
        if (rrc != 0 || !isSystemdActive(sbFps.toString())) {
            cleanupFps(s, r);
            return "✗ 推流服务未启动";
        }
        // 第四步：清理临时文件（参照实现同款，成功路径也清）
        cleanupFps(s, r);
        clearLastProbe();
        return "✓ 推流上限已设置为 " + fps + " FPS";
    }

    private static void cleanupFps(Object s, GuestSoftApLauncher.Reporter r) {
        try {
            GuestSoftApLauncher.exec(s, "rm -f /tmp/wayland_vm.frame-rate.service "
                    + "/tmp/wayland_vm.frame-rate.service.new "
                    + "/usr/lib/systemd/system/wayland_vm.service.hs5-new", r);
        } catch (Throwable ignored) {
        }
    }

    /** 仪表地图布局切换（参照实现 P.b 复刻）：SSH → gdbus emit cluster-hmi setNaviShow/Hide。 */
    public static void emitNavi(boolean show, GuestSoftApLauncher.Reporter r) {
        Object s = connect(r);
        if (s == null) {
            r.log("emitNavi: SOS 连接失败");
            return;
        }
        try {
            String signal = show ? "setNaviShow" : "setNaviHide";
            String cmd = "timeout -k 1 4 gdbus emit --address 'unix:abstract=clusterHmiDbusServer' "
                    + "--object-path '/com/neusoft/cluster/hmi/dbus' "
                    + "--signal 'com.neusoft.cluster.hmi." + signal + "'";
            StringBuilder sb = new StringBuilder();
            // 参照实现 P.b → P.d()（P.java:66-72）：通道 connect 5000、等待上限 8000ms、轮询 40ms
            int rc = GuestSoftApLauncher.exec2(s, cmd, sb, r,
                    GuestSoftApLauncher.GDBUS_TIMEOUT_MS, GuestSoftApLauncher.GDBUS_POLL_INTERVAL_MS);
            r.log((rc == 0 ? "✓ " : "✗ ") + signal + " 已发送（exit=" + rc + "）");
        } finally {
            try {
                s.getClass().getMethod("disconnect").invoke(s);
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------- 四文件刷入（AbstractC0042x.i 复刻） ----------------

    private static final String H_IAS_FS = "a69cc243e673ecc9443e68db295c15a9e2822ae91f4efa815430ae6ae9513e90";
    private static final String H_IAS_ORG = "4f785a049ef4b24566937a4b7bfe550be5a0ec95d9a03cfcafb2da4648ee5dd8";
    private static final String H_KZB_ORG = "60eff987e31ec66b173fb7099ec6ed6611b6c8fffdfa8ffb99eb7986654a8c11";
    private static final String H_KZB_V14 = "4f57f8d4cc12bd3a36147fdc75bc654615b4d703bb33359e92ac4253b26c5edd";
    private static final String H_VMD = "1ef3005c1160f6b13cf1fbccaa62e01b86f9b1cd90c17dddec207c7ab4a61538";
    private static final String H_SVC = "43bad3862c4775c0276dff2627faac2d158bf7ccbd3d4f8ef38a88690ecf013e";
    private static final String DIR = "/tmp/hs5-cluster-input";
    private static final String[] NAMES = {"ias-shell.so", "DashBoard_Main.kzb", "vmdisplay-wayland", "wayland_vm.service"};
    private static final java.util.concurrent.atomic.AtomicBoolean FLASH_BUSY =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public static String flash(android.content.Context ctx, Object s, int mode, GuestSoftApLauncher.Reporter r) {
        // 参照实现 y0.f(w, i)（y0.java:113-122）：只放行还原（1）与 V14（4），其余入口抛「该安装入口已移除」
        String rejected = installEntryRejected(mode);
        if (rejected != null) {
            return "✗ " + rejected;
        }
        synchronized (RIG_LOCK) {
            return flashLocked(ctx, s, mode, r);
        }
    }

    /** 参照实现 y0.f：mode 1（还原原厂）/ 4（一键全屏 V14）放行返回 null；其余返回拒绝文案。 */
    static String installEntryRejected(int mode) {
        return (mode == 1 || mode == 4) ? null : "该安装入口已移除，请使用 一键全屏V14。";
    }

    private static String flashLocked(android.content.Context ctx, Object s, int mode, GuestSoftApLauncher.Reporter r) {
        if (!FLASH_BUSY.compareAndSet(false, true)) {
            return "⚠ 仪表刷入任务正在进行中，请等待当前任务完成";
        }
        java.io.File cache = ctx != null ? ctx.getCacheDir() : null;
        java.io.File ias = null;
        java.io.File kzb = null;
        java.io.File vmd = null;
        java.io.File svc = null;
        try {
            // 安全闸门 ①：只要具备红旗 ACRN SOS 通道即可（3110 / 3090 东软单 KZB / 3092 通道）
            Hs5FirmwareCheck.Result fw = Hs5FirmwareCheck.detect(ctx);
            if (!fw.isHs5SosCapable) {
                return "✗ 安全拦截：" + fw.nonSosBlockMessage(mode == 1 ? "还原原厂仪表" : "一键全屏 V14");
            }

            // 安全闸门 ②：刷写前强制实时探测 SOS 四文件与 systemd 服务状态（对齐参照实现 AbstractC0042x.f / y0.f）
            r.log("安全预检：正在核验当前仪表文件指纹与服务状态…");
            ProbeResult preProbe = probeCluster(s, ctx, r);
            if (preProbe == null) {
                return "✗ 安全拦截：未能确认当前仪表配置（四文件或服务读取失败），尚未修改任何文件。";
            }
            // 参照实现 f(b0) 同款硬条件：必须存在单 KZB 仪表文件；3092 多 KZB 架构没有该文件，禁止写入
            if (!preProbe.kzbHash.matches("[a-fA-F0-9]{64}")) {
                return "✗ 安全拦截：未检测到 /usr/bin/cluster-hmi/DashBoard_Main.kzb（"
                        + preProbe.profileName + "）。3092 多 KZB 架构不支持一键全屏 V14/还原，"
                        + "可使用 30/12 FPS 推流帧率；尚未修改任何文件。";
            }
            // 参照实现 AbstractC0042x.k 同款：只要探针成功即允许刷入，不再额外要求当前文件
            // 属于已知基线（安装时由四文件本地/远端哈希保证写入内容正确）。

            // 参照实现状态机（严格对齐 AbstractC0042x.k + cluster_storage.sh）
            runL6(s, ctx, "maintain", r);
            StringBuilder st = new StringBuilder();
            int src = runL6Out(s, ctx, "status", st, null);
            String backupState = (src == 0) ? st.toString().trim() : "";

            // 还原原车（mode == 1）：若已保存有效用户初始四文件，优先原样还原（含帧率），与参照实现一致！
            if (mode == 1 && "USER".equals(backupState)) {
                r.log("还原来源：用户首次保存的原始四文件（尺寸与帧率一并原样恢复）");
                int arc = runL6(s, ctx, "apply-original", r);
                if (arc != 0) {
                    return "✗ 还原用户初始档案失败，尚未破坏备份";
                }
                StringBuilder sbOrig = new StringBuilder();
                int rrc = GuestSoftApLauncher.exec2(s, "set -e; systemctl daemon-reload; "
                        + "systemctl restart weston.service; "
                        + "systemctl restart cluster-hmi.service connect-hmi.service wayland_vm.service; "
                        + "systemctl is-active weston.service cluster-hmi.service connect-hmi.service wayland_vm.service",
                        sbOrig, r, 180_000L);
                if (rrc != 0) return "✗ 服务重启验证失败：\n" + sanitizeLog(sbOrig.toString());
                clearLastProbe();
                return "✓ 用户初始四文件已原样还原（含原车尺寸与帧率）";
            }

            r.log("提取素材（mode=" + mode + "）…");
            ias = extract(ctx, mode == 1 ? "ias_shell_original.bin" : "ias_shell_map_origin.bin",
                    new java.io.File(cache, "profile-ias.so"));
            String kzbAsset;
            String expectedKzbHash;
            if (mode == 1) {
                java.io.File stable = extract(ctx, "dashboard_main_stable.bin",
                        new java.io.File(cache, "kzb-stable.tmp"));
                kzb = buildOriginalKzb(ctx, stable, new java.io.File(cache, "profile-dashboard.kzb"));
                stable.delete();
                new java.io.File(cache, "xor.tmp").delete();
                expectedKzbHash = H_KZB_ORG;
            } else {
                kzbAsset = "dashboard_main_v13.bin";
                kzb = extract(ctx, kzbAsset, new java.io.File(cache, "profile-dashboard.kzb"));
                expectedKzbHash = H_KZB_V14;
            }
            vmd = extract(ctx, "vmdisplay_wayland_original.bin",
                    new java.io.File(cache, "profile-vmdisplay"));
            svc = extract(ctx, "wayland_vm_default.txt",
                    new java.io.File(cache, "profile-wayland.service"));

            java.io.File[] files = {ias, kzb, vmd, svc};
            String[] expect = mode == 1
                    ? new String[]{H_IAS_ORG, expectedKzbHash, H_VMD, H_SVC}
                    : new String[]{H_IAS_FS, expectedKzbHash, H_VMD, H_SVC};
            long total = 0;
            for (int i = 0; i < 4; i++) {
                String h = sha256(files[i]);
                if (!expect[i].equalsIgnoreCase(h)) {
                    return "✗ 素材校验失败（" + i + "）：" + h;
                }
                total += files[i].length();
            }
            r.log("✓ 四文件本地校验通过（" + total + " 字节）");

            boolean needAsk = (mode != 1 && "ASK".equals(backupState));
            if (needAsk) {
                final java.util.concurrent.CountDownLatch latch =
                        new java.util.concurrent.CountDownLatch(1);
                final boolean[] userChoice = {false};
                final boolean[] answered = {false};
                android.os.Handler main = new android.os.Handler(
                        android.os.Looper.getMainLooper());
                main.post(() -> {
                    try {
                        if (ctx instanceof android.app.Activity) {
                            android.app.Activity act = (android.app.Activity) ctx;
                            if (act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                                latch.countDown();
                                return;
                            }
                        }
                        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(ctx)
                                .setTitle("保存当前仪表初始文件？")
                                .setMessage("首次刷入前可选择保存当前初始文件（还原时原样恢复，含帧率）；"
                                        + "不保存则还原时使用内置原厂四文件（1030×509、12 FPS）。")
                                .setNegativeButton("不保存", (d, w) -> {
                                    userChoice[0] = false;
                                    answered[0] = true;
                                    latch.countDown();
                                })
                                .setPositiveButton("保存", (d, w) -> {
                                    userChoice[0] = true;
                                    answered[0] = true;
                                    latch.countDown();
                                })
                                .setCancelable(false)
                                .create();
                        dlg.setOnDismissListener(d -> latch.countDown());
                        dlg.show();
                    } catch (Throwable t) {
                        latch.countDown();
                    }
                });
                latch.await(120, java.util.concurrent.TimeUnit.SECONDS);
                // 参照实现 AbstractC0042x.p 同款：未做出备份选择时禁止继续（bool == null → 抛错终止）
                if (!answered[0]) {
                    return "✗ 未选择是否备份当前初始文件，已终止刷入（未修改任何文件）";
                }
                runL6(s, ctx, userChoice[0] ? "backup" : "skip", r);
            }

            int rc = runL6(s, ctx, "prepare-input " + total, r);
            if (rc != 0) return "prepare-input 失败";
            for (int i = 0; i < 4; i++) {
                String remote = DIR + "/" + NAMES[i];
                upload(s, files[i], remote, r);
                StringBuilder sb = new StringBuilder();
                // 参照实现 AbstractC0042x.java:524「校验已上传的…」60000L
                rc = GuestSoftApLauncher.exec2(s, "sha256sum < " + remote, sb, null, STEP_TIMEOUT_MS);
                String rawOut = sb.toString().trim();
                String gotHash = rawOut.isEmpty() ? "" : rawOut.split("\\s+")[0];
                if (rc != 0 || !expect[i].equalsIgnoreCase(gotHash)) {
                    return "✗ 远端校验失败：" + NAMES[i];
                }
            }
            r.log("✓ 远端四文件校验通过");

            if (mode != 1) {
                StringBuilder sb = new StringBuilder();
                String cmd = "set -e; mv '" + DIR + "/wayland_vm.service' '" + DIR + "/template.service'; "
                        + "fps=12; selected=$(sed -nE '/^ExecStart=\\/usr\\/libexec\\/vmdisplay-wayland/ "
                        + "s/.*-l[[:space:]]+([0-9]+).*/\\1/p' /usr/lib/systemd/system/wayland_vm.service | head -n 1); "
                        + "case \"$selected\" in ''|*[!0-9]*) ;; *) fps=$selected;; esac; "
                        + "sed -E \"s/-W[[:space:]]+[0-9]+/-W 1920/; s/-H[[:space:]]+[0-9]+/-H 720/; "
                        + "s/-l[[:space:]]+[0-9]+/-l $fps/\" '" + DIR + "/template.service' "
                        + "> '" + DIR + "/wayland_vm.service'; "
                        + "grep -q -- '-W 1920 -H 720' '" + DIR + "/wayland_vm.service'";
                // 参照实现 AbstractC0042x.java:184「生成全屏配置（保留当前帧率）」60000L
                rc = GuestSoftApLauncher.exec2(s, cmd, sb, null, STEP_TIMEOUT_MS);
                if (rc != 0) return "✗ 生成全屏配置失败";
            }
            rc = runL6(s, ctx, "seal-input", r);
            if (rc != 0) return "seal-input 失败";
            // 参照实现 AbstractC0042x.i() 同款：seal 后强制重新探针一次并校验单 KZB 完整
            ProbeResult postSeal = probeCluster(s, ctx, r);
            if (postSeal == null || !postSeal.kzbHash.matches("[a-fA-F0-9]{64}")) {
                return "✗ 安全拦截：seal-input 后复检仪表配置失败，已中止 apply-input";
            }
            rc = runL6(s, ctx, "apply-input", r);
            if (rc != 0) return "apply-input 失败";
            StringBuilder sb = new StringBuilder();
            rc = GuestSoftApLauncher.exec2(s, "set -e; systemctl daemon-reload; "
                    + "systemctl restart weston.service; "
                    + "systemctl restart cluster-hmi.service connect-hmi.service wayland_vm.service; "
                    + "systemctl is-active weston.service cluster-hmi.service connect-hmi.service wayland_vm.service",
                    sb, r, 180_000L);
            if (rc != 0) return "✗ 服务重启验证失败：\n" + sanitizeLog(sb.toString());
            clearLastProbe();
            return mode == 1
                    ? "✓ 内置原厂四文件已还原（1030×509、12 FPS）"
                    : "✓ 一键全屏V14 刷入完成；帧率保持不变";
        } catch (Throwable t) {
            return "✗ 异常：" + sanitizeLog(t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            try { runL6(s, ctx, "clean-input", r); } catch (Throwable ignored) {}
            for (java.io.File tmp : new java.io.File[]{ias, kzb, vmd, svc}) {
                if (tmp != null && tmp.exists()) {
                    try { tmp.delete(); } catch (Throwable ignored) {}
                }
            }
            FLASH_BUSY.set(false);
        }
    }

    private static java.io.File extract(android.content.Context ctx, String asset, java.io.File dst) throws Exception {
        byte[] b = new byte[65536];
        int n;
        try (java.io.InputStream in = ctx.getAssets().open("hs5flash/" + asset);
             java.io.OutputStream out = new java.io.FileOutputStream(dst)) {
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        return dst;
    }

    private static java.io.File buildOriginalKzb(android.content.Context ctx, java.io.File stable,
                                                 java.io.File dst) throws Exception {
        java.io.File xorTmp = new java.io.File(ctx.getCacheDir(), "xor.tmp");
        try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(
                     new java.io.FileInputStream(extract(ctx, "dashboard_main_original_xor.gzbin", xorTmp)));
             java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
             java.io.FileInputStream st = new java.io.FileInputStream(stable)) {
            byte[] a = new byte[65536], c = new byte[65536];
            while (true) {
                int i = 0;
                while (i < 65536) {
                    int rr = st.read(a, i, 65536 - i);
                    if (rr < 0) break;
                    i += rr;
                }
                int j = 0;
                while (j < 65536) {
                    int rr = gz.read(c, j, 65536 - j);
                    if (rr < 0) break;
                    j += rr;
                }
                if (i != j) throw new IllegalStateException("KZB 差分长度不一致");
                if (i == 0) break;
                for (int k = 0; k < i; k++) a[k] ^= c[k];
                out.write(a, 0, i);
            }
            return dst;
        } finally {
            if (xorTmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                xorTmp.delete();
            }
        }
    }

    private static String sha256(java.io.File f) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) md.update(b, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x & 255));
        return sb.toString();
    }

    public static void cleanLegacyBackups(android.content.Context ctx, Object s,
                                          GuestSoftApLauncher.Reporter r) {
        cleanLegacyBackupsResult(ctx, s, r);
    }

    /**
     * 返回清理是否真的成功（入参缺失 / 返回码非 0 / 抛异常都是 false）。
     * 参照实现 RunnableC0007d0 case 1：失败时记「旧版备份清理未完成：<原因>」、弹「备份清理未完成」，
     * 只有成功才显示结果。v2 改前返回 void，工具页无论成败都追加「✓ 已执行旧版冗余备份清理」。
     */
    public static boolean cleanLegacyBackupsResult(android.content.Context ctx, Object s,
                                                   GuestSoftApLauncher.Reporter r) {
        if (ctx == null || s == null) return false;
        try {
            StringBuilder out = new StringBuilder();
            int rc = runL6Out(s, ctx, "maintain-report", out, r);
            if (out.length() > 0 && r != null) {
                for (String line : out.toString().trim().split("\\r?\\n")) {
                    r.log(line);
                }
            }
            if (r != null) {
                r.log(rc == 0 ? "✓ 旧版冗余备份清理完成" : ("✗ 清理备份返回码：" + rc));
            }
            return rc == 0;
        } catch (Throwable t) {
            if (r != null) r.log("✗ 清理备份失败：" + t.getClass().getSimpleName());
            return false;
        }
    }

    private static int runL6(Object s, android.content.Context ctx, String action,
                             GuestSoftApLauncher.Reporter r) throws Exception {
        return runL6Out(s, ctx, action, new StringBuilder(), r);
    }

    private static int runL6Out(Object s, android.content.Context ctx, String action,
                                StringBuilder out, GuestSoftApLauncher.Reporter r) throws Exception {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream in = ctx.getAssets().open("hs5flash/cluster_storage.sh")) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
        }
        String script = new String(buf.toByteArray(), "UTF-8");
        String esc = "'" + script.replace("'", "'\"'\"'") + "'";
        // 参照实现 AbstractC0042x：hs5-files 各步都是 60000L（改前走 exec2 默认的 120000ms，远端卡死时每步多等 60 秒）
        return GuestSoftApLauncher.exec2(s, "sh -c " + esc + " hs5-files " + action, out, r, STEP_TIMEOUT_MS);
    }

    private static int exec2q(Object s, String cmd, StringBuilder sb) {
        return GuestSoftApLauncher.exec2(s, cmd, sb, null);
    }

    private static void upload(Object s, java.io.File f, String remote,
                               GuestSoftApLauncher.Reporter r) throws Exception {
        Object ch = null;
        java.io.FileInputStream fin = null;
        try {
            ch = invoke(s, "openChannel", "exec");
            invoke(ch, "setCommand", "cat > " + remote);
            java.io.ByteArrayOutputStream errBuf = new java.io.ByteArrayOutputStream();
            invoke(ch, "setErrStream", errBuf);
            fin = new java.io.FileInputStream(f);
            invoke(ch, "setInputStream", fin);
            // 参照实现 B0.d:110 channelExec.connect(5000)；上传等待 120000ms 与参照实现 B0.d:113 一致
            invoke(ch, "connect", Integer.valueOf(CHANNEL_CONNECT_TIMEOUT_MS));
            long deadline = android.os.SystemClock.elapsedRealtime() + 120000L;
            while (!((Boolean) invoke(ch, "isClosed")).booleanValue()) {
                if (android.os.SystemClock.elapsedRealtime() > deadline) {
                    throw new IllegalStateException("上传超时：" + f.getName());
                }
                Thread.sleep(50);
            }
            int code = ((Integer) invoke(ch, "getExitStatus")).intValue();
            if (code != 0) {
                throw new IllegalStateException("上传失败 " + f.getName() + " exit=" + code);
            }
            r.log("✓ 已上传 " + f.getName() + "（" + f.length() + " 字节）");
        } finally {
            if (fin != null) {
                try { fin.close(); } catch (Throwable ignored) {}
            }
            if (ch != null) {
                try { invoke(ch, "disconnect"); } catch (Throwable ignored) {}
            }
        }
    }

    private SosFlashChannel() {
    }
}
