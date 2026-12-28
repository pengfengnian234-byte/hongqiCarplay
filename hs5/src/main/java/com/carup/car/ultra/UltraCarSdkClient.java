package com.carup.car.ultra;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * 统一 CarSDK 数据客户端（3110/3092 通用）。
 *
 * 通过 Car.createCar + CarPropertyManager 反射读取 VHAL 属性——
 * 3110 车机（PATEO CarService + alfusos VHAL）和 3092 车机（Qisi CarService +
 * alfusos VHAL）都有同一套 android.car CarService + alfusos VHAL，
 * 一个客户端覆盖两固件。
 *
 * 优先级：CarSDK 属性 > HQVehicleService/QisiAdapterService 补充 > 演示。
 * 权限：CarPropertyManager.getProperty 标准读取无需系统权限（实车已验证）。
 */
public final class UltraCarSdkClient {
    private static final String TAG = "CARUP-CARSDK";

    // ---- VHAL 属性 ID（CarVendorProperty 3110 实测 + 标准 Automotive）----
    // 标准 Automotive 属性 ID
    public static final int PROP_PERF_VEHICLE_SPEED = 291186703;    // 0x11600207
    public static final int PROP_ENGINE_RPM = 291504647;            // 0x19000400
    public static final int PROP_FUEL_LEVEL = 308704626;            // 0x12660000+30
    public static final int PROP_EV_BATTERY_LEVEL = 308704631;
    public static final int PROP_ENGINE_COOLANT_TEMP = 291504649;
    public static final int PROP_ENGINE_OIL_TEMP = 291504650;
    public static final int PROP_ENV_OUTSIDE_TEMP = 291505923;
    public static final int PROP_PARKING_BRAKE = 287310850;
    public static final int PROP_NIGHT_MODE = 287310607;
    public static final int PROP_TIRE_PRESSURE = 392582660;         // area: 1/4/16/64
    public static final int PROP_GEAR_SELECTION = 289408001;
    public static final int PROP_IGNITION = 287313700;              // IGNITION_STATE
    public static final int PROP_ODOMETER = 291504644;
    public static final int PROP_RANGE_REMAINING = 291504631;
    // 3110 CarVendorProperty 厂商扩展（VHAL 支持、SDK 未暴露的）
    public static final int PROP_EMS_FUEL_CONSUMPTION = 559942949;  // ID_EMS4_N_FUELCONSUMPTION
    public static final int PROP_CHARGING_PORT = 557845798;         // 对应 100 的厂商 ID
    public static final int PROP_IPC_FUEL_LEVEL = 557845796;        // ID_IPC1_N_FUELLEVEL
    public static final int PROP_CAR_RUNNING_TIME = 557845795;

    // ---- 缓存 ----
    private static final Map<Integer, Object> propCache = new HashMap<>();
    private static Object carInstance;
    private static Object propManager;
    private static Class<?> propValueClass;
    private static boolean initialized;
    private static boolean initFailed;
    private static Context appContext;

    private UltraCarSdkClient() { }

    /** 初始化（幂等，失败可重试——车机启动后 CarService 可能延迟就绪）。 */
    public static synchronized boolean ensureInit(Context context) {
        if (initialized) return true;
        if (initFailed) {
            // 延迟重试：CarService 可能延迟就绪
            if (System.currentTimeMillis() - lastFailMs < 30000) return false;
        }
        try {
            Class<?> carClass = Class.forName("android.car.Car");
            Method create = null;
            for (Method m : carClass.getMethods()) {
                if ("createCar".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    create = m;
                    break;
                }
            }
            if (create == null) { initFailed = true; lastFailMs = System.currentTimeMillis(); return false; }
            carInstance = create.invoke(null, context.getApplicationContext());
            Method getMgr = null;
            for (Method m : carClass.getMethods()) {
                if ("getCarManager".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    getMgr = m;
                    break;
                }
            }
            propManager = getMgr != null ? getMgr.invoke(carInstance, "property") : null;
            if (propManager == null) { initFailed = true; lastFailMs = System.currentTimeMillis(); return false; }
            propValueClass = Class.forName("android.car.hardware.CarPropertyValue");
            initialized = true;
            Log.i(TAG, "CarSDK initialized");
            return true;
        } catch (Throwable t) {
            initFailed = true;
            lastFailMs = System.currentTimeMillis();
            Log.i(TAG, "CarSDK init failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static long lastFailMs;

    /** 读属性（Float/Integer/Boolean/String），失败返回 null。 */
    public static Object getProperty(int propId, int areaId) {
        if (!initialized || propManager == null) return null;
        try {
            Method get = propManager.getClass().getMethod(
                    "getProperty", Object.class, int.class, int.class);
            // 用 Float.class 作为通用类型
            Object r = get.invoke(propManager, Float.class, propId, areaId);
            if (r == null) return null;
            Method getValue = r.getClass().getMethod("getValue");
            Object value = getValue.invoke(r);
            if (value instanceof Number) {
                return ((Number) value).floatValue();
            }
            return value;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 读属性（整数返回）。 */
    public static Integer getIntProperty(int propId, int areaId) {
        Object v = getProperty(propId, areaId);
        return v instanceof Number ? Math.round(((Number) v).floatValue()) : null;
    }

    /** 读属性（布尔返回）。 */
    public static Boolean getBoolProperty(int propId, int areaId) {
        Object v = getProperty(propId, areaId);
        return v instanceof Boolean ? (Boolean) v : null;
    }

    /** 注册属性变化订阅（事件驱动，替代轮询）。 */
    public static boolean registerCallback(Object callback, int propId, float rate) {
        if (!initialized || propManager == null) return false;
        try {
            Class<?> cbClass = Class.forName(
                    "android.car.hardware.property.CarPropertyManager$CarPropertyEventCallback");
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    cbClass.getClassLoader(), new Class<?>[]{cbClass},
                    (proxyObj, method, args) -> {
                        if ("onPropertyChanged".equals(method.getName())
                                && args != null && args.length == 1
                                && args[0] != null) {
                            try {
                                int pid = (Integer) args[0].getClass()
                                        .getMethod("getPropertyId").invoke(args[0]);
                                Object val = args[0].getClass()
                                        .getMethod("getValue").invoke(args[0]);
                                synchronized (propCache) {
                                    propCache.put(pid, val);
                                }
                            } catch (Throwable ignored) { }
                        }
                        return null;
                    });
            Method reg = propManager.getClass().getMethod(
                    "registerCallback", cbClass, int.class, float.class);
            reg.invoke(propManager, proxy, propId, rate);
            Log.i(TAG, "registered prop " + propId);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "registerCallback fail: " + t.getClass().getSimpleName());
            return false;
        }
    }

    public static Object getCarInstance() { return carInstance; }
    public static Object getPropertyManager() { return propManager; }
    public static boolean isReady() { return initialized && propManager != null; }
    public static boolean isInitFailed() { return initFailed; }

    // ================= 运行时属性发现 =================
    /** VHAL 支持的全部属性 ID 列表（CarPropertyManager.getPropertyList 返回）。 */
    private static int[] supportedPropIds;

    /**
     * 运行时从 VHAL 查询全部支持的属性 ID。
     * 输出到 logcat 供分析——确认 3110/3092 的 VHAL 实际暴露了哪些数据。
     */
    public static int[] discoverAllProperties() {
        if (!initialized || propManager == null) return new int[0];
        try {
            Method getList = propManager.getClass().getMethod("getPropertyList");
            Object configs = getList.invoke(propManager);
            if (configs instanceof java.util.List) {
                java.util.List<?> list = (java.util.List<?>) configs;
                int[] ids = new int[list.size()];
                StringBuilder sb = new StringBuilder("VHAL supported properties (");
                sb.append(list.size()).append("): ");
                for (int i = 0; i < list.size(); i++) {
                    Object config = list.get(i);
                    Method getId = config.getClass().getMethod("getPropertyId");
                    ids[i] = (Integer) getId.invoke(config);
                    sb.append(String.format("0x%08X ", ids[i]));
                }
                supportedPropIds = ids;
                Log.i(TAG, sb.toString());
                return ids;
            }
        } catch (Throwable t) {
            Log.w(TAG, "discoverAllProperties fail: " + t.getClass().getSimpleName());
        }
        return new int[0];
    }

    public static int[] getSupportedPropIds() {
        return supportedPropIds != null ? supportedPropIds : new int[0];
    }
}
