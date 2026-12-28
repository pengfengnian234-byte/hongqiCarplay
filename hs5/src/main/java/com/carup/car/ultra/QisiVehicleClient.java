package com.carup.car.ultra;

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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 3092（红旗 HS5 22 款 / Qisi 固件）车辆信号源。
 *
 * 双源（与参照实现 22hs5Play 的 gf.java 逐条对照）：
 *
 * A) HAL 源（优先）——反射 android.car.Car → getCarManager("property")
 *    → CarPropertyManager.getProperty(Class, propId, area)。
 *    属性名 = android.car.VehiclePropertyIds 常量（参照实现 ef.java 同款）：
 *      PERF_VEHICLE_SPEED (m/s → ×3.6 kph)   [gf.java:305-308, af.java case2]
 *      GEAR_SELECTION (位掩码: 1=N 2=R 4=P 8=D 16+=手动档) [af.java case3]
 *      ENGINE_RPM / FUEL_LEVEL+INFO_FUEL_CAPACITY (→百分比)
 *      RANGE_REMAINING (m→km) / PERF_ODOMETER (km)
 *      ENV_OUTSIDE_TEMPERATURE / ENGINE_OIL_TEMP / ENGINE_COOLANT_TEMP (℃)
 *      PARKING_BRAKE_ON / NIGHT_MODE (boolean)
 *      TIRE_PRESSURE (area=1/4/16/64 四轮, kPa)
 *
 * B) QISI 源（兜底）——绑 ltd.qisi.adapterservice/.QISIAdapterService
 *    root descriptor ltd.qisi.adapterproxy.IVehicleRemoteClienter：
 *      transact(1, module) → readStrongBinder 取子接口 [a13.b]
 *      module 15 = ltd.qisi.adapterproxy.ICarVehicleStateManager [z03.java:97]
 *        tx7 = 车速 kph / tx6 = 挡位 / tx3 = 点火 [af.java case2/3/4]
 *
 * 轮询 1s → Listener.onState。任何源失败静默降级，两源都空时 live=false。
 */
public final class QisiVehicleClient {
    private static final String TAG = "CARUP-QISI-VEH";

    private static final ComponentName SERVICE = ComponentName.unflattenFromString(
            "ltd.qisi.adapterservice/.QISIAdapterService");
    private static final String ROOT_DESCRIPTOR =
            "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String VEHICLE_DESCRIPTOR =
            "ltd.qisi.adapterproxy.ICarVehicleStateManager";
    /** z03.java:97 module 15 = ICarVehicleStateManager。 */
    private static final int MODULE_VEHICLE = 15;
    /** a13.b：transact(1, module) 查询子接口。 */
    private static final int TX_QUERY_MODULE = 1;
    /** af.java：StateManager 事务号。 */
    private static final int TX_SPEED = 7;
    private static final int TX_GEAR = 6;
    private static final int TX_IGNITION = 3;

    private static final long POLL_INTERVAL_MS = 1000L;
    private static final long REBIND_DELAY_MS = 5000L;
    private static final int MAX_BIND_ATTEMPTS = 3;

    /** 参照实现 gf.f() 经 tk.d 的逐键有效期（见 halFloat(String, long)）。 */
    private static final long TTL_FAST_MS = 1000L;
    private static final long TTL_TEMP_MS = 5000L;
    private static final long TTL_SLOW_MS = 10000L;

    public interface Listener {
        void onState(UltraVehicleState state);
    }

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private ScheduledExecutorService worker;
    private ScheduledFuture<?> pollFuture;
    private ServiceConnection connection;
    private volatile IBinder rootBinder;
    private volatile IBinder vehicleBinder;
    private volatile boolean started;
    private volatile boolean binding;
    private volatile int bindFailures;
    private volatile Listener listener;
    private volatile String lastNote = "";

    // ---- HAL 源（反射 android.car）——状态机在 UltraCarHalReader（参照实现 ef 对齐），这里只留轮询侧的取值 ----
    private final UltraCarHalReader hal;
    // ---- 门/盖真值（3110 CarCabinManager ID_DOOR_POS=373295872, VehicleAreaDoor
    //      areaId: 1 左前/4 右前/16 左后/64 右后/0x10000000 引擎盖/0x20000000 尾门;
    //      3092 Qisi 门态 tx 未分析,缺失即 NA）----
    private volatile Object cabinManager;
    private volatile Method cabinGetInt;
    public interface DoorListener {
        void onDoors(boolean fl, boolean fr, boolean rl, boolean rr,
                     boolean hood, boolean trunk);
    }
    private volatile DoorListener doorListener;
    private static volatile DoorListener globalDoorListener;
    private static final int ID_DOOR_POS = 373295872;

    public static void setGlobalDoorListener(DoorListener l) {
        globalDoorListener = l;
    }

    public void setDoorListener(DoorListener l) {
        doorListener = l;
    }

    public QisiVehicleClient(Context context) {
        Context application = context == null ? null : context.getApplicationContext();
        this.context = application != null ? application : context;
        hal = UltraCarHalReader.reflective(this.context, TAG);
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
                Thread thread = new Thread(runnable, "CarUp-QisiVehicle");
                thread.setDaemon(true);
                return thread;
            });
            pollFuture = worker.scheduleWithFixedDelay(this::pollOnce,
                    500L, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
            ensureBound();
        }
    }

    /**
     * 车辆服务根 binder（ltd.qisi.adapterproxy.IVehicleRemoteClienter，参照实现 a13.d）
     * 是否在手。参照实现 gf.a(Map) 的本地保存分支要求 X.d == null。
     */
    public boolean hasVehicleBinder() {
        return rootBinder != null;
    }

    public void stop() {
        ServiceConnection oldConn;
        synchronized (lock) {
            listener = null;
            if (pollFuture != null) {
                pollFuture.cancel(false);
                pollFuture = null;
            }
            if (worker != null) {
                worker.shutdown();
                worker = null;
            }
            oldConn = connection;
            connection = null;
            // HAL 句柄、属性 / 方法缓存随会话释放（参照实现 gf.close() → ef.a()）
            hal.reset();
            cabinManager = null;
            cabinGetInt = null;
            rootBinder = null;
            vehicleBinder = null;
            binding = false;
            started = false;
        }
        if (oldConn != null) {
            try {
                context.unbindService(oldConn);
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------- QISI 绑定 ----------------

    private void ensureBound() {
        ServiceConnection staleConn = null;
        synchronized (lock) {
            if (!started) {
                return;
            }
            if (rootBinder != null && rootBinder.isBinderAlive() && vehicleBinder != null) {
                return;
            }
            if (binding || bindFailures >= MAX_BIND_ATTEMPTS) {
                return;
            }
            binding = true;
            staleConn = connection;
            connection = null;
        }
        if (staleConn != null) {
            try { context.unbindService(staleConn); } catch (Throwable ignored) {}
        }
        try {
            Intent intent = new Intent().setComponent(SERVICE);
            ServiceConnection c = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    IBinder vm = queryVehicleModule(service);
                    synchronized (lock) {
                        binding = false;
                        rootBinder = service;
                        vehicleBinder = vm;
                        if (vm == null) {
                            bindFailures++;
                        }
                    }
                    Log.i(TAG, "QISI connected vehicleModule=" + (vm != null));
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    synchronized (lock) {
                        binding = false;
                        rootBinder = null;
                        vehicleBinder = null;
                    }
                }

                @Override
                public void onBindingDied(ComponentName name) {
                    synchronized (lock) {
                        binding = false;
                        rootBinder = null;
                        vehicleBinder = null;
                    }
                }
            };
            boolean ok = context.bindService(intent, c, Context.BIND_AUTO_CREATE);
            synchronized (lock) {
                if (ok) {
                    connection = c;
                } else {
                    binding = false;
                    bindFailures++;
                }
            }
            if (!ok) {
                Log.w(TAG, "bindService returned false (" + bindFailures + ")");
                scheduleRebind();
            }
        } catch (Throwable t) {
            synchronized (lock) {
                binding = false;
                bindFailures++;
            }
            Log.w(TAG, "bindService failed: " + t);
            scheduleRebind();
        }
    }

    private void scheduleRebind() {
        if (bindFailures < MAX_BIND_ATTEMPTS && worker != null) {
            worker.schedule(this::ensureBound, REBIND_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** a13.b 同款：root.transact(1, module) → 子接口 binder（descriptor 校验）。 */
    private static IBinder queryVehicleModule(IBinder root) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESCRIPTOR);
            data.writeInt(MODULE_VEHICLE);
            if (root.transact(TX_QUERY_MODULE, data, reply, 0)) {
                reply.readException();
                IBinder sub = reply.readStrongBinder();
                if (sub != null
                        && VEHICLE_DESCRIPTOR.equals(sub.getInterfaceDescriptor())) {
                    return sub;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "queryVehicleModule failed: " + t.getClass().getSimpleName());
        } finally {
            data.recycle();
            reply.recycle();
        }
        return null;
    }

    /** a13.c 同款：StateManager 事务（无参，回包 readInt）。 */
    private static Integer vehicleTransact(IBinder binder, int tx) {
        if (binder == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(VEHICLE_DESCRIPTOR);
            if (binder.transact(tx, data, reply, 0)) {
                reply.readException();
                if (reply.dataAvail() >= 4) {
                    return reply.readInt();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
            reply.recycle();
        }
        return null;
    }

    /** 参照实现 ef.b()：管理器不在手时尝试连接（10s 退避），失败静默降级为 QISI-only。 */
    private void ensureHal() {
        // 连接、配置表 / 方法缓存、负缓存都在 UltraCarHalReader
        if (hal.connect()) {
            probeHalSupport();
        }
    }

    /**
     * 关键属性支持性探测（一次性，日志输出实证结论）。
     * 3092 固件静态分析：这些属性除 SPEED/GEAR/FUEL/ODO/ENV（CarService 默认集）
     * 外均未固件实证——本探测在实车上给出 SUPPORTED/UNSUPPORTED 终判。
     * 读不到的属性后续轮询自然 NA（不造假），此日志仅用于排查。
     */
    private static boolean halProbed;
    private void probeHalSupport() {
        if (halProbed) {
            return;
        }
        halProbed = true;
        final String[] probes = {
                "PERF_VEHICLE_SPEED", "GEAR_SELECTION", "ENGINE_RPM", "FUEL_LEVEL",
                "INFO_FUEL_CAPACITY", "EV_BATTERY_LEVEL", "INFO_EV_BATTERY_CAPACITY",
                "RANGE_REMAINING", "PERF_ODOMETER", "ENGINE_OIL_TEMP",
                "ENGINE_COOLANT_TEMP", "ENV_OUTSIDE_TEMPERATURE",
                "PARKING_BRAKE_ON", "NIGHT_MODE", "TIRE_PRESSURE",
        };
        StringBuilder sb = new StringBuilder("3092 HAL probe:");
        int ok = 0;
        for (String prop : probes) {
            Object v;
            try {
                v = halReadEager(prop, "TIRE_PRESSURE".equals(prop)
                        ? Float.class : Boolean.class);
            } catch (Throwable t) {
                v = null;
            }
            // boolean 类属性用 Float 读会抛异常，换 Boolean 再试一次
            if (v == null) {
                try {
                    v = halReadEager(prop, Float.class);
                } catch (Throwable t) {
                    v = null;
                }
            }
            boolean supported = v != null;
            if (supported) {
                ok++;
            }
            sb.append(' ').append(prop).append('=')
                    .append(supported ? "YES" : "NO");
        }
        Log.i(TAG, sb + " (" + ok + "/" + probes.length + ")");
    }

    /** 读 HAL 属性（参照实现 ef.d：配置表 / 方法缓存 / 10s 负缓存都在 UltraCarHalReader）。 */
    private Object halRead(String prop, Class<?> type) {
        return hal.read(prop, type, null, 0L);
    }

    /** 启动探测用：不等负缓存，首查配置后当次读值（v2 自有，生产轮询不走）。 */
    private Object halReadEager(String prop, Class<?> type) {
        return hal.readEager(prop, type, null);
    }

    /** 分区属性（胎压四轮 area 1/4/16/64），带参照实现 TTL。 */
    private Float halArea(String prop, int area) {
        Object v = hal.read(prop, Float.class, Integer.valueOf(area), TTL_SLOW_MS);
        return v instanceof Number ? ((Number) v).floatValue() : null;
    }

    private Float halFloat(String prop) {
        Object v = halRead(prop, Float.class);
        return v instanceof Number ? ((Number) v).floatValue() : null;
    }

    private Boolean halBool(String prop) {
        Object v = halRead(prop, Boolean.class);
        return v instanceof Boolean ? (Boolean) v : null;
    }

    /**
     * 带参照实现 TTL 的读取。参照实现 gf.f() 经 tk.d(key, ttl, …) 取值，
     * 键在 TTL 内直接回旧值（tk.java:67-122）：车速 / 挡位 / 点火 / 转速 1000ms（gf.i 的 flag 16）、
     * 三处温度 5000ms、油量 / 电池 / 续航 / 里程 / 胎压 10000ms（gf.java:307-389）。
     */
    private Float halFloat(String prop, long ttlMs) {
        Object v = hal.read(prop, Float.class, null, ttlMs);
        return v instanceof Number ? ((Number) v).floatValue() : null;
    }

    private Boolean halBool(String prop, long ttlMs) {
        Object v = hal.read(prop, Boolean.class, null, ttlMs);
        return v instanceof Boolean ? (Boolean) v : null;
    }

    private Object halRead(String prop, Class<?> type, long ttlMs) {
        return hal.read(prop, type, null, ttlMs);
    }

    /**
     * 空调本地分支（参照实现 gf.d() 的 Car HAL 覆盖）用的属性读取，
     * 语义同参照实现 ef.d(prop, cls, area)：area 为 null 取配置表第一项，带成功值 TTL。
     */
    public Object readHal(String prop, Class<?> type, Integer area, long ttlMs) {
        return hal.read(prop, type, area, ttlMs);
    }

    /** 门/盖用的 cabin 管理器（v2 自有；断连重置后懒取）。 */
    private void ensureCabin() {
        if (cabinGetInt != null && cabinManager != null) {
            return;
        }
        try {
            Object cm = hal.manager("cabin");
            if (cm != null) {
                for (Method m : cm.getClass().getMethods()) {
                    if ("getIntProperty".equals(m.getName()) && m.getParameterTypes().length == 2) {
                        synchronized (lock) {
                            cabinManager = cm;
                            cabinGetInt = m;
                        }
                        Log.i(TAG, "cabin manager ready (door monitor)");
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 轮询 ----------------

    private void pollOnce() {
        try {
            ensureHal();
            if (vehicleBinder == null && !binding && bindFailures < MAX_BIND_ATTEMPTS) {
                ensureBound();
            }

            int speed = UltraVehicleState.NA;
            float speedKph = Float.NaN;
            int fuel = UltraVehicleState.NA;
            int range = UltraVehicleState.NA;
            int mileage = UltraVehicleState.NA;
            int ignition = UltraVehicleState.NA;
            int gear = UltraVehicleState.NA;
            String gearText = null;
            int nightMode = UltraVehicleState.NA;
            int rpm = UltraVehicleState.NA;
            int battery = UltraVehicleState.NA;
            float oil = Float.NaN;
            float coolant = Float.NaN;
            float ambient = Float.NaN;
            float tireFl = Float.NaN;
            float tireFr = Float.NaN;
            float tireRl = Float.NaN;
            float tireRr = Float.NaN;
            StringBuilder note = new StringBuilder();

            // ---- HAL 源 ----
            if (hal.ready()) {
                Float v = halFloat("PERF_VEHICLE_SPEED", TTL_FAST_MS);
                if (v != null) {
                    // 参照实现 af.java:26-40 的 HAL 路径保留 v * 3.6f 的浮点值下发，
                    // QISI 路径才是整数。speed（int）仍取整给既有消费方，浮点值放 speedKph 给 Ultra 映射。
                    speedKph = v * 3.6f;
                    if (!(speedKph >= 0f)) {
                        speedKph = Float.NaN;
                    } else {
                        speed = Math.round(speedKph);
                    }
                }
                Object rpmVal = halRead("ENGINE_RPM", Float.class, TTL_FAST_MS);
                if (rpmVal instanceof Number && ((Number) rpmVal).floatValue() >= 0f) {
                    rpm = Math.round(((Number) rpmVal).floatValue());
                }
                Object g = halRead("GEAR_SELECTION", Integer.class, TTL_FAST_MS);
                if (g instanceof Number) {
                    int mask = ((Number) g).intValue();
                    gear = gearFromHal(mask);
                    gearText = gearLabelFromHal(mask);
                }
                Float fuelMl = halFloat("FUEL_LEVEL", TTL_SLOW_MS);
                Float fuelCap = halFloat("INFO_FUEL_CAPACITY", TTL_SLOW_MS);
                if (fuelMl != null && fuelCap != null && fuelCap > 0f) {
                    fuel = Math.round(fuelMl / fuelCap * 100f);
                }
                if (fuel == UltraVehicleState.NA) {
                    Float ev = halFloat("EV_BATTERY_LEVEL", TTL_SLOW_MS);
                    Float evCap = halFloat("INFO_EV_BATTERY_CAPACITY", TTL_SLOW_MS);
                    if (ev != null && evCap != null && evCap > 0f) {
                        fuel = Math.round(ev / evCap * 100f);
                    }
                }
                // 电量真值（EV 字段独立于油量;0..100 直读或除容量归一）
                Float evLvl = halFloat("EV_BATTERY_LEVEL", TTL_SLOW_MS);
                Float evCap = halFloat("INFO_EV_BATTERY_CAPACITY", TTL_SLOW_MS);
                if (evLvl != null) {
                    if (evCap != null && evCap > 0f && evLvl > 100f) {
                        battery = Math.round(evLvl / evCap * 100f);
                    } else if (evLvl >= 0f && evLvl <= 100f) {
                        battery = Math.round(evLvl);
                    }
                }
                Float rng = halFloat("RANGE_REMAINING", TTL_SLOW_MS);
                if (rng != null && rng >= 0f) {
                    range = Math.round(rng / 1000f);
                }
                Float odo = halFloat("PERF_ODOMETER", TTL_SLOW_MS);
                if (odo != null && odo >= 0f) {
                    mileage = Math.round(odo);
                }
                Float t = halFloat("ENGINE_OIL_TEMP", TTL_TEMP_MS);
                if (t != null) {
                    oil = t;
                }
                t = halFloat("ENGINE_COOLANT_TEMP", TTL_TEMP_MS);
                if (t != null) {
                    coolant = t;
                }
                t = halFloat("ENV_OUTSIDE_TEMPERATURE", TTL_TEMP_MS);
                if (t != null) {
                    ambient = t;
                }
                Boolean night = halBool("NIGHT_MODE", TTL_FAST_MS);
                if (night != null) {
                    nightMode = night ? 1 : 0;
                    try {
                        com.carup.car.cluster.Hs5VehicleLifecycleGuard.onVehicleNightMode(nightMode);
                    } catch (Throwable ignored) {}
                }
                // 胎压：area 1/4/16/64（参照实现 y6 位掩码同款）
                tireFl = halArea("TIRE_PRESSURE", 1);
                tireFr = halArea("TIRE_PRESSURE", 4);
                tireRl = halArea("TIRE_PRESSURE", 16);
                tireRr = halArea("TIRE_PRESSURE", 64);
                note.append("HAL");
            }

            // ---- QISI 源（补缺）----
            if (vehicleBinder != null) {
                if (speed == UltraVehicleState.NA) {
                    Integer q = vehicleTransact(vehicleBinder, TX_SPEED);
                    if (q != null && q >= 0) {
                        speed = q;
                    }
                }
                if (gear == UltraVehicleState.NA) {
                    Integer q = vehicleTransact(vehicleBinder, TX_GEAR);
                    if (q != null) {
                        int rawQ = q.intValue();
                        if (rawQ == 0) {
                            gear = 0;
                            gearText = "P";
                        } else if (rawQ >= 1 && rawQ <= 8) {
                            gear = 100 + rawQ;
                            gearText = String.valueOf(rawQ);
                        }
                    }
                }
                {
                    Integer q = vehicleTransact(vehicleBinder, TX_IGNITION);
                    // 参照实现 af.java:107-115：0→关，1..14→开，其余（含 15/-1）不更新
                    if (q != null) {
                        int v = q.intValue();
                        if (v == 0) {
                            ignition = 0;
                        } else if (v >= 1 && v <= 14) {
                            ignition = 1;
                        }
                    }
                }
                if (note.length() > 0) {
                    note.append("+");
                }
                note.append("QISI");
            }

            boolean live = speed != UltraVehicleState.NA
                    || gear != UltraVehicleState.NA
                    || fuel != UltraVehicleState.NA
                    || ignition != UltraVehicleState.NA;
            String noteStr = note.toString();
            if (live && !noteStr.equals(lastNote)) {
                lastNote = noteStr;
                Log.i(TAG, "vehicle source=" + noteStr + " speed=" + speed
                        + " gear=" + gear + " fuel=" + fuel);
            }
            if (!live) {
                return;
            }
            final UltraVehicleState state = new UltraVehicleState(
                    true, speed, fuel, range, mileage, UltraVehicleState.NA, ignition,
                    UltraVehicleState.NA, Float.NaN, UltraVehicleState.NA,
                    UltraVehicleState.NA, UltraVehicleState.NA, UltraVehicleState.NA,
                    gear, battery, UltraVehicleState.NA, UltraVehicleState.NA,
                    tireFl, tireFr, tireRl, tireRr,
                    oil, coolant, ambient, nightMode, rpm,
                    // 采样时间戳必须是墙钟：UltraVehicleState.freshLive() 用 System.currentTimeMillis() 算样本年龄，
                    // 改前传的是 SystemClock.elapsedRealtime()，年龄恒为「墙钟 − 开机时长」> MAX_AGE_MS，
                    // VehicleDataHub.submit / UltraVehicleMapper 会把每一帧都当过期丢掉（UltraVehicleClient:685 一直是墙钟）。
                    noteStr, System.currentTimeMillis());
            state.gearText = gearText;
            state.speedKph = speedKph;
            // 3092 告警真值（HAL 可得项；索引固定见 UltraVehicleState.alarms）
            Boolean pb = halBool("PARKING_BRAKE_ON", TTL_FAST_MS);
            state.alarms = new int[]{
                    pb != null && pb ? 1 : 0,           // 0 刹车（手刹激活）
                    UltraVehicleState.NA,               // 1 安全带（无 HAL）
                    UltraVehicleState.NA,               // 2 胎压告警（tireValue 有但状态位无）
                    UltraVehicleState.NA,               // 3 充电口盖
                    UltraVehicleState.NA, UltraVehicleState.NA,
                    UltraVehicleState.NA, UltraVehicleState.NA,
                    UltraVehicleState.NA, UltraVehicleState.NA};
            // 参照实现 gf.java:370-373 的 parkingBrake 是独立信号，
            // 缺读时是 null；改前只有 alarms[0] 且缺读记 0（= 未拉手刹）。
            state.parkingBrake = pb == null ? UltraVehicleState.NA : (pb.booleanValue() ? 1 : 0);
            // 3092 故障灯填充（HAL + 阈值推导）
            state.initLamps();
            Boolean[] lampArr = state.lamps;
            if (lampArr != null) {
                if (pb != null) lampArr[6] = pb;                                    // BRAKE_SYS
                if (!Float.isNaN(tireFl) && (tireFl < 200f || tireFl > 350f)) lampArr[8] = true;
                if (!Float.isNaN(tireFr) && (tireFr < 200f || tireFr > 350f)) lampArr[8] = true;
                if (!Float.isNaN(tireRl) && (tireRl < 200f || tireRl > 350f)) lampArr[8] = true;
                if (!Float.isNaN(tireRr) && (tireRr < 200f || tireRr > 350f)) lampArr[8] = true;
                if (!Float.isNaN(oil)) lampArr[2] = oil >= 135f;                 // OIL_TEMP_HIGH (°C; cold oil is normal)
                if (!Float.isNaN(coolant)) lampArr[3] = coolant >= 115f;           // ENG_TEMP_HIGH
                if (fuel != UltraVehicleState.NA && fuel >= 0 && fuel <= 12) lampArr[21] = true;
            }
            // 提交全局数据单例（一处解析，多处渲染）
            VehicleDataHub.get().submit(state);
            // 2 胎压告警真值：HAL 胎压存在但压力异常判定在车侧——留 NA 不造假
            mainHandler.post(() -> {
                Listener l = listener;
                if (l != null) {
                    l.onState(state);
                }
            });
            // 门/盖真值轮询（3110 CarCabinManager；每 poll 一次，1s 级足够）
            pollDoors();
        } catch (Throwable t) {
            Log.w(TAG, "poll failed: " + t);
        }
    }

    /** 门/盖真值轮询（ID_DOOR_POS 六 areaId；1=开。仅 live 车机有 cabin service）。 */
    private void pollDoors() {
        DoorListener l = doorListener != null ? doorListener : globalDoorListener;
        if (l == null) {
            return;
        }
        ensureCabin();
        if (cabinGetInt == null || cabinManager == null) {
            return;
        }
        try {
            Object fl = cabinGetInt.invoke(cabinManager, ID_DOOR_POS, 1);
            Object fr = cabinGetInt.invoke(cabinManager, ID_DOOR_POS, 4);
            Object rl = cabinGetInt.invoke(cabinManager, ID_DOOR_POS, 16);
            Object rr = cabinGetInt.invoke(cabinManager, ID_DOOR_POS, 64);
            Object hood = cabinGetInt.invoke(cabinManager, ID_DOOR_POS, 0x10000000);
            Object trunk = cabinGetInt.invoke(cabinManager, ID_DOOR_POS, 0x20000000);
            mainHandler.post(() -> {
                DoorListener dl = doorListener != null ? doorListener : globalDoorListener;
                if (dl != null) {
                    dl.onDoors(isOpen(fl), isOpen(fr), isOpen(rl), isOpen(rr),
                            isOpen(hood), isOpen(trunk));
                }
            });
        } catch (Throwable ignored) {
            // 实车 cabin 缺失/权限拒绝：静默（AlertView 保持关闭）
        }
    }

    private static boolean isOpen(Object v) {
        return v instanceof Number && ((Number) v).intValue() == 1;
    }

    /** 参照实现 af.java case3：GEAR_SELECTION 位掩码 1=N 2=R 4=P 8=D，16..4096 手动档。 */
    private static int gearFromHal(int mask) {
        switch (mask) {
            case 1: return 2; // N
            case 2: return 1; // R
            case 4: return 0; // P
            case 8: return 3; // D
            default:
                if (mask >= 16 && Integer.bitCount(mask) == 1) {
                    int n = Integer.numberOfTrailingZeros(mask) - 3;
                    return (n >= 1 && n <= 9) ? (100 + n) : UltraVehicleState.NA;
                }
                return UltraVehicleState.NA;
        }
    }

    private static String gearLabelFromHal(int mask) {
        switch (mask) {
            case 1: return "N";
            case 2: return "R";
            case 4: return "P";
            case 8: return "D";
            default:
                if (mask >= 16 && Integer.bitCount(mask) == 1) {
                    int n = Integer.numberOfTrailingZeros(mask) - 3;
                    return (n >= 1 && n <= 9) ? String.valueOf(n) : null;
                }
                return null;
        }
    }

}
