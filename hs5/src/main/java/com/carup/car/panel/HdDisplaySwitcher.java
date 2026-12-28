package com.carup.car.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.carup.car.wireless.GuestSoftApLauncher;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/**
 * 独立高清切换（参照实现 AbstractC0008e/C0002b 同机制复刻，去授权）。
 *
 * 机制（工具输出实证）：
 *  setprop debug.hwc.nested-display.width/height → getprop 回读校验
 *  → setprop ctl.restart surfaceflinger → 轮询 init.svc.surfaceflinger=running
 * 原值备份在 prefs carplay_display_backup（与参照实现同名同键，可互通恢复）。
 *
 * 与仪表全屏 V14 的区别：本功能只改 Android Guest 的嵌套显示属性，不碰 SOS 域
 * 四文件，不需要 SSH；失败时给出明确权限原因（普通 App 受 SELinux 限制时）。
 */
public final class HdDisplaySwitcher {

    private static final String TAG = "CARUP-HD";
    public static final String PREFS = "carplay_display_backup";
    public static final String KEY_AUTO_HD = "auto_apply_hd";
    public static final String KEY_REAPPLY_BOOT = "reapply_on_boot";
    public static final String KEY_PENDING = "display_change_pending_v2";
    public static final String KEY_FAILURE = "display_change_failure_v2";
    public static final String KEY_BOOT_ID = "display_change_boot_v3";
    public static final String ACTION_DISPLAY_STARTUP_DONE = "com.carup.car.action.DISPLAY_STARTUP_DONE";
    private static final Object DISPLAY_LOCK = new Object();
    private static final String PROP_W = "debug.hwc.nested-display.width";
    private static final String PROP_H = "debug.hwc.nested-display.height";
    private static final String TARGET_W = "1920";
    private static final String TARGET_H = "720";
    private static final String DEFAULT_W = "1030";
    private static final String DEFAULT_H = "509";

    private HdDisplaySwitcher() {
    }

    /** 检查是否触发上次尺寸切换未完成保护锁（对齐参照实现 DisplayStartupService + AbstractC0008e）。 */
    public static boolean isPendingGuardTriggered(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_PENDING, false);
    }

    /**
     * 参照实现 AbstractC0008e.j/l 同款：开机读取实际显示状态，跨启动的旧 pending 标记自动清除。
     * 同一次启动内（boot_id 相同）只有实际已是 1920×720 或已回到备份原值才清；
     * 跨启动（boot_id 不同）一律视为旧标记清除，避免永久卡在保护锁。
     */
    public static void reconcilePendingOnBoot(Context ctx, GuestSoftApLauncher.Reporter r) {
        synchronized (DISPLAY_LOCK) {
            if (ctx == null || !isPendingGuardTriggered(ctx)) {
                return;
            }
            SharedPreferences p = ctx.getSharedPreferences(PREFS, 0);
            String curBoot = readBootId();
            String storedBoot = p.getString(KEY_BOOT_ID, "");
            String curW = safeGetProp(PROP_W);
            String curH = safeGetProp(PROP_H);
            int[] metrics = readClusterMetrics(ctx);
            if (metrics == null || metrics[0] <= 0 || metrics[1] <= 0) {
                // 参照实现 AbstractC0008e.l 同款：读不到实际尺寸时保持保护锁，不误清
                if (r != null) r.log("显示尺寸暂不可读，保留上次中断标记");
                return;
            }
            boolean atTarget = TARGET_W.equals(curW) && TARGET_H.equals(curH)
                    && metrics[0] == 1920 && metrics[1] == 720;
            int targetDispW = p.getInt("display_target_display_width_v3", -1);
            int targetDispH = p.getInt("display_target_display_height_v3", -1);
            String targetPropW = p.getString("display_target_width_v3", TARGET_W);
            String targetPropH = p.getString("display_target_height_v3", TARGET_H);
            boolean atRecordedTarget = targetPropW.equals(curW) && targetPropH.equals(curH)
                    && targetDispW > 0 && targetDispH > 0
                    && metrics[0] == targetDispW && metrics[1] == targetDispH;
            boolean atBackup = p.getBoolean("has_backup", false)
                    && p.getString("width", "").equals(curW)
                    && p.getString("height", "").equals(curH)
                    && p.getInt("display_width", -1) == metrics[0]
                    && p.getInt("display_height", -1) == metrics[1];
            boolean sameBoot = !storedBoot.isEmpty() && !curBoot.isEmpty()
                    && storedBoot.equals(curBoot);
            boolean hasRecordedTarget = targetDispW > 0 && targetDispH > 0;
            if (!sameBoot || atTarget || atRecordedTarget || (!hasRecordedTarget && atBackup)) {
                clearPending(ctx);
                if (r != null) {
                    r.log("已读取实际显示状态，清除旧中断标记（boot="
                            + (sameBoot ? "same" : "changed") + "，当前 "
                            + (curW.isEmpty() ? "默认" : curW) + "×"
                            + (curH.isEmpty() ? "默认" : curH) + "）");
                }
            }
        }
    }

    private static boolean isAutoHdOn(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, 0);
        return sp.getBoolean(KEY_AUTO_HD, false) || sp.getBoolean(KEY_REAPPLY_BOOT, false);
    }

    private static void clearPending(Context ctx) {
        ctx.getSharedPreferences(PREFS, 0).edit()
                .putBoolean(KEY_PENDING, false)
                .remove(KEY_FAILURE)
                .remove(KEY_BOOT_ID)
                .remove("display_target_width_v3")
                .remove("display_target_height_v3")
                .remove("display_target_display_width_v3")
                .remove("display_target_display_height_v3")
                .commit();
    }

    /**
     * 参照实现 DisplayStartupService.a() 同款开机自动全屏：
     * 开关 → 3110 校验 → pending 对账 → 已是 1920 跳过 → 应用。
     * 返回 true 表示显示/软件尚未就绪，调用方在 120s 窗口内每 5s 重试。
     */
    public static boolean autoApplyOnBoot(Context ctx, GuestSoftApLauncher.Reporter r) {
        synchronized (DISPLAY_LOCK) {
            if (ctx == null) {
                return false;
            }
            if (!isAutoHdOn(ctx)) {
                if (r != null) r.log("自动全屏已关闭，跳过");
                return false;
            }
            Hs5FirmwareCheck.Result fw;
            try {
                fw = Hs5FirmwareCheck.detect(ctx);
            } catch (Throwable t) {
                if (r != null) r.log("自动全屏跳过：固件检测失败");
                return false;
            }
            if (!fw.isStrict3110) {
                if (r != null) r.log("自动全屏跳过：" + fw.non3110BlockMessage("开机自动全屏"));
                return false;
            }
            reconcilePendingOnBoot(ctx, r);
            if (isPendingGuardTriggered(ctx)) {
                if (r != null) r.log("上次尺寸操作未完成，本次跳过自动刷新；可手动应用或恢复");
                return false;
            }
            if (!displayServiceReady(ctx)) {
                if (r != null) r.log("显示或软件检测暂未就绪，等待下一次只读检查");
                return true;
            }
            if (isTargetState(ctx)) {
                clearPending(ctx);
                if (r != null) r.log("已是 1920×720，跳过刷新");
                return false;
            }
            String res = apply1920(ctx, r);
            com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                    com.carup.car.cluster.IncidentArchiveManager.CAT_DISPLAY,
                    "autoApplyOnBoot -> " + res);
            if (r != null) r.log("自动全屏结果：" + res);
            return false;
        }
    }

    /** 参照实现 C0006d.b() 同款：属性与实际显示尺寸都必须是 1920×720。 */
    private static boolean isTargetState(Context ctx) {
        if (!TARGET_W.equals(safeGetProp(PROP_W)) || !TARGET_H.equals(safeGetProp(PROP_H))) {
            return false;
        }
        int[] m = readClusterMetrics(ctx);
        return m != null && m[0] == 1920 && m[1] == 720;
    }

    /**
     * 参照实现 CallableC0000a + C0040v.b 同款：先 DisplayManager 找 "Cluster-Display"
     * 的 physicalWidth/Height，失败再解析 `dumpsys display` 的 DisplayDeviceInfo。
     */
    public static int[] readClusterMetrics(Context ctx) {
        MetricsResult api = readMetricsResultFromDisplayManager(ctx);
        if (api.multipleMatch) {
            return null;
        }
        if (api.metrics != null) {
            return api.metrics;
        }
        return readMetricsFromDumpsys();
    }

    private static final class MetricsResult {
        final boolean multipleMatch;
        final int[] metrics;
        MetricsResult(boolean multipleMatch, int[] metrics) {
            this.multipleMatch = multipleMatch;
            this.metrics = metrics;
        }
    }

    private static MetricsResult readMetricsResultFromDisplayManager(Context ctx) {
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager) ctx.getSystemService(
                            Context.DISPLAY_SERVICE);
            if (dm == null) {
                return new MetricsResult(false, null);
            }
            int matchCount = 0;
            int[] found = null;
            for (android.view.Display d : dm.getDisplays()) {
                if (d != null && d.isValid() && d.getDisplayId() > 0
                        && "Cluster-Display".equals(d.getName())) {
                    android.view.Display.Mode m = d.getMode();
                    if (m != null && m.getPhysicalWidth() > 0 && m.getPhysicalHeight() > 0) {
                        matchCount++;
                        found = new int[]{m.getPhysicalWidth(), m.getPhysicalHeight()};
                    }
                }
            }
            if (matchCount > 1) {
                Log.w(TAG, "duplicate Cluster-Display detected (" + matchCount + "), rejecting ambiguous metrics");
                return new MetricsResult(true, null);
            }
            return new MetricsResult(false, found);
        } catch (Throwable ignored) {
        }
        return new MetricsResult(false, null);
    }

    private static int[] readMetricsFromDumpsys() {
        Process p = null;
        try {
            p = new ProcessBuilder("dumpsys", "display").redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 1024 * 1024) {
                        break;
                    }
                }
            }
            waitBounded(p, 4000L);
            String out = sb.toString();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "DisplayDeviceInfo\\s*\\{\\s*\"([^\"\\r\\n]+)\"\\s*:\\s*").matcher(out);
            int[] first = null;
            while (m.find()) {
                if (!"Cluster-Display".equals(m.group(1))) {
                    continue;
                }
                java.util.regex.Matcher r = java.util.regex.Pattern.compile(
                        "(?:uniqueId\\s*=\\s*\"[^\"\\r\\n]*\"\\s*,\\s*)?(\\d+)\\s*[x×]\\s*(\\d+)")
                        .matcher(out);
                r.region(m.end(), out.length());
                if (r.lookingAt()) {
                    int w = Integer.parseInt(r.group(1));
                    int h = Integer.parseInt(r.group(2));
                    if (w > 0 && h > 0) {
                        if (first == null) {
                            first = new int[]{w, h};
                        } else if (first[0] != w || first[1] != h) {
                            Log.w(TAG, "conflicting dumpsys Cluster-Display sizes: "
                                    + first[0] + "x" + first[1] + " vs " + w + "x" + h);
                            return null;
                        }
                    }
                }
            }
            return first;
        } catch (InterruptedException e) {
            // 等 dumpsys 时被中断不能把中断标志吞掉，后面的预算检查点靠它停下。
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
        } finally {
            destroyQuietly(p);
        }
        return null;
    }

    /** 参照实现 DisplayStartupService 同款就绪判定：DisplayManager 优先，读取到有效仪表尺寸即就绪。 */
    private static boolean displayServiceReady(Context ctx) {
        int[] m = readClusterMetrics(ctx);
        return m != null && m[0] > 0 && m[1] > 0;
    }

    public static String lastFailureReason(Context ctx) {
        if (ctx == null) return "";
        String s = ctx.getSharedPreferences(PREFS, 0).getString(KEY_FAILURE, "");
        return s == null ? "" : s;
    }

    private static String readBootId() {
        try (BufferedReader br = new BufferedReader(
                new java.io.FileReader("/proc/sys/kernel/random/boot_id"))) {
            String line = br.readLine();
            if (line != null && line.trim().matches("[0-9a-fA-F-]{36}")) {
                return line.trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 最近一次读到的实际 Cluster-Display 尺寸文本（如 "1920 × 720"）；读不到时保持上一次的值。 */
    private static volatile String cachedActual;

    static String actualText(int[] m) {
        return m == null ? null : m[0] + " × " + m[1];
    }

    static String currentLine(String props, String actual) {
        return props + "（实际 " + (actual == null ? "未读到" : actual) + "）";
    }

    private static String propsLine() {
        String w = safeGetProp(PROP_W);
        String h = safeGetProp(PROP_H);
        return (w.isEmpty() && h.isEmpty())
                ? "系统默认"
                : (w.isEmpty() ? "?" : w) + " × " + (h.isEmpty() ? "?" : h);
    }

    /**
     * 当前嵌套显示分辨率 + 实际 Cluster-Display 尺寸（参照实现 C0006d.c 同款展示）。
     * DisplayManager 取不到时回落 dumpsys、最多等 4 秒，只能在后台线程调用。
     */
    public static String current(Context ctx) {
        String props = propsLine();
        String actual = actualText(readClusterMetrics(ctx));
        if (actual != null) {
            cachedActual = actual;
        }
        return currentLine(props, actual);
    }

    /**
     * 不阻塞的版本——属性现读（两次 SystemProperties.get），实际尺寸取最近一次
     * {@link #current(Context)} 读到的值；进程内还没读到过时显示「未读到」。
     */
    public static String currentCached(Context ctx) {
        return currentLine(propsLine(), cachedActual);
    }

    /** 进程内是否读到过实际尺寸（没读到时工具页再到后台补读一次）。 */
    public static boolean hasCachedActual() {
        return cachedActual != null;
    }

    /** 应用 1920×720（含严格 3110 校验、有效副屏前置校验、原值备份、防循环黑屏锁、失败自动回滚、回读校验、surfaceflinger 重启与就绪轮询）。 */
    public static String apply1920(Context ctx, GuestSoftApLauncher.Reporter r) {
        synchronized (DISPLAY_LOCK) {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS, 0);
            String backupW = prefs.getString("width", "");
            String backupH = prefs.getString("height", "");
            boolean hasBackup = prefs.getBoolean("has_backup", false);
            String prevW = safeGetProp(PROP_W);
            String prevH = safeGetProp(PROP_H);
            try {
                Hs5FirmwareCheck.Result fw = Hs5FirmwareCheck.detect(ctx);
                if (!fw.isStrict3110) {
                    return "✗ 安全拦截：" + fw.non3110BlockMessage("中控高清 1920×720 切换");
                }
                if (isTargetState(ctx)) {
                    return "✓ 已是 1920×720，无需切换（当前：" + current(ctx) + "）";
                }
                int[] oldMetrics = readClusterMetrics(ctx);
                if (oldMetrics == null || oldMetrics[0] <= 0 || oldMetrics[1] <= 0) {
                    return "✗ 安全拦截：未检测到唯一有效的 Cluster-Display 副屏，未修改任何显示属性";
                }
                if (!hasBackup) {
                    SharedPreferences.Editor ed = prefs.edit()
                            .putBoolean("has_backup", true)
                            .putString("width", prevW)
                            .putString("height", prevH)
                            .putInt("display_width", oldMetrics[0])
                            .putInt("display_height", oldMetrics[1]);
                    if (!ed.commit()) {
                        return "✗ 备份写入失败，未修改显示";
                    }
                    backupW = prevW;
                    backupH = prevH;
                    if (r != null) {
                        r.log("已备份原属性：" + (prevW.isEmpty() ? "默认" : prevW)
                                + " × " + (prevH.isEmpty() ? "默认" : prevH)
                                + "，实际 " + oldMetrics[0] + "×" + oldMetrics[1]);
                    }
                }
                prefs.edit()
                        .putBoolean(KEY_PENDING, true)
                        .putString(KEY_BOOT_ID, readBootId())
                        .putString("display_target_width_v3", TARGET_W)
                        .putString("display_target_height_v3", TARGET_H)
                        .putInt("display_target_display_width_v3", 1920)
                        .putInt("display_target_display_height_v3", 720)
                        .putString(KEY_FAILURE, "上次尺寸操作待确认")
                        .commit();
                // 参照实现 AbstractC0008e.a（:19-40）：写属性并回读共用 6000ms（w0），单条取 min(3000, 剩余)
                PropBudget budget = PropBudget.start(System.nanoTime(), PropBudget.TOTAL_MS);
                if (!setAndVerify(PROP_W, TARGET_W, r, budget) || !setAndVerify(PROP_H, TARGET_H, r, budget)) {
                    rollbackPropsQuietly(prevW, prevH);
                    String msg = propWriteFailureMessage(budget,
                            "属性写入被拒（普通 App 可能无 setprop 权限，需车机特权环境）");
                    prefs.edit().putBoolean(KEY_PENDING, true).putString(KEY_FAILURE, msg).commit();
                    return "✗ " + msg + "（已回滚原属性）";
                }
                if (r != null) r.log("nested-display 属性已置 1920×720，重启 surfaceflinger…");
                if (!restartSurfaceFlinger(r)) {
                    rollbackPropsQuietly(prevW, prevH);
                    String msg = "重启 surfaceflinger 失败或 12s 未恢复 running";
                    prefs.edit().putBoolean(KEY_PENDING, true).putString(KEY_FAILURE, msg).commit();
                    return "✗ " + msg + "（已回滚原属性）";
                }
                // 参照实现 C0002b.a 同款：轮询实际显示尺寸必须达到 1920×720，否则回滚
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                boolean verified = false;
                while (System.nanoTime() < deadline) {
                    if (isTargetState(ctx)) {
                        verified = true;
                        break;
                    }
                    Thread.sleep(500L);
                }
                if (!verified) {
                    rollbackPropsQuietly(prevW, prevH);
                    String msg = "显示尺寸校验未通过（当前 " + current(ctx) + "），原显示属性已恢复；未再次刷新显示服务";
                    if (r != null) r.log(msg);
                    prefs.edit().putBoolean(KEY_PENDING, true)
                            .putString(KEY_FAILURE, msg).commit();
                    return "✗ " + msg;
                }
                clearPending(ctx);
                com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                        com.carup.car.cluster.IncidentArchiveManager.CAT_DISPLAY,
                        "apply1920 OK " + current(ctx));
                return "✓ 已切换为 1920×720（当前：" + current(ctx) + "）";
            } catch (Throwable t) {
                Log.w(TAG, "apply failed", t);
                rollbackPropsQuietly(hasBackup ? backupW : prevW, hasBackup ? backupH : prevH);
                String msg = t.getClass().getSimpleName() + " " + t.getMessage();
                try {
                    prefs.edit()
                            .putBoolean(KEY_PENDING, true)
                            .putString(KEY_FAILURE, "切换异常已回滚原属性：" + msg)
                            .commit();
                } catch (Throwable ignored) {
                }
                return "✗ 切换失败：" + msg;
            }
        }
    }

    /**
     * 参照实现的仪表包 w0（w0.java:8-23）：一段流程共用的截止时间。单条命令取 min(上限, 剩余)；
     * 剩余 <= 0 即预算用尽（参照实现抛 IllegalStateException("显示尺寸操作超时，已停止等待")）。
     */
    static final class PropBudget {
        /** AbstractC0008e.java:21：new w0(6000L)。 */
        static final long TOTAL_MS = 6000L;
        /** AbstractC0008e.java:279：w0Var.a(3000L)。 */
        static final long PER_COMMAND_MS = 3000L;
        /** w0.java:22。 */
        static final String EXHAUSTED_MESSAGE = "显示尺寸操作超时，已停止等待";

        private final long startNanos;
        private final long totalMs;
        private boolean commandTimedOut;

        private PropBudget(long startNanos, long totalMs) {
            this.startNanos = startNanos;
            this.totalMs = totalMs;
        }

        static PropBudget start(long nowNanos, long totalMs) {
            return new PropBudget(nowNanos, totalMs);
        }

        /** 参照实现 w0.a(j)：剩余 > 0 → min(剩余, capMs)；否则 0（预算用尽，调用方不得再起进程）。 */
        long allowance(long nowNanos, long capMs) {
            long elapsedMs = (nowNanos - startNanos) / 1_000_000L;
            long remainingMs = totalMs - elapsedMs;
            return remainingMs <= 0L ? 0L : Math.min(remainingMs, capMs);
        }

        /** w0（字节码 77-82）：线程被中断时抛的消息。 */
        static final String CANCELLED_MESSAGE = "操作已取消";

        /**
         * 参照实现 w0（字节码 37-82） a(long) 第一步查线程中断，被中断即抛
         * InterruptedException("操作已取消")。显示启动服务 onDestroy → shutdownNow() 之后，
         * 流程靠这一步停下；v2 改前只算剩余时间，已经越过的检查点不会再停。
         */
        long allowanceOrCancel(long nowNanos, long capMs) throws InterruptedException {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException(CANCELLED_MESSAGE);
            }
            return allowance(nowNanos, capMs);
        }

        /** 参照实现 w0.a 抛「显示尺寸操作超时」或 AbstractC0042x.r（:428）抛「执行超时」。 */
        boolean timedOut(long nowNanos) {
            return commandTimedOut || allowance(nowNanos, PER_COMMAND_MS) <= 0L;
        }

        void noteCommandTimedOut() {
            commandTimedOut = true;
        }
    }

    /** 写属性阶段失败的原因：超时用参照实现原文（w0.java:22），否则是写入被拒。 */
    static String propWriteFailureMessage(PropBudget budget, String rejectedMessage) {
        return budget.timedOut(System.nanoTime()) ? PropBudget.EXHAUSTED_MESSAGE : rejectedMessage;
    }

    /**
     * 参照实现 e.1（字节码 495-529）（e.d 的 catch）：先 Thread.interrupted() 清掉中断标志再写回原属性，
     * 回滚结束后把标志补回去。不清的话，被取消那一次的回滚会立刻再被中断，属性停在半写状态。
     */
    private static void rollbackPropsQuietly(String w, String h) {
        boolean interrupted = Thread.interrupted();
        try {
            if (w != null) safeSetProp(PROP_W, w);
            if (h != null) safeSetProp(PROP_H, h);
        } catch (Throwable ignored) {
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** 校验是否有合法的原尺寸备份（空属性值 "" 代表系统默认，只要 has_backup=true 即合法）。 */
    public static boolean isRestoreBackupAvailable(boolean hasBackup) {
        return hasBackup;
    }

    /** 还原备份的原属性（含空属性系统默认备份、崩溃保护锁与失败回滚，保留原厂备份不删除）。 */
    public static String restore(Context ctx, GuestSoftApLauncher.Reporter r) {
        synchronized (DISPLAY_LOCK) {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS, 0);
            String prevW = safeGetProp(PROP_W);
            String prevH = safeGetProp(PROP_H);
            try {
                Hs5FirmwareCheck.Result fw = Hs5FirmwareCheck.detect(ctx);
                if (!fw.isStrict3110) {
                    return "✗ 安全拦截：" + fw.non3110BlockMessage("中控显示分辨率还原");
                }
                boolean hasBackup = prefs.getBoolean("has_backup", false);
                if (!isRestoreBackupAvailable(hasBackup)) {
                    // 参照实现 AbstractC0008e.m 同款：没有原尺寸备份时拒绝还原，绝不硬写 1030×509
                    return "✗ 未找到原显示尺寸备份，未修改（3090/3092 原厂尺寸可能不是 1030×509）";
                }
                String w = prefs.getString("width", "");
                String h = prefs.getString("height", "");
                if (w == null) w = "";
                if (h == null) h = "";
                int bw = prefs.getInt("display_width", -1);
                int bh = prefs.getInt("display_height", -1);
                int targetDispW = bw > 0 ? bw : Integer.parseInt(DEFAULT_W);
                int targetDispH = bh > 0 ? bh : Integer.parseInt(DEFAULT_H);
                prefs.edit()
                        .putBoolean(KEY_AUTO_HD, false)
                        .putBoolean(KEY_REAPPLY_BOOT, false)
                        .putBoolean(KEY_PENDING, true)
                        .putString(KEY_BOOT_ID, readBootId())
                        .putString("display_target_width_v3", w)
                        .putString("display_target_height_v3", h)
                        .putInt("display_target_display_width_v3", targetDispW)
                        .putInt("display_target_display_height_v3", targetDispH)
                        .putString(KEY_FAILURE, "上次还原操作待确认")
                        // 参照实现 AbstractC0008e.java:252：还原时把信号源键写回 BOX
                        .putString("casting_source_v1", "BOX")
                        .commit();
                int[] curMetrics = readClusterMetrics(ctx);
                boolean alreadyProps = safeGetProp(PROP_W).equals(w) && safeGetProp(PROP_H).equals(h);
                boolean alreadyMetrics = curMetrics != null
                        && curMetrics[0] == targetDispW && curMetrics[1] == targetDispH;
                if (!alreadyProps || !alreadyMetrics) {
                    // 参照实现 AbstractC0008e.m → d → C0002b.a → a(str, str2)：同样共用 6000ms
                    PropBudget budget = PropBudget.start(System.nanoTime(), PropBudget.TOTAL_MS);
                    if (!setAndVerify(PROP_W, w, r, budget) || !setAndVerify(PROP_H, h, r, budget)) {
                        rollbackPropsQuietly(prevW, prevH);
                        String msg = propWriteFailureMessage(budget, "还原属性写入被拒（权限不足）");
                        prefs.edit().putBoolean(KEY_PENDING, true).putString(KEY_FAILURE, msg).commit();
                        return "✗ " + msg + "（已回滚）";
                    }
                    if (!restartSurfaceFlinger(r)) {
                        rollbackPropsQuietly(prevW, prevH);
                        String msg = "还原重启 surfaceflinger 失败或超时";
                        prefs.edit().putBoolean(KEY_PENDING, true).putString(KEY_FAILURE, msg).commit();
                        return "✗ " + msg + "（已回滚）";
                    }
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                    boolean verified = false;
                    while (System.nanoTime() < deadline) {
                        int[] m = readClusterMetrics(ctx);
                        boolean propsOk = safeGetProp(PROP_W).equals(w) && safeGetProp(PROP_H).equals(h);
                        boolean metricOk = (m != null && m[0] == targetDispW && m[1] == targetDispH);
                        if (propsOk && metricOk) {
                            verified = true;
                            break;
                        }
                        Thread.sleep(500L);
                    }
                    if (!verified) {
                        rollbackPropsQuietly(prevW, prevH);
                        String msg = "还原尺寸校验未通过（期望 " + targetDispW + "×" + targetDispH
                                + "，当前 " + current(ctx) + "），原显示属性已恢复；未再次刷新显示服务";
                        if (r != null) r.log(msg);
                        prefs.edit().putBoolean(KEY_PENDING, true).putString(KEY_FAILURE, msg).commit();
                        return "✗ " + msg;
                    }
                }
                // 保留原始 has_backup/width/height 档案以支持重复切换与还原，仅清除中断标记
                prefs.edit()
                        .putBoolean(KEY_PENDING, false)
                        .remove(KEY_FAILURE)
                        .remove(KEY_BOOT_ID)
                        .remove("display_target_width_v3")
                        .remove("display_target_height_v3")
                        .remove("display_target_display_width_v3")
                        .remove("display_target_display_height_v3")
                        .commit();
                com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                        com.carup.car.cluster.IncidentArchiveManager.CAT_DISPLAY,
                        "restore OK " + current(ctx));
                return "✓ 已还原（当前：" + current(ctx) + "），已同步关闭开机自动高清并保留原厂备份";
            } catch (Throwable t) {
                Log.w(TAG, "restore failed", t);
                rollbackPropsQuietly(prevW, prevH);
                try {
                    prefs.edit()
                            .putBoolean(KEY_PENDING, true)
                            .putString(KEY_FAILURE, "还原异常：" + t.getClass().getSimpleName() + " " + t.getMessage())
                            .commit();
                } catch (Throwable ignored) {
                }
                return "✗ 还原失败：" + t.getClass().getSimpleName() + " " + t.getMessage();
            }
        }
    }

    /**
     * 写一条属性并回读。budget 是写属性阶段的共用截止时间，单条取 min(3000, 剩余)（参照实现 AbstractC0008e.n：w0Var.a(3000L)）；
     * 预算用尽返回 false，由调用方走现有的失败回滚。
     */
    private static boolean setAndVerify(String prop, String value,
                                        GuestSoftApLauncher.Reporter r, PropBudget budget)
            throws InterruptedException {
        long timeoutMs = budget.allowanceOrCancel(System.nanoTime(), PropBudget.PER_COMMAND_MS);
        if (timeoutMs <= 0L) {
            return false;
        }
        String err = safeSetProp(prop, value, timeoutMs);
        if (err != null) {
            if (CANCELLED.equals(err)) {
                throw new InterruptedException(PropBudget.CANCELLED_MESSAGE);
            }
            if ("timeout".equals(err)) budget.noteCommandTimedOut();
            if (r != null) r.log("setprop " + prop + " 失败：" + err);
            return false;
        }
        timeoutMs = budget.allowanceOrCancel(System.nanoTime(), PropBudget.PER_COMMAND_MS);
        if (timeoutMs <= 0L) {
            return false;
        }
        String actual = safeGetProp(prop, timeoutMs);
        if (!value.equals(actual)) {
            if (r != null) r.log("回读校验失败：期望 " + (value.isEmpty() ? "空" : value) + " 实际 " + (actual.isEmpty() ? "空" : actual));
            return false;
        }
        return true;
    }

    private static boolean restartSurfaceFlinger(GuestSoftApLauncher.Reporter r)
            throws InterruptedException {
        String err = safeSetProp("ctl.restart", "surfaceflinger");
        if (CANCELLED.equals(err)) {
            // 参照实现 e.n 的第一条命令同样先过 w0.a（中断检查）：被取消就不再重启显示服务，交给上层回滚。
            throw new InterruptedException(PropBudget.CANCELLED_MESSAGE);
        }
        if (err != null) {
            if (r != null) r.log("ctl.restart 被拒（" + err + "），无法重启显示服务");
            return false;
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime() < deadline) {
            Thread.sleep(500);
            if ("running".equals(safeGetProp("init.svc.surfaceflinger").trim())) {
                if (r != null) r.log("surfaceflinger 已恢复 running");
                return true;
            }
        }
        if (r != null) r.log("surfaceflinger 就绪等待超时（12s）");
        return false;
    }

    // ---- 属性读写：先 ProcessBuilder（参照实现同路径），失败再反射 SystemProperties ----

    /** safeSetProp / setAndVerify 在线程已中断时用的失败标记。 */
    static final String CANCELLED = "cancelled";

    private static String safeSetProp(String key, String value) {
        return safeSetProp(key, value, 5000L);
    }

    /**
     * timeoutMs 是本条命令的等待上限：写属性阶段传 min(3000, 剩余)，其余调用点传原值 5000。
     * timeoutMs <= 0 表示阶段预算已用尽，不再起进程。进程结束后才读输出，命令卡死时不会无限等待。
     *
     * <p>线程已带中断标志（显示启动服务已销毁）时直接返回 {@link #CANCELLED}，
     * 不起进程、不走反射；进程起来之后才被中断的，恢复中断标志后同样返回 CANCELLED。
     */
    static String safeSetProp(String key, String value, long timeoutMs) {
        if (timeoutMs <= 0L) {
            return "timeout";
        }
        if (Thread.currentThread().isInterrupted()) {
            return CANCELLED;
        }
        Process p = null;
        try {
            p = new ProcessBuilder("setprop", key, value)
                    .redirectErrorStream(true).start();
            int code = waitBounded(p, timeoutMs);
            if (code == 0) {
                return null;
            }
            if (code == Integer.MIN_VALUE) {
                return "timeout";
            }
            // 回退反射
            return reflectSet(key, value, readAll(p));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CANCELLED;
        } catch (Throwable t) {
            return reflectSet(key, value, t.getClass().getSimpleName());
        } finally {
            destroyQuietly(p);
        }
    }

    private static String reflectSet(String key, String value, String firstError) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method set = sp.getDeclaredMethod("set", String.class, String.class);
            set.setAccessible(true);
            set.invoke(null, key, value);
            return null;
        } catch (Throwable t) {
            return firstError + " / reflect: " + t.getClass().getSimpleName();
        }
    }

    private static String safeGetProp(String key) {
        return safeGetProp(key, 5000L);
    }

    private static String safeGetProp(String key, long timeoutMs) {
        // 优先反射 SystemProperties.get（零 fork、零主线程卡顿），失败再回退 getprop
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getDeclaredMethod("get", String.class);
            get.setAccessible(true);
            Object v = get.invoke(null, key);
            if (v != null) {
                return String.valueOf(v).trim();
            }
        } catch (Throwable ignored) {
        }
        Process p = null;
        try {
            if (timeoutMs <= 0L) {
                return "";
            }
            p = new ProcessBuilder("getprop", key)
                    .redirectErrorStream(true).start();
            if (waitBounded(p, timeoutMs) == 0) {
                return readAll(p).trim();
            }
        } catch (Throwable ignored) {
        } finally {
            destroyQuietly(p);
        }
        return "";
    }

    private static int waitBounded(Process p, long timeoutMs) throws InterruptedException {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                return Integer.MIN_VALUE;
            }
            return p.exitValue();
        }
        return p.waitFor();
    }

    private static void destroyQuietly(Process p) {
        if (p == null) return;
        try { p.getOutputStream().close(); } catch (Throwable ignored) {}
        try { p.getInputStream().close(); } catch (Throwable ignored) {}
        try { p.getErrorStream().close(); } catch (Throwable ignored) {}
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                p.destroyForcibly();
            } else {
                p.destroy();
            }
        } catch (Throwable ignored) {}
    }

    private static String readAll(Process p) {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(p.getInputStream()))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
