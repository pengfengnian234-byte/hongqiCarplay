package com.carup.car.ultra;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;

/**
 * 参照实现 {@code ef}（android.car 反射读取器）的对齐实现：{@code ef.b()}（ef.java:60-199，建管理器）与
 * {@code ef.d(prop, cls, area)}（ef.java:202-410，读属性）。
 * {@code QisiVehicleClient} 里原来的 HAL 段搬到了这里，行为按参照实现逐条对齐：
 * <ul>
 *   <li>属性名 → id 与 areaIds 首查后缓存（参照实现 {@code j} 表）；{@code getStatus} / {@code getValue}
 *       按返回值类缓存（参照实现 {@code o} 表）。配置存在时当次直接继续读值（{@code ef.smali:838-849 goto :goto_b7}）；
 *       仅在配置查不到时负缓存 10s 并回 null（{@code ef.smali:851-856}）。</li>
 *   <li>连接时 {@code createCar} / {@code getCarManager} / {@code getProperty} 找不到签名只回 null，10s 后重试；
 *       只有 {@code android.car.Car} 类不存在才永久禁用（ef.java:97-104）。</li>
 *   <li>area 解析（ef.java:259-320）：精确匹配 → 位包含（配置项非 0 且包含请求位）→ 配置里的 0；都不中则负缓存
 *       10s 并回 null。只有没指定 area 时才取配置表的第一项——没有「回退到第一项」这一级。</li>
 *   <li>状态非 0 → 负缓存 10s；值是 Number 且绝对值大于 {@code Double.MAX_VALUE}（无穷大）→ 丢弃，不缓存。</li>
 * </ul>
 * 反射面收在 {@link Link}，状态机（退避 / 负缓存 / 配置表 / area 解析 / TTL 复用）用假 Link 就能在 JVM 单测里验证。
 * 所有方法同步：轮询线程、遥测推送线程与空调读取方会并发进来（参照实现 {@code d()} 也是 synchronized）。
 */
final class UltraCarHalReader {

    /** 反射面。除 {@link #carClassExists} 外都只在已连接后调用；异常由实现自己吞掉并回「不可用」。 */
    interface Link {
        boolean carClassExists();

        /** 建属性管理器；null = 这次没建成（调用方 10s 后再试）。 */
        Object connect();

        /** Car.isConnected()；调不到按 false（参照实现 ef.java:70-81）。 */
        boolean isConnected();

        void disconnect();

        /** getCarManager(name)；拿不到回 null。 */
        Object manager(String name);

        /** VehiclePropertyIds 里的常量值；没有这个常量回 null。 */
        Integer propertyId(String prop);

        /** 属性配置的 areaIds；配置查不到回 null。 */
        int[] areaIds(String prop);

        /** getProperty(type, propId, area) 的原始返回（未判 status）；抛异常向上传。 */
        Object property(Class<?> type, int propId, int area) throws Exception;

        /** 原始返回值类上的 {getStatus, getValue}；找不到的方法为 null。 */
        Method[] valueMethods(Class<?> rawClass);
    }

    interface Clock {
        long now();
    }

    /** 属性配置：id 与 areaIds（参照实现 df）。 */
    private static final class Prop {
        final int id;
        final int[] areas;

        Prop(int id, int[] areas) {
            this.id = id;
            this.areas = areas;
        }
    }

    static final long NEGATIVE_MS = 10_000L;
    static final long RETRY_MS = 10_000L;

    private final Link link;
    private final Clock clock;
    private final String tag;

    private Object manager;
    private final HashMap<String, Object> managers = new HashMap<>();
    private final HashMap<String, Prop> props = new HashMap<>();
    private final HashMap<String, Long> negative = new HashMap<>();
    /** 成功值 TTL 复用（参照实现 tk.d）：键 → {值, 过期时刻}。 */
    private final HashMap<String, Object> fresh = new HashMap<>();
    private final HashMap<Class<?>, Method[]> valueMethods = new HashMap<>();
    private final HashSet<String> logged = new HashSet<>();
    private long retryAtMs;
    private boolean carMissing;

    UltraCarHalReader(Link link, Clock clock, String tag) {
        this.link = link;
        this.clock = clock;
        this.tag = tag;
    }

    /** 生产用：反射 android.car。 */
    static UltraCarHalReader reflective(Context context, String tag) {
        return new UltraCarHalReader(new ReflectiveLink(context), new Clock() {
            @Override
            public long now() {
                return android.os.SystemClock.elapsedRealtime();
            }
        }, tag);
    }

    /** 属性管理器是否在手（不触发连接；供轮询入口判断）。 */
    synchronized boolean ready() {
        return manager != null;
    }

    /** 参照实现 ef.b(now)：管理器不在手时尝试连接；建成回 true。 */
    synchronized boolean connect() {
        return ensureConnected(clock.now());
    }

    /** 参照实现 ef.b：Car 类存在（ef.b 字段）。 */
    boolean carClassExists() {
        return link.carClassExists();
    }

    /** 参照实现 ef.b(now)：管理器不在手时尝试连接，失败 10s 后重试；断连时全量重置后重建。 */
    private boolean ensureConnected(long now) {
        if (manager != null) {
            if (link.isConnected()) {
                return true;
            }
            // 参照实现 ef.java:81-92：断连 → disconnect + 全量重置，本轮回 null，下一轮再重建
            link.disconnect();
            clear();
            return false;
        }
        if (carMissing || now < retryAtMs) {
            return false;
        }
        retryAtMs = now + RETRY_MS;
        if (!link.carClassExists()) {
            carMissing = true;
            return false;
        }
        manager = link.connect();
        return manager != null;
    }

    /** 按 name 取管理器（v2 自有：门/盖用的 cabin）；断连重置后重新取。 */
    synchronized Object manager(String name) {
        if (!ensureConnected(clock.now())) {
            return null;
        }
        Object m = managers.get(name);
        if (m == null && !managers.containsKey(name)) {
            m = link.manager(name);
            managers.put(name, m);
        }
        return m;
    }

    /** 参照实现 ef.d(prop, cls, area)：每次都回源读。 */
    synchronized Object read(String prop, Class<?> type, Integer area) {
        return readInternal(prop, type, area, 0L, false);
    }

    /**
     * 带成功值 TTL 的读取（参照实现 tk.d：键在 TTL 内直接回旧值，过期才回源）。
     * {@code ttlMs <= 0} 表示不缓存成功值。
     */
    synchronized Object read(String prop, Class<?> type, Integer area, long ttlMs) {
        return readInternal(prop, type, area, ttlMs, false);
    }

    /**
     * v2 自有的「这一次就要结果」读取（启动探测用）：不等负缓存，首查配置后当次接着读值。
     * 生产轮询不走这里——参照实现首查配置的那一轮就是回 null 的。
     */
    synchronized Object readEager(String prop, Class<?> type, Integer area) {
        return readInternal(prop, type, area, 0L, true);
    }

    private Object readInternal(String prop, Class<?> type, Integer area, long ttlMs, boolean eager) {
        if (carMissing || prop == null || type == null) {
            return null;
        }
        long now = clock.now();
        String key = key(prop, area);
        if (ttlMs > 0L) {
            Object[] hit = (Object[]) fresh.get(key);
            if (hit != null && now < ((Long) hit[1]).longValue()) {
                return hit[0];
            }
            fresh.remove(key);
        }
        Long until = negative.get(key);
        if (!eager && until != null && now < until.longValue()) {
            return null;
        }
        if (!ensureConnected(now)) {
            return null;
        }
        Prop p = props.get(prop);
        if (p == null) {
            Integer id = link.propertyId(prop);
            if (id == null) {
                // 参照实现 ef.java:233-236：常量查不到直接回 null，不缓存
                return null;
            }
            int[] ids = link.areaIds(prop);
            if (ids == null) {
                // 配置查不到：这一轮不读，10s 后重查（参照实现 dfVar 仍为空的那一支）
                if (!eager) {
                    negative.put(key, now + NEGATIVE_MS);
                }
                return null;
            }
            p = new Prop(id.intValue(), ids.length == 0 ? new int[]{0} : ids);
            props.put(prop, p);
            // 参照实现 ef.smali:838-856：配置存在后 goto :goto_b7 立即继续解析 area 并读值，不负缓存
        }
        Integer resolved = resolveArea(p.areas, area);
        if (resolved == null) {
            negative.put(key, now + NEGATIVE_MS);
            return null;
        }
        Class<?> boxed = box(type);
        Object raw;
        try {
            raw = link.property(boxed, p.id, resolved.intValue());
        } catch (Throwable t) {
            fail(now, key, prop, t);
            return null;
        }
        if (raw == null) {
            return null;
        }
        Method[] methods = valueMethods.get(raw.getClass());
        if (methods == null) {
            methods = link.valueMethods(raw.getClass());
            if (methods == null) {
                methods = new Method[2];
            }
            valueMethods.put(raw.getClass(), methods);
        }
        try {
            Object status = methods[0] != null ? methods[0].invoke(raw) : null;
            if (status instanceof Number && ((Number) status).intValue() != 0) {
                negative.put(key, now + NEGATIVE_MS);
                return null;
            }
            Object value = methods[1] != null ? methods[1].invoke(raw) : null;
            if (value instanceof Number
                    && Math.abs(((Number) value).doubleValue()) > Double.MAX_VALUE) {
                // 参照实现 ef.java:384-386：无穷大丢弃，不缓存
                return null;
            }
            if (value == null) {
                return null;
            }
            negative.remove(key);
            if (ttlMs > 0L && !eager) {
                fresh.put(key, new Object[]{value, Long.valueOf(now + ttlMs)});
            }
            return value;
        } catch (Throwable t) {
            fail(now, key, prop, t);
            return null;
        }
    }

    /** 会话结束 / 手动重置：断开并清空全部缓存（参照实现 ef.a() 加 disconnect）。 */
    synchronized void reset() {
        link.disconnect();
        clear();
        retryAtMs = 0L;
    }

    /** 只清缓存（测试与断连重建用）。 */
    private void clear() {
        manager = null;
        managers.clear();
        props.clear();
        negative.clear();
        fresh.clear();
        valueMethods.clear();
        logged.clear();
    }

    private void fail(long now, String key, String prop, Throwable t) {
        negative.put(key, now + NEGATIVE_MS);
        if (logged.add(prop)) {
            Throwable cause = t.getCause();
            String msg = cause != null && cause.getMessage() != null ? cause.getMessage() : t.getMessage();
            Log.d(tag, "Vehicle HAL " + prop + " unavailable: " + msg);
        }
        if (!link.isConnected()) {
            link.disconnect();
            clear();
        }
    }

    static String key(String prop, Integer area) {
        return prop + "/" + (area == null ? "default" : area);
    }

    /** 基本类型 → 包装类（参照实现 ef.java:321-327）。 */
    static Class<?> box(Class<?> type) {
        if (type == Float.TYPE) return Float.class;
        if (type == Integer.TYPE) return Integer.class;
        if (type == Boolean.TYPE) return Boolean.class;
        return type;
    }

    /**
     * 参照实现 ef.java:259-320 的 area 解析。{@code requested == null}：取配置表第一项；
     * 否则 精确 → 位包含（配置项非 0 且包含请求位）→ 配置里的 0；都不中回 null（调用方负缓存）。
     */
    static Integer resolveArea(int[] configured, Integer requested) {
        if (configured == null || configured.length == 0) {
            return null;
        }
        if (requested == null) {
            return Integer.valueOf(configured[0]);
        }
        int want = requested.intValue();
        for (int a : configured) {
            if (a == want) {
                return Integer.valueOf(a);
            }
        }
        for (int a : configured) {
            if (a != 0 && (want & a) == want) {
                return Integer.valueOf(a);
            }
        }
        for (int a : configured) {
            if (a == 0) {
                return Integer.valueOf(0);
            }
        }
        return null;
    }

    /** 生产用反射面。 */
    static final class ReflectiveLink implements Link {
        private final Context context;
        private Class<?> carClass;
        private Object car;
        private Method isConnected;
        private Method getCarManager;
        private Class<?> propIdsClass;
        private Object propManager;
        private Method getCarPropertyConfig;
        private Method getProperty;

        ReflectiveLink(Context context) {
            this.context = context;
        }

        @Override
        public boolean carClassExists() {
            try {
                carClass = Class.forName("android.car.Car");
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        private static Method find(Class<?> cls, String name, int params) {
            if (cls == null) {
                return null;
            }
            for (Method m : cls.getMethods()) {
                if (name.equals(m.getName()) && m.getParameterTypes().length == params) {
                    return m;
                }
            }
            return null;
        }

        @Override
        public Object connect() {
            try {
                Method create = find(carClass, "createCar", 1);
                if (create == null) {
                    return null;
                }
                car = create.invoke(null, context);
                isConnected = find(carClass, "isConnected", 0);
                getCarManager = find(carClass, "getCarManager", 1);
                if (getCarManager == null) {
                    return null;
                }
                propIdsClass = Class.forName("android.car.VehiclePropertyIds");
                propManager = getCarManager.invoke(car, "property");
                if (propManager != null) {
                    getCarPropertyConfig = find(propManager.getClass(), "getCarPropertyConfig", 1);
                    getProperty = find(propManager.getClass(), "getProperty", 3);
                }
                return propManager;
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public boolean isConnected() {
            try {
                return isConnected != null && car != null
                        && !Boolean.FALSE.equals(isConnected.invoke(car));
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public void disconnect() {
            try {
                if (car != null) {
                    car.getClass().getMethod("disconnect").invoke(car);
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public Object manager(String name) {
            try {
                return getCarManager != null && car != null ? getCarManager.invoke(car, name) : null;
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public Integer propertyId(String prop) {
            try {
                return Integer.valueOf(propIdsClass.getField(prop).getInt(null));
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public int[] areaIds(String prop) {
            try {
                Integer id = propertyId(prop);
                if (id == null || getCarPropertyConfig == null) {
                    return null;
                }
                Object cfg = getCarPropertyConfig.invoke(propManager, id);
                Object ids = cfg != null ? cfg.getClass().getMethod("getAreaIds").invoke(cfg) : null;
                return ids instanceof int[] ? (int[]) ids : null;
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public Object property(Class<?> type, int propId, int area) throws Exception {
            return getProperty.invoke(propManager, type, Integer.valueOf(propId), Integer.valueOf(area));
        }

        @Override
        public Method[] valueMethods(Class<?> rawClass) {
            return new Method[]{find(rawClass, "getStatus", 0), find(rawClass, "getValue", 0)};
        }
    }
}
