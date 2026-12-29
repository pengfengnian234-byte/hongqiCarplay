package com.carup.car.ultra;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.carup.car.ultra.nativecore.UltraNativeSession;
import com.carup.car.ultra.nativecore.UltraVehicleMapper;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ultra 原生会话桥——把 UltraNativeSession / UltraVehicleMapper 接入连接链。
 *
 * 挂接点（全部零语义改动，普通模式一律空操作）：
 *  - CarPlayHostActivity.startCarPlay 标准路径入口 → onConnectionStart(ctx)
 *  - CarPlayHostActivity.shutdown 开头            → onConnectionStop()
 *  - Iap2Session RX（QisiMediaBridge 先例）        → onFrame(msgId, payload)
 *    —— 会话层=有线/无线共用，0xEA00..0xEA03 EA 帧在此观察+解析
 *
 * 实现范围（拿到真实报文再实现接受逻辑，不盲写协议）：
 *  - 连接建立（Ultra 模式）：创建 native 会话 + info 探测 + 车辆信号 1s 轮询 →
 *    多页仪表；gauges / climate / radio / 音量比由 1s 周期的 pushTelemetryOnce 统一发 native call
 *  - EA 帧：完整结构化日志（消息 id/长度/参数表/可打印串），0xEA00 解析
 *    session id 与协议串，**不回包**（应答格式无实车样本，伪造有断链风险——
 *    参见 Identification 被拒事故）
 *  - 实车抓到首个 0xEA00 真实样本后再实现 0xAE 系应答与 lane 数据面
 */
public final class UltraEapBridge {
    private static final String TAG = "CARUP-ULTRA-BRIDGE";
    /** EA 帧头 hex 输出上限。 */
    private static final int HEX_HEAD = 32;

    private static final Object LOCK = new Object();
    /** 参照实现 v50 synchronized 串行锁：确保 native call（info / uiReopen / message / uiMessage / telemetry）不并发重入。 */
    private static final Object NATIVE_CALL_LOCK = new Object();
    /** 仪表浮窗看门狗（3s tick：帧停摆自愈重推 surface）。 */
    private static volatile android.os.Handler watchdogHandler;
    private static volatile Runnable watchdogTask;
    /** Ultra 模式观测开关（连接开始时按模式置位；EA 帧观察的门）。 */
    private static volatile boolean ultraModeActive;
    private static volatile boolean started;
    private static volatile UltraNativeSession nativeSession;
    /**
     * 当前 native 会话是否来自 createEmpty 兜底（仅服务车辆数据注入，无主题配置）。
     * 参照实现没有空配置会话这条路径（CarPlayHostActivity 字节码 9145-9150：不满足就 return，
     * 整个会话重建中止），所以这种会话不算「真实会话」——uiSync 协商门（isNativeSessionReal）
     * 不认它，避免把商家的 native 门（e7.java:1272-1273 c0.d != null）架空。
     */
    private static volatile boolean nativeSessionFromEmpty;
    private static volatile UltraVehicleClient vehicleClient;
    private static volatile QisiVehicleClient qisiVehicleClient;
    private static volatile int vehicleUpdates;
    private static volatile int eaFrames;
    /** native info 回包（含 vehicleStateProtocolInfo），供 /info 注入器消费。 */
    public static volatile Map<String, Object> nativeInfoReply;
    /** 应用 context（onConnectionStart 缓存，注入器模式门控用）。 */
    private static volatile Context appContextCache;
    // ---- 参照实现 v50 sessionMode 状态：uiSync 协商(j0) / lane2 连接(l0) / 最近 uiReady ----
    private static final Object SESSION_MODE_LOCK = new Object();
    private static volatile boolean sessionUiSync;
    private static volatile boolean sessionLane2Connected;
    private static volatile boolean nativeUiReady;
    private static volatile boolean sessionModeEmitted;

    // ---- Ultra 运行期故障回退（进程级）----
    private static final Object RUNTIME_FAILURE_LOCK = new Object();
    /** native 应答 events 里报运行期失败的事件类型（字段 source / reason）。 */
    static final String EVENT_RUNTIME_FAILURE = "runtimeFailure";
    /** native 会话建不出来，或运行期报了失败事件：置位后本进程后续会话一律按普通 CarPlay 协商，进程重启才清。 */
    private static volatile boolean runtimeFailedForProcess;
    /** 进程内第一次故障的来源（native / ui / caf 等）与原因（诊断用）。 */
    private static volatile String runtimeFailureSource;
    private static volatile String runtimeFailureReason;
    /** 本次桥接周期里已经向宿主投递过运行期故障；同一故障只触发一次重建，onConnectionStart 开新周期时清。 */
    private static volatile boolean runtimeFailureReported;
    /** 本次桥接周期里有该通知宿主的故障但当时没有监听者；宿主下次注册监听时补投。 */
    private static volatile boolean runtimeFailureUndelivered;
    private static volatile String runtimeFailureUndeliveredSource;
    private static volatile String runtimeFailureUndeliveredReason;
    private static volatile RuntimeFailureListener runtimeFailureListener;

    /** Ultra 运行期故障通知。回调可能来自任意线程，实现方自行切线程并做会话代际守卫。 */
    public interface RuntimeFailureListener {
        void onUltraRuntimeFailure(String source, String reason);
    }

    /** 注册运行期故障监听（宿主每次建会话时注册；传 null 注销）。有未投递的故障时当场补投给新监听。 */
    public static void setRuntimeFailureListener(RuntimeFailureListener listener) {
        RuntimeFailureListener toCall = null;
        String source = null;
        String reason = null;
        synchronized (RUNTIME_FAILURE_LOCK) {
            runtimeFailureListener = listener;
            if (listener != null && runtimeFailureUndelivered) {
                runtimeFailureUndelivered = false;
                runtimeFailureReported = true;
                toCall = listener;
                source = runtimeFailureUndeliveredSource;
                reason = runtimeFailureUndeliveredReason;
            }
        }
        if (toCall != null) {
            deliverRuntimeFailure(toCall, source, reason);
        }
    }

    /** 本进程的 Ultra 运行时是否已故障（协商门控与主题门控据此按普通 CarPlay 走）。 */
    public static boolean isRuntimeFailedForProcess() {
        return runtimeFailedForProcess;
    }

    /** 进程内第一次故障的原因；没故障过为 null。 */
    public static String runtimeFailureReason() {
        return runtimeFailureReason;
    }

    /**
     * 运行期失败入口：lane / native 运行时报了不可恢复的故障时调用。记进程级回退标志；当前会话确实是 Ultra 会话
     * （已协商 uiSync）时通知宿主重建为普通 CarPlay 会话，普通会话只记标志不打扰。
     */
    public static void onUltraRuntimeFailure(String source, String reason) {
        markRuntimeFailure(source, reason);
    }

    /** 单测复位进程级状态。生产环境没有调用点：标志按进程生效。 */
    public static void resetRuntimeFailureForTest() {
        synchronized (RUNTIME_FAILURE_LOCK) {
            runtimeFailedForProcess = false;
            runtimeFailureSource = null;
            runtimeFailureReason = null;
            runtimeFailureReported = false;
            runtimeFailureUndelivered = false;
            runtimeFailureUndeliveredSource = null;
            runtimeFailureUndeliveredReason = null;
            runtimeFailureListener = null;
        }
    }

    /** 新桥接周期开始：清本周期的投递闩。进程级回退标志不动，要等进程重启。 */
    private static void resetRuntimeFailureCycle() {
        synchronized (RUNTIME_FAILURE_LOCK) {
            runtimeFailureReported = false;
            runtimeFailureUndelivered = false;
            runtimeFailureUndeliveredSource = null;
            runtimeFailureUndeliveredReason = null;
        }
    }

    static void markRuntimeFailure(String source, String reason) {
        RuntimeFailureListener toCall = null;
        String deliveredSource = null;
        String deliveredReason = null;
        try {
            synchronized (RUNTIME_FAILURE_LOCK) {
                if (!runtimeFailedForProcess) {
                    runtimeFailedForProcess = true;
                    runtimeFailureSource = source;
                    runtimeFailureReason = reason;
                    Log.w(TAG, "Ultra runtime failed for this process: source=" + source + " reason=" + reason);
                }
                if (!UltraInfoInjector.isNegotiated() || runtimeFailureReported) {
                    return;
                }
                toCall = runtimeFailureListener;
                if (toCall == null) {
                    runtimeFailureUndelivered = true;
                    runtimeFailureUndeliveredSource = source;
                    runtimeFailureUndeliveredReason = reason;
                    return;
                }
                runtimeFailureReported = true;
                // 通知里带的是这一次的故障；进程内第一次的来源与原因留在上面两个诊断字段里。
                deliveredSource = source;
                deliveredReason = reason;
            }
            deliverRuntimeFailure(toCall, deliveredSource, deliveredReason);
        } catch (Throwable t) {
            Log.w(TAG, "runtime failure handling failed: " + t.getClass().getSimpleName());
        }
    }

    private static void deliverRuntimeFailure(RuntimeFailureListener listener, String source, String reason) {
        try {
            listener.onUltraRuntimeFailure(source, reason);
        } catch (Throwable t) {
            Log.w(TAG, "runtime failure listener failed: " + t.getClass().getSimpleName());
        }
    }

    private UltraEapBridge() {
    }

    /** 注入器读取模式用的应用 context。 */
    public static Context appContext() {
        return appContextCache;
    }

    /** 仅清理 Phase A 前版本生成的旧导航 dex 缓存目录。 */
    private static void cleanupLegacyNavCache(Context context) {
        if (context == null) return;
        try {
            deleteLegacyCache(new java.io.File(context.getFilesDir(), "merchant-dex"));
            deleteLegacyCache(new java.io.File(context.getCodeCacheDir(), "merchant-dex"));
        } catch (Throwable ignored) {
        }
    }

    private static void deleteLegacyCache(java.io.File file) {
        if (file == null || !file.exists()) return;
        java.io.File[] children = file.listFiles();
        if (children != null) {
            for (java.io.File child : children) deleteLegacyCache(child);
        }
        try { file.delete(); } catch (Throwable ignored) { }
    }

    /**
     * SETUP Ultra 协商成功回调（参照实现 e7:1226-1231 同构）。
     * 参照实现在协商处理时对 native 会话发 {"action":"uiReopen"}——通知 native
     * UI 重开（手机侧 Ultra 会话建立，仪表/uiSync 数据面即将激活）。
     */
    public static void onUltraNegotiated() {
        // 参照实现 e7.java:1226-1231：SETUP 接受 features 后 → v50.b()（关全部 lane sink、l0=false、i(false) 发 sessionMode
        // {ready:false, uiSync}）→ v50.a({action:"uiReopen"})（不消费回包 messages，避免把重开前的旧帧投递出去）。
        sessionUiSync = UltraInfoInjector.isFeatureNegotiated("uiSync");
        sessionLane2Connected = false;
        nativeUiReady = false;
        try {
            com.carup.car.ultra.lane.VehicleLaneBridge.closeActiveClients();
        } catch (Throwable ignored) {
        }
        synchronized (SESSION_MODE_LOCK) {
            sessionModeEmitted = false;
        }
        notifySessionModeEvent(false);
        synchronized (NATIVE_CALL_LOCK) {
            UltraNativeSession s = nativeSession;
            if (s == null || !s.alive()) {
                Log.i(TAG, "uiReopen skipped: no native session");
                return;
            }
            try {
                Map<String, Object> req = new LinkedHashMap<>();
                req.put("action", "uiReopen");
                Map<String, Object> r = s.call(req);
                Log.i(TAG, "uiReopen reply="
                        + (r == null ? ("null (" + s.lastError + ")") : r.keySet()));
            } catch (Throwable t) {
                Log.w(TAG, "uiReopen failed: " + t.getClass().getSimpleName());
            }
        }
    }

    /** 参照实现 v50.i(boolean)：ready 去重后产生 {type:sessionMode, ready, uiSync} 事件给宿主 UI。 */
    private static void emitSessionMode(boolean ready) {
        synchronized (SESSION_MODE_LOCK) {
            if (sessionModeEmitted == ready) {
                return;
            }
            sessionModeEmitted = ready;
        }
        Log.i(TAG, "Ultra presentation ready=" + ready);
        notifySessionModeEvent(ready);
    }

    /** 事件落点（参照实现 q6 case1 → zb2.u → lc case3；v2 直接进本地事件处理）。 */
    private static void notifySessionModeEvent(boolean ready) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("type", "sessionMode");
        ev.put("ready", Boolean.valueOf(ready));
        ev.put("uiSync", Boolean.valueOf(sessionUiSync));
        handleNativeEvent(ev);
    }

    /** 参照实现 t50.a()：lane2 connect → l0=true; f("uiReopen", {})；disconnect → l0=false; i(false)。 */
    private static void onLane2State(boolean connected) {
        sessionLane2Connected = connected;
        if (connected) {
            Log.i(TAG, "lane2 uiSync connected; sending uiReopen");
            sendAction("uiReopen", null);
        } else {
            nativeUiReady = false;
            emitSessionMode(false);
        }
    }

    /** 当前是否已收到 native uiReady 且 uiSync 协商/lane2 就绪（诊断用）。 */
    public static boolean isSessionModeReady() {
        return sessionModeEmitted;
    }

    /** 参照实现 v50.d0 != 0：native 会话是否存活，供 VehicleLaneBridge 决定直通 libhqplay_ultra。 */
    public static boolean isNativeSessionAlive() {
        UltraNativeSession s = nativeSession;
        return s != null && s.alive();
    }

    /**
     * 参照实现 e7.java:1272-1273（c0.d != null 才接受 uiSync）意义上的「真实会话」：
     * native 会话存活 且 不是 createEmpty 兜底建出来的。uiSync 协商门只认这个——
     * 空配置兜底会话只服务车辆数据注入，参照实现没有这条路径（不满足就中止重建），不能拿它放行 uiSync。
     * 会话创建只在 onConnectionStart（连接开始、早于 SETUP 协商，等价于商家 e7.java:1246-1250
     * 在协商内先 b() 的时序效果）——协商时只判不再建。
     */
    public static boolean isNativeSessionReal() {
        return isNativeSessionAlive() && !nativeSessionFromEmpty;
    }

    /**
     * SETUP 协商前确保 native 会话已按 onConnectionStart 初始化（幂等）。
     * 已存活、已启动或进程级运行期故障后直接返回，不重复创建。
     */
    static void ensureNativeSessionForNegotiation() {
        if (isNativeSessionAlive() || isRuntimeFailedForProcess()) {
            return;
        }
        Context ctx = appContextCache;
        if (ctx != null && !started) {
            onConnectionStart(ctx);
        }
    }

    /**
     * 参照实现 u50.b(byte[])：将 lane0 / lane1（action="message"）与 lane2（action="uiMessage"）收到的
     * APTransport 负载直通 libhqplay_ultra.so，并把回包 messages[] / events[] / uiReady 交给 routeNativeReply。
     */
    public static boolean handleNativeLaneMessage(int lane, byte[] data) {
        if (data == null) {
            return false;
        }
        synchronized (NATIVE_CALL_LOCK) {
            UltraNativeSession s = nativeSession;
            if (s == null || !s.alive()) {
                return false;
            }
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("action", lane == 2 ? "uiMessage" : "message");
            req.put("lane", Integer.valueOf(lane));
            req.put("data", data);
            if (lane == 2) {
                logLane2Packet("rx", data);
            } else {
                // 参照实现 v50.g 非 lane2 分支（"Ultra CAF rx"）：手机发来的每条车控帧
                // （configRequest / registerRequest / writeRequest / controlRequest）解码并记录。
                // 改前这里零日志——车机上手机有没有真的发空调写入完全不可见（商家可见）。
                logCafPacket("rx", lane, data);
            }
            Map<String, Object> reply = s.call(req);
            if (reply != null) {
                routeNativeReply(reply);
            } else {
                Log.w(TAG, "native lane" + lane + " call returned null: " + s.lastError);
            }
            return true;
        }
    }

    /**
     * 对齐参照实现 v50.g() 非 lane2 分支："Ultra CAF rx/tx lane=N bytes=N plugin=X command=Y"。
     * 外层 OPACK 解出 pluginID 与 pluginData 里的 command（configRequest/registerRequest/
     * readRequest/writeRequest/controlRequest）。写键值不在此展开（writeRequest 的 values
     * 由 VehicleStateResponder.write 逐键记录；本方法只负责帧级可见性）。
     */
    private static void logCafPacket(String dir, int lane, byte[] raw) {
        try {
            Object outerObj = com.carup.car.ultra.lane.VehicleLaneBridge.decodeOpack(raw);
            Map<?, ?> outer = outerObj instanceof Map ? (Map<?, ?>) outerObj : null;
            Object pluginData = outer != null ? outer.get("pluginData") : null;
            Map<?, ?> inner = pluginData instanceof byte[]
                    ? asMap(com.carup.car.ultra.lane.OpackCodec.decode((byte[]) pluginData)) : null;
            Log.i(TAG, "Ultra CAF " + dir + " lane=" + lane + " bytes=" + raw.length
                    + " plugin=" + (outer != null ? outer.get("pluginID") : null)
                    + " command=" + (inner != null ? inner.get("command") : null)
                    + (inner != null && inner.get("transactionID") != null
                            ? " txn=" + inner.get("transactionID") : ""));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 参照实现 CarPlayHostActivity.java:1778-1915（o50.h 的来源）：str13 = p74.j，即
     * hqplay_ultra.theme_assets。
     * <ul>
     *   <li>为空（cp3.b0）→ images = nz0.X，空字典（1782-1784、1913-1915）；</li>
     *   <li>非空且是目录 → 1789：{@code eg3.s(new l31(new lt0(file, 1, e31.X), true, new uv3(26)), 64)}
     *       = FileTreeWalk 自顶向下递归整棵目录树、只取普通文件、最多 64 个；
     *       1794-1808：累计 length &lt; 3145728 才读，读失败跳过，本文件 + 累计 ≤ 3145728 才收；
     *       1811-1872：键 = 文件相对目录的路径，分隔符换成 '/'。</li>
     * </ul>
     * 商家的稳定状态是空：onCreate 后台跑 r7.t（CarPlayHostActivity.java:2925），identity 为空时调 r7.r，
     * r7.r 安装后写 p74.i(主题, 选择串, "")（CFR r7.java:1304）→ theme_assets = ""；之后 r7.E 看到已有
     * 保存主题就不再解压到 livi-ultra-themes。所以商家实车的 images 就是 {}，v2 installBundled 写
     * theme_assets="" 与之同态。这里只照商家读 theme_assets，不回填、不解压。
     */
    private static Map<String, Object> loadThemeImages(Context ctx) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (ctx == null) return out;
        try {
            // UltraThemePackage.PREFS（与商家 p74 同一个 prefs 文件）。
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences("hqplay_ultra", Context.MODE_PRIVATE);
            String dirPath = sp.getString("theme_assets", "");
            if (dirPath == null || dirPath.trim().isEmpty()) return out;
            File base = new File(dirPath);
            if (!base.isDirectory()) return out;
            List<File> files = new java.util.ArrayList<>();
            collectThemeFiles(base, files, 0);
            int total = 0;
            for (File f : files) {
                if (total >= 3145728) break;
                if (!f.isFile()) continue;
                byte[] data = readFile(f);
                if (data == null) continue;
                if (data.length + total > 3145728) continue;
                out.put(themeImageKey(base, f), data);
                total += data.length;
            }
            if (!out.isEmpty()) {
                Log.i(TAG, "create config images loaded: " + out.size() + " files " + total + "B from " + dirPath);
            } else {
                Log.w(TAG, "create config images empty under " + dirPath + " (theme_assets has no files)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "loadThemeImages failed: " + t.getClass().getSimpleName());
        }
        return out;
    }

    /** FileTreeWalk(TOP_DOWN) 的等价实现：目录名/文件名排序后深度优先，凑满 64 个文件即停。 */
    private static void collectThemeFiles(File dir, List<File> out, int depth) {
        if (dir == null || depth > 32 || out.size() >= 64) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children, java.util.Comparator.comparing(File::getName));
        for (File child : children) {
            if (out.size() >= 64) return;
            if (child.isDirectory()) {
                collectThemeFiles(child, out, depth + 1);
            } else if (child.isFile()) {
                out.add(child);
            }
        }
    }

    /** st3.g1 同义：文件相对目录的路径，分隔符统一成 '/'（如 AssetData/CarPlayPhone.assets/package.json）。 */
    static String themeImageKey(File base, File file) {
        try {
            java.nio.file.Path root = base.toPath().toAbsolutePath().normalize();
            java.nio.file.Path path = file.toPath().toAbsolutePath().normalize();
            if (!path.startsWith(root) || path.equals(root)) {
                return file.getName();
            }
            StringBuilder key = new StringBuilder();
            for (java.nio.file.Path part : root.relativize(path)) {
                if (key.length() > 0) key.append('/');
                key.append(part.toString());
            }
            return key.toString();
        } catch (Throwable t) {
            return file.getName();
        }
    }

    private static byte[] readFile(File f) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 对齐参照实现 v50.g()：仅解码 lane2 UI Sync 报文头与命令类型，便于定位主题/布局交互。 */
    private static void logLane2Packet(String dir, byte[] raw) {
        try {
            Object outerObj = com.carup.car.ultra.lane.VehicleLaneBridge.decodeOpack(raw);
            Map<?, ?> outer = outerObj instanceof Map ? (Map<?, ?>) outerObj : null;
            Object d1 = outer != null ? outer.get("data") : null;
            Map<?, ?> m1 = d1 instanceof byte[] ? asMap(com.carup.car.ultra.nativecore.UltraBplist.parse((byte[]) d1)) : null;
            Object d2 = m1 != null ? m1.get("data") : null;
            Map<?, ?> m2 = d2 instanceof byte[] ? asMap(com.carup.car.ultra.nativecore.UltraBplist.parse((byte[]) d2)) : null;
            Log.i(TAG, "Ultra UI " + dir + " bytes=" + raw.length
                    + " type=" + (m1 != null ? m1.get("type") : null)
                    + " ssn=" + (m1 != null ? m1.get("ssn") : null)
                    + " psn=" + (m1 != null ? m1.get("psn") : null)
                    + " asn=" + (m1 != null ? m1.get("asn") : null)
                    + " cmd=" + (m2 != null ? m2.get("type") : null)
                    + (m2 != null && m2.containsKey("display") ? " display=" + m2.get("display") : "")
                    + (m2 != null && m2.containsKey("layout") ? " layout=" + m2.get("layout") : ""));
        } catch (Throwable ignored) {
        }
    }

    private static Map<?, ?> asMap(Object o) {
        return o instanceof Map ? (Map<?, ?>) o : null;
    }

    /** startCarPlay 标准路径入口调用；普通模式只跳过 Ultra 桥（native/主题），
     *  车辆数据客户端+浮窗喂数 watchdog 照常启动——v388: gx1 页面在普通模式
     *  同样需要导航/车辆数据（此前 standard 模式 bridge idle → tickMerchant
     *  永不执行 → P2/P3/P5 导航恒空、表盘数据静止）。幂等。 */
    public static void onConnectionStart(Context context) {
        try {
            appContextCache = context != null ? context.getApplicationContext() : null;
            // 参照实现 vt3.U 在会话重启时重跑同款——每会话开始前确保仪表
            // Presentation 已建立，111 声明门禁（hasClusterPresentation）才能放行。
            if (context instanceof android.app.Activity) {
                android.app.Activity host = (android.app.Activity) context;
                if (!host.isFinishing()) {
                    com.carup.car.ultra.UltraClusterWindow.prepare(host);
                }
            }
            cleanupLegacyNavCache(appContextCache);
            if (!com.carup.car.hs5.Hs5DevicePolicy.shouldEnableUltraCluster(context)) {
                Log.i(TAG, "standard non-cluster device; skipping cluster watchdog & vehicle bridge");
                return;
            }
            // 自动协商（移除旧手动模式锁）——只要本机开启了集群/Ultra 承载能力，
            // 就初始化车辆总线监听与看门狗，等待 iPhone 在 SETUP 阶段自动协商 uiSync/vehicleStateProtocol。
            synchronized (LOCK) {
                if (started) {
                    Log.i(TAG, "bridge already running");
                    return;
                }
                started = true;
                ultraModeActive = true;
                eaFrames = 0;
                vehicleUpdates = 0;
                resetRuntimeFailureCycle();
            }
            Log.i(TAG, "ultra bridge starting (auto-negotiation ready)");

            // 参照实现 r7.E()：先确保内置主题包已安装落盘，fullThemeConfig 才能读到真实 display id / layout / zones。
            try {
                UltraThemePackage.ensureBundledInstalled(context);
            } catch (Throwable ignored) {
            }

            // 1) native 会话：UltraBplist 已与参照实现 or.b() 1:1 对齐，直接创建完整主题配置会话；失败再回退 empty
            // 阶梯里只要有一步是 native 真失败（不是本地校验拒绝），最后又没建出会话，
            // 就记进程级运行期故障，之后的协商按普通 CarPlay 走。
            boolean nativeCreateFailed = false;
            boolean usedEmptyFallback = false;
            UltraNativeSession session = UltraNativeSession.createFrom(fullThemeConfig());
            if (session != null) {
                Log.i(TAG, "libhqplay_ultra full-config create OK");
            } else if (UltraNativeSession.lastCreateRejected) {
                // 被本地校验拒掉（转速范围不变量，UltraRpmRange.rangeError）时 native 根本
                // 没被调用，不回退 createMerchant / createEmpty——改前三步同在一条链上，前两步是本地校验拒的、
                // 第三步 createEmpty 不校验，结果照常建出一个空配置的 native 会话，校验被架空。参照实现是不满足就
                // return，整个会话重建中止（CarPlayHostActivity，字节码 9145-9150），没有空配置会话这条路径。
                Log.w(TAG, "full-config create rejected by local validation: " + UltraNativeSession.lastCreateError
                        + "; no fallback to createMerchant / createEmpty");
            } else {
                nativeCreateFailed = true;
                Log.w(TAG, "full-config create failed: " + UltraNativeSession.lastCreateError
                        + "; trying createMerchant");
                session = UltraNativeSession.createMerchant(appContext(), fullThemeConfig());
                if (session == null && UltraNativeSession.lastCreateRejected) {
                    // 同 01-01：第二步也是本地校验拒的，不再走不校验的 createEmpty
                    Log.w(TAG, "merchant-config create rejected by local validation: "
                            + UltraNativeSession.lastCreateError + "; no fallback to createEmpty");
                } else if (session == null) {
                    Log.w(TAG, "merchant-config create failed: " + UltraNativeSession.lastCreateError
                            + "; trying createEmpty");
                    session = UltraNativeSession.createEmpty();
                    usedEmptyFallback = session != null;
                }
            }
            nativeSession = session;
            nativeSessionFromEmpty = usedEmptyFallback;
            if (session == null) {
                Log.w(TAG, "native create failed: " + UltraNativeSession.lastCreateError
                        + "; EA observation continues, vehicle injection degraded");
                if (nativeCreateFailed) {
                    markRuntimeFailure("native", "create failed: " + UltraNativeSession.lastCreateError);
                }
            } else {
                Map<String, Object> info = session.call(UltraVehicleMapper.buildInfoRequest());
                routeNativeReply(info);
                nativeInfoReply = info;
                Log.i(TAG, "native info reply="
                        + (info == null ? ("null (" + session.lastError + ")") : info.keySet()));
                // vehicleStateProtocolInfo 内容摘要（实验判据）
                if (info != null) {
                    Object proto = info.get("vehicleStateProtocolInfo");
                    if (proto instanceof Map) {
                        Map<?, ?> pm = (Map<?, ?>) proto;
                        Object configs = pm.get("pluginConfigs");
                        Log.i(TAG, "protocolInfo detail: version=" + pm.get("protocolVersion")
                                + " pluginConfigs="
                                + (configs instanceof List ? ((List<?>) configs).size() : configs)
                                + " mapping=" + (pm.get("pluginMapping") != null ? "yes" : "no"));
                        // pluginConfigs[0] 全字段 + 顶层键集（对手机拒因定位）
                        if (configs instanceof List && !((List<?>) configs).isEmpty()) {
                            Object first = ((List<?>) configs).get(0);
                            Log.i(TAG, "protocolInfo topKeys=" + pm.keySet());
                            Log.i(TAG, "pluginConfig[0]=" + first);
                        }
                    } else {
                        Log.i(TAG, "protocolInfo type=" + (proto == null ? "null" : proto.getClass().getSimpleName()));
                    }
                }
                // D+ 步：双表盘几何（参照实现 gx1.java:559-560：g32.G(车速, 步长, 0, false) / g32.G(rpmMax, 1000, redlineRpm, true)）
                // 转速量程取 LiviVehicleSettings（gx1.java:554-555 读数据表的 rpmMax / redlineRpm = nx1.d/e），
                // 不再写死 8000 / 6500。
                // 车速量程改 gx1.java:553/559——round(maxSpeedKph × 单位系数) 与 speedScaleStep，
                // 默认 200 / 40；改前写死 240 / 20（v2 内无人写 Livi 设置，默认值下与参照实现可见不同）。
                com.carup.car.ultra.LiviVehicleSettings liviGeo =
                        com.carup.car.ultra.LiviVehicleSettings.load(appContext());
                Map<String, Object> speedGeo = session.dashboard(
                        Math.round(liviGeo.maxSpeedKph * liviGeo.speedUnitScale()), liviGeo.speedScaleStep, false, 0);
                Map<String, Object> rpmGeo = session.dashboard(liviGeo.rpmMax, 1000, true, liviGeo.redlineRpm);
                UltraClusterWindow.setGaugeGeometry(speedGeo, rpmGeo);
                if (speedGeo == null) {
                    Log.w(TAG, "speed gauge geometry failed: " + session.lastError);
                }
                if (rpmGeo == null) {
                    Log.w(TAG, "rpm gauge geometry failed: " + session.lastError);
                }
            }

            // 2) 车辆信号 → 多页仪表（按固件分派；gauges 由 pushTelemetryOnce 每秒统一发）
            startVehicleClients(context);
            // 车辆档案（参照实现 gf.k(false)：30s 缓存的 VIN/品牌/车型/平台 读取）
            try {
                com.carup.car.cluster.QisiVehicleProfileClient.get().start(context);
            } catch (Throwable ignored) {
            }
            sessionUiSync = UltraInfoInjector.isFeatureNegotiated("uiSync");
            sessionLane2Connected = false;
            nativeUiReady = false;
            synchronized (SESSION_MODE_LOCK) {
                sessionModeEmitted = false;
            }
            try {
                com.carup.car.ultra.lane.VehicleLaneBridge.setLaneStateListener(
                        new com.carup.car.ultra.lane.VehicleLaneBridge.LaneStateListener() {
                            @Override
                            public void onLaneStateChanged(int lane, boolean connected) {
                                if (lane == 2) {
                                    onLane2State(connected);
                                }
                            }
                        });
            } catch (Throwable ignored) {
            }
            try {
                // 参照实现 r7.E()：首次启动安装内置主题包（校验 + 归一化 + 写入 hqplay_ultra 主题键）
                UltraThemePackage.ensureBundledInstalled(context);
            } catch (Throwable ignored) {
            }
            // onConnectionStop 会 stop() 电台桥（置 closed，之后 snapshot() 不再自行绑定），
            // 每次会话开始显式 start 才重新绑定适配服务（幂等：已绑定直接返回）。
            com.carup.car.cluster.QisiRadioBridge.get().start(context);
            installRadioNoticeListener();
            startTelemetryPusher();
            Log.i(TAG, "bridge started (native=" + (session != null) + ")");

            // 3) 仪表浮窗看门狗
            startWatchdog();
        } catch (Throwable t) {
            Log.w(TAG, "onConnectionStart failed; ultra observation degraded", t);
        }
    }

    /**
     * 当前生效的日夜状态：优先遵循红旗车联的外观设置（深色/浅色/跟随车机）与车机夜间信号，
     * 避免 Android 9 车机 Configuration.uiMode 恒为 NIGHT_NO 导致每次重连 Ultra 强行切白。
     */
    private static boolean isNightMode() {
        try {
            android.content.Context c = appContext();
            if (c == null) return true;
            return com.carup.car.cluster.Hs5VehicleLifecycleGuard.resolveDarkMode(c);
        } catch (Throwable t) {
            try {
                android.content.Context c = appContext();
                if (c == null) return true;
                int mode = c.getResources().getConfiguration().uiMode
                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
                return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            } catch (Throwable ignored) {
                return true;
            }
        }
    }

    /** 宿主切换日夜或会话激活时立即同步给 Ultra native 会话，避免重连后停留在默认浅色。 */
    public static void syncDarkMode(boolean dark) {
        lastDarkSent = Boolean.valueOf(dark);
        if (!isNativeSessionAlive()) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("dark", Boolean.valueOf(dark));
        sendAction("dark", p);
    }

    /**
     * 手机侧通过 Ultra appearance 事件下发 "auto"(preference=0) 表示「跟随车机」：
     * 若用户已在车机端显式固定为深色或浅色，不得在重连瞬间把车机设置覆盖回自动/浅色；
     * 只有手机显式指定 light/dark，或车机本就处于自动/跟随状态时才同步写回宿主偏好。
     */
    public static boolean shouldOverwriteHostAppearance(String currentHostMode, String incomingMerchantMode) {
        if ("dark".equalsIgnoreCase(incomingMerchantMode) || "light".equalsIgnoreCase(incomingMerchantMode)) {
            return true;
        }
        return !"dark".equalsIgnoreCase(currentHostMode) && !"light".equalsIgnoreCase(currentHostMode);
    }

    /**
     * 参照实现 qg1.u + ze.case0（carplayUltra 命令）：iPhone 通过 AirPlay command 下发车控指令。
     *  - volume: {name, level 0..1} → AudioManager.setStreamVolume（volume/audioVolume/navVolume/voiceAssistantVolume→STREAM_MUSIC，
     *    callVolume→STREAM_VOICE_CALL）；
     *  - climate / radio：下发空调与电台（{@link #applyClimateCommand} / {@link #runRadioCommand}），处理完立即推一次
     *    状态；车辆适配器缺席时命令不落地（{@link #hasVehicleAdapter}）；
     *  - appearance / sessionMode / layout / palette：不在这里处理，由 {@link #handleCarplayUltraThemeEvent} 认领。
     */
    public static boolean handleCarplayUltraCommand(Map<?, ?> params) {
        if (params == null) {
            return false;
        }
        Object typeO = params.get("type");
        String type = typeO instanceof String ? (String) typeO : "";
        if ("volume".equals(type)) {
            Object nameO = params.get("name");
            String name = nameO instanceof String ? (String) nameO : "";
            int stream;
            if ("volume".equals(name) || "audioVolume".equals(name) || "navVolume".equals(name)
                    || "voiceAssistantVolume".equals(name)) {
                stream = android.media.AudioManager.STREAM_MUSIC;
            } else if ("callVolume".equals(name)) {
                stream = android.media.AudioManager.STREAM_VOICE_CALL;
            } else {
                Log.w(TAG, "carplayUltra volume unknown name=" + name);
                return false;
            }
            Object levelO = params.get("level");
            if (!(levelO instanceof Number)) {
                return false;
            }
            double level = ((Number) levelO).doubleValue();
            if (Double.isNaN(level) || Double.isInfinite(level)) {
                return false;
            }
            Context ctx = appContext();
            if (ctx == null) {
                return false;
            }
            android.media.AudioManager am = (android.media.AudioManager)
                    ctx.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return false;
            }
            int max = am.getStreamMaxVolume(stream);
            if (max <= 0) {
                return false;
            }
            double clamped = Math.max(0.0d, Math.min(1.0d, level));
            int target = (int) Math.round(clamped * max);
            try {
                am.setStreamVolume(stream, target, 0);
                Log.i(TAG, "carplayUltra volume " + name + " level=" + level + " stream=" + stream + " target=" + target);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "carplayUltra volume failed: " + t.getClass().getSimpleName());
                return false;
            }
        } else if ("climate".equals(type)) {
            Object values = params.get("values");
            Log.i(TAG, "carplayUltra climate command keys="
                    + (values instanceof Map ? ((Map<?, ?>) values).keySet() : "none"));
            // 参照实现 ze.X（d84）只在协商出 CarPlay Ultra 时才建
            // （CarPlayHostActivity.java:2293-2300：AirPlayUltraConfig.carPlayUltra 非空 → new b9(ctx)），
            // 缺席时空调命令不落地，只记日志（ye.java:118-131）。
            if (!hasVehicleAdapter()) {
                Log.w(TAG, "Ultra climate command has no accepting vehicle adapter");
                pushTelemetryAfterCommand();
                return false;
            }
            Context ctx = appContext();
            if (ctx == null || !(values instanceof Map)) {
                return false;
            }
            try {
                java.util.Map<String, Object> typed = new java.util.LinkedHashMap<String, Object>();
                for (java.util.Map.Entry<?, ?> e : ((Map<?, ?>) values).entrySet()) {
                    if (e.getKey() instanceof String) typed.put((String) e.getKey(), e.getValue());
                }
                boolean ok = applyClimateCommand(ctx, typed,
                        com.carup.car.cluster.QisiClimateBridge.isAvailable());
                if (!ok) {
                    // ye.java:126-128：d84.a(map) 回 false 记同一句
                    Log.w(TAG, "Ultra climate command has no accepting vehicle adapter");
                }
                Log.i(TAG, "carplayUltra climate apply ok=" + ok);
                // 参照实现 ye（字节码 2244-2248）——climate / radio 命令处理完同步 ze.d() 立即推一次状态
                pushTelemetryAfterCommand();
                return ok;
            } catch (Throwable t) {
                Log.w(TAG, "carplayUltra climate failed: " + t.getClass().getSimpleName());
                return false;
            }
        } else if ("radio".equals(type)) {
            Object cmdO = params.get("command");
            Object stationO = params.get("station");
            String cmd = cmdO instanceof String ? (String) cmdO : "";
            String station = stationO instanceof String ? (String) stationO : "";
            Log.i(TAG, "carplayUltra radio command=" + cmd + " station=" + station);
            try {
                com.carup.car.cluster.QisiRadioBridge radio = com.carup.car.cluster.QisiRadioBridge.get();
                // 适配器缺席（参照实现 d84 == null）→ 空状态表过 yf4.F（ye.java:173-200）：
                // available 缺省为真、无电台无当前台 → radio.waiting，命令不下发
                if (!hasVehicleAdapter()) {
                    Log.i(TAG, "Ultra radio command rejected: radio.waiting; radio.waiting.support");
                    pushRadioNotice("radio.waiting", "radio.waiting.support", null);
                    pushTelemetryAfterCommand();
                    return false;
                }
                boolean ok = runRadioCommand(radio, cmd, station);
                Log.i(TAG, "carplayUltra radio apply cmd=" + cmd + " ok=" + ok);
                if (!ok) {
                    // 参照实现 ye.java:145-171（case 0）：d84.g 返回 false → mapB = d84.b()（电台状态 Map）
                    // → f74 = yf4.F(mapB)（unavailable/waiting/pick 三态，yf4.java:233-277）；
                    // f74 == null 时才回 radio.action_failed，detail = lastError 非空 ? lastError : null。
                    com.carup.car.cluster.QisiRadioBridge.Snapshot snap = radio.snapshot();
                    String[] notice = com.carup.car.cluster.QisiRadioBridge.computeNotice(snap);
                    if (notice != null) {
                        Log.i(TAG, "Ultra radio command rejected: " + notice[0] + "; " + notice[1]);
                        pushRadioNotice(notice[0], notice[1], notice[2]);
                    } else {
                        String lastError = snap == null ? null : snap.lastError;
                        String detail = (lastError == null || lastError.isEmpty()) ? null : lastError;
                        Log.i(TAG, "Ultra radio command rejected: radio.action_failed; " + detail);
                        pushRadioNotice("radio.action_failed", "radio.action_failed.support", detail);
                    }
                }
                // 成功或失败都立即推一次（参照实现 ye，字节码 2244-2248）
                pushTelemetryAfterCommand();
                return ok;
            } catch (Throwable t) {
                Log.w(TAG, "carplayUltra radio failed: " + t.getClass().getSimpleName());
                return false;
            }
        }
        return false;
    }

    /**
     * 参照实现 {@code ze.X}（车辆适配器 d84）是否在手。参照实现的 d84 就是 b9
     * （CarPlayHostActivity.java:2293-2300：{@code AirPlayUltraConfig.carPlayUltra != null} 才 {@code new b9(ctx)}，
     * 否则传 null），即协商出 CarPlay Ultra 才有；v2 对应 UltraInfoInjector 的本会话协商态。
     */
    static boolean hasVehicleAdapter() {
        return UltraInfoInjector.isNegotiated();
    }

    /** 车辆服务根 binder（参照实现 X.d / a13.d）是否在手；车辆客户端不在手按不在手。 */
    public static boolean hasVehicleBinder() {
        QisiVehicleClient q = qisiVehicleClient;
        return q != null && q.hasVehicleBinder();
    }

    /**
     * 参照实现 gf.d() 的 Car HAL 空调读取（经 ef.d(prop, cls, area)）。
     * Qisi 车辆客户端在手时用它的读句柄（同一条 Car 连接），否则用会话自带的读句柄；读不到回 null。
     */
    public static Object readHal(String prop, Class<?> type, Integer area, long ttlMs) {
        try {
            QisiVehicleClient q = qisiVehicleClient;
            if (q != null) {
                return q.readHal(prop, type, area, ttlMs);
            }
            Context ctx = appContext();
            if (ctx == null) {
                return null;
            }
            UltraCarHalReader hal = climateHal;
            if (hal == null) {
                synchronized (ClimateHalLock.class) {
                    hal = climateHal;
                    if (hal == null) {
                        hal = UltraCarHalReader.reflective(ctx, TAG + "/ClimateHal");
                        climateHal = hal;
                    }
                }
            }
            hal.connect();
            return hal.read(prop, type, area, ttlMs);
        } catch (Throwable t) {
            return null;
        }
    }

    /** {@link #climateHal} 的懒建锁（不与 UltraEapBridge.class 的其它 synchronized 段争用）。 */
    private static final class ClimateHalLock {
        private ClimateHalLock() {
        }
    }

    /** 没有 Qisi 车辆客户端的会话（3110 固件 / 无车辆服务）自带的 Car HAL 读句柄。 */
    private static volatile UltraCarHalReader climateHal;

    /**
     * 参照实现 gf.a(Map)（gf.java:94-122）：ATC binder 就绪就写车（l13.b）；否则只有「没有 android.car.Car 类、
     * 没装 ltd.qisi.adapterservice、车辆服务 binder 为空」三条都成立才把表存进本地软件态，其余情况回 false。
     * 改前只要 ATC 不可用就存本地并回它的结果——装了 Qisi 适配服务但空调模块
     * 没就绪、或带 Car HAL 的车机上，手机端点空调「成功」而车没有动作，面板随后显示的是本地假状态。
     */
    static boolean applyClimateCommand(Context ctx, java.util.Map<String, Object> typed, boolean atcAvailable) {
        if (atcAvailable) {
            return com.carup.car.cluster.QisiClimateBridge.applyClimateMap(ctx, typed);
        }
        if (com.carup.car.cluster.HqClimateBridge.isAvailable()) {
            return com.carup.car.cluster.HqClimateBridge.applyClimateMap(ctx, typed);
        }
        QisiVehicleClient q = qisiVehicleClient;
        if (!UltraLocalClimateGate.allowed(ctx, q != null && q.hasVehicleBinder())) {
            Log.i(TAG, "carplayUltra climate local fallback refused"
                    + " (Car HAL / adapter service / vehicle binder present)");
            return false;
        }
        boolean saved = com.carup.car.ultra.lane.VehicleStateResponder.persistClimateMap(typed);
        Log.i(TAG, "carplayUltra climate local fallback saved=" + saved);
        return saved;
    }

    /**
     * 电台命令执行（参照实现 gf.g()）。play 只播当前台，没有当前台回 false
     * （QisiRadioBridge 写 radio.error.no_stations，随后走三态通知提示选台），不再回退去播列表第一个台。
     */
    static boolean runRadioCommand(com.carup.car.cluster.QisiRadioBridge radio, String cmd, String station) {
        if (radio == null) {
            return false;
        }
        if ("play".equals(cmd)) {
            return radio.playCurrent();
        } else if ("pause".equals(cmd)) {
            return radio.pause();
        } else if ("next".equals(cmd)) {
            return radio.step(true);
        } else if ("previous".equals(cmd)) {
            return radio.step(false);
        } else if ("tune".equals(cmd) && !station.isEmpty()) {
            return radio.tuneByIdentifier(station);
        }
        return false;
    }

    /** 命令后立即推；推送自身出错不改写命令结果。 */
    static void pushTelemetryAfterCommand() {
        try {
            pushTelemetryOnce();
        } catch (Throwable t) {
            Log.w(TAG, "post-command telemetry push failed: " + t.getClass().getSimpleName());
        }
    }

    /** 参照实现 pe case4 + v50.f("notice")：电台三态（unavailable/waiting/pick）通知链。 */
    private static void installRadioNoticeListener() {
        try {
            com.carup.car.cluster.QisiRadioBridge.setNoticeListener(
                    new com.carup.car.cluster.QisiRadioBridge.NoticeListener() {
                        @Override
                        public void onRadioNotice(String titleKey, String supportKey, String detail) {
                            sendAction("notice", buildRadioNoticePayload(titleKey, supportKey, detail));
                            Log.i(TAG, "radio notice: " + titleKey);
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 参照实现 ze.case3 + v50.f("notice")：电台/车辆命令失败时向手机推 notice
     * （native notice 动作 + carplayUltra {type:"notice",title,text,symbol:"radio"}）。
     */
    public static void pushRadioNotice(String titleKey, String textKey) {
        pushRadioNotice(titleKey, textKey, null);
    }

    /** 参照实现 f74(title, support, params/detail)：detail 非空时拼到 text 后（与 NoticeListener 路径一致）。 */
    private static final java.util.Map<String, String> RADIO_NOTICE_TEXTS = new java.util.LinkedHashMap<>();

    static {
        RADIO_NOTICE_TEXTS.put("radio.unavailable", "收音机不可用");
        RADIO_NOTICE_TEXTS.put("radio.waiting", "等待电台数据");
        RADIO_NOTICE_TEXTS.put("radio.waiting.support", "请先在原车收音机选择电台，收到状态后将自动显示");
        RADIO_NOTICE_TEXTS.put("radio.pick", "请选择电台");
        RADIO_NOTICE_TEXTS.put("radio.pick.support", "已收到 {count} 个原车电台");
        RADIO_NOTICE_TEXTS.put("radio.reason.head_unit", "原车收音机接口未连接，请检查服务及绑定权限");
        RADIO_NOTICE_TEXTS.put("radio.reason.no_service", "当前设备未提供广播调谐器服务，请在支持的原车车机上使用");
        RADIO_NOTICE_TEXTS.put("radio.reason.no_session", "广播调谐器会话尚未连接");
        RADIO_NOTICE_TEXTS.put("radio.reason.no_modules", "当前系统不支持读取广播模块");
        RADIO_NOTICE_TEXTS.put("radio.reason.permission", "广播服务权限不足，请检查车机授权");
        RADIO_NOTICE_TEXTS.put("radio.reason.none", "未连接可用的广播调谐器，请检查车机收音机接口");
        RADIO_NOTICE_TEXTS.put("radio.action_failed", "收音机操作未完成");
        RADIO_NOTICE_TEXTS.put("radio.action_failed.support", "原车未接受操作，请检查收音机连接及当前电台");
        RADIO_NOTICE_TEXTS.put("radio.error.waiting_tuner", "等待原车调谐器状态");
        RADIO_NOTICE_TEXTS.put("radio.error.callback_refused", "原车拒绝注册收音机回调");
        RADIO_NOTICE_TEXTS.put("radio.error.init_failed", "原车收音机初始化失败");
        RADIO_NOTICE_TEXTS.put("radio.error.open_failed", "原车调谐器打开请求失败");
        RADIO_NOTICE_TEXTS.put("radio.error.waiting_modules", "等待原车广播模块初始化完成");
        RADIO_NOTICE_TEXTS.put("radio.error.no_stations", "尚无可用电台；请先在原车收音机选台");
        RADIO_NOTICE_TEXTS.put("radio.error.command_rejected", "原车收音机未接受操作请求");
        RADIO_NOTICE_TEXTS.put("radio.error.operation_failed", "原车收音机操作失败");
        RADIO_NOTICE_TEXTS.put("radio.error.tune_failed", "原车调谐失败");
        RADIO_NOTICE_TEXTS.put("radio.error.unavailable", "原车调谐器不可用");
        RADIO_NOTICE_TEXTS.put("radio.error.not_connected", "原车 QISI 收音机接口未连接，请检查服务及绑定权限");
    }

    private static volatile UltraVehicleSettings.TextResolver radioTextResolver;

    public static void setTextResolver(UltraVehicleSettings.TextResolver resolver) {
        radioTextResolver = resolver;
    }

    static String localizeRadioKey(String key) {
        if (key == null) return "";
        UltraVehicleSettings.TextResolver r = radioTextResolver;
        if (r != null) {
            try {
                String v = r.resolve(key);
                if (v != null && !v.trim().isEmpty() && !v.equals(key) && !v.startsWith("missing ")) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        String mapped = RADIO_NOTICE_TEXTS.get(key);
        return mapped != null ? mapped : key;
    }

    static Map<String, Object> buildRadioNoticePayload(String titleKey, String textKey, String detail) {
        String title = localizeRadioKey(titleKey);
        String text;
        if (detail != null && detail.startsWith("count=")) {
            String count = detail.substring("count=".length());
            text = localizeRadioKey(textKey).replace("{count}", count);
        } else if (detail != null && !detail.trim().isEmpty()) {
            text = localizeRadioKey(detail.trim());
        } else {
            text = localizeRadioKey(textKey);
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("title", title);
        p.put("text", text);
        p.put("symbol", "radio");
        return p;
    }

    public static void pushRadioNotice(String titleKey, String textKey, String detail) {
        try {
            sendAction("notice", buildRadioNoticePayload(titleKey, textKey, detail));
            Log.i(TAG, "radio notice sent: " + titleKey);
        } catch (Throwable ignored) {
        }
    }

    /** 参照实现 v50.f(action, map)：{action:..., ...map} 走 native call。 */
    private static boolean sendAction(String action, Map<String, Object> params) {
        synchronized (NATIVE_CALL_LOCK) {
            UltraNativeSession s = nativeSession;
            if (s == null) return false;
            Map<String, Object> req = new LinkedHashMap<>();
            if (params != null) req.putAll(params);
            req.put("action", action);
            try {
                Map<String, Object> reply = s.call(req);
                if (reply != null) {
                    routeNativeReply(reply);
                }
                Log.i(TAG, "ultra action " + action + " sent");
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "ultra action " + action + " failed: " + t.getClass().getSimpleName());
                return false;
            }
        }
    }

    // ---- 参照实现 ze.d + v6 case4/case5 + gc case1：1s 周期推送 gauges/climate/radio ----
    private static volatile java.util.concurrent.ScheduledExecutorService telemetryExecutor;
    private static volatile java.util.concurrent.ScheduledFuture<?> telemetryFuture;
    private static final java.util.Map<String, Integer> VOLUME_STREAMS = new java.util.LinkedHashMap<String, Integer>();

    static {
        VOLUME_STREAMS.put("volume", android.media.AudioManager.STREAM_MUSIC);
        VOLUME_STREAMS.put("audioVolume", android.media.AudioManager.STREAM_MUSIC);
        VOLUME_STREAMS.put("navVolume", android.media.AudioManager.STREAM_MUSIC);
        VOLUME_STREAMS.put("voiceAssistantVolume", android.media.AudioManager.STREAM_MUSIC);
        VOLUME_STREAMS.put("callVolume", android.media.AudioManager.STREAM_VOICE_CALL);
    }

    private static void startTelemetryPusher() {
        stopTelemetryPusher();
        try {
            final java.util.concurrent.ScheduledExecutorService ex =
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
                            new java.util.concurrent.ThreadFactory() {
                                @Override
                                public Thread newThread(Runnable r) {
                                    Thread t = new Thread(r, "ultra-telemetry");
                                    t.setDaemon(true);
                                    return t;
                                }
                            });
            telemetryExecutor = ex;
            telemetryFuture = ex.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    try {
                        pushTelemetryOnce();
                    } catch (Throwable t) {
                        Log.w(TAG, "telemetry push failed: " + t.getClass().getSimpleName());
                    }
                }
            }, 0L, 1L, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable t) {
            Log.w(TAG, "telemetry pusher start failed: " + t.getClass().getSimpleName());
        }
    }

    private static void stopTelemetryPusher() {
        java.util.concurrent.ScheduledFuture<?> f = telemetryFuture;
        telemetryFuture = null;
        if (f != null) {
            f.cancel(false);
        }
        java.util.concurrent.ScheduledExecutorService ex = telemetryExecutor;
        telemetryExecutor = null;
        if (ex != null) {
            ex.shutdownNow();
        }
    }

    /** 参照实现 ze.d(e7, obj)：1s 周期把 5 流音量比 + gauges + climate + radio 状态推给会话/native。 */
    private static void pushTelemetryOnce() {
        Context ctx = appContext();
        if (ctx == null || nativeSession == null) {
            return;
        }
        // 1) 5 流音量比（volume/audioVolume/navVolume/voiceAssistantVolume/callVolume）
        android.media.AudioManager am = (android.media.AudioManager)
                ctx.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
        Map<String, Object> volumes = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Integer> e : VOLUME_STREAMS.entrySet()) {
            int stream = e.getValue().intValue();
            double ratio = 0.0d;
            if (am != null) {
                int max = am.getStreamMaxVolume(stream);
                if (max > 0) {
                    ratio = (double) am.getStreamVolume(stream) / (double) max;
                }
            }
            volumes.put(e.getKey(), Double.valueOf(ratio));
        }
        // 2) gauges：参照实现 ze.d（ze.java:83-91）—— 先放 d84.f()（gf.f() 的车辆信号表 + 7 个车辆设置键），
        //    音量比追加在后。与 UltraVehicleMapper 用同一张表，避免两个发送方对同一批键给出不同类型
        //    （把 gear 改成参照实现用的字符串后，这里手写的 Double 会让手机端挡位在数字与文案间跳）
        Map<String, Object> gauges = new LinkedHashMap<String, Object>();
        try {
            gauges.putAll(UltraVehicleMapper.buildGaugesValues(
                    // 读补齐帧并逐组判新鲜度（不再用 1500ms 总门控）
                    com.carup.car.ultra.VehicleDataHub.get().lastTieredState(),
                    com.carup.car.ultra.VehicleDataHub.livi()));
        } catch (Throwable ignored) {
        }
        gauges.putAll(volumes);
        Map<String, Object> gaugesParams = new LinkedHashMap<String, Object>();
        gaugesParams.put("values", gauges);
        sendAction("gauges", gaugesParams);
        // 3) climate：d84.d()（ze.java:93-97 整张表下发，非空才推）。ATC binder
        //    未就绪时参照实现同样有表（默认值 + 本地软件态 + Car HAL 覆盖 + source），改前这里只在 ATC 可用时才取值，
        //    没有 ATC 的车机上 climate 流一条都不推。
        Map<String, Object> climate = new LinkedHashMap<String, Object>();
        try {
            climate.putAll(com.carup.car.ultra.lane.VehicleStateResponder.publicClimateValues());
        } catch (Throwable ignored) {
        }
        if (!climate.isEmpty()) {
            Map<String, Object> cp = new LinkedHashMap<String, Object>();
            cp.put("values", climate);
            sendAction("climate", cp);
        }
        // 4) radio：d84.b() = l13.i() ——电台表每项展开成 {id, name, shortName, ensemble}，
        //    current 是当前台 id（没有当前台为 null），source 恒 "qisi"，并带 moduleCount / title / artist / album /
        //    artwork / playing / unavailableReason / lastError。改前把 Station 对象原样放进 values：UltraBplist.encode
        //    对不认识的类型写 0x40，手机端收到 stations = [null, …]；键序与取值在 UltraRadioValues。
        Map<String, Object> radio = new LinkedHashMap<String, Object>();
        try {
            radio.putAll(UltraRadioValues.build(com.carup.car.cluster.QisiRadioBridge.get().snapshot()));
        } catch (Throwable t) {
            // 参照实现 ze.d 对 d84.b() == null 用空表（ze.java:99-100），这里同样发空表；改前补的
            // source="none" / available=false 不是参照实现的缺省读法（yf4.F 对 available 缺省按 true）
            Log.w(TAG, "radio state build failed: " + t.getClass().getSimpleName());
        }
        Map<String, Object> rp = new LinkedHashMap<String, Object>();
        rp.put("values", radio);
        sendAction("radio", rp);
    }

    private static volatile Boolean lastDarkSent;

    /** 参照实现 v50.h()/e7.x()：布局动作 {display,id,palette,active(Map)}。 */
    public static boolean sendLayoutAction(String action, String display, String id,
                                           String palette, boolean active) {
        Map<String, Object> activeMap = new LinkedHashMap<>();
        try {
            UltraThemePackage.Theme theme = UltraThemePackage.loadThemeCached(appContext());
            UltraThemePackage.Layout l = theme != null && id != null ? theme.layoutById(id) : null;
            if (l != null && l.zones != null) {
                activeMap.putAll(l.zones);
            }
        } catch (Throwable ignored) {
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("display", display);
        p.put("id", id);
        p.put("palette", palette != null ? palette : "");
        p.put("active", activeMap);
        return sendAction(action, p);
    }

    /** 参照实现 e7.h()：中央布局清空后要求跟随 {display}。 */
    public static boolean sendFollowLayout(String display) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("display", display);
        return sendAction("followLayout", p);
    }

    private static final long FULL_MAP_FORCE_SYNC_GUARD_MS = 5000L;
    private static final long CLUSTER_FULL_MAP_REPUSH_DEBOUNCE_MS = 400L;
    private static volatile long fullMapForceSyncGuardUntilMs = 0L;
    private static volatile long lastClusterFullMapRepushMs = 0L;

    /** 纯判定逻辑（供 JVM 单测）：主题含 MapsMedia 且远端发来非全幅地图双表盘款式时拦截重推，400ms 内防 layout+palette 双发乒乓。 */
    static boolean shouldRepushClusterFullMap(
            boolean hasFullMapLayout,
            String remoteLayoutId,
            long nowMs,
            long lastRepushMs) {
        if (!hasFullMapLayout || remoteLayoutId == null || remoteLayoutId.isEmpty()) {
            return false;
        }
        if (UltraThemePackage.FULL_MAP_LAYOUT_ID.equals(remoteLayoutId)) {
            return false;
        }
        return lastRepushMs <= 0L || (nowMs - lastRepushMs) >= CLUSTER_FULL_MAP_REPUSH_DEBOUNCE_MS;
    }

    /**
     * 参照实现 ts.f(CarPlayHostActivity, true)（ts.java:2437-2470）：
     * 将当前保存的 Cluster 布局/调色板与 Center 背景布局（空则发 followLayout）同步下发给 native 会话。
     */
    public static void applySavedThemeToNative(Context ctx) {
        if (ctx == null || !isNativeSessionAlive()) {
            return;
        }
        try {
            Context app = ctx.getApplicationContext();
            UltraThemePackage.Theme theme = UltraThemePackage.loadTheme(app);
            if (theme == null) {
                return;
            }
            String[] displayIds = themeDisplayIds(theme);
            UltraThemePackage.Selection sel = UltraThemePackage.currentSelection(app, theme);
            if (sel != null && sel.layoutId != null && !sel.layoutId.isEmpty()) {
                if (UltraThemePackage.isForceFullMapSyncPending(app)
                        && UltraThemePackage.FULL_MAP_LAYOUT_ID.equals(sel.layoutId)) {
                    fullMapForceSyncGuardUntilMs =
                            android.os.SystemClock.elapsedRealtime() + FULL_MAP_FORCE_SYNC_GUARD_MS;
                    UltraThemePackage.clearForceFullMapSync(app);
                }
                sendLayoutAction("layout", displayIds[0], sel.layoutId,
                        sel.paletteId != null ? sel.paletteId : "", true);
            }
            android.content.SharedPreferences usp =
                    app.getSharedPreferences("hqplay_ultra", Context.MODE_PRIVATE);
            String centerLayoutId = usp.getString("center_layout", "");
            String centerPaletteId = usp.getString("center_palette", "");
            if (centerLayoutId == null || centerLayoutId.trim().isEmpty()) {
                sendFollowLayout(displayIds[1]);
            } else {
                sendLayoutAction("layout", displayIds[1], centerLayoutId.trim(),
                        centerPaletteId != null ? centerPaletteId : "", true);
            }
            boolean resolvedDark = isNightMode();
            syncDarkMode(resolvedDark);
            Log.i(TAG, "applied saved theme to native cluster="
                    + (sel != null ? sel.layoutId + "/" + sel.paletteId : "none")
                    + " center=" + (centerLayoutId == null || centerLayoutId.trim().isEmpty()
                    ? "followLayout" : centerLayoutId.trim() + "/" + centerPaletteId)
                    + " dark=" + resolvedDark);
        } catch (Throwable t) {
            Log.w(TAG, "applySavedThemeToNative failed: " + t.getClass().getSimpleName());
        }
    }

    /** 布局切换时由 UI 调用：发 layout 并记住（rememberLayout）；含 MapsMedia 时仪表始终锁定全幅地图。 */
    public static void onClusterLayoutSelected(String layoutId) {
        if (layoutId == null || layoutId.isEmpty()) {
            return;
        }
        String targetLayout = layoutId;
        String palette = "blue";
        Context c = appContext();
        UltraThemePackage.Theme theme = c != null ? UltraThemePackage.loadTheme(c) : null;
        if (theme != null && theme.layoutById(UltraThemePackage.FULL_MAP_LAYOUT_ID) != null) {
            UltraThemePackage.Selection fullMap =
                    UltraThemePackage.enforceClusterFullMapLayout(theme, layoutId, null);
            if (fullMap != null) {
                targetLayout = fullMap.layoutId;
                palette = fullMap.paletteId != null ? fullMap.paletteId : "";
            }
        }
        sendLayoutAction("layout", "Cluster_Display", targetLayout, palette, true);
        sendLayoutAction("rememberLayout", "Cluster_Display", targetLayout, palette, true);
    }

    /** create 配置里两个 display id 的缺省值：v2 内置主题包（44C9FA31EC-985）package.json 里的实值。 */
    static final String DEFAULT_CLUSTER_DISPLAY = "Cluster_Display";
    static final String DEFAULT_CENTER_DISPLAY = "Center_Display";

    /**
     * create 配置的 panel / clusterDisplay / centerDisplay 取当前主题的两个 display id
     * （参照实现 v50.java:66-69：panel 与 clusterDisplay 是 c60.c，centerDisplay 是 c60.b，来自 s74.b / s74.c）。
     * 没有可用主题时沿用内置主题包的值：参照实现在 theme 为 null 时不发 clusterDisplay / centerDisplay、panel 发占位 id
     * （v50.java:63-65），v2 没有这条路径的实车数据，不跟着改。
     *
     * @return {@code [仪表 display id, 主屏 display id]}
     */
    static String[] themeDisplayIds(UltraThemePackage.Theme theme) {
        String cluster = theme != null && theme.clusterDisplay != null && !theme.clusterDisplay.isEmpty()
                ? theme.clusterDisplay : DEFAULT_CLUSTER_DISPLAY;
        String center = theme != null && theme.mainDisplay != null && !theme.mainDisplay.isEmpty()
                ? theme.mainDisplay : DEFAULT_CENTER_DISPLAY;
        return new String[] {cluster, center};
    }

    /** C2.2 探测页验证过的完整主题配置（create 阶梯 step1-8 全量）。 */
    private static Map<String, Object> fullThemeConfig() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("version", "950.7.1");
        config.put("buildDate", "HS5 MI8 Ultra");
        config.put("dark", Boolean.valueOf(isNightMode()));
        config.put("climate", Boolean.TRUE);
        config.put("vehicleGauges", Boolean.TRUE);
        // 参照实现 Ultra 配置的 rpmMax / rpmRedline 取自 LiviVehicleSettings（CarPlayHostActivity.java:1775-1776
        // → nx1.d/e），不再读 diplay prefs 的 ultra_rpm_max / ultra_rpm_redline（v2 内无写入方，恒为默认 8000 / 6500）。
        // （同处 :1773-1778 → o50 → v50.java:52-57）climate 取 Livi 的 climateControls；
        // 转速只在车型有转速表（nx1.b()）时取设置值，否则发 0 / 0；electric = nx1.c()。改前 v2 写死 true / 设置值 / false。
        com.carup.car.ultra.LiviVehicleSettings livi =
                com.carup.car.ultra.LiviVehicleSettings.load(appContext());
        config.put("climate", Boolean.valueOf(livi.climateControls));
        UltraRpmRange.applyVehicleFlags(config, livi);
        // 参照实现 CarPlayHostActivity.java:1778-1915（o50.h）：images 取自 hqplay_ultra.theme_assets——
        // 为空发空字典（商家稳定状态，见 loadThemeImages 注释），非空目录则递归读其中的文件。
        config.put("images", loadThemeImages(appContext()));
        // 车辆设置表发 12 对展示文案（参照实现 CarPlayHostActivity.java:1933-1983），不再发空表。
        config.put("vehicleSettings", UltraVehicleSettings.load(appContext(), livi));
        // display id / variant 修正为真实主题包（44C9FA31EC-985.zip
        // package.json）实值——displays[].id = Cluster_Display / Center_Display，
        // variant = 985；旧值为探测二分时代的占位 UUID。
        // panel / clusterDisplay / centerDisplay 改取当前主题的两个 display id
        // （参照实现 v50.java:66-69 取 c60.c / c60.b）；换主题包后不再跟着内置包的值走。
        UltraThemePackage.Theme loadedTheme = UltraThemePackage.loadThemeCached(appContext());
        String[] displayIds = themeDisplayIds(loadedTheme);
        config.put("panel", displayIds[0]);
        config.put("zone1", "");
        config.put("zone2", "");
        // 参照实现 s74.java:160 -> v50.java:68：variant 默认为空串 ""（而非 "985"）。
        config.put("variant", "");
        config.put("clusterDisplay", displayIds[0]);
        config.put("centerDisplay", displayIds[1]);
        try {
            Context c = appContext();
            if (c != null) {
                android.content.SharedPreferences usp =
                        c.getApplicationContext().getSharedPreferences("hqplay_ultra", Context.MODE_PRIVATE);
                String centerLayoutId = usp.getString("center_layout", "");
                String centerPaletteId = usp.getString("center_palette", "");
                if (centerLayoutId != null && !centerLayoutId.trim().isEmpty()) {
                    Map<String, Object> centerLayout = new LinkedHashMap<>();
                    centerLayout.put("id", centerLayoutId.trim());
                    centerLayout.put("palette", centerPaletteId != null ? centerPaletteId : "");
                    centerLayout.put("active", new LinkedHashMap<String, Object>());
                    config.put("centerLayout", centerLayout);
                }
            }
        } catch (Throwable ignored) {
        }
        UltraThemePackage.Selection sel = UltraThemePackage.currentSelection(appContext(), loadedTheme);
        String layoutId = sel != null && sel.layoutId != null ? sel.layoutId : UltraThemePackage.FULL_MAP_LAYOUT_ID;
        String paletteId = sel != null && sel.paletteId != null ? sel.paletteId : "";
        Map<String, Object> activeComponents = new LinkedHashMap<>();
        UltraThemePackage.Layout chosenLayout = loadedTheme != null ? loadedTheme.layoutById(layoutId) : null;
        if (chosenLayout != null && chosenLayout.zones != null) {
            activeComponents.putAll(chosenLayout.zones);
        }
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("id", layoutId);
        layout.put("palette", paletteId);
        layout.put("active", activeComponents);
        config.put("layout", layout);
        return config;
    }

    /** 车辆数据客户端启动（按固件分派,普通/Ultra 模式共用;幂等——
     *  客户端内部 started/start 二次调用防护）。 */
    private static void startVehicleClients(Context context) {
        if (vehicleClient != null || qisiVehicleClient != null) {
            return;
        }
        if (com.carup.car.panel.Hs5FirmwareCheck.detect(context).isQisi) {
            // 3092：QISI 双源（android.car HAL + module15 StateManager）
            QisiVehicleClient q = new QisiVehicleClient(context);
            qisiVehicleClient = q;
            q.start(new QisiVehicleClient.Listener() {
                @Override
                public void onState(com.carup.car.ultra.UltraVehicleState state) {
                    pushVehicleState(state);
                }
            });
        } else {
            if (!com.carup.car.panel.Hs5FirmwareCheck.detect(context).hasHqVehicle) {
                return;
            }
            // 3110：HQVehicleService 事务直读 + HAL 转速/水温
            UltraVehicleClient client = new UltraVehicleClient(context);
            vehicleClient = client;
            client.start(new UltraVehicleClient.Listener() {
                @Override
                public void onState(com.carup.car.ultra.UltraVehicleState state) {
                    pushVehicleState(state);
                }
            });
        }
    }

    private static void startWatchdog() {
        stopWatchdog();
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    UltraClusterWindow.watchdog();
                } catch (Throwable ignored) {
                }
                try {
                    UltraClusterWindow.updateMedia();
                } catch (Throwable ignored) {
                }
                try {
                    UltraClusterWindow.tickMerchant();
                } catch (Throwable ignored) {
                }
                try {
                    com.carup.car.cluster.QisiVehicleProfileClient.get().refresh(false);
                } catch (Throwable ignored) {
                }
                try {
                    boolean dark = isNightMode();
                    Boolean last = lastDarkSent;
                    if (last == null || last.booleanValue() != dark) {
                        lastDarkSent = Boolean.valueOf(dark);
                        Map<String, Object> p = new LinkedHashMap<>();
                        p.put("dark", Boolean.valueOf(dark));
                        sendAction("dark", p);
                    }
                } catch (Throwable ignored) {
                }
                android.os.Handler h2 = watchdogHandler;
                Runnable t2 = watchdogTask;
                if (h2 != null && t2 != null) {
                    // 1s→3s——每秒全 Map/String 重建触发高频 GC
                    //（sticky GC 暂停 50-100ms=周期性卡顿），演示/喂数 3s 足够
                    //（DiPlay 同为 3s tick 曾 3s，后误改 1s）。
                    h2.postDelayed(t2, 3000L);
                }
            }
        };
        watchdogHandler = h;
        watchdogTask = task;
        h.postDelayed(task, 3000L);
    }

    private static void stopWatchdog() {
        android.os.Handler h = watchdogHandler;
        Runnable t = watchdogTask;
        watchdogHandler = null;
        watchdogTask = null;
        if (h != null && t != null) {
            h.removeCallbacks(t);
        }
    }

    /** shutdown 入口调用；无条件清理（幂等）。 */
    public static void onConnectionStop() {
        if (!started && !ultraModeActive) {
            return;
        }
        try {
            // 参照实现 b9.close() 引用计数归零 → gf.close()（gf.java:138-159）→ l13.close()
            // → h()（l13.java:1055-1075）：注销回调、清电台表 / 当前台 / 播放态、错误复位 waiting_tuner。
            // 改前 QisiRadioBridge.stop() 全工程没有调用点：解连后回调还挂在适配服务上，电台表 / 当前台 / 播放态
            // 留到下一会话，下一会话收到新回调之前看到的是上一会话的旧状态。
            try {
                com.carup.car.cluster.QisiRadioBridge.setNoticeListener(null);
                com.carup.car.cluster.QisiRadioBridge.get().stop();
            } catch (Throwable ignored) {
            }
            UltraVehicleClient client = vehicleClient;
            vehicleClient = null;
            if (client != null) {
                client.stop();
            }
            QisiVehicleClient q = qisiVehicleClient;
            qisiVehicleClient = null;
            if (q != null) {
                q.stop();
            }
            // 会话自带的 Car HAL 读句柄随会话释放（参照实现 gf.close() → ef.a()）
            UltraCarHalReader climateHalReader = climateHal;
            climateHal = null;
            if (climateHalReader != null) {
                climateHalReader.reset();
            }
            try {
                com.carup.car.cluster.QisiVehicleProfileClient.get().stop();
            } catch (Throwable ignored) {
            }
            UltraNativeSession session = nativeSession;
            nativeSession = null;
            nativeInfoReply = null;
            // VS-PROBE：复位协商标志，避免下一会话继承上轮 negotiated 状态
            UltraInfoInjector.resetSession();
            // VS-PROBE 阶段2：关闭 vehicle lane 监听 socket
            try {
                com.carup.car.ultra.lane.VehicleLaneBridge.setLaneStateListener(null);
                com.carup.car.ultra.lane.VehicleLaneBridge.stopAll();
            } catch (Throwable ignored) {
            }
            sessionUiSync = false;
            sessionLane2Connected = false;
            nativeUiReady = false;
            lastDarkSent = null;
            synchronized (SESSION_MODE_LOCK) {
                sessionModeEmitted = false;
            }
            if (session != null) {
                session.close();
            }
            Log.i(TAG, "bridge stopped (eaFrames=" + eaFrames
                    + " vehicleUpdates=" + vehicleUpdates + ")");
        } catch (Throwable t) {
            Log.w(TAG, "onConnectionStop failed", t);
        } finally {
            stopWatchdog();
            stopTelemetryPusher();
            try {
                UltraClusterWindow.hide();
            } catch (Throwable ignored) {
            }
            synchronized (LOCK) {
                started = false;
                ultraModeActive = false;
            }
        }
    }

    /**
     * Iap2Session RX 钩子：EA 帧（0xEA00..0xEA03）观察与解析。
     * 普通（非 Ultra）模式直接返回——零开销、零行为变化。
     */
    public static void onFrame(int messageId, byte[] payload) {
        // 参照实现 b00 同款：0xEA00 且 payload 指明 com.shilapi.xcertplay → 退出到车机主页。
        // 与 Ultra 模式无关，任何会话都要处理（参照实现由 HostActivity 自身监听）。
        if (messageId == 0xea00) {
            handleEa00ExitToHome(payload);
        }
        if (!ultraModeActive) {
            return;
        }
        try {
            eaFrames++;
            String head = hexHead(payload);
            Log.i(TAG, "EA frame #" + eaFrames + " id=0x"
                    + Integer.toHexString(messageId) + " len="
                    + (payload == null ? 0 : payload.length) + " head=" + head);
            String params = parseParams(payload);
            if (params != null) {
                Log.i(TAG, "EA params: " + params);
            }
            if (messageId == 0xea00) {
                Log.i(TAG, "0xEA00 EA-StartSession observed (no reply this round; "
                        + "response format needs a real sample first)");
            }
        } catch (Throwable t) {
            // 观察点绝不影响 iAP2 主链。
            Log.w(TAG, "onFrame observe failed", t);
        }
    }

    /** 参照实现 b00 L185-192 同款：EA00 payload 含包名 → 退出到一汽桌面（含悬浮球）。 */
    private static void handleEa00ExitToHome(byte[] payload) {
        try {
            if (payload == null) {
                return;
            }
            String text = new String(payload, "UTF-8");
            if (!text.contains("com.shilapi.xcertplay") && !text.contains("com.carup.car")) {
                return;
            }
            if (com.carup.car.hs5.Hs5SessionState.requestExitToHeadUnit("ultra_0xEA00")) {
                Log.i(TAG, "0xEA00 for com.shilapi.xcertplay -> exiting to head unit home");
            } else {
                // 参照实现 b00.java:184-192 只投递「退回桌面」一件事，没有会话时什么都不做；
                // 改前这里兜底拆会话，是参照实现没有的行为。
                Log.i(TAG, "0xEA00 exit requested -> no active session, nothing to exit");
            }
        } catch (Throwable t) {
            Log.w(TAG, "0xEA00 exit handler failed: " + t.getClass().getSimpleName());
        }
    }

    /**
     * 参照实现 v50.d 同款：native call 回包的 messages[]/events[] 处理。
     * messages 每条 {lane:int, data:byte[]}：lane!=2 投递到对应数据面（参照实现同款，
     * 精确 lane 缺失时回退 lane0/lane1）；lane2 参照实现不投递，仅记录。
     * events 参照实现交给适配器驱动 UI；CarUp UI 走自有数据，仅记录条数。
     */
    private static void routeNativeReply(Map<String, Object> reply) {
        if (reply == null) {
            return;
        }
        try {
            // 先投递 messages[]，确保本轮握手应答严格先于 sessionMode 触发的 layout/followLayout
            // 上 lane2（参照实现 v50.d 通过 runOnUiThread 异步派发 sessionMode，messages[] 恒先发出）。
            Object msgs = reply.get("messages");
            List<?> msgList = msgs instanceof List ? (List<?>) msgs : Collections.<Object>emptyList();
            int sent = 0, skipped = 0;
            for (Object o : msgList) {
                if (!(o instanceof Map)) {
                    continue;
                }
                Map<?, ?> m = (Map<?, ?>) o;
                Object laneO = m.get("lane");
                Object dataO = m.get("data");
                if (!(laneO instanceof Number) || !(dataO instanceof byte[])) {
                    continue;
                }
                int lane = ((Number) laneO).intValue();
                // 参照实现 v50.d：data 长度 > 4194272 → 拒绝（参照实现直接 return，不再投递后续消息）
                if (((byte[]) dataO).length > 4194272) {
                    Log.w(TAG, "native message too large lane=" + lane + " bytes=" + ((byte[]) dataO).length + "; aborting reply routing");
                    return;
                }
                // 参照实现 v50.d：先按精确 lane 投递；lane 缺失且非 lane2 时回退 lane0/lane1（sendLane 内处理）
                if (lane == 2) {
                    logLane2Packet("tx", (byte[]) dataO);
                } else {
                    // 参照实现 v50.g 非 lane2 分支（"Ultra CAF tx"）：车控通道每个出站帧
                    // 解码外层 OPACK 记 plugin/command——空调等 writeResponse 一眼可见。
                    logCafPacket("tx", lane, (byte[]) dataO);
                }
                if (com.carup.car.ultra.lane.VehicleLaneBridge.sendLane(lane, (byte[]) dataO)) {
                    sent++;
                } else {
                    skipped++;
                }
            }
            if (!msgList.isEmpty()) {
                Log.i(TAG, "native messages routed sent=" + sent + " skipped=" + skipped);
            }
            // 再处理 uiReady → emitSessionMode(uiReady && uiSync && lane2Connected)
            Object uiReady = reply.get("uiReady");
            if (uiReady instanceof Boolean) {
                nativeUiReady = ((Boolean) uiReady).booleanValue();
                emitSessionMode(nativeUiReady && sessionUiSync && sessionLane2Connected);
            }
            Object events = reply.get("events");
            if (events instanceof java.util.List) {
                for (Object e : (java.util.List<?>) events) {
                    if (e instanceof Map) {
                        handleNativeEvent((Map<?, ?>) e);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "routeNativeReply failed", t);
        }
    }

    /**
     * 参照实现 zb2/lc 同款 Ultra 事件消费（CarUp 可落地的部分）：
     *  - appearance(preference 1/2/0) → 写 diplay/appearance + xcertplay_airplay/appearance_mode（同键同值）；
     *  - sessionMode/layout/palette/gauges/climateState/radioState → 记录类型。
     * 参照实现 layout/palette 走其 p74/s74 主题引擎并回写 e7 会话；CarUp 仪表页使用
     * 参照实现 gx1 皮肤（同一套资产），布局入口在 CarUp 设置/页面手势，手机侧主题
     * 同步走 uiSync lane（UiSyncResponder 已实现），故这里不重复造第二套。
     */
    /**
     * AirPlay command {@code carplayUltra} 的主题类子类型入口，供宿主在界面线程调用。
     *
     * <p>参照实现 {@code zb2.u(e7, "carplayUltra", map)}（zb2.java:428-440）把它交给 {@code runOnUiThread(lc case 3)}
     * （lc.java:91-238）：先校验是当前会话，再按 {@code map.type} 分发；改前 v2 这四类的处理只在
     * {@link #handleNativeEvent} 里，只接 native 应答的 events 与自发的 sessionMode，AirPlay command 进不去。
     *
     * <p>参数表形状同 native events，{@code type} 就是子类型：
     * <ul>
     *   <li>{@code appearance}：{@code preference} 1 → light、2 → dark、其余 → auto；</li>
     *   <li>{@code sessionMode}：{@code ready}；</li>
     *   <li>{@code layout} / {@code palette}：{@code id}（或 layoutID / layoutIdentifier）、{@code palette}、{@code display}。</li>
     * </ul>
     * 会话归属校验由调用方做（宿主知道当前会话）。
     *
     * @return 是这四类之一回 true（内部各段自带兜底，不向上抛）；其它类型回 false，调用方再走
     *         {@link #handleCarplayUltraCommand}。两个方法对同一个参数表只会有一边认领。
     */
    public static boolean handleCarplayUltraThemeEvent(Map<?, ?> params) {
        if (params == null) {
            return false;
        }
        Object type = params.get("type");
        boolean theme = "appearance".equals(type) || "sessionMode".equals(type)
                || "layout".equals(type) || "palette".equals(type);
        if (!theme) {
            return false;
        }
        handleNativeEvent(params);
        return true;
    }

    private static void handleNativeEvent(Map<?, ?> event) {
        Object typeO = event.get("type");
        String type = typeO instanceof String ? (String) typeO : null;
        if (type == null) {
            return;
        }
        Log.i(TAG, "native event type=" + type);
        if ("volume".equals(type) || "climate".equals(type) || "radio".equals(type)) {
            handleCarplayUltraCommand(event);
            return;
        }
        if (EVENT_RUNTIME_FAILURE.equals(type)) {
            // 运行期失败事件：记进程级回退标志；当前是 Ultra 会话就通知宿主重建为普通 CarPlay。
            onUltraRuntimeFailure(
                    event.get("source") instanceof String ? (String) event.get("source") : "native",
                    event.get("reason") instanceof String ? (String) event.get("reason") : "runtime failure");
            return;
        }
        Context c = appContextCache;
        if ("appearance".equals(type)) {
            // 参照实现 lc.java:223-224：1 → light，2 → dark，其余（缺省、非数字）→ auto。
            String mode = com.carup.car.ultra.theme.ThemeAppearance.merchantMode(event.get("preference"));
            try {
                if (c != null) {
                    // 参照实现把这份偏好落在 hqplay_ultra/appearance（lc.java:226-227 写、bg.java:696 读）
                    com.carup.car.ultra.theme.ThemeAppearance.saveMerchant(c, mode);
                    String currentHostMode = com.carup.car.hs5.Hs5DevicePolicy.readAppearanceMode(c);
                    if (shouldOverwriteHostAppearance(currentHostMode, mode)) {
                        String hostMode = com.carup.car.hs5.Hs5DevicePolicy.normalizeAppearanceMode(mode);
                        c.getSharedPreferences("diplay", Context.MODE_PRIVATE).edit()
                                .remove("appearance_mode")
                                .putString("appearance", hostMode).apply();
                        c.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit()
                                .putString("appearance_mode", hostMode).apply();
                    } else {
                        // 手机发来 preference=0（自动跟随车机）而车机已显式固定深/浅色：保留车机偏好并立即回推 dark 状态
                        syncDarkMode(isNightMode());
                    }
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if ("sessionMode".equals(type)) {
            Object readyO = event.get("ready");
            Object uiSyncO = event.get("uiSync");
            Log.i(TAG, "Ultra presentation ready=" + readyO + " uiSync=" + uiSyncO);
            // Ultra 呈现就绪后在主线程异步下发当前保存的 Cluster 布局/调色板与 Center 布局/跟随，
            // 避免在 routeNativeReply 持锁期间同步重入抢跑。
            if (Boolean.TRUE.equals(readyO) && c != null) {
                final Context appCtx = c;
                android.os.Looper mainLooper = null;
                try {
                    mainLooper = android.os.Looper.getMainLooper();
                } catch (Throwable ignored) {
                }
                if (mainLooper != null) {
                    new android.os.Handler(mainLooper).post(new Runnable() {
                        @Override
                        public void run() {
                            applySavedThemeToNative(appCtx);
                        }
                    });
                } else {
                    applySavedThemeToNative(appCtx);
                }
            }
            return;
        }
        if ("layout".equals(type) || "palette".equals(type)) {
            try {
                // 参照实现 lc.java case3：layout/palette 事件需按已安装主题校验（布局存在、调色板属于该布局），
                // 通过后写 hqplay_ultra(layout/palette) 并回 e7.x("layout") 让 native 同步。
                Object layoutIdO = event.get("layoutID");
                if (!(layoutIdO instanceof String)) layoutIdO = event.get("layoutIdentifier");
                if (!(layoutIdO instanceof String)) layoutIdO = event.get("id");
                Object paletteO = event.get("palette");
                if (!(paletteO instanceof String)) paletteO = event.get("paletteIdentifier");
                Object displayO = event.get("display");
                String layoutId = layoutIdO instanceof String ? (String) layoutIdO : null;
                String paletteId = paletteO instanceof String ? (String) paletteO : null;
                String display = displayO instanceof String && !((String) displayO).isEmpty()
                        ? (String) displayO : "Cluster_Display";
                if (c != null) {
                    android.content.SharedPreferences.Editor ed =
                            c.getSharedPreferences("diplay", Context.MODE_PRIVATE).edit();
                    if (layoutId != null) ed.putString("ultra_native_layout", layoutId);
                    if (paletteId != null) ed.putString("ultra_native_palette", paletteId);
                    ed.apply();
                    UltraThemePackage.Theme theme = UltraThemePackage.loadTheme(c);
                    if (theme != null && layoutId != null) {
                        String[] displayIds = themeDisplayIds(theme);
                        if (displayIds[1].equals(display)) {
                            if (UltraThemePackage.selectCenterLayout(c, layoutId, paletteId)) {
                                String savedCenterPal = c.getSharedPreferences("hqplay_ultra", Context.MODE_PRIVATE)
                                        .getString("center_palette", "");
                                sendLayoutAction("rememberLayout", display, layoutId,
                                        savedCenterPal != null ? savedCenterPal : "", false);
                                Log.i(TAG, "native event " + type + " applied center layout=" + layoutId
                                        + " palette=" + savedCenterPal);
                            }
                        } else {
                            UltraThemePackage.Layout layout = theme.layoutById(layoutId);
                            boolean paletteOk = paletteId != null
                                    && (theme.palettes.containsKey(paletteId)
                                    || (layout != null && layout.palettes.contains(paletteId)));
                            if (layout != null && (paletteId == null || paletteOk)) {
                                boolean hasFullMap = theme.layoutById(UltraThemePackage.FULL_MAP_LAYOUT_ID) != null;
                                if (hasFullMap && !UltraThemePackage.FULL_MAP_LAYOUT_ID.equals(layoutId)) {
                                    // 仪表屏（Cluster_Display）永久锁定只认 MapsMedia 全幅地图，拒绝 5 套空槽双表盘，
                                    // 防止黑屏或与红旗原厂/V14 仪表重表；Center_Display 主屏壁纸/配色上方已独立放行不受影响。
                                    UltraThemePackage.Selection fullMap =
                                            UltraThemePackage.enforceClusterFullMapLayout(theme, layoutId, paletteId);
                                    if (fullMap != null) {
                                        UltraThemePackage.syncClusterLayoutFromRemote(c, fullMap.layoutId, fullMap.paletteId);
                                        long nowMs = android.os.SystemClock.elapsedRealtime();
                                        if (shouldRepushClusterFullMap(true, layoutId, nowMs, lastClusterFullMapRepushMs)) {
                                            lastClusterFullMapRepushMs = nowMs;
                                            sendLayoutAction("layout", display, fullMap.layoutId, fullMap.paletteId, true);
                                            sendLayoutAction("rememberLayout", display, fullMap.layoutId, fullMap.paletteId, false);
                                            Log.i(TAG, "native event " + type + " blocked dial layout="
                                                    + layoutId + "; locked Cluster_Display to MapsMedia ("
                                                    + fullMap.paletteId + ")");
                                        }
                                    }
                                } else if (UltraThemePackage.syncClusterLayoutFromRemote(c, layoutId, paletteId)) {
                                    UltraThemePackage.Selection sel =
                                            UltraThemePackage.currentSelection(c, theme);
                                    if (sel != null) {
                                        sendLayoutAction("rememberLayout", display, sel.layoutId, sel.paletteId, false);
                                        Log.i(TAG, "native event " + type + " applied layout=" + sel.layoutId
                                                + " palette=" + sel.paletteId);
                                    }
                                }
                            } else {
                                Log.w(TAG, "native event " + type + " rejected: layout=" + layoutId
                                        + " palette=" + paletteId + " not in theme");
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 车辆状态更新 → 多页仪表。这里不再向 native 发 gauges：参照实现只有 ze.d 的 1 秒周期一份
     * （ze.java:61-121：音量比 + gauges + climate + radio），由 pushTelemetryOnce 统一发。
     * 改前这里是每次状态更新发一份、telemetry 每秒再发一份，同一批键两份。
     */
    private static void pushVehicleState(com.carup.car.ultra.UltraVehicleState state) {
        if (state == null) {
            return;
        }
        vehicleUpdates++;
        UltraClusterWindow.setVehicleState(state);
    }

    /** iAP2 参数表解析：[paramId u8][len u16 BE][value]…；返回可读摘要或 null。 */
    private static String parseParams(byte[] payload) {
        if (payload == null || payload.length < 3) {
            return payload == null || payload.length == 0 ? null : "(too short)";
        }
        StringBuilder sb = new StringBuilder();
        int off = 0;
        int count = 0;
        while (off + 3 <= payload.length && count < 16) {
            int id = payload[off] & 0xff;
            int len = ((payload[off + 1] & 0xff) << 8) | (payload[off + 2] & 0xff);
            off += 3;
            if (len < 0 || off + len > payload.length) {
                sb.append("[id=").append(id).append(" len=").append(len).append(" TRUNCATED]");
                break;
            }
            sb.append('[').append("id=").append(id).append(" len=").append(len);
            if (len > 0 && len <= 128) {
                String text = printable(payload, off, len);
                if (text != null) {
                    sb.append(" str=").append(text);
                } else {
                    sb.append(" hex=").append(hexOf(payload, off, Math.min(len, 16)));
                }
            }
            sb.append(']');
            off += len;
            count++;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 尝试按 UTF-8 可打印串解码（iAP2 string 参数以 NUL 结尾）。 */
    private static String printable(byte[] data, int off, int len) {
        int end = len;
        if (end > 0 && data[off + end - 1] == 0) {
            end--;
        }
        int printableChars = 0;
        for (int i = 0; i < end; i++) {
            int c = data[off + i] & 0xff;
            if (c >= 0x20 && c < 0x7f) {
                printableChars++;
            } else if (c == 0) {
                return null;
            }
        }
        if (end == 0 || printableChars * 10 < end * 8) {
            return null;
        }
        return new String(data, off, end, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String hexHead(byte[] data) {
        return data == null ? "(null)" : hexOf(data, 0, Math.min(data.length, HEX_HEAD));
    }

    private static String hexOf(byte[] data, int off, int len) {
        StringBuilder sb = new StringBuilder(len * 2);
        for (int i = 0; i < len; i++) {
            sb.append(Character.forDigit((data[off + i] >> 4) & 0xf, 16));
            sb.append(Character.forDigit(data[off + i] & 0xf, 16));
        }
        return sb.toString();
    }
}

