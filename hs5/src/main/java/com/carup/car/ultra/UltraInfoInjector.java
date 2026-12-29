package com.carup.car.ultra;

import android.util.Log;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * /info 应答注入 vehicleStateProtocolInfo + uiSyncInfo。
 *
 * 依据（参照实现对照）：样本（22hs5Play ultra）的 /info 应答在 v50 原生会话
 * 存在时 putAll 追加两键——
 *   vehicleStateProtocolInfo = native call({"action":"info"}) 回包内容
 *   uiSyncInfo = 空 dict（标记）
 * 手机只有看到这两个键才会启用完整仪表协议（插件/仪表卡片/地图），否则仪表流
 * 只渲染近乎空白的画布（实测白板根因）。
 *
 * 数据源：UltraEapBridge.nativeInfoReply（桥启动时 native info 探测已取得）。
 * 非 Ultra 模式或无数据时原样返回，零影响。
 */
public final class UltraInfoInjector {
    private static final String TAG = "CARUP-ULTRA";
    private static volatile boolean logged;

    private UltraInfoInjector() {
    }

    /** VS-PROBE 开关 prefs（diplay 域）；默认 1=开，置 0 关闭回退稳定形态。 */
    private static final String PROBE_PREFS = "diplay";
    private static final String PROBE_KEY = "ultra_vs_probe";

    /**
     * 仅在 Ultra 模式且探针开关打开时启用；任何异常按关闭处理，普通模式零影响。
     *
     * 门禁从纯会话级（sessionUltraActive）改为「会话级 OR 持久 sticky」——
     * ultra_negotiated_rounds>=1 视同 Ultra。平板实测 v547 后仍"连接两次"的残余跳变
     * 正在这里：/info#1 在手机 SETUP 之前跑，冷启动进程内 sessionUltraActive=false
     * → ultra=false → applyClimateLayout(false) 普通布局；SETUP 接受 uiSync 置位后
     * /info#2 变 Ultra 布局 → displayPanels 1→2 → iOS 检测配置不一致 TEARDOWN。
     * v544 的 stickyUltra 设计意图（"首轮即对称 Ultra 形态"）正是被本方法的原门禁
     * 短路而从未生效。SETUP 侧早已 rounds>=1 主动声明 uiSync（negotiateUltra 315 行），
     * 本地 config 侧 v547 已 rounds>=1 恒含 111，/info 侧跟上即三方全程对称零跳变
     * （参照实现 dk.f 语义：displays/布局由装配态决定，恒定不跳变）。
     */
    private static boolean probeEnabled(android.content.Context ctx) {
        try {
            if (ctx == null || !UltraClusterGate.enabled(ctx)) {
                return false;
            }
            return ctx.getSharedPreferences(PROBE_PREFS, android.content.Context.MODE_PRIVATE)
                    .getInt(PROBE_KEY, 1) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 会话结束复位协商标志，避免 negotiated 跨会话残留（onConnectionStop 调用）。 */
    public static void resetSession() {
        negotiated = false;
        logged = false;
        dumpedOnce = false;
        negotiateUltraAcceptedFeatures = null;
        testThemeReady = null;
        testRuntimeReady = null;
        testProtocolInfoValid = null;
        themeAssembly = null;
    }

    /**
     * 会话前校验主题元数据（参照实现 r7.w，r7.java:1049-1115）。
     * 参照实现在会话重建入口后台装配一次，回主线程按代次判活后：Prepared → 实验会话；FellBack → 回退普通会话；
     * NotRequested → 无提示。v2 的「回退普通会话」= uiSync 不进支持集（本类协商门的既有语义），
     * 所以这里把装配结果并到 uiSync 的前置条件里，每个会话只校验一次（{@link #resetSession()} 清空）。
     */
    private static volatile com.carup.car.ultra.theme.ThemeAssembly.Result themeAssembly;
    /** 单测注入的装配状态（null = 按实际校验）。 */
    private static volatile com.carup.car.ultra.theme.ThemeAssembly.State testThemeAssembly;

    public static void setThemeAssemblyForTest(com.carup.car.ultra.theme.ThemeAssembly.State state) {
        testThemeAssembly = state;
    }

    static com.carup.car.ultra.theme.ThemeAssembly.State themeAssemblyState(android.content.Context ctx) {
        if (testThemeAssembly != null) {
            return testThemeAssembly;
        }
        try {
            com.carup.car.ultra.theme.ThemeAssembly.Result result = themeAssembly;
            if (result == null) {
                Log.i(TAG, "正在校验 CarPlay Ultra 主题元数据");
                // clusterAvailable：本次会话有没有仪表显示配置（参照实现 s5.f != null）。
                result = com.carup.car.ultra.theme.ThemeAssembly.verify(ctx,
                        com.carup.car.hs5.Hs5DevicePolicy.shouldEnableUltraCluster(ctx));
                themeAssembly = result;
                if (result.state == com.carup.car.ultra.theme.ThemeAssembly.State.PREPARED) {
                    Log.i(TAG, "CarPlay Ultra 实验会话已装配（" + result + "）");
                } else if (result.state == com.carup.car.ultra.theme.ThemeAssembly.State.FELL_BACK) {
                    Log.w(TAG, "CarPlay Ultra 实验回退普通会话（" + result + "）");
                }
            }
            return result.state;
        } catch (Throwable t) {
            // ThemeAssembly.verify 自身不抛；真抛了按参照实现 r7.w 最外层 catch 的兜底处理（记回退）。
            Log.w(TAG, "CarPlay Ultra 实验回退普通会话（实验装配失败：" + t.getClass().getSimpleName() + "）");
            return com.carup.car.ultra.theme.ThemeAssembly.State.FELL_BACK;
        }
    }

    /** uiSync 的主题前置条件 = 已选布局可用 且 装配结果为 Prepared（参照实现 lc.java:78-87：只有 r50 才重建实验会话）。 */
    static boolean themeGate(boolean layoutAvailable,
                             com.carup.car.ultra.theme.ThemeAssembly.State assemblyState) {
        return layoutAvailable && assemblyState == com.carup.car.ultra.theme.ThemeAssembly.State.PREPARED;
    }

    /**
     * 当前会话可用的 Ultra 主题三段标识（形如 44C9FA31EC:985:19.0），用于 iAP2 0x1D01 字段 6 与 0x4301 参数 6/7。
     * 未启用 Ultra、运行期已回退或主题装配未就绪时返回 null。
     */
    public static String activeThemeAssetIdentity(android.content.Context ctx) {
        if (ctx == null || !isRuntimeReady()) {
            return null;
        }
        try {
            if (ctx.getSharedPreferences(PROBE_PREFS, android.content.Context.MODE_PRIVATE)
                    .getInt(PROBE_KEY, 1) == 0) {
                return null;
            }
            if (!UltraClusterGate.stickyOrSession(ctx)
                    && !com.carup.car.hs5.Hs5DevicePolicy.shouldEnableUltraCluster(ctx)) {
                return null;
            }
        } catch (Throwable t) {
            return null;
        }
        if (themeAssemblyState(ctx) != com.carup.car.ultra.theme.ThemeAssembly.State.PREPARED) {
            return null;
        }
        com.carup.car.ultra.theme.ThemeAssembly.Result res = themeAssembly;
        return res != null && res.identity != null ? res.identity.toString() : null;
    }

    /** 参照实现 s5.c()：Ultra uiSync 会话使用主题包的 mainDisplay id（Center_Display），否则返回 null 沿用默认 UUID。 */
    public static String activeMainDisplayUuid(android.content.Context ctx) {
        if (!negotiated || !isFeatureNegotiated("uiSync") || ctx == null) {
            return null;
        }
        try {
            String[] ids = UltraEapBridge.themeDisplayIds(UltraThemePackage.loadThemeCached(ctx));
            return ids[1];
        } catch (Throwable t) {
            return UltraEapBridge.DEFAULT_CENTER_DISPLAY;
        }
    }

    /** 参照实现 s5.b()：Ultra uiSync 会话使用主题包的 clusterDisplay id（Cluster_Display），否则返回 null 沿用默认 UUID。 */
    public static String activeClusterDisplayUuid(android.content.Context ctx) {
        if (!negotiated || !isFeatureNegotiated("uiSync") || ctx == null) {
            return null;
        }
        try {
            String[] ids = UltraEapBridge.themeDisplayIds(UltraThemePackage.loadThemeCached(ctx));
            return ids[0];
        } catch (Throwable t) {
            return UltraEapBridge.DEFAULT_CLUSTER_DISPLAY;
        }
    }

    /**
     * 参照实现 dk.java:3183-3195 & e7.java:247-260（n30Var）：
     * Ultra uiSync 会话激活时，主屏 displays[0] 与触摸坐标统一使用主题包声明的 Center_Display 画布尺寸（如 1920x720），
     * 否则返回 null 沿用宿主屏幕尺寸。
     */
    public static int[] activeMainCanvasSize(android.content.Context ctx) {
        if (!negotiated || !isFeatureNegotiated("uiSync") || ctx == null) {
            return null;
        }
        try {
            UltraThemePackage.Theme theme = UltraThemePackage.loadThemeCached(ctx);
            if (theme != null && theme.mainCanvasWidthPixels > 0 && theme.mainCanvasHeightPixels > 0) {
                return new int[] { theme.mainCanvasWidthPixels, theme.mainCanvasHeightPixels };
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * CarPlay Ultra 主题包（package.json）中 Cluster_Display 固定按主题画布坐标系（1920×720）排版各 zone
     * （如 DualDial 地图框 [[660,120],[600,480]]、MapsMedia 全幅 [[0,0],[1920,720]]）。
     * 若在未刷 V14 的 1030×509 车机上向 iPhone 声明 1030×508，iPhone 仍按 1920×720 坐标排版并裁成左上角 1030×508，
     * 导致车标/道路掉出右下方、画面只剩左上角卡片与空白区域。
     * 因此 Ultra uiSync 生效时，Cluster_Display 必须与主题包画布尺寸（1920×720）严格对齐，再由本地副屏容器完整铺满显示。
     */
    public static int[] activeClusterCanvasSize(android.content.Context ctx) {
        if (!negotiated || !isFeatureNegotiated("uiSync")) {
            return null;
        }
        return themeClusterCanvasSize(ctx);
    }

    /** 读取当前已装 Ultra 主题包的 Cluster_Display 画布尺寸；未提供时回落 1920×720。 */
    public static int[] themeClusterCanvasSize(android.content.Context ctx) {
        if (ctx != null) {
            try {
                UltraThemePackage.Theme theme = UltraThemePackage.loadThemeCached(ctx);
                if (theme != null && theme.clusterCanvasWidthPixels > 0 && theme.clusterCanvasHeightPixels > 0) {
                    return new int[] { theme.clusterCanvasWidthPixels & ~1, theme.clusterCanvasHeightPixels & ~1 };
                }
            } catch (Throwable ignored) {
            }
        }
        return new int[] { 1920, 720 };
    }

    /**
     * AirPlaySession /info 序列化前调用。
     * VS-PROBE（阶段1 最小实验）：已协商且 Ultra 模式下，只注入
     * vehicleStateProtocolInfo 一个键，刻意不注 uiSyncInfo——避开
     * ClusterControl/EA 通道（证书 reset 墙），单独验证手机是否
     * 愿意在标准 MFi 下开 vehicle state 控制通道。未协商绝不注入
     * （hooks.c 实证：found but not negotiated 会被手机拒绝）。
     */
    public static Map inject(Map info) {
        try {
            if (info == null) {
                return info;
            }
            android.content.Context ctx = UltraEapBridge.appContext();
            boolean ultra = probeEnabled(ctx);
            boolean uiSyncAccepted = negotiated
                    && negotiateUltraAcceptedFeatures != null
                    && negotiateUltraAcceptedFeatures.contains("uiSync");
            applyClimateLayout(info, ultra && uiSyncAccepted);
            if (!ultra) {
                // 普通模式：仅标准主屏布局，无 Ultra 协议键/plugin 面板，一次连上不触发 TEARDOWN
                if (!dumpedOnce) {
                    dumpedOnce = true;
                    dumpInfo(info, false);
                }
                return info;
            }
            // Preserve the host audio feature mask across both Ultra negotiation passes (dk.java:3227).
            // dumpInfo 只在首次协商成功后落盘一次（原每 GET 全量写文件=
            // 持续 IO；诊断价值已完成，保留一次性快照供排查）。
            if (!negotiated) {
                Log.i(TAG, "VS-PROBE /info#1: layout keys only (pre-negotiation)");
                return info;
            }
            if (!dumpedOnce) {
                dumpedOnce = true;
                dumpInfo(info, negotiated);
            }
            Map<String, Object> reply = UltraEapBridge.nativeInfoReply;
            // 对齐参照实现 v50.a({"action":"info"})：优先使用 libhqplay_ultra 原生返回的 vehicleStateProtocolInfo；
            // 仅当原生回包尚未就绪时才回退到内置 assets/ultra/vspi.bplist。
            Object protocolInfo = (reply != null && !reply.isEmpty())
                    ? reply.get("vehicleStateProtocolInfo")
                    : null;
            if (protocolInfo == null && ctx != null) {
                protocolInfo = vspiFromAssets(ctx);
            }
            if (protocolInfo == null) {
                Log.w(TAG, "VS-PROBE /info: no native info reply and no vspi fallback, skip");
                return info;
            }
            String reason = validate(protocolInfo);
            if (reason != null) {
                // 参照实现 f6.b(k7)（f6.java:41-69）在 /info 构建处（ia.java:1140，e7.o() 内）抛 t5；
                // e7.o() 的调用方（e7.java:1755-1766）catch Exception → 回 500 并记日志
                // "airplay handler failed"——会话 fail-fast，不返回带病 /info。
                // v2 对齐：这里抛 IllegalStateException（t5 同为 IllegalArgumentException 子类），
                // 由 AirPlaySession 控制循环 catch Exception → 500（与参照实现 :1757 同款），不在此吞掉。
                throw new IllegalStateException("vehicleStateProtocolInfo validation failed: " + reason);
            }
            info.put("vehicleStateProtocolInfo", protocolInfo);
            // uiSyncInfo 只在 SETUP 实际接受了 uiSync 时注入——hooks.c 铁证
            // "协商了才能有键"必须成对。本会话手机 proposal 不含 uiSync(iPhone 忽略
            // 此车后状态重置,或 UI 缓存)时注入空 dict = 同款"有键无协商"
            // → 手机校验失败 → TEARDOWN 循环(实测 v372 起)。
            if (uiSyncAccepted) {
                info.put("uiSyncInfo", new LinkedHashMap<String, Object>());
                Log.i(TAG, "VS-PROBE /info: injected vehicleStateProtocolInfo + uiSyncInfo(empty)");
            } else {
                Log.i(TAG, "VS-PROBE /info: injected vehicleStateProtocolInfo only (uiSync not proposed)");
            }
            // v545→v546 回退：动态补 111 手机侧全接受（四流齐开实测），但本地
            // createAirPlayConfig 无该显示器→111 流 noSurface 丢帧→主流抖动→手机
            // 12.5s 后仍 TEARDOWN（比原 3-5s 更糟）。默认关闭，待 createAirPlayConfig
            // 的集群门禁（11906 :cond_f / UltraClusterGate）改为持久化判定、本地窗口
            // 与 /info 同步含 111 后再启用（prefs diplay/carup_ondemand_cluster=true）。
            boolean onDemandAppend = false;
            try {
                android.content.Context actx = UltraEapBridge.appContext();
                onDemandAppend = actx != null && actx.getSharedPreferences("diplay",
                        android.content.Context.MODE_PRIVATE)
                        .getBoolean("carup_ondemand_cluster", false);
            } catch (Throwable ignored) {
            }
            if (onDemandAppend && negotiated && negotiateUltraAcceptedFeatures != null
                    && negotiateUltraAcceptedFeatures.contains("altScreen")) {
                appendClusterDisplayIfMissing(info);
            }
            return info;
        } catch (IllegalStateException validationFailure) {
            // VSPI 校验失败必须穿透到 /info 控制循环（参照实现 e7.java:1757 回 500），不得在此吞掉。
            throw validationFailure;
        } catch (Throwable t) {
            Log.w(TAG, "VS-PROBE inject failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
            return info;
        }
    }

    /**
     * /info 应答动态补 111 仪表显示器（手机已协商 altScreen 而本地配置尚未含）。
     * 字段对齐第二次会话 /info 的实测 111 条目（uuid 0002/type=111/800x480/200x120mm/
     * maxFPS=30/initialURL=maps:/car/instrumentcluster/map）。
     */
    private static void appendClusterDisplayIfMissing(Map info) {
        try {
            Object displaysObj = info == null ? null : info.get("displays");
            if (!(displaysObj instanceof java.util.List)) {
                return;
            }
            java.util.List displays = (java.util.List) displaysObj;
            for (Object d : displays) {
                if (d instanceof Map) {
                    Object t = ((Map) d).get("type");
                    if (t instanceof Integer && ((Integer) t).intValue() == 111) {
                        return; // 已有 111，无需补
                    }
                }
            }
            Map<String, Object> area = new LinkedHashMap<String, Object>();
            area.put("widthPixels", Integer.valueOf(800));
            area.put("heightPixels", Integer.valueOf(480));
            area.put("originXPixels", Integer.valueOf(0));
            area.put("originYPixels", Integer.valueOf(0));
            Map<String, Object> safe = new LinkedHashMap<String, Object>(area);
            area.put("safeArea", safe);
            area.put("drawUIOutsideSafeArea", Boolean.TRUE);
            Map<String, Object> cluster = new LinkedHashMap<String, Object>();
            cluster.put("uuid", "b7e6c5a0-2222-4000-8000-000000000002");
            cluster.put("type", Integer.valueOf(111));
            cluster.put("maxFPS", Integer.valueOf(30));
            cluster.put("widthPixels", Integer.valueOf(800));
            cluster.put("heightPixels", Integer.valueOf(480));
            cluster.put("widthPhysical", Integer.valueOf(200));
            cluster.put("heightPhysical", Integer.valueOf(120));
            cluster.put("features", Integer.valueOf(10));
            cluster.put("primaryInputDevice", Integer.valueOf(0));
            cluster.put("viewAreas", java.util.Collections.singletonList(area));
            cluster.put("initialViewArea", Integer.valueOf(0));
            cluster.put("initialURL", "maps:/car/instrumentcluster/map");
            displays.add(cluster);
            Log.i(TAG, "VS-PROBE /info: cluster 111 display appended on demand (altScreen negotiated)");
        } catch (Throwable t) {
            Log.w(TAG, "appendClusterDisplayIfMissing failed: " + t.getClass().getSimpleName());
        }
    }

    /**
     * SETUP 特性协商，Ultra 路径按参照实现 Ultra 分支复刻（e7.java:1158-1212）。
     *
     * 参照实现：支持集 = 基础集（ia.u）∪ 就绪集，每项先过前置条件（ia.u / T0 / U0，不符抛 t5）；
     * enabled = 支持集 ∩ 请求，请求为空给支持集全集，未知名丢弃。落到 v2 混合形态：
     *  - 基础集 = AirPlayDisplayControlFactory.Session.negotiate 给出的固定集；
     *  - Ultra 附加集见 {@link #supportedFeatures}，前置条件不满足的不进支持集；
     *  - 手机 proposal 不含 uiSync（或 uiSync 前置条件不满足）时保持普通会话：固定集不求交，
     *    同参照实现普通会话分支（e7.java:1133-1156）。
     * 协商后动作（prelistenSync、onUltraNegotiated、置 UltraClusterGate 会话标志）只在 uiSync 进 enabled
     * 时执行，动作本身不变（参照实现 e7.java:1221-1258 也只在 uiSync 协商后才有 native 动作）。
     * vehicle state 130 流（ProtocolData / ProtocolData2）由 VehicleLaneBridge 按本会话接受的 feature 接管。
     */
    public static void negotiateUltra(java.util.List proposal, java.util.ArrayList enabled) {
        try {
            if (proposal == null || enabled == null) {
                return;
            }
            android.content.Context pctx = UltraEapBridge.appContext();
            // 参照实现 e7.java:1246-1254：SETUP 协商内先同步确保 native 会话启动（var24_23.b()），
            // 之后才用 c0.d != null（:1273）决定 uiSync。v2 此前顺序反了（先接受 uiSync、协商后的
            // 后台线程才拉起 native），这里把 ensure 挪到判门之前、协商线程内同步执行（幂等）。
            try {
                UltraEapBridge.ensureNativeSessionForNegotiation();
            } catch (Throwable t) {
                Log.w(TAG, "ensure native session before negotiation failed: "
                        + t.getClass().getSimpleName());
            }
            // enabled 进来时是普通会话的固定集（基础集）。enabled = 支持集 ∩ 请求；请求为空给支持集全集；未知名丢弃。
            boolean themeReady = isThemeClusterLayoutAvailable(pctx);
            boolean protocolInfoValid = isVehicleStateProtocolValid(pctx);
            java.util.ArrayList<String> negotiatedFeatures = negotiateFeatures(
                    proposal,
                    supportedFeatures(enabled, themeReady, isRuntimeReady(), protocolInfoValid),
                    themeReady,
                    protocolInfoValid);
            if (negotiatedFeatures.contains("uiSync")) {
                enabled.clear();
                enabled.addAll(negotiatedFeatures);
            }
            if (!enabled.contains("uiSync")) {
                com.carup.car.ultra.UltraClusterGate.setSessionUltra(false);
                negotiated = false;
                negotiateUltraAcceptedFeatures = null;
                if (pctx != null) {
                    try {
                        pctx.getSharedPreferences(PROBE_PREFS, android.content.Context.MODE_PRIVATE)
                                .edit()
                                .putInt("ultra_negotiated_rounds", 0)
                                .apply();
                    } catch (Throwable ignored) {
                    }
                }
                Log.i(TAG, "VS-PROBE SETUP: uiSync not enabled (not proposed, or its preconditions failed); "
                        + "keeping standard CarPlay proposal=" + proposal);
                return;
            }
            com.carup.car.ultra.UltraClusterGate.setSessionUltra(true);
            negotiated = true;
            negotiateUltraAcceptedFeatures = new java.util.HashSet<String>(enabled);
            Log.i(TAG, "VS-PROBE SETUP: runtime enabled features=" + enabled);
            final android.content.Context roundCtx = pctx;
            try {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            com.carup.car.ultra.lane.VehicleLaneBridge.prelistenSync();
                        } catch (Throwable t) {
                            Log.w(TAG, "prelistenSync invoke failed: " + t.getClass().getSimpleName());
                        }
                        try {
                            // 参照实现 e7:1226-1231：features 协商后 v50.b() + uiReopen / sessionMode{ready:false}
                            com.carup.car.ultra.UltraEapBridge.onUltraNegotiated();
                        } catch (Throwable t) {
                            Log.w(TAG, "onUltraNegotiated invoke failed: " + t.getClass().getSimpleName());
                        }
                        if (roundCtx != null) {
                            try {
                                android.content.SharedPreferences sp = roundCtx.getSharedPreferences(
                                        PROBE_PREFS, android.content.Context.MODE_PRIVATE);
                                sp.edit().putInt("ultra_negotiated_rounds",
                                        sp.getInt("ultra_negotiated_rounds", 0) + 1).apply();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }, "carup-ultra-neg").start();
            } catch (Throwable t) {
                Log.w(TAG, "negotiate tail thread failed: " + t.getClass().getSimpleName());
            }
        } catch (UltraNegotiationException contradiction) {
            // 参照实现 t5 穿透到 e7.java:1288-1294（SETUP 回 400、连接保留）；v2 由 AirPlaySession.handleSetup 捕获后回 400。
            throw contradiction;
        } catch (Throwable t) {
            Log.w(TAG, "VS-PROBE negotiate failed: " + t.getClass().getSimpleName());
        }
    }

    /** 本会话 Ultra 协商已成功（negotiateUltra 置位）。 */
    private static volatile boolean negotiated;
    private static volatile boolean dumpedOnce;
    /** 本会话 SETUP 实际接受的 feature 集（uiSyncInfo 注入条件）。 */
    static volatile java.util.Set<String> negotiateUltraAcceptedFeatures;

    /** VS-PROBE：vehicle lane 桥接读取协商状态（只在协商成功后接管 vehicle 流）。 */
    public static boolean isNegotiated() {
        return negotiated;
    }

    /** 参照实现 v50.g0.contains(feature)：本会话 SETUP 是否接受了该 feature（vehicleStateProtocol / uiSync）。 */
    public static boolean isFeatureNegotiated(String feature) {
        java.util.Set<String> set = negotiateUltraAcceptedFeatures;
        return set != null && set.contains(feature);
    }

    /**
     * 参照实现 t5（ia.java:1071、:1075、:1083、:1090、:1133；IllegalArgumentException 子类）：特性协商发现配置自相矛盾。
     * e7.java:1288-1294 捕获后 SETUP 回 400 并保持连接；v2 由 AirPlaySession.handleSetup 捕获后同样回 400。
     * 前置条件不满足的 feature 在装配支持集时就被排除，所以正常情况下不可达，只保留参照实现这个出口。
     */
    public static final class UltraNegotiationException extends IllegalArgumentException {
        public UltraNegotiationException(String message) {
            super(message);
        }
    }

    /** 单测注入的前置条件（null = 按实际状态判定）；JVM 单测没有 Android 上下文、已装主题与 native 库。 */
    private static volatile Boolean testThemeReady;
    private static volatile Boolean testRuntimeReady;
    private static volatile Boolean testProtocolInfoValid;

    public static void setNegotiationPreconditionsForTest(
            Boolean themeReady, Boolean runtimeReady, Boolean protocolInfoValid) {
        testThemeReady = themeReady;
        testRuntimeReady = runtimeReady;
        testProtocolInfoValid = protocolInfoValid;
    }

    /**
     * 支持集 = 基础集 ∪ Ultra 附加集。基础集由 AirPlayDisplayControlFactory.Session.negotiate 给出
     * （viewAreas / iAPChannel / videoPlayback / altScreen，对应参照实现 ia.u 的前三项与就绪集里的 altScreen）。
     * Ultra 附加集：uiSync = 已选主题 cluster 布局可用 且 Ultra 运行时就绪（参照实现形态 B：e7.java:1242-1251
     * native 运行时在且 o50.d 非空；形态 A：T0 校验 sidecar 与处理者）；vehicleStateProtocol =
     * vehicleStateProtocolInfo 通过结构校验（参照实现 f6.b，ia.java:1140）。前置条件不满足的不进支持集
     * （参照实现两种形态都在装配阶段排除：r7.java:1049-1115 回退普通会话，i7.java:85-103 按处理者推导就绪集）。
     */
    static java.util.LinkedHashSet<String> supportedFeatures(
            java.util.Collection<String> base, boolean themeReady, boolean runtimeReady, boolean protocolInfoValid) {
        java.util.LinkedHashSet<String> supported = new java.util.LinkedHashSet<String>(base);
        if (themeReady && runtimeReady) {
            supported.add("uiSync");
        }
        if (protocolInfoValid) {
            supported.add("vehicleStateProtocol");
        }
        return supported;
    }

    /**
     * 参照实现 e7.java:1159-1212：enabled = 支持集 ∩ 请求。请求为空（没有字符串项）给支持集全集；未知名丢弃；
     * 顺序跟请求。最后按参照实现 ia.U0（ia.java:1118-1141，e7.java:1219）对有 sidecar 的 feature 再核一次依赖，
     * 缺失即抛 t5 同款异常——支持集已按同一批条件装配，这里只防御自相矛盾的输入。
     */
    static java.util.ArrayList<String> negotiateFeatures(
            java.util.List<?> proposal, java.util.Set<String> supported, boolean themeReady, boolean protocolInfoValid) {
        java.util.ArrayList<String> enabled = new java.util.ArrayList<String>();
        boolean requested = false;
        for (Object feature : proposal) {
            if (!(feature instanceof String)) {
                continue;
            }
            requested = true;
            if (supported.contains(feature) && !enabled.contains(feature)) {
                enabled.add((String) feature);
            }
        }
        if (!requested) {
            enabled.addAll(supported);
        }
        if (enabled.contains("vehicleStateProtocol") && !protocolInfoValid) {
            throw new UltraNegotiationException(
                    "AirPlay feature 'vehicleStateProtocol' is ready but 'vehicleStateProtocolInfo' is missing");
        }
        if (enabled.contains("uiSync") && !themeReady) {
            throw new UltraNegotiationException(
                    "AirPlay feature 'uiSync' is ready but 'uiSyncInfo' is missing");
        }
        return enabled;
    }

    /** 已选主题的 cluster 布局可用 且 会话装配校验通过（参照实现 r7.w：主题元数据或仪表显示不可用 → 回退普通会话，r7.java:1049-1115）。 */
    static boolean isThemeClusterLayoutAvailable(android.content.Context ctx) {
        // 运行期故障后本进程按普通 CarPlay 走，主题前置条件视同不满足。
        if (UltraEapBridge.isRuntimeFailedForProcess()) {
            return false;
        }
        if (testThemeReady != null) {
            return testThemeReady;
        }
        try {
            if (ctx == null) {
                return false;
            }
            boolean layoutAvailable =
                    UltraThemePackage.currentSelection(ctx, UltraThemePackage.loadTheme(ctx)) != null;
            return themeGate(layoutAvailable, themeAssemblyState(ctx));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Ultra 运行时就绪（参照实现 e7.java:1272-1273：uiSync 进支持集的前提 = native 会话真的建出来，
     * c0.d != null；商家在 SETUP 协商内先 b() 拉起会话再判）。
     *
     * 改前这里是「除进程级故障外恒 true」（借口是 VehicleLaneBridge 的 Java 应答器不依赖运行时），
     * 实际把商家的 native 门架空了：createEmpty 兜底建出的空配置会话、甚至没建出会话也放行 uiSync，
     * 手机随之建 uiSync 通道（07D9F906 lane）——全部实测会话里，该通道一出现手机就不建 102 音频流
     * （商家 5 会话 1×130 全有 102；平板 log_13/14 三通道有 102；车机两次与平板 log_02~12 四通道全无 102）。
     * 现在只认 {@link UltraEapBridge#isNativeSessionReal()}（存活 且 非 createEmpty 兜底）。
     */
    static boolean isRuntimeReady() {
        // native 建不出会话或运行期报过失败：本进程不再就绪，uiSync 不进支持集。
        if (UltraEapBridge.isRuntimeFailedForProcess()) {
            return false;
        }
        if (testRuntimeReady != null) {
            return testRuntimeReady;
        }
        return UltraEapBridge.isNativeSessionReal();
    }

    /** vehicleStateProtocolInfo 能通过结构校验（与 /info 注入用的是同一份数据源）。 */
    static boolean isVehicleStateProtocolValid(android.content.Context ctx) {
        if (testProtocolInfoValid != null) {
            return testProtocolInfoValid;
        }
        try {
            Object protocolInfo = null;
            Map<String, Object> reply = UltraEapBridge.nativeInfoReply;
            if (reply != null && !reply.isEmpty()) {
                protocolInfo = reply.get("vehicleStateProtocolInfo");
            }
            if (protocolInfo == null && ctx != null) {
                protocolInfo = vspiFromAssets(ctx);
            }
            return protocolInfo != null && validate(protocolInfo) == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * CarPlay Ultra displayPanels 注入（严格对齐参照实现 dk.java:3333-3360）：
     * 按 /info 里的真实 displays（110 主屏 / 111 仪表）逐一生成 panel，uid 等于 display uuid，
     * 仅 111 仪表 panel 携带 showsInstruments 与 displayPlugins；不改写主屏 viewAreas、不注入无流 type=4 牺牲 panel。
     */
    @SuppressWarnings("unchecked")
    static void applyClimateLayout(Map info, boolean allowUltraPluginPanel) {
        try {
            if (!allowUltraPluginPanel) {
                Log.i(TAG, "displayPanels: standard session (no uiSync) — skip displayPanels");
                return;
            }
            Object displaysObj = info.get("displays");
            if (!(displaysObj instanceof List) || ((List<Object>) displaysObj).isEmpty()) {
                Log.w(TAG, "displayPanels: no displays in /info");
                return;
            }
            List<Object> displays = (List<Object>) displaysObj;
            java.util.List<Map<String, Object>> panels =
                    new java.util.ArrayList<Map<String, Object>>(displays.size());
            for (int i = 0; i < displays.size(); i++) {
                Object d = displays.get(i);
                if (!(d instanceof Map)) {
                    continue;
                }
                Map<String, Object> display = (Map<String, Object>) d;
                Object uuid = display.get("uuid");
                if (!(uuid instanceof String) || ((String) uuid).isEmpty()) {
                    continue;
                }
                boolean isAlt = Integer.valueOf(111).equals(asInt(display.get("type")));
                panels.add(buildPanel((String) uuid, display, isAlt, isAlt));
            }
            info.put("displayPanels", panels);
            Log.i(TAG, "displayPanels injected count=" + panels.size() + " (merchant dk.java:3333-3360)");
        } catch (Throwable t) {
            Log.w(TAG, "displayPanels inject failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /** 每 display 一 panel（对齐 dk.java:3349-3352）：uid=displayUuid，仅 111 仪表 panel 带 showsInstruments 与 displayPlugins。 */
    private static Map<String, Object> buildPanel(String uuid, Map<String, Object> display,
                                                  boolean isAlt, boolean themed) {
        Map<String, Object> panel = new LinkedHashMap<String, Object>();
        panel.put("uid", uuid);
        copyIfPresent(panel, display, "widthPixels");
        copyIfPresent(panel, display, "heightPixels");
        copyIfPresent(panel, display, "widthPhysical");
        copyIfPresent(panel, display, "heightPhysical");
        java.util.List<Object> props = new java.util.ArrayList<Object>();
        if (isAlt) {
            props.add("showsInstruments");
        }
        panel.put("properties", props);
        Map<String, Object> stream = new LinkedHashMap<String, Object>();
        stream.put("uuid", uuid);
        stream.put("originXPixels", Integer.valueOf(0));
        stream.put("originYPixels", Integer.valueOf(0));
        stream.put("zIndex", Integer.valueOf(0));
        java.util.List<Object> streams = new java.util.ArrayList<Object>();
        streams.add(stream);
        panel.put("initialVideoStreams", streams);
        if (themed) {
            Map<String, Object> plugin = new LinkedHashMap<String, Object>();
            plugin.put("uid", uuid);
            java.util.List<Object> composed = new java.util.ArrayList<Object>();
            composed.add(uuid);
            plugin.put("videoStreams", composed);
            java.util.List<Object> plugins = new java.util.ArrayList<Object>();
            plugins.add(plugin);
            panel.put("displayPlugins", plugins);
        }
        return panel;
    }

    private static void copyIfPresent(Map<String, Object> to, Map<String, Object> from, String key) {
        Object v = from.get(key);
        if (v != null) {
            to.put(key, v);
        }
    }

    private static Integer asInt(Object v) {
        if (v instanceof Integer) {
            return (Integer) v;
        }
        if (v instanceof Long) {
            return Integer.valueOf((int) (long) (Long) v);
        }
        return null;
    }

    /** vspi.bplist 解码缓存（ultra-lite 完整车辆描述）。 */
    private static volatile Object vspiCache;
    private static volatile boolean vspiTried;

    /** 读 assets/ultra/vspi.bplist 并解码为 Map；失败返回 null（回退 native）。 */
    private static Object vspiFromAssets(android.content.Context ctx) {
        if (vspiCache != null) {
            return vspiCache;
        }
        if (vspiTried) {
            return null;
        }
        vspiTried = true;
        try {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = ctx.getAssets().open("ultra/vspi.bplist");
            try {
                byte[] tmp = new byte[8192];
                int n;
                while ((n = in.read(tmp)) > 0) {
                    buf.write(tmp, 0, n);
                }
            } finally {
                in.close();
            }
            Object parsed = com.carup.car.ultra.nativecore.UltraBplist.parse(buf.toByteArray());
            if (parsed instanceof Map) {
                vspiCache = parsed;
                Log.i(TAG, "vspi.bplist loaded: " + buf.size() + "B keys=" + ((Map<?, ?>) parsed).keySet());
                return parsed;
            }
            Log.w(TAG, "vspi.bplist parsed to " + (parsed == null ? "null" : parsed.getClass().getSimpleName()));
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "vspi.bplist load failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
            return null;
        }
    }

    /**
     * v281 诊断：把 inject 后的 /info map 完整落盘（externalFilesDir/vs-info.txt），
     * 直接核对手机实际收到的键集（布局不出现的决定性排查——打印层与 wire 层
     * 可能不一致，落盘是序列化前最后一手数据）。每次 GET 覆写，negotiated 标记。
     */
    private static void dumpInfo(Map info, boolean negotiated) {
        // 已确认字段结构稳定，跳过每次 /info 握手主链路的字符串拼接与同步写盘
    }

    /**
     * 参照实现 f6.java 校验规则移植；返回 null=通过，否则返回不通过原因。
     *  - protocolInfo 必须是 Map
     *  - protocolVersion == "1.0"
     *  - pluginConfigs 非空 List，每项含 pluginID(Integer)，无重复
     *  - pluginMapping（如存在）values 非空白
     */
    private static String validate(Object protocolInfo) {
        if (!(protocolInfo instanceof Map)) {
            return "protocolInfo not a map";
        }
        Map<?, ?> p = (Map<?, ?>) protocolInfo;
        Object version = p.get("protocolVersion");
        if (!"1.0".equals(version)) {
            return "protocolVersion=" + version;
        }
        Object configsObj = p.get("pluginConfigs");
        if (!(configsObj instanceof List) || ((List<?>) configsObj).isEmpty()) {
            return "pluginConfigs empty";
        }
        java.util.Set<Long> ids = new java.util.HashSet<>();
        int plugins = 0;
        for (Object c : (List<?>) configsObj) {
            if (!(c instanceof Map)) {
                return "pluginConfig not a map";
            }
            // 参照实现 l7 构造（l7，字节码 22-124）——pluginID 只认 Byte / Short /
            // Integer / Long（其余类型抛 "must be an integer"），并且必须非负（抛 "must be non-negative"）。
            // 改前 instanceof Number 就放行：1.5 / NaN 这类浮点 id 被 intValue() 截断后当整数用。
            Object id = ((Map<?, ?>) c).get("pluginID");
            if (!(id instanceof Byte) && !(id instanceof Short) && !(id instanceof Integer)
                    && !(id instanceof Long)) {
                return "pluginID missing";
            }
            long pluginId = ((Number) id).longValue();
            if (pluginId < 0L) {
                return "pluginID negative " + id;
            }
            // 参照实现 f6.b()：重复判定用 long，不折成 int
            if (!ids.add(Long.valueOf(pluginId))) {
                return "duplicate pluginID " + id;
            }
            plugins++;
        }
        if (plugins == 0) {
            return "no plugins";
        }
        Object mappingObj = p.get("pluginMapping");
        if (mappingObj instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) mappingObj).entrySet()) {
                Object pluginName = entry.getKey();
                if (!(pluginName instanceof String) || ((String) pluginName).trim().isEmpty()) {
                    return "blank plugin name in mapping";
                }
                Object pluginId = entry.getValue();
                if (!(pluginId instanceof Number)) {
                    return "invalid pluginID for mapping " + pluginName;
                }
                Number numericId = (Number) pluginId;
                double asDouble = numericId.doubleValue();
                int asInt = numericId.intValue();
                if (!Double.isFinite(asDouble) || asDouble != asInt || asInt < 0) {
                    return "invalid pluginID for mapping " + pluginName;
                }
                if (!ids.contains(Long.valueOf(asInt))) {
                    return "unknown pluginID " + asInt + " in mapping " + pluginName;
                }
            }
        }
        return null;
    }
}
