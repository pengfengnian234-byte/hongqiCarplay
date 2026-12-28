package com.carup.car.ultra;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import com.carup.car.ultra.merchant.MerchantAmbientFrameSource;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * HS5 3110 只读车辆信号客户端。
 *
 * 绑定 com.faw.hqzl3.hqvehicleservice/.HQVehicleService（exported、无服务级权限），
 * 通过 IVehicleRemoteClienter 的固定事务号读取少量车辆状态。
 * 事务号来自 3110 固件（PATEO_HQVehicleService），不是推测值。
 *
 * 约束：
 *  - 只读，不调用任何 set/open/close 事务；
 *  - 所有失败都在本地吞掉，不抛给界面，不影响 CarPlay 链路；
 *  - 轮询在后台线程，1s 一次；界面只读取最近快照；
 *  - 单位未知，调用方不得把原始值用于安全相关判断。
 */
public final class UltraVehicleClient {
    private static final String TAG = "CARUP-ULTRA-VEH";

    public static final String SERVICE_PACKAGE = "com.faw.hqzl3.hqvehicleservice";
    public static final String SERVICE_CLASS =
            "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    private static final String DESCRIPTOR =
            "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    /**
     * CarStateChangedListener 回调 Parcel 携带的接口 token 是 listener 自身的描述符，
     * 不是服务端 DESCRIPTOR。改前用 DESCRIPTOR 去 enforce 回调包 →
     * "expected IVehicleRemoteClienter but read IVehicleCarStateChangedListener"
     * （2026-12-26 实车日志 131 条实证）→ 速度/挡位/门态/安全带订阅推送全部解析失败，
     * 只剩轮询兜底。注册（tx3 writeInterfaceToken）仍用服务端 DESCRIPTOR，不变。
     */
    private static final String LISTENER_DESCRIPTOR =
            "com.faw.hqzl3.hqvehicleproxy.IVehicleCarStateChangedListener";

    /* 3110 IVehicleRemoteClienter.Stub 事务号（工具输出核对）。 */
    private static final int TX_CAR_SPEED = 78;
    private static final int TX_REMAIN_MILEAGE = 73;
    private static final int TX_CAR_IGNITION = 74;
    private static final int TX_TOTAL_MILEAGE = 95;
    private static final int TX_AVG_FUEL_CONSUMPTION = 96;
    private static final int TX_REMAIN_FUEL = 106;
    private static final int TX_AC_STATE = 41;
    private static final int TX_AC_TEMPERATURE = 44;
    private static final int TX_AC_VOLUME = 46;
    private static final int TX_AC_BLOW_MODE = 48;
    private static final int TX_AC_DEFOG = 53;
    private static final int TX_AC_AUTO_MODE = 58;
    private static final int TX_GEAR = 77;
    private static final int TX_REMAIN_BATTERY = 94;
    private static final int TX_CAR_ELECTRIC = 72;
    private static final int TX_IN_CAR_PM25 = 61;
    private static final int TX_TYRE_PRESSURE = 98;
    // 6 个缺失项（ICarVehicleStateManagerSDK 全量对账补齐）
    private static final int TX_CAR_RUNNING_TIME = 99;
    private static final int TX_CHARGING_PORT = 100;
    private static final int TX_AVG_POWER_CONSUMPTION = 105;
    private static final int TX_DSM_OPEN_STATE = 92;
    private static final int TX_POSITION_LIGHT = 89;
    /** 门/盖真值（IVehicleRemoteClienter.Stub TRANSACTION 常量，工具输出核对）：
     *  getCarDoorState(areaId) areaId 同 VehicleAreaDoor：1/4/16/64 四门,
     *  0x10000000 引擎盖;尾门走专用 getTrunkLidStatus()。返回 1=开。 */
    private static final int TX_CAR_DOOR_STATE = 76;
    private static final int TX_TRUNK_LID_STATUS = 103;
    /** 告警/状态真值 tx（IVehicleRemoteClienter.Stub 常量,工具输出核对）。
     *  注：两固件均无 OBD-II DTC 读取接口——"故障码"以这组真实告警状态为准。 */
    private static final int TX_CAR_BRAKE = 82;
    private static final int TX_SEAT_BELT_STATUS = 75;
    private static final int TX_TIRE_PRESSURE_STATUS = 97;
    private static final int TX_CHARGING_PORT_STATUS = 100;
    private static final int TX_CAR_FCW = 80;
    private static final int TX_CAR_AEB = 81;
    private static final int TX_FATIGUE_DRIVING = 107;
    private static final int TX_LDW_STATUS = 112;
    private static final int TX_BSD_STATUS = 110;
    private static final int TX_CAR_BMS = 79;
    private static final int DOOR_ROW1_LEFT = 1;
    private static final int DOOR_ROW1_RIGHT = 4;
    private static final int DOOR_ROW2_LEFT = 16;
    private static final int DOOR_ROW2_RIGHT = 64;
    private static final int DOOR_HOOD = 0x10000000;

    // ---- v388 HAL 真值源（22hs5play gf.java 同款：ENGINE_RPM/COOLANT/OIL/外温等,
    //      3110 上转速与水温只走 android.car HAL,HQVehicleService tx 表没有）----
    private Object halCar;
    private Object halPropManager;
    private java.lang.reflect.Method halGetProperty;
    private java.lang.reflect.Method halGetConfig;
    private Class<?> halPropIds;
    private boolean halDisabled;
    private static volatile UltraVehicleClient sInstance;

    private void ensureHal() {
        if (halDisabled || halPropManager != null) {
            return;
        }
        try {
            Class<?> carClass = Class.forName("android.car.Car");
            java.lang.reflect.Method create = null;
            for (java.lang.reflect.Method m : carClass.getMethods()) {
                if ("createCar".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    create = m;
                    break;
                }
            }
            if (create == null) {
                halDisabled = true;
                return;
            }
            halCar = create.invoke(null, context);
            java.lang.reflect.Method getManager = null;
            for (java.lang.reflect.Method m : carClass.getMethods()) {
                if ("getCarManager".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    getManager = m;
                    break;
                }
            }
            Object manager = getManager != null ? getManager.invoke(halCar, "property") : null;
            if (manager == null) {
                halDisabled = true;
                return;
            }
            for (java.lang.reflect.Method m : manager.getClass().getMethods()) {
                if ("getProperty".equals(m.getName()) && m.getParameterTypes().length == 3) {
                    halGetProperty = m;
                } else if ("getCarPropertyConfig".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    halGetConfig = m;
                }
            }
            halPropIds = Class.forName("android.car.VehiclePropertyIds");
            halPropManager = manager;
            sInstance = this;
            Log.i(TAG, "HAL ready (rpm/coolant source)");
        } catch (Throwable t) {
            halDisabled = true;
            Log.i(TAG, "android.car unavailable: " + t.getClass().getSimpleName());
        }
    }

    private int resolveHalAreaId(int propId, int preferredArea) {
        try {
            if (halGetConfig != null && halPropManager != null) {
                Object cfg = halGetConfig.invoke(halPropManager, propId);
                if (cfg != null) {
                    int[] areas = (int[]) cfg.getClass().getMethod("getAreaIds").invoke(cfg);
                    if (areas != null && areas.length > 0) {
                        for (int a : areas) {
                            if (a == preferredArea) return a;
                        }
                        return areas[0];
                    }
                }
            }
        } catch (Throwable ignored) {}
        return preferredArea;
    }

    private static Object extractAvailableHalValue(Object raw) {
        if (raw == null) return null;
        try {
            Object st = raw.getClass().getMethod("getStatus").invoke(raw);
            if (st instanceof Integer && ((Integer) st).intValue() != 0) {
                return null; // STATUS_AVAILABLE == 0 required
            }
        } catch (Throwable ignored) {}
        try {
            return raw.getClass().getMethod("getValue").invoke(raw);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    private Float halFloat(String prop) {
        if (halPropManager == null) {
            return null;
        }
        try {
            java.lang.reflect.Field f = halPropIds.getField(prop);
            int id = f.getInt(null);
            int area = resolveHalAreaId(id, 0);
            Object r = extractAvailableHalValue(halGetProperty.invoke(halPropManager, Float.class, id, area));
            return r instanceof Number ? ((Number) r).floatValue() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // HVAC HAL remains read-only; climate writes use Qisi or local software state.

    /** 门态监听（UltraClusterWindow → UltraVehicleAlertView 真值浮层）。 */
    public interface DoorListener {
        void onDoors(boolean fl, boolean fr, boolean rl, boolean rr,
                     boolean hood, boolean trunk);
    }

    private volatile DoorListener doorListener;

    // ================= 订阅式信号（tx3 CarStateChangedListener Binder） =================
    /** 订阅推送缓存（实时值，轮询作为校准兜底；NA=未收到）。 */
    public static volatile int subSpeed = UltraVehicleState.NA;
    public static volatile int subGear = UltraVehicleState.NA;
    public static volatile int subBelt = UltraVehicleState.NA;
    public static volatile int subFatigue = UltraVehicleState.NA;
    private Binder carStateBinder;
    private boolean subscribeTried;
    private volatile boolean subscribed;

    /** CarStateChangedListener 回调号（Stub TRANSACTION 常量,工具输出核对）：
     *  8 门态(areaId,state) 10 速度 11 挡位 12 安全带(areaId,state) 7 疲劳等级。 */
    private Binder buildCarStateBinder() {
        return new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply,
                                         int flags) {
                try {
                    data.enforceInterface(LISTENER_DESCRIPTOR);
                    switch (code) {
                        case 8: {
                            int areaId = data.readInt();
                            int state = data.readInt();
                            onSubDoor(areaId, state);
                            break;
                        }
                        case 10: {
                            subSpeed = data.readInt();
                            break;
                        }
                        case 11: {
                            subGear = data.readInt();
                            break;
                        }
                        case 12: {
                            int area = data.readInt();
                            int st = data.readInt();
                            if (st == 1) {
                                subBelt = 1; // 任一座位未系告警
                            } else if (subBelt == 1) {
                                subBelt = 0;
                            }
                            break;
                        }
                        case 7: {
                            subFatigue = data.readInt();
                            break;
                        }
                        default:
                            break;
                    }
                    if (reply != null) {
                        reply.writeNoException();
                    }
                    return true;
                } catch (Throwable ignored) {
                    try {
                        return super.onTransact(code, data, reply, flags);
                    } catch (android.os.RemoteException re) {
                        return false;
                    }
                }
            }

            /** 门态 areaId（VehicleAreaDoor 语义）→ 更新缓存并切回主线程分发，避免 Binder 线程触 UI 异常。 */
            private void onSubDoor(int areaId, int state) {
                boolean open = state == 1;
                if (areaId == 1) {
                    lastFl = open;
                } else if (areaId == 4) {
                    lastFr = open;
                } else if (areaId == 16) {
                    lastRl = open;
                } else if (areaId == 64) {
                    lastRr = open;
                } else if (areaId == 0x10000000) {
                    lastHood = open;
                } else if (areaId == 0x20000000) {
                    lastTrunk = open;
                } else {
                    return;
                }
                final DoorListener l = doorListener != null ? doorListener : globalDoorListener;
                if (l == null) {
                    return;
                }
                final boolean fl = lastFl, fr = lastFr, rl = lastRl, rr = lastRr,
                        hood = lastHood, trunk = lastTrunk;
                mainHandler.post(() -> {
                    try {
                        l.onDoors(fl, fr, rl, rr, hood, trunk);
                    } catch (Throwable ignored) {}
                });
            }
        };
    }

    /** 订阅值覆盖的门态缓存（onSubDoor 用）。 */
    static volatile boolean lastFl, lastFr, lastRl, lastRr, lastHood, lastTrunk;

    /** tx3 注册订阅（幂等；轮询保留为订阅失败/校准兜底）。 */
    private void trySubscribe(IBinder current) {
        if (subscribeTried || current == null) {
            return;
        }
        subscribeTried = true;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            if (carStateBinder == null) {
                carStateBinder = buildCarStateBinder();
            }
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(carStateBinder);
            boolean ok = current.transact(3, data, reply, 0); // registerCarStateChangedListener
            subscribed = ok;
            Log.i(TAG, "car state subscribe (tx3) ok=" + ok);
        } catch (Throwable t) {
            Log.w(TAG, "subscribe fail: " + t.getClass().getSimpleName());
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 全局门态监听（静态桥：UltraClusterWindow 浮层，实例化前即可挂）。 */
    private static volatile DoorListener globalDoorListener;

    public static void setGlobalDoorListener(DoorListener l) {
        globalDoorListener = l;
    }

    public void setDoorListener(DoorListener l) {
        doorListener = l;
    }

    /** 空调分区索引未知；0 为驱动侧候选，失败时字段为 NA。 */
    private static final int AC_ZONE_DRIVER = 0;
    /**
     * 整轮轮询周期。全部车辆信号共用这一轮，每轮约 50 次 Binder 读取，保持 1000ms。
     * 参照实现 q54.java:233,357 的 200ms 只针对挡位专用线程（其它信号另有通道），
     * v2 由 {@link #GEAR_POLL_INTERVAL_MS} 的挡位快通道对应；transact 3 订阅监听是 v2 扩展，挡位不依赖它。
     */
    static final long POLL_INTERVAL_MS = 1000L;
    /** 挡位快通道周期，对齐参照实现挡位专用线程的 200ms（q54.java:233,357）。 */
    static final long GEAR_POLL_INTERVAL_MS = 200L;
    private static final long REBIND_DELAY_MS = 5000L;
    private static final int MAX_BIND_ATTEMPTS = 3;

    public interface Listener {
        void onState(UltraVehicleState state);
    }

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private ScheduledExecutorService worker;
    private ScheduledFuture<?> pollFuture;
    private ScheduledFuture<?> gearFuture;
    /** 挡位快通道最近一次有效读数；只在 worker 线程上更新，stop() 时复位。 */
    private volatile int fastGear = UltraVehicleState.NA;
    /** 挡位读数（参照实现 r54：raw + 采样时刻，有效 1000ms / 保留 3000ms）；快通道每 200ms 刷新，stop() 时复位。 */
    private static volatile int gearSampleRaw = UltraVehicleState.NA;
    private static volatile long gearSampleAtMs = 0L;
    private ServiceConnection connection;
    private volatile IBinder binder;
    private volatile boolean started;
    private volatile boolean binding;
    private volatile int bindFailures;
    private volatile UltraVehicleState last;
    private volatile Listener listener;

    public UltraVehicleClient(Context context) {
        Context application = context == null ? null : context.getApplicationContext();
        this.context = application != null ? application : context;
    }

    public void start(Listener newListener) {
        synchronized (lock) {
            listener = newListener;
            if (started || context == null) {
                return;
            }
            started = true;
            bindFailures = 0;
            worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "CarUp-UltraVehicle");
                thread.setDaemon(true);
                return thread;
            });
            ensureBoundLocked();
        }
    }

    public void stop() {
        ServiceConnection oldConnection;
        Object oldCar;
        synchronized (lock) {
            started = false;
            listener = null;
            if (pollFuture != null) {
                pollFuture.cancel(false);
                pollFuture = null;
            }
            if (gearFuture != null) {
                gearFuture.cancel(false);
                gearFuture = null;
            }
            fastGear = UltraVehicleState.NA;
            gearSampleRaw = UltraVehicleState.NA;
            gearSampleAtMs = 0L;
            if (worker != null) {
                worker.shutdownNow();
                worker = null;
            }
            binder = null;
            binding = false;
            oldConnection = connection;
            connection = null;
            last = null;
            oldCar = halCar;
            halCar = null;
            halPropManager = null;
            halDisabled = false;
            subscribed = false;
            subscribeTried = false;
        }
        if (oldCar != null) {
            try {
                oldCar.getClass().getMethod("disconnect").invoke(oldCar);
            } catch (Throwable ignored) {}
        }
        if (oldConnection != null) {
            try {
                context.unbindService(oldConnection);
            } catch (Throwable ignored) {
                // 未绑定成功或系统已清理时 unbind 会抛异常，忽略。
            }
        }
    }

    public UltraVehicleState getLastState() {
        return last;
    }

    /** 最近一次绑定/轮询失败原因（诊断用），成功建立后清空。 */
    public volatile String lastError;

    private void ensureBoundLocked() {
        if (!started || binder != null || binding) {
            return;
        }
        binding = true;
        if (connection == null) {
            connection = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    synchronized (lock) {
                        binder = service;
                        binding = false;
                        bindFailures = 0;
                    }
                    startPolling();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    synchronized (lock) {
                        binder = null;
                        binding = false;
                    }
                    lastError = "service disconnected";
                    emit(UltraVehicleState.unavailable("车辆服务已断开"));
                    scheduleRebind();
                }
            };
        }
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(SERVICE_PACKAGE, SERVICE_CLASS));
            boolean bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            if (!bound) {
                binding = false;
                bindFailures++;
                lastError = "bindService returned false (" + bindFailures + "/" + MAX_BIND_ATTEMPTS + ")";
                Log.i(TAG, "车辆服务绑定失败 (" + bindFailures + "/" + MAX_BIND_ATTEMPTS + ")");
                emit(UltraVehicleState.unavailable("车辆服务绑定失败"));
                scheduleRebind();
            }
        } catch (Throwable failure) {
            binding = false;
            bindFailures++;
            lastError = failure.getClass().getSimpleName() + " on bind ("
                    + bindFailures + "/" + MAX_BIND_ATTEMPTS + ")";
            Log.w(TAG, "bindService failed (" + bindFailures + "/" + MAX_BIND_ATTEMPTS + "): "
                    + failure.getClass().getSimpleName());
            emit(UltraVehicleState.unavailable("车辆服务不可用"));
            scheduleRebind();
        }
    }

    private void scheduleRebind() {
        ScheduledExecutorService executor;
        synchronized (lock) {
            if (!started || bindFailures >= MAX_BIND_ATTEMPTS) {
                return;
            }
            executor = worker;
        }
        if (executor == null || executor.isShutdown()) {
            return;
        }
        try {
            executor.schedule(new Runnable() {
                @Override
                public void run() {
                    synchronized (lock) {
                        ensureBoundLocked();
                    }
                }
            }, REBIND_DELAY_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private void startPolling() {
        synchronized (lock) {
            if (!started || worker == null) {
                return;
            }
            if (pollFuture != null && !pollFuture.isCancelled()) {
                return;
            }
            try {
                pollFuture = worker.scheduleWithFixedDelay(new Runnable() {
                    @Override
                    public void run() {
                        pollOnce();
                    }
                }, 0L, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
                // 挡位快通道与整轮同在单线程 worker 上串行执行，不会与整轮并发，也不会堆积。
                gearFuture = worker.scheduleWithFixedDelay(new Runnable() {
                    @Override
                    public void run() {
                        pollGearOnce();
                    }
                }, GEAR_POLL_INTERVAL_MS, GEAR_POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 挡位读数前后两次都有效且发生变化时，才补跑一次整轮；抽成纯函数便于单测。 */
    static boolean gearChangeNeedsRefresh(int previous, int next) {
        return previous != UltraVehicleState.NA && next != UltraVehicleState.NA && next != previous;
    }

    /**
     * 挡位快通道：每 200ms 只读一次挡位（transact 77），读数变化时立刻补跑一次整轮，
     * 新挡位经现有的 submit / emit 路径送出。整轮仍按 {@link #POLL_INTERVAL_MS}。
     */
    private void pollGearOnce() {
        IBinder current = binder;
        if (current == null) {
            return;
        }
        long sampleAtMs = android.os.SystemClock.elapsedRealtime();
        int next = readInt(current, TX_GEAR, false);
        int previous = fastGear;
        if (next != UltraVehicleState.NA) {
            fastGear = next;
        }
        // 参照实现 q54.java:321-345：读到的挡位在 0~8 才发布 new r54(raw, 采样时刻, 1000L, 3000L)
        if (next >= 0 && next <= 8) {
            gearSampleRaw = next;
            gearSampleAtMs = sampleAtMs;
        }
        if (gearChangeNeedsRefresh(previous, next)) {
            pollOnce();
        }
    }

    /**
     * 沉浸面板用的挡位读数（参照实现 r54：raw + 采样时刻 + validMillis=1000 + retainedMillis=3000，q54.java:343）。
     * 快通道 200ms 读一次，所以读数年龄最多约 200ms；读不到时不再刷新，1000ms 后自然失效、3000ms 后保留期也结束。
     *
     * @return 没有任何读数时返回 null。
     */
    public static MerchantAmbientFrameSource.GearReading gearReading() {
        long atMs = gearSampleAtMs;
        if (atMs <= 0L) {
            return null;
        }
        return new MerchantAmbientFrameSource.GearReading(gearSampleRaw, atMs, 1000L, 3000L);
    }

    private void pollOnce() {
        IBinder current = binder;
        if (current == null) {
            emit(UltraVehicleState.unavailable("等待车辆服务"));
            return;
        }
        // 订阅注册（tx3 一次；订阅推送门/速/挡/带/疲劳，轮询降为校准兜底）
        if (!subscribed) {
            trySubscribe(current);
        }
        int speed = readInt(current, TX_CAR_SPEED, false);
        int range = readInt(current, TX_REMAIN_MILEAGE, false);
        int ignition = readInt(current, TX_CAR_IGNITION, false);
        int mileage = readInt(current, TX_TOTAL_MILEAGE, false);
        int avgFuel = readInt(current, TX_AVG_FUEL_CONSUMPTION, false);
        int fuel = readInt(current, TX_REMAIN_FUEL, false);
        int acOn = readInt(current, TX_AC_STATE, true);
        float acTemp = readFloat(current, TX_AC_TEMPERATURE, true);
        int acVolume = readInt(current, TX_AC_VOLUME, true);
        int acBlow = readInt(current, TX_AC_BLOW_MODE, true);
        int acDefog = readInt(current, TX_AC_DEFOG, false);
        int acAuto = readInt(current, TX_AC_AUTO_MODE, true);
        int gear = readInt(current, TX_GEAR, false);
        int battery = readInt(current, TX_REMAIN_BATTERY, false);
        int electric = readInt(current, TX_CAR_ELECTRIC, false);
        int pm25 = readInt(current, TX_IN_CAR_PM25, false);
        float tireFrontLeft = readFloatArg(current, TX_TYRE_PRESSURE, 0);
        float tireFrontRight = readFloatArg(current, TX_TYRE_PRESSURE, 1);
        float tireRearLeft = readFloatArg(current, TX_TYRE_PRESSURE, 2);
        float tireRearRight = readFloatArg(current, TX_TYRE_PRESSURE, 3);

        int successful = countReadable(speed, range, ignition, mileage, avgFuel, fuel);
        pollDoors(current);
        // 6 个补齐项（ICarVehicleStateManagerSDK 全量对账）
        int runningTime = readInt(current, TX_CAR_RUNNING_TIME, false);
        int chargingPort = readIntArg(current, TX_CHARGING_PORT, 0);
        int avgPower = readInt(current, TX_AVG_POWER_CONSUMPTION, false);
        int dsmOpen = readInt(current, TX_DSM_OPEN_STATE, false);
        int posLight = readInt(current, TX_POSITION_LIGHT, false);
        int tireStatus = readIntArg(current, TX_TIRE_PRESSURE_STATUS, 0);
        // 告警真值（索引固定见 UltraVehicleState.alarms 注释）
        int[] alarms = new int[10];
        alarms[0] = readInt(current, TX_CAR_BRAKE, false);
        alarms[1] = readInt(current, TX_SEAT_BELT_STATUS, false);
        alarms[2] = readInt(current, TX_TIRE_PRESSURE_STATUS, false);
        alarms[3] = readInt(current, TX_CHARGING_PORT_STATUS, false);
        alarms[4] = readInt(current, TX_CAR_FCW, false);
        alarms[5] = readInt(current, TX_CAR_AEB, false);
        alarms[6] = readInt(current, TX_FATIGUE_DRIVING, false);
        alarms[7] = readInt(current, TX_LDW_STATUS, false);
        alarms[8] = readInt(current, TX_BSD_STATUS, false);
        alarms[9] = readInt(current, TX_CAR_BMS, false);
        final int[] alarmsOut = alarms;
        // HAL 真值补齐（22hs5play gf.java 同款——3110 转速/水温只走 HAL）
        ensureHal();
        float halOil = Float.NaN, halCoolant = Float.NaN, halAmbient = Float.NaN;
        int halNight = UltraVehicleState.NA, halRpm = UltraVehicleState.NA;
        Float hv = halFloat("ENGINE_OIL_TEMP");
        if (hv != null && hv > -40f && hv < 150f) {
            halOil = hv;
        }
        hv = halFloat("ENGINE_COOLANT_TEMP");
        if (hv != null && hv > -40f && hv < 150f) {
            halCoolant = hv;
        }
        hv = halFloat("ENV_OUTSIDE_TEMPERATURE");
        if (hv != null && hv > -40f && hv < 90f) {
            halAmbient = hv;
        }
        Float rpmV = halFloat("ENGINE_RPM");
        if (rpmV != null && rpmV >= 0f && rpmV < 10000f) {
            halRpm = Math.round(rpmV);
        }
        Boolean night = null;
        try {
            if (halPropManager != null) {
                java.lang.reflect.Field f = halPropIds.getField("NIGHT_MODE");
                int nightId = f.getInt(null);
                Object r = extractAvailableHalValue(halGetProperty.invoke(halPropManager, Boolean.class,
                        nightId, resolveHalAreaId(nightId, 0)));
                night = r instanceof Boolean ? (Boolean) r : null;
            }
        } catch (Throwable ignored) {
        }
        if (night != null) {
            halNight = night ? 1 : 0;
        }
        if (halNight == UltraVehicleState.NA && posLight != UltraVehicleState.NA) {
            halNight = posLight > 0 ? 1 : 0;
        }
        if (halNight != UltraVehicleState.NA) {
            try {
                com.carup.car.cluster.Hs5VehicleLifecycleGuard.onVehicleNightMode(halNight);
            } catch (Throwable ignored) {}
        }
        lastError = successful == 0 ? "all reads NA" : null;
        String note;
        if (successful == 0) {
            note = "车辆服务无响应";
        } else if (acOn == UltraVehicleState.NA) {
            note = "车辆基本信号可读；空调字段不可用";
        } else {
            note = "HQVehicleService 原始值";
        }
        UltraVehicleState state = new UltraVehicleState(successful > 0, speed, fuel,
                range, mileage, avgFuel, ignition, acOn, acTemp, acVolume, acBlow,
                acAuto, acDefog, gear, battery, electric, pm25,
                tireFrontLeft, tireFrontRight, tireRearLeft, tireRearRight,
                halOil, halCoolant, halAmbient, halNight, halRpm,
                note, System.currentTimeMillis());
        state.alarms = alarmsOut;
        // 参照实现 gf.java:370-373 的 parkingBrake 是独立信号，缺读时下发 null。
        // tx82 读到 0 / 1 才算有值；读失败时 alarms[0] 是 NA。
        state.parkingBrake = alarmsOut[0] == 1 ? 1 : alarmsOut[0] == 0 ? 0 : UltraVehicleState.NA;
        // 故障告警灯填充——复用本轮已读 alarms 与 dsmOpen，避免重复 1s 同步 Binder 读取
        state.initLamps();
        fillLamps(state, current, alarmsOut, dsmOpen);
        // 订阅值合并（实时推送优先于轮询快照；NA=未收到不覆盖）
        // speed/gear 是 final，订阅合并通过 alarms 透传（VehicleDataHub 校验时读取）
        if (subBelt != UltraVehicleState.NA) {
            state.alarms[1] = subBelt;
        }
        if (subFatigue != UltraVehicleState.NA) {
            state.alarms[6] = subFatigue;
        }
        // 提交全局数据单例（一处解析，多处渲染）
        VehicleDataHub.get().submit(state);
        emit(state);
    }

    private static int countReadable(int... values) {
        int count = 0;
        for (int value : values) {
            if (value != UltraVehicleState.NA) {
                count++;
            }
        }
        return count;
    }

    private static int readInt(IBinder binder, int transaction, boolean hasArg) {
        try {
            return callInt(binder, transaction, hasArg);
        } catch (Throwable failure) {
            return UltraVehicleState.NA;
        }
    }

    /** 带参整读（getCarDoorState(areaId) 等）。 */
    private static int readIntArg(IBinder binder, int transaction, int arg) {
        try {
            return callIntArg(binder, transaction, arg);
        } catch (Throwable failure) {
            return UltraVehicleState.NA;
        }
    }

    /** 门/盖真值轮询：getCarDoorState(areaId)×5 + getTrunkLidStatus()；1=开。 */
    // ================= 故障告警灯填充 =================

    /** 从 tx 通道读取故障灯状态（null=该灯网关未转发到 IVI 域，不可用）。 */
    private void fillLamps(UltraVehicleState state, IBinder current, int[] alarms, int dsmOpen) {
        Boolean[] l = state.lamps;
        if (l == null || current == null) return;
        try {
            // 🛞 制动（复用 alarms[0]）
            l[6] = alarms[0] == 1;                                         // BRAKE_SYS
            // 🛞 胎压告警（任一轮异常）
            int tpmsFl = readIntArg(current, TX_TIRE_PRESSURE_STATUS, 1);
            int tpmsFr = readIntArg(current, TX_TIRE_PRESSURE_STATUS, 4);
            int tpmsRl = readIntArg(current, TX_TIRE_PRESSURE_STATUS, 16);
            int tpmsRr = readIntArg(current, TX_TIRE_PRESSURE_STATUS, 64);
            l[8] = (tpmsFl == 1 || tpmsFr == 1 || tpmsRl == 1 || tpmsRr == 1); // TPMS
            // 电源（复用 alarms[9]）
            l[9] = alarms[9] == 1;                                         // BAT_CHARGE
            // 🧠 ADAS（复用 alarms[4/7/8] 与 dsmOpen；v502: NA 不再误判为 DMS_FAULT）
            l[11] = alarms[4] == 1;                                        // FCW
            l[12] = alarms[7] == 1;                                        // LDW
            l[13] = alarms[8] == 1;                                        // BSD
            l[14] = dsmOpen != UltraVehicleState.NA && dsmOpen != 0;       // DMS_FAULT
            // 🚪 车身
            l[15] = readIntArg(current, TX_SEAT_BELT_STATUS, 1) == 1;      // SEAT_BELT_DRIVER
            l[16] = readIntArg(current, TX_SEAT_BELT_STATUS, 4) == 1;      // SEAT_BELT_PASS
            l[17] = (lastFl || lastFr || lastRl || lastRr);                // DOOR_OPEN（复用 pollDoors 结果）
            l[18] = lastHood;                                              // HOOD_OPEN
            l[19] = lastTrunk;                                             // TRUNK_OPEN
            // 📌 其它（阈值判断）
            if (state.fuel != UltraVehicleState.NA && state.fuel >= 0 && state.fuel <= 12) {
                l[21] = true; // LOW_FUEL（≤12%）
            } else if (state.fuel != UltraVehicleState.NA) {
                l[21] = false;
            }
            // 水温过高（VHAL 或 tx 读取，≥115°C）
            if (!Float.isNaN(state.coolantTempC)) {
                l[3] = state.coolantTempC >= 115f; // ENG_TEMP_HIGH
            }
            // 以下灯在 3110 IVehicleRemoteClienter 中无直接 tx 方法，
            // 网关可能未转发到 IVI 域——保持 null（不可用）：
            // l[0]  MIL       — ECM 排放故障灯（需 CAN bit 解码）
            // l[1]  SVS       — 发动机系统故障（需 CAN bit）
            // l[2]  OIL_PRESS — 机油压力（需 CAN bit）
            // l[4]  ABS       — ABS 故障（需 CAN bit）
            // l[5]  ESC       — ESC 稳定（VHAL ID_ESP_OFF_LAMP_STATUS 可能有）
            // l[7]  EPB_FAULT — 电子驻车故障（需 CAN bit）
            // l[10] SRS_AIRBAG — 气囊故障（需 CAN bit）
            // l[20] TCU_FAULT — 变速箱故障（需 CAN bit）
            // l[22] WASH_FLUID — 洗涤液低（需 CAN bit）
            // l[23] LAMP_FAULT — 灯光故障（需 CAN bit）
        } catch (Throwable ignored) {
        }
    }

    private void pollDoors(IBinder current) {
        DoorListener l = doorListener != null ? doorListener : globalDoorListener;
        if (current == null || l == null) {
            return;
        }
        int fl = readIntArg(current, TX_CAR_DOOR_STATE, DOOR_ROW1_LEFT);
        int fr = readIntArg(current, TX_CAR_DOOR_STATE, DOOR_ROW1_RIGHT);
        int rl = readIntArg(current, TX_CAR_DOOR_STATE, DOOR_ROW2_LEFT);
        int rr = readIntArg(current, TX_CAR_DOOR_STATE, DOOR_ROW2_RIGHT);
        int hood = readIntArg(current, TX_CAR_DOOR_STATE, DOOR_HOOD);
        int trunk = readInt(current, TX_TRUNK_LID_STATUS, false);
        // 同步订阅门态缓存（订阅单门推送的其他门位取自此）
        lastFl = fl == 1;
        lastFr = fr == 1;
        lastRl = rl == 1;
        lastRr = rr == 1;
        lastHood = hood == 1;
        lastTrunk = trunk == 1;
        final boolean flO = fl == 1, frO = fr == 1, rlO = rl == 1, rrO = rr == 1;
        final boolean hO = hood == 1, tO = trunk == 1;
        mainHandler.post(() -> {
            DoorListener dl = doorListener != null ? doorListener : globalDoorListener;
            if (dl != null) {
                dl.onDoors(flO, frO, rlO, rrO, hO, tO);
            }
        });
    }

    private static float readFloat(IBinder binder, int transaction, boolean hasArg) {
        try {
            return callFloat(binder, transaction, hasArg);
        } catch (Throwable failure) {
            return Float.NaN;
        }
    }

    private static float readFloatArg(IBinder binder, int transaction, int arg) {
        try {
            return callFloatArg(binder, transaction, arg);
        } catch (Throwable failure) {
            return Float.NaN;
        }
    }

    private static int callInt(IBinder binder, int transaction, boolean hasArg)
            throws RemoteException {
        if (hasArg) {
            return callIntArg(binder, transaction, AC_ZONE_DRIVER);
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!binder.transact(transaction, data, reply, 0)) {
                throw new RemoteException("transact " + transaction + " failed");
            }
            reply.readException();
            return reply.readInt();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static int callIntArg(IBinder binder, int transaction, int arg)
            throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(arg);
            if (!binder.transact(transaction, data, reply, 0)) {
                throw new RemoteException("transact " + transaction + " failed");
            }
            reply.readException();
            return reply.readInt();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static float callFloat(IBinder binder, int transaction, boolean hasArg)
            throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (hasArg) {
                data.writeInt(AC_ZONE_DRIVER);
            }
            if (!binder.transact(transaction, data, reply, 0)) {
                throw new RemoteException("transact " + transaction + " failed");
            }
            reply.readException();
            return reply.readFloat();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static float callFloatArg(IBinder binder, int transaction, int arg)
            throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(arg);
            if (!binder.transact(transaction, data, reply, 0)) {
                throw new RemoteException("transact " + transaction + " failed");
            }
            reply.readException();
            return reply.readFloat();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void emit(final UltraVehicleState state) {
        last = state;
        final Listener current = listener;
        if (current == null) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                Listener target = listener;
                if (target != null) {
                    try {
                        target.onState(state);
                    } catch (Throwable failure) {
                        Log.w(TAG, "listener failed: " + failure.getClass().getSimpleName());
                    }
                }
            }
        });
    }
}
