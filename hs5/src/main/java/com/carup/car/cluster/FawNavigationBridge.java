package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.media.QisiMediaBridge;
import com.shilapi.xcertplay.hud.BydAppleManeuver;
import com.shilapi.xcertplay.hud.BydHudGuidance;
import com.shilapi.xcertplay.hud.BydHudRouteChange;
import com.shilapi.xcertplay.hud.BydHudRouteState;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal FAW instrument-cluster TBT client for HS5 3110.
 *
 * Firmware evidence:
 *  - exported service: com.faw.hqzl3.hqvehicleservice/.HQVehicleService
 *  - descriptor: com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter
 *  - transaction 18: setNavigationStatusToCluster(int)
 *  - transaction 19: setTbtInfoToCluster(int direction, int exit, int meters, String display)
 *
 * AMap NEW_ICON -> FAW HUD direction mapping is copied from the OEM
 * PATEO_HQNaviService ClusterManager#clusterToHUD implementation. CarUp already
 * converts Apple maneuver type to the same AMap NEW_ICON value in
 * BydHudRouteState#current().
 */
public final class FawNavigationBridge {
    private static final String TAG = "CARUP-FAW-NAV";
    private static volatile ComponentName serviceComponent;
    private static final String SERVICE_PKG = "com.faw.hqzl3.hqvehicleservice";
    private static final String SERVICE_CLS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    private static final String DESCRIPTOR =
            "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    private static final int TRANSACT_STATUS = 18;
    private static final int TRANSACT_TBT = 19;
    private static final int TRANSACT_ROAD = 20;
    private static final int STATUS_START = 0;
    private static final int STATUS_STOP = 1;
    private static final int STATUS_ALIVE = 3;
    private static final int STATUS_DEAD = 4;
    private static final String ACTION_AMAP_SEND = "AUTONAVI_STANDARD_BROADCAST_SEND";
    // 参照实现 vt3.b0()：catch RuntimeException 仅记日志，无一次性熔断位（v1 的 amapBroadcastBlocked 已去除）。

    private static final Object INIT_LOCK = new Object();
    private static volatile Handler mainHandler;
    private static final long ALIVE_TIMEOUT_MS = 60000L;
    private static Context app;
    private static ExecutorService worker;
    private static ScheduledExecutorService heartbeat;
    private static ScheduledFuture<?> heartbeatFuture;
    private static ServiceConnection connection;
    private static volatile IBinder remote;
    private static volatile boolean routeActive;
    private static volatile boolean stopQueued;
    private static volatile boolean alive;
    private static volatile boolean stopping;
    private static volatile boolean qisiMode;
    private static String lastTbtKey = "";
    private static volatile String lastRoadKey = "";
    private static volatile boolean roadUnsupported;
    private static volatile boolean pendingRoadValid;
    private static volatile int lastSentIcon = -1;
    /** 参照实现 p0 同款：CarPlay maneuver 原始类型（0x5202 field 3）。 */
    private static volatile int lastSentRawType = -1;
    private static volatile int lastSentMeters = -1;
    private static volatile String lastSentRoad = "";
    private static volatile long lastTbtAtMs;
    private static int pendingIcon = -1;
    private static int pendingRawType = -1;
    private static int pendingMeters = -1;
    private static String pendingTbtRoad = "";
    private static String pendingRoad = "";
    private static BydHudRouteState routeParser;
    /** Pure-source live iAP2 0x5201/0x5202 navigation state consumed by CarPlayDataHub & OP-Ultra. */
    public static volatile BydHudRouteState navState;

    private FawNavigationBridge() { }

    private static ComponentName serviceComponent() {
        ComponentName c = serviceComponent;
        if (c == null) {
            c = new ComponentName(SERVICE_PKG, SERVICE_CLS);
            serviceComponent = c;
        }
        return c;
    }

    private static Handler mainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        return h;
    }

    /** Called by BydNavigationOutputs.start after CarUp stores its application context. */
    public static void start(Context context) {
        if (context == null) return;
        final Context application = context.getApplicationContext();
        if (application == null) return;
        synchronized (INIT_LOCK) {
            if (app != null) return;
            final boolean qisiAvailable = QisiClusterBridge.available(application);
            if (qisiAvailable || !is3110(application)) {
                if (!qisiAvailable) {
                    Log.i(TAG, "disabled: not HS5 3110 and no Qisi cluster service");
                    app = application;
                    // 0x5001 NowPlaying 缓存与车机 Qisi 服务无关（iAP2 层数据），
                    // 平板/无固件也要启动——P5 媒体页数据源
                    QisiMediaBridge.start(application);
                    // 导航解析仍需启动——P2/P3/P5 页面导航数据源（navState）。
                    // worker 不建则 onFrame 首行 executor==null 直接丢 0x5201；
                    // 本模式不连 FAW 服务（send 路径 binder==null 全部静默挂起）。
                    stopping = false;
                    routeActive = false;
                    alive = false;
                    stopQueued = false;
                    lastTbtKey = "";
                    lastRoadKey = "";
                    roadUnsupported = false;
                    pendingRoadValid = false;
                    lastSentIcon = -1;
                    lastSentRawType = -1;
                    lastSentMeters = -1;
                    lastSentRoad = "";
                    lastTbtAtMs = 0L;
                    pendingIcon = -1;
                    pendingRawType = -1;
                    pendingMeters = -1;
                    pendingTbtRoad = "";
                    pendingRoad = "";
                    worker = Executors.newSingleThreadExecutor(runnable -> {
                        Thread thread = new Thread(runnable, "CarUp-NavParse");
                        thread.setDaemon(true);
                        return thread;
                    });
                    return;
                }
                qisiMode = true;
                app = application;
                stopping = false;
                routeActive = false;
                alive = false;
                stopQueued = false;
                lastTbtKey = "";
                lastRoadKey = "";
                roadUnsupported = false;
                pendingRoadValid = false;
                lastSentIcon = -1;
                lastSentRawType = -1;
                lastSentMeters = -1;
                lastSentRoad = "";
                lastTbtAtMs = 0L;
                pendingIcon = -1;
                pendingRawType = -1;
                pendingMeters = -1;
                pendingTbtRoad = "";
                pendingRoad = "";
                worker = Executors.newSingleThreadExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "CarUp-QisiCluster");
                    thread.setDaemon(true);
                    return thread;
                });
                QisiClusterBridge.start(application);
                QisiHudBridge.start(application);
                QisiMediaBridge.start(application);
                // 对齐参照实现 vt3 策略：不自动换肤（tx2 仅诊断页手动）。
                QisiSystemBridge.start(application);
                // tx89 请求系统打开副屏 display 通道；DisplayManager 枚举得到就由
                // UltraClusterWindow.ensurePresentation 投 111+gx1，枚举不到保持原厂仪表。
                QisiSystemBridge.enterFullScreen();
                QisiConfigBridge.start(application);
                QisiCapabilityBridge.start(application);
                // 空调控制桥（module33 ICarATCManager，参照实现 l13 协议复刻）
                QisiClimateBridge.start(application);
                // 参照实现 native 侧轮询 gf.d()：会话期持续把真车气候状态推给手机 dock
                com.carup.car.ultra.lane.VehicleStateResponder.startClimatePolling();
                try { FawClusterKeyController.startForCarPlay(application); } catch (Throwable ignored) {}
                try { FawHudCallBridge.start(application); } catch (Throwable ignored) {}
                Log.i(TAG, "Qisi cluster mode enabled (3092); merchant policy: display present -> present, absent -> stock");
                return;
            }
            qisiMode = false;
            app = application;
            HqClimateBridge.start(application);
            com.carup.car.ultra.lane.VehicleStateResponder.startClimatePolling();
            try { FawClusterKeyController.startForCarPlay(application); } catch (Throwable ignored) {}
            try { FawHudCallBridge.start(application); } catch (Throwable ignored) {}
            stopping = false;
            routeActive = false;
            alive = false;
            stopQueued = false;
            lastTbtKey = "";
            lastRoadKey = "";
            roadUnsupported = false;
            pendingRoadValid = false;
            lastSentIcon = -1;
            lastSentRawType = -1;
            lastSentMeters = -1;
            lastSentRoad = "";
            lastTbtAtMs = 0L;
            pendingIcon = -1;
            pendingRawType = -1;
            pendingMeters = -1;
            pendingTbtRoad = "";
            pendingRoad = "";
            ensureHeartbeat();
            worker = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "CarUp-FawNavigation");
                thread.setDaemon(true);
                return thread;
            });
            connection = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                    if (stopping) return;
                    if (!serviceComponent().equals(name) || binder == null) {
                        Log.w(TAG, "unexpected FAW service binding: " + name);
                        return;
                    }
                    try {
                        String descriptor = binder.getInterfaceDescriptor();
                        if (!DESCRIPTOR.equals(descriptor)) {
                            Log.w(TAG, "FAW ABI mismatch descriptor=" + descriptor);
                            return;
                        }
                        remote = binder;
                        stopQueued = false;
                        routeActive = false;
                        alive = false;
                        lastTbtKey = "";
                        ensureHeartbeat();
                        Log.i(TAG, "FAW navigation service connected descriptor=" + descriptor);
                        ExecutorService connectedExecutor = worker;
                        if (connectedExecutor != null) {
                            try {
                                connectedExecutor.execute(FawNavigationBridge::flushPending);
                            } catch (Throwable ignored) { }
                        }
                    } catch (Throwable failure) {
                        Log.w(TAG, "FAW descriptor inspection failed: "
                                + failure.getClass().getSimpleName(), failure);
                    }
                }

                @Override public void onServiceDisconnected(ComponentName name) {
                    remote = null;
                    routeActive = false;
                    alive = false;
                    cancelHeartbeat();
                    Log.w(TAG, "FAW navigation service disconnected");
                }

                @Override public void onBindingDied(ComponentName name) {
                    remote = null;
                    routeActive = false;
                    alive = false;
                    cancelHeartbeat();
                    Log.w(TAG, "FAW navigation binding died");
                }

                @Override public void onNullBinding(ComponentName name) {
                    Log.w(TAG, "FAW navigation service returned null binding");
                }
            };
            try {
                boolean submitted = app.bindService(new Intent().setComponent(serviceComponent()),
                        connection, Context.BIND_AUTO_CREATE);
                Log.i(TAG, "FAW service bind requested result=" + submitted);
            } catch (Throwable failure) {
                Log.w(TAG, "FAW service bind failed: " + failure.getClass().getSimpleName(), failure);
            }
        }
    }

    /** Called for iPhone iAP2 route messages 0x5201/0x5202. */
    public static void onFrame(final int messageId, final byte[] payload) {
        if (stopping) return;
        // 取证日志（每 30 帧一条,确认 recv 钩子是否真的到达这里）
        if (navDiagCount++ % 30 == 0) {
            Log.i(TAG, "onFrame id=0x" + Integer.toHexString(messageId)
                    + " len=" + (payload == null ? 0 : payload.length)
                    + " worker=" + (worker != null));
        }
        // 诊断：0x5202 (maneuvers) 到达率——百度不发 0x5202 则转向指令无源
        if (messageId == 0x5202 && route5202Dumps < 6) {
            route5202Dumps++;
            StringBuilder sb = new StringBuilder("0x5202[" + (payload == null ? 0 : payload.length) + "]");
            if (payload != null) {
                sb.append(' ');
                for (int i = 0; i < Math.min(payload.length, 48); i++) {
                    sb.append(String.format("%02x", payload[i] & 0xFF));
                }
            }
            Log.i(TAG, sb.toString());
        }
        final ExecutorService executor = worker;
        if (executor == null) return;
        final byte[] copy = payload == null ? new byte[0] : payload.clone();
        try {
            executor.execute(() -> processFrame(messageId, copy));
        } catch (Throwable rejected) {
            Log.w(TAG, "FAW navigation work rejected: " + rejected.getClass().getSimpleName());
        }
    }

    private static int route5202Dumps;
    private static int navDiagCount;

    /** Called by CarPlayController.close to clear a possibly active cluster route. */
    public static void stop() {
        try { FawHudCallBridge.stop(); } catch (Throwable ignored) {}
        if (qisiMode) {
            try { FawClusterKeyController.stopForCarPlay(); } catch (Throwable ignored) {}
            qisiMode = false;
            if (routeActive) {
                QisiClusterBridge.sendNaviStatus(app, 0);
                QisiClusterBridge.clearNavi(app);
            }
            QisiHudBridge.end();
            QisiHudBridge.stop();
            QisiMediaBridge.stop();
            QisiThemeBridge.stop();
            QisiSystemBridge.exitFullScreen();
            QisiSystemBridge.stop();
            QisiConfigBridge.stop();
            QisiCapabilityBridge.stop();
            QisiClimateBridge.stop();
            com.carup.car.ultra.lane.VehicleStateResponder.stopClimatePolling();
            final ExecutorService executor = worker;
            worker = null;
            if (executor != null) executor.shutdown();
            QisiClusterBridge.stop();
            synchronized (INIT_LOCK) {
                app = null;
            }
            return;
        }
        try { FawClusterKeyController.stopForCarPlay(); } catch (Throwable ignored) {}
        HqClimateBridge.stop();
        com.carup.car.ultra.lane.VehicleStateResponder.stopClimatePolling();
        final ExecutorService executor = worker;
        final Context context = app;
        final ServiceConnection serviceConnection = connection;
        final IBinder binder = remote;
        if (executor == null || context == null) {
            cancelHeartbeat();
            remote = null;
            connection = null;
            worker = null;
            synchronized (INIT_LOCK) {
                app = null;
            }
            return;
        }
        stopping = true;
        try {
            executor.execute(() -> {
                try {
                    sendNavigationEnd(binder);
                } catch (Throwable failure) {
                    Log.w(TAG, "navigation stop failed: "
                            + failure.getClass().getSimpleName(), failure);
                } finally {
                    cancelHeartbeat();
                    remote = null;
                    if (serviceConnection != null) {
                        mainHandler().post(() -> {
                            try {
                                context.unbindService(serviceConnection);
                            } catch (RuntimeException ignored) { }
                        });
                    }
                    executor.shutdown();
                    synchronized (INIT_LOCK) {
                        app = null;
                        connection = null;
                        worker = null;
                    }
                }
            });
        } catch (Throwable rejected) {
            sendNavigationEnd(binder);
            cancelHeartbeat();
            remote = null;
            if (serviceConnection != null) {
                mainHandler().post(() -> {
                    try {
                        context.unbindService(serviceConnection);
                    } catch (RuntimeException ignored) { }
                });
            }
            executor.shutdown();
            synchronized (INIT_LOCK) {
                app = null;
                connection = null;
                worker = null;
            }
        }
    }

    private static void processFrame(int messageId, byte[] payload) {
        if (stopping) return;
        try {
            if (routeParser == null) {
                routeParser = new BydHudRouteState();
                navState = routeParser;
            }
            BydHudRouteChange change = routeParser.accept(messageId, payload);
            BydHudGuidance guidance = routeParser.current();
            BydAppleManeuver apple = routeParser.currentApple();
            // Submit live CarPlay route state directly to CarPlayDataHub
            com.carup.car.ultra.CarPlayDataHub.get().submitNav(routeParser);
            if (change == BydHudRouteChange.CLEAR) {
                sendNavigationEnd();
                return;
            }
            if (guidance == null) return;
            if (change != BydHudRouteChange.GUIDANCE && change != BydHudRouteChange.NONE) return;

            int meters = guidance.distanceMeters;
            int amapIcon = guidance.gaode;
            // Use raw Apple maneuver type (0x5202 field 3) for merchantHudIcon()!
            int rawType = apple != null ? apple.type : guidance.rawAppleType;
            String road = guidance.road != null ? guidance.road : "";
            if (navDiagCount % 30 == 1) {
                Log.i(TAG, "parsed guidance meters=" + meters + " icon=" + amapIcon
                        + " raw=" + rawType + " hud=" + merchantHudIcon(rawType)
                        + " road=" + road + " active=" + routeActive);
            }
            if (meters < 0 || amapIcon < 0) return;
            String key = amapIcon + ":" + meters + ":" + road;
            pendingIcon = amapIcon;
            pendingRawType = rawType;
            pendingMeters = meters;
            pendingTbtRoad = road;
            if (shouldSend(amapIcon, meters, road)) {
                sendNavigationStart();
                sendTbt(amapIcon, rawType, meters, road);
            }
            // Road names use transaction 20 and are not throttled by distance.
            if (!road.equals(lastRoadKey)) {
                sendRoadName(road);
            }
            lastTbtKey = key;
        } catch (Throwable failure) {
            Log.w(TAG, "route frame processing failed: "
                    + failure.getClass().getSimpleName(), failure);
        }
    }

    private static void flushPending() {
        int icon = pendingIcon;
        int raw = pendingRawType;
        int meters = pendingMeters;
        String road = pendingTbtRoad != null ? pendingTbtRoad : lastSentRoad;
        // TBT and road-name retries are independent: a road-only pending must
        // still be flushed even when there is no pending TBT.
        if (icon >= 0 && meters >= 0) {
            sendNavigationStart();
            sendTbt(icon, raw, meters, road);
        }
        if (pendingRoadValid) sendRoadName(pendingRoad);
    }

    /** Event-priority gate: turn/road changes are immediate; distance is merged. */
    private static boolean shouldSend(int icon, int meters, String road) {
        // 参照实现 p0.java：每个导航事件都发 10001 广播，没有 10m / 250ms 合并节流
        return true;
    }

    /** Transaction 20: next road name. 3090/3110 与 3092 均统一走 AMap 10001 广播，不再直写 HQVehicleService 双写冲突。 */
    private static void sendRoadName(String road) {
        if (!com.carup.car.hs5.Hs5DevicePolicy.isHudForwardingEnabled(app)) return;
        // 统一仅走 AUTONAVI_STANDARD_BROADCAST_SEND（NEXT_ROAD_NAME），避免与原厂 ClusterManager 双写导致 HUD 闪烁。
        lastRoadKey = road == null ? "" : road;
        pendingRoad = "";
        pendingRoadValid = false;
    }

    private static void sendNavigationStart() {
        if (!com.carup.car.hs5.Hs5DevicePolicy.isHudForwardingEnabled(app)) return;
        if (qisiMode) {
            if (!routeActive) {
                QisiHudBridge.begin();
                QisiClusterBridge.sendNaviStatus(app, 1);
                routeActive = true;
                stopQueued = false;
                sendAmapState(8);
            }
            return;
        }
        if (!routeActive) {
            routeActive = true;
            alive = true;
            stopQueued = false;
            sendAmapState(8);
            Log.i(TAG, "navigation start sent via AMap broadcast (8)");
        }
    }

    private static void sendNavigationEnd() {
        if (qisiMode) {
            boolean hadRoute = routeActive;
            QisiHudBridge.end();
            if (hadRoute) {
                QisiClusterBridge.sendNaviStatus(app, 0);
                QisiClusterBridge.clearNavi(app);
                sendAmapState(9);
            }
            routeActive = false;
            stopQueued = false;
            lastTbtKey = "";
            lastSentIcon = -1;
            lastSentRawType = -1;
            lastSentMeters = -1;
            lastSentRoad = "";
            lastTbtAtMs = 0L;
            pendingIcon = -1;
            pendingRawType = -1;
            pendingMeters = -1;
            pendingTbtRoad = "";
            pendingRoad = "";
            pendingRoadValid = false;
            return;
        }
        sendNavigationEnd(remote);
    }

    private static void sendNavigationEnd(IBinder binder) {
        if (!routeActive || stopQueued) {
            cancelHeartbeat();
            return;
        }
        stopQueued = true;
        routeActive = false;
        alive = false;
        sendAmapState(9);
        lastTbtKey = "";
        lastRoadKey = "";
        lastSentIcon = -1;
        lastSentRawType = -1;
        lastSentMeters = -1;
        lastSentRoad = "";
        lastTbtAtMs = 0L;
        pendingIcon = -1;
        pendingRawType = -1;
        pendingMeters = -1;
        pendingTbtRoad = "";
        pendingRoad = "";
        pendingRoadValid = false;
        cancelHeartbeat();
        Log.i(TAG, "navigation stop sent via AMap broadcast (9)");
    }

    private static boolean sendTbt(int amapIcon, int rawType, int meters, String road) {
        if (stopping) return false;
        if (!com.carup.car.hs5.Hs5DevicePolicy.isHudForwardingEnabled(app)) return false;
        final int hudIcon = rawType >= 0 ? merchantHudIcon(rawType) : 9;
        final int roundaboutExit = readRoundaboutExit();
        // 统一仅发 AUTONAVI_STANDARD_BROADCAST_SEND (KEY_TYPE=10001)：
        // 原厂 ClusterManager 收到广播后负责转译并写入 HQVehicleService.setTbtInfoToCluster；
        // 3090/3110 若再直写 HQVehicleService TRANSACT_TBT(19)，会与 ClusterManager 每秒双写不同
        // direction/exit 值导致 HUD 图标 1Hz 闪烁。
        sendAmapGuide(hudIcon, meters, road, roundaboutExit);
        lastSentIcon = amapIcon;
        lastSentRawType = rawType;
        lastSentMeters = meters;
        lastSentRoad = road == null ? "" : road;
        lastTbtAtMs = SystemClock.elapsedRealtime();
        pendingIcon = -1;
        pendingRawType = -1;
        pendingMeters = -1;
        pendingTbtRoad = "";
        Log.i(TAG, "TBT broadcast sent raw=" + rawType + " hud=" + hudIcon
                + " amap=" + amapIcon + " meters=" + meters + " road=" + road);
        return true;
    }

    private static int readRoundaboutExit() {
        try {
            BydHudRouteState parser = routeParser;
            if (parser == null) return 0;
            if (parser.roundaboutExit > 0) return parser.roundaboutExit;
            BydHudGuidance g = parser.current();
            if (g != null && g.roundaboutExit > 0) return g.roundaboutExit;
        } catch (Throwable ignored) {}
        return 0;
    }

    public static void onHudForwardingDisabled() {
        ExecutorService exec = worker;
        if (exec != null) {
            try {
                exec.execute(() -> {
                    if (routeActive) {
                        sendNavigationEnd();
                    } else {
                        sendAmapState(9);
                    }
                });
                return;
            } catch (Throwable ignored) { }
        }
        sendAmapState(9);
    }

    private static void sendAmapState(int extraState) {
        Context ctx = app;
        if (ctx == null) return;
        try {
            Intent intent = new Intent(ACTION_AMAP_SEND);
            intent.putExtra("KEY_TYPE", 10019);
            intent.putExtra("EXTRA_STATE", extraState);
            ctx.sendBroadcast(intent);
        } catch (RuntimeException re) {
            Log.w(TAG, "HUD：平台拒绝了该广播（AUTONAVI_STANDARD_BROADCAST_SEND）: " + re.getClass().getSimpleName());
        }
    }

    private static void sendAmapGuide(int hudIcon, int meters, String road, int roundaboutExit) {
        Context ctx = app;
        if (ctx == null) return;
        try {
            BydHudRouteState rs = routeParser;
            long remMeters = rs != null && rs.remainingMeters != null ? rs.remainingMeters : -1L;
            long remSeconds = rs != null && rs.remainingSeconds != null ? rs.remainingSeconds : -1L;
            String curRoad = rs == null ? "行驶中" : rs.currentRoadForAmap();
            String remDistText = remMeters >= 0L
                    ? formatDistance((int) Math.min(remMeters, Integer.MAX_VALUE))
                    : formatDistance(Math.max(0, meters) + 5000);
            String remTimeText = remSeconds >= 0L ? formatRemainingTime(remSeconds) : "30分钟";
            Intent intent = new Intent(ACTION_AMAP_SEND);
            intent.putExtra("KEY_TYPE", 10001);
            intent.putExtra("NEW_ICON", hudIcon);
            intent.putExtra("ROUNG_ABOUT_NUM", Math.max(0, roundaboutExit));
            intent.putExtra("SEG_REMAIN_DIS", Math.max(0, meters));
            intent.putExtra("SEG_REMAIN_DIS_AUTO", formatDistance(meters));
            intent.putExtra("NEXT_ROAD_NAME", road == null ? "" : road);
            intent.putExtra("ROUTE_REMAIN_DIS_AUTO", remDistText);
            intent.putExtra("ROUTE_REMAIN_TIME_AUTO", remTimeText);
            intent.putExtra("CUR_ROAD_NAME", curRoad);
            ctx.sendBroadcast(intent);
        } catch (RuntimeException re) {
            Log.w(TAG, "HUD：平台拒绝了该广播（AUTONAVI_STANDARD_BROADCAST_SEND）: " + re.getClass().getSimpleName());
        }
    }

    private static String formatRemainingTime(long seconds) {
        if (seconds <= 0L) return "0分钟";
        long mins = (seconds + 59L) / 60L;
        if (mins >= 60L) {
            long hrs = mins / 60L;
            long rem = mins % 60L;
            return rem > 0L ? (hrs + "小时" + rem + "分钟") : (hrs + "小时");
        }
        return mins + "分钟";
    }

    private static int transactStatus(int status) {
        return transactStatus(remote, status);
    }

    private static int transactStatus(IBinder binder, int status) {
        if (binder == null) {
            Log.d(TAG, "status deferred: FAW service not connected status=" + status);
            return -1;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(status);
            if (!binder.transact(TRANSACT_STATUS, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : -1;
        } catch (Throwable failure) {
            Log.w(TAG, "status failed " + status + ": "
                    + failure.getClass().getSimpleName(), failure);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static ScheduledExecutorService ensureHeartbeat() {
        ScheduledExecutorService hb = heartbeat;
        if (hb == null && !stopping) {
            hb = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "CarUp-FawNavigation-Heartbeat");
                thread.setDaemon(true);
                return thread;
            });
            heartbeat = hb;
        }
        return hb;
    }

    private static void touchHeartbeat() {
        ScheduledExecutorService hb = ensureHeartbeat();
        if (hb == null || stopping) return;
        ScheduledFuture<?> previous = heartbeatFuture;
        if (previous != null) previous.cancel(false);
        try {
            heartbeatFuture = hb.schedule(() -> {
                ExecutorService executor = worker;
                if (executor == null) return;
                try {
                    executor.execute(FawNavigationBridge::sendAliveTimeout);
                } catch (Throwable ignored) { }
            }, ALIVE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) { }
    }

    private static void sendAliveTimeout() {
        IBinder binder = remote;
        if (binder == null || !routeActive || !alive) return;
        int result = transactStatus(binder, STATUS_DEAD);
        if (result >= 0) {
            alive = false;
            lastTbtKey = "";
            Log.i(TAG, "navigation alive timeout sent result=" + result);
        }
    }

    private static void cancelHeartbeat() {
        ScheduledFuture<?> future = heartbeatFuture;
        heartbeatFuture = null;
        if (future != null) future.cancel(false);
        ScheduledExecutorService hb = heartbeat;
        heartbeat = null;
        if (hb != null) hb.shutdownNow();
    }

    /** Exact OEM mapping from PATEO_HQNaviService ClusterManager#clusterToHUD. */
    /**
     * 参照实现 merchant.dex（红旗版）p0 的 maneuverClass → HUD 图标表，逐值复刻：
     *  - 先按 o20 把 0x5202 原始类型归组（class），再按 p0 packed-switch 取图标：
     *    class 2→2(左)、3→3(右)、4→4、5→5、6→6、7→7、8→8、9/10/0→6、
     *    11→11、12→12、13→4、14→5、17→11、18→12、19→8、24/25/26→11、28→11、
     *    65→4、66→5。
     * 旧 amapToFaw 表（左→4、右→8）在实车上左右相反，已被此表替换。
     */
    public static int merchantHudIcon(int raw) {
        if (raw < 0) return -1;
        int cls;
        if (raw == 0) {
            cls = 9;
        } else if (raw == 1 || raw == 20 || raw == 22 || raw == 52) {
            cls = 2;
        } else if (raw == 2 || raw == 21 || raw == 23 || raw == 53) {
            cls = 3;
        } else if (raw == 3 || raw == 5 || raw == 8 || raw == 9
                || raw == 15 || raw == 16 || raw == 17 || raw == 51) {
            cls = 9;
        } else if (raw == 11) {
            cls = 0;
        } else if (raw == 4 || raw == 18 || raw == 19 || raw == 26) {
            cls = 8;
        } else if (raw == 6) {
            cls = 11;
        } else if (raw == 7) {
            cls = 12;
        } else if (raw == 13) {
            cls = 4;
        } else if (raw == 14) {
            cls = 5;
        } else if (raw == 10 || raw == 12 || raw == 24 || raw == 25 || raw == 27) {
            cls = 10;
        } else if (raw == 49) {
            cls = 13;
        } else if (raw == 50) {
            cls = 14;
        } else if (raw == 47) {
            cls = 2;
        } else if (raw == 48) {
            cls = 3;
        } else if (raw >= 28 && raw < 47) {
            // 参照实现 o20.b() 字节码 28..46 不命中任何分支，保留初值 12
            cls = 12;
        } else {
            cls = 0;
        }
        switch (cls) {
            case 2: return 2;   // 左转
            case 3: return 3;   // 右转
            case 4: return 4;
            case 5: return 5;
            case 6: return 6;
            case 7: return 7;
            case 8: return 8;
            case 11: return 11;
            case 12: return 12;
            case 13: return 4;
            case 14: return 5;
            case 17: return 11;
            case 18: return 12;
            case 19: return 8;
            case 24:
            case 25:
            case 26:
            case 28:
                return 11;
            case 65: return 4;
            case 66: return 5;
            default: return 9;  // class 0/9/10：直行/抵达
        }
    }

    static int amapToFaw(int icon) {
        switch (icon) {
            case 2: return 4;
            case 3: return 8;
            case 4: return 3;
            case 5: return 9;
            case 6: return 5;
            case 7: return 7;
            case 8: return 6;
            case 9: return 2;
            case 10: return 24;
            case 11: return 21;
            case 12: return 22;
            case 13: return 25;
            case 14: return 26;
            case 15: return 27;
            case 16: return 28;
            case 17: return 19;
            case 18: return 20;
            case 19: return 10;
            case 20: return 23;
            case 21: return 11;
            case 22: return 12;
            case 23: return 13;
            case 24: return 14;
            case 25: return 15;
            case 26: return 16;
            case 27: return 17;
            case 28: return 18;
            default: return 0;
        }
    }

    private static String formatDistance(int meters) {
        int clamped = Math.max(0, meters);
        if (clamped >= 10000) {
            return (clamped / 1000) + "km";
        }
        if (clamped >= 1000) {
            return String.format(Locale.US, "%.1fkm", clamped / 1000.0f);
        }
        return clamped + "m";
    }

    public static boolean isNavigationActive() {
        return routeActive && (SystemClock.elapsedRealtime() - lastTbtAtMs) < ALIVE_TIMEOUT_MS;
    }

    public static com.shilapi.xcertplay.hud.HudLaneGuidance currentLaneGuidance() {
        BydHudRouteState rs = routeParser;
        return rs != null ? rs.currentLaneGuidance() : null;
    }

    public static com.shilapi.xcertplay.hud.HudTrafficLight currentTrafficLight() {
        BydHudRouteState rs = routeParser;
        return rs != null ? rs.currentTrafficLight(SystemClock.elapsedRealtime()) : null;
    }

    /** Clears active HUD/cluster route state immediately when CarPlay drops (aligned with 22hs5play CarPlayHostActivity.L). */
    public static void clearRoute() {
        ExecutorService exec = worker;
        if (exec != null && !stopping) {
            try {
                exec.execute(() -> {
                    if (stopping) return;
                    if (routeParser != null) {
                        routeParser.clear();
                        com.carup.car.ultra.CarPlayDataHub.get().submitNav(routeParser);
                    }
                    sendNavigationEnd();
                });
                return;
            } catch (Throwable ignored) {
            }
        }
        BydHudRouteState rs = routeParser;
        if (rs != null) {
            rs.clear();
            com.carup.car.ultra.CarPlayDataHub.get().submitNav(rs);
        }
    }

    private static boolean is3110(Context context) {
        try {
            com.carup.car.panel.Hs5FirmwareCheck.Result fw =
                    com.carup.car.panel.Hs5FirmwareCheck.detect(context);
            return fw != null && (fw.isStrict3110 || (!fw.isQisi && fw.hasHqVehicle));
        } catch (Throwable failure) {
            Log.w(TAG, "HS5 environment probe failed: "
                    + failure.getClass().getSimpleName(), failure);
            return false;
        }
    }
}
