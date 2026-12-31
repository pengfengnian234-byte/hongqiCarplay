package com.carup.car.panel;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.view.Display;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 红旗 HS5 车机系统版本与硬件能力检测器（对齐参照实现 com.hs5.clustercontrol N.java / L.java + 3092/3110 固件实证）：
 *
 * 固件实证差异（hs5-fw 3110 vs 3092 sos_rootfs.img + hwcomposer.broxton.so 逐字节比对）：
 * 1. 3110（hs5y21_11_311000，东软）：
 *    - 原厂 wayland_vm.service 为 -W 1030 -H 509 -l 12，hwcomposer 默认 nested-display=1030×509；
 *    - 仪表程序为单一 /usr/bin/cluster-hmi/DashBoard_Main.kzb；
 *    - 支持：一键全屏 V14、原厂还原、中控高清 1920×720、30/12 FPS 推流帧率、360 联动、导航联动。
 * 2. 3092（hs5y22_11_309200，博泰 Qisi，3090 分支修复版）：
 *    - SOS SSH（172.30.100.11）、root 密码（/etc/shadow）、vmdisplay-wayland、wayland_vm.service 通道与 3110 完全一致；
 *    - 原厂 wayland_vm.service 已是 -W 1920 -H 720 -l 12，hwcomposer 默认已是 1920×720（原厂即全屏，无需刷 V14 或高清切换）；
 *    - 仪表为新版多 KZB 架构（c100_master.kzb / fullmap.kzb / adas.kzb，无 DashBoard_Main.kzb），禁止硬刷 3110 V14 四文件；
 *    - 支持：SOS 内网检测 + 推流帧率 30 FPS / 12 FPS 修改（原厂同样锁 12 FPS）！
 * 3. 3090（hs5y21_11_309004 东软老版或博泰版）：
 *    - 具备 ACRN SOS 通道，支持 SOS 内网检测与 30/12 FPS 推流帧率修改；
 *    - 东软单 KZB（存在 DashBoard_Main.kzb）按参照实现探针放行 V14/高清；
 *      博泰多 KZB（无 DashBoard_Main.kzb）由探针硬拦截，避免写入错误架构。
 */
public final class Hs5FirmwareCheck {

    private static final String[] VERSION_PROPS = {
            "ro.build.display.id",
            "ro.build.id",
            "ro.redstone.version"
    };
    private static final Pattern HS5_VER_PATTERN = Pattern.compile(
            "^hs5y[0-9]{2}_[0-9]+_([0-9]{4})[0-9]{2}_[0-9]+_[0-9]+(?: (?:test|release)-keys)?$");

    private static final ComponentName HQ_VEHICLE_SVC = ComponentName.unflattenFromString(
            "com.faw.hqzl3.hqvehicleservice/com.faw.hqzl3.hqvehicleservice.HQVehicleService");
    private static final ComponentName HV_CTRL_SVC = ComponentName.unflattenFromString(
            "faw.system.viewservice/faw.system.viewservice.HVCtrlService");
    private static final ComponentName QISI_SVC = ComponentName.unflattenFromString(
            "ltd.qisi.adapterservice/.QISIAdapterService");

    public static final class Result {
        /** 识别出的 4 位固件号（如 "3110" / "3092" / "3090"）或 "未识别（机型）"。 */
        public final String versionLabel;
        /** 原始属性摘要（供诊断与日志查看）。 */
        public final String rawIds;
        /** 是否严格 3110 固件（V14/高清已改为按单 KZB 探针放行，此字段仅用于 UI 标注与兼容判断）。 */
        public final boolean isStrict3110;
        /** 是否检测到博泰 Qisi 生态（3092 / 3212 / Qisi 族，原厂已默认 1920×720 且无 DashBoard_Main.kzb）。 */
        public final boolean isQisi;
        /** 是否为 3092 / hs5y22 Qisi 固件（原厂已是 1920×720 全屏，仅需 30/12 FPS 帧率通道）。 */
        public final boolean is3092Family;
        /** 是否为红旗 HS5 ACRN 车机（3110 / 3092 / 3090 / 3212），具备 SOS 172.30.100.11 与 wayland_vm 帧率通道。 */
        public final boolean isHs5SosCapable;
        /** 是否存在一汽原车 HQVehicleService（3110 / hs5y21 3090 东软族）。 */
        public final boolean hasHqVehicle;
        /** 是否存在一汽原车 HVCtrlService（方向盘实体键 / 360 视图焦点）。 */
        public final boolean hasHvCtrl;
        /** 当前设备是否检测到独立副屏（displayId > 0，例如 Cluster-Display）。 */
        public final boolean hasClusterDisplay;

        Result(String versionLabel, String rawIds, boolean isStrict3110,
               boolean isQisi, boolean is3092Family, boolean isHs5SosCapable,
               boolean hasHqVehicle, boolean hasHvCtrl, boolean hasClusterDisplay) {
            this.versionLabel = versionLabel;
            this.rawIds = rawIds;
            this.isStrict3110 = isStrict3110;
            this.isQisi = isQisi;
            this.is3092Family = is3092Family;
            this.isHs5SosCapable = isHs5SosCapable;
            this.hasHqVehicle = hasHqVehicle;
            this.hasHvCtrl = hasHvCtrl;
            this.hasClusterDisplay = hasClusterDisplay;
        }

        /** 是否具备一汽原车车辆/按键服务（东软 3110 / hs5y21 3090）。 */
        public boolean isHs5AcrnVehicle() {
            return isStrict3110 || hasHqVehicle || hasHvCtrl;
        }

        /** 顶栏精简环境徽章文本。 */
        public String shortBadge() {
            if (isStrict3110) {
                return "✓ 车机：HS5 3110（全功能适配）";
            }
            if (is3092Family) {
                return "✓ 车机：HS5 " + versionLabel + "（博泰 Qisi · 原厂已全屏 · 支持 30FPS）";
            }
            if (isHs5SosCapable) {
                return "⚠ 车机：HS5 " + versionLabel + "（东软单 KZB · 支持 30FPS）";
            }
            return "ℹ 通用设备模式（已隐藏车机专属项）";
        }

        /** 拒绝非 3110 执行 V14 / 3110 高清切换时的精准原因说明。 */
        public String non3110BlockMessage(String featureName) {
            StringBuilder sb = new StringBuilder();
            sb.append("当前车机系统版本：").append(versionLabel).append("\n");
            if (is3092Family) {
                sb.append("经 3092 固件实证：3092 原厂已默认 1920×720 全屏输出（wayland_vm 与 hwcomposer 均为 1920×720），")
                        .append("且仪表为新版多 KZB 架构（c100_master.kzb，无 3110 的 DashBoard_Main.kzb），")
                        .append("无需也不允许刷入 3110「").append(featureName).append("」（硬刷会导致异常）。\n")
                        .append("提示：3092 与 3110 共用同一 SOS 通道且原厂锁 12 FPS，可直接使用「30 FPS 推流帧率」提升流畅度！");
            } else {
                sb.append("「").append(featureName).append("」按原方案标准仅校验并支持 22 款红旗 HS5 3110 系统，")
                        .append("当前环境不符合条件，已安全拦截以防仪表黑屏或显示异常。");
                if (isHs5SosCapable) {
                    sb.append("\n提示：当前车机具备红旗 ACRN SOS 通道，仍可使用「检测仪表内网连接」与「30/12 FPS 推流帧率」。");
                }
            }
            if (rawIds != null && !rawIds.isEmpty()) {
                sb.append("\n检测标识：").append(rawIds);
            }
            return sb.toString();
        }

        /** 拒绝非 HS5 车机执行 SOS / 30 FPS 帧率操作时的原因说明。 */
        public String nonSosBlockMessage(String featureName) {
            return "当前设备（" + versionLabel + "）非红旗 HS5 ACRN 车机，不存在 SOS 仪表内网（172.30.100.11）与 wayland_vm.service，"
                    + "已禁止执行「" + featureName + "」。";
        }
    }

    private static volatile Result sCachedStaticResult;
    private static volatile long sClusterCheckedAtMs = 0L;
    private static volatile Result sCachedResult;

    private Hs5FirmwareCheck() {
    }

    /** 非阻塞读取进程级缓存的固件检测结果（未完成检测时返回 null，不触发任何 I/O 或系统调用）。 */
    public static Result peekCached() {
        Result cached = sCachedResult;
        return cached != null ? cached : sCachedStaticResult;
    }

    /** 零 fork 优先检测当前车机系统版本与原车服务能力（进程级缓存静态特征，副屏状态 10s 短周期刷新）。 */
    public static Result detect(Context ctx) {
        if (ctx != null) {
            Result stat = sCachedStaticResult;
            if (stat != null) {
                long now = android.os.SystemClock.elapsedRealtime();
                Result cached = sCachedResult;
                if (cached != null && (now - sClusterCheckedAtMs) < 10_000L) {
                    return cached;
                }
                boolean cluster = detectClusterDisplay(ctx);
                sClusterCheckedAtMs = now;
                Result next = (cluster == stat.hasClusterDisplay)
                        ? stat
                        : new Result(stat.versionLabel, stat.rawIds, stat.isStrict3110,
                                stat.isQisi, stat.is3092Family, stat.isHs5SosCapable,
                                stat.hasHqVehicle, stat.hasHvCtrl, cluster);
                sCachedResult = next;
                return next;
            }
        }
        LinkedHashSet<String> parsedVersions = new LinkedHashSet<>();
        LinkedHashSet<String> rawSet = new LinkedHashSet<>();
        boolean anyUnparsed = false;

        for (String prop : VERSION_PROPS) {
            String val = readProp(prop);
            if (val.isEmpty()) {
                continue;
            }
            String clean = val.replaceAll("[\\r\\n\\t]+", " ").trim();
            rawSet.add(prop + "=" + clean);
            String ver = extractFourDigitVersion(clean);
            if (ver != null) {
                parsedVersions.add(ver);
            } else {
                anyUnparsed = true;
            }
        }

        if (rawSet.isEmpty()) {
            String disp = Build.DISPLAY == null ? "" : Build.DISPLAY.trim();
            String id = Build.ID == null ? "" : Build.ID.trim();
            if (!disp.isEmpty()) {
                rawSet.add("Build.DISPLAY=" + disp);
                String v = extractFourDigitVersion(disp);
                if (v != null) parsedVersions.add(v); else anyUnparsed = true;
            }
            if (!id.isEmpty() && !id.equals(disp)) {
                rawSet.add("Build.ID=" + id);
                String v = extractFourDigitVersion(id);
                if (v != null) parsedVersions.add(v); else anyUnparsed = true;
            }
        }

        boolean isQisi = hasService(ctx, QISI_SVC);
        boolean hasHqVehicle = hasService(ctx, HQ_VEHICLE_SVC);
        boolean hasHvCtrl = hasService(ctx, HV_CTRL_SVC);
        boolean hasClusterDisplay = detectClusterDisplay(ctx);

        String product = readProp("ro.product.name");
        String device = readProp("ro.product.device");
        String board = readProp("ro.board.platform");
        boolean isT1cAcrn = "t1c_acrn".equals(product) || "t1c_acrn".equals(device)
                || "t1c_acrn".equals(Build.PRODUCT) || "t1c_acrn".equals(Build.DEVICE)
                || ("broxton".equals(board) && "intel".equalsIgnoreCase(Build.MANUFACTURER));

        String label;
        if (parsedVersions.isEmpty()) {
            if (isQisi) {
                String fallback = (Build.DISPLAY + " " + Build.VERSION.INCREMENTAL);
                label = fallback.contains("3090") ? "3090 (Qisi)" : "3092 (Qisi)";
            } else {
                label = "未识别（" + (Build.MODEL == null || Build.MODEL.isEmpty() ? "非 HS5 车机" : Build.MODEL) + "）";
            }
        } else {
            StringBuilder sb = new StringBuilder();
            boolean first = true;
            for (String v : parsedVersions) {
                if (!first) sb.append(" / ");
                sb.append(v);
                first = false;
            }
            if (parsedVersions.size() > 1) {
                sb.append("（版本标识不一致）");
            } else if (anyUnparsed) {
                sb.append("（标识未完整确认）");
            }
            label = sb.toString();
        }

        StringBuilder rawSb = new StringBuilder();
        boolean firstRaw = true;
        for (String r : rawSet) {
            if (!firstRaw) rawSb.append("；");
            rawSb.append(r);
            firstRaw = false;
        }
        String rawStr = rawSb.toString();
        if (rawStr.length() > 220) {
            rawStr = rawStr.substring(0, 220) + "…";
        }

        boolean strict3110 = !anyUnparsed
                && !isQisi
                && parsedVersions.size() == 1
                && parsedVersions.contains("3110");
        boolean is3092Family = (isQisi && (isT1cAcrn || parsedVersions.contains("3090")))
                || parsedVersions.contains("3092")
                || parsedVersions.contains("3212");
        // 严格要求实车 HS5 ACRN 硬件或 HS5 固件版本号，避免平板上安装模拟/测试服务 APK 导致误判！
        boolean isHs5SosCapable = strict3110 || is3092Family
                || parsedVersions.contains("3090")
                || isT1cAcrn;

        Result result = new Result(label, rawStr, strict3110, isQisi, is3092Family,
                isHs5SosCapable, hasHqVehicle, hasHvCtrl, hasClusterDisplay);
        if (ctx != null) {
            sCachedStaticResult = result;
            sCachedResult = result;
            sClusterCheckedAtMs = android.os.SystemClock.elapsedRealtime();
        }
        return result;
    }

    static String extractFourDigitVersion(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.matches("[0-9]{4}")) {
            return s;
        }
        Matcher m = HS5_VER_PATTERN.matcher(s);
        if (m.matches()) {
            return m.group(1);
        }
        return null;
    }

    private static boolean hasService(Context ctx, ComponentName cn) {
        if (ctx == null || cn == null) return false;
        try {
            android.content.pm.ResolveInfo ri = ctx.getPackageManager()
                    .resolveService(new Intent().setComponent(cn), 0);
            if (ri == null || ri.serviceInfo == null || ri.serviceInfo.applicationInfo == null) {
                return false;
            }
            // 仅认可车机系统/厂商分区预置的原车服务（FLAG_SYSTEM），排除平板测试安装的模拟 APK
            return (ri.serviceInfo.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean detectClusterDisplay(Context ctx) {
        if (ctx == null) return false;
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return false;
            Display[] displays = dm.getDisplays();
            if (displays == null) return false;
            for (Display d : displays) {
                if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String readProp(String key) {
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
            p = new ProcessBuilder("getprop", key).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
            if (Build.VERSION.SDK_INT >= 26) {
                if (p.waitFor(2000L, TimeUnit.MILLISECONDS) && p.exitValue() == 0) {
                    return sb.toString().trim();
                }
            } else if (p.waitFor() == 0) {
                return sb.toString().trim();
            }
        } catch (Throwable ignored) {
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
        return "";
    }
}
