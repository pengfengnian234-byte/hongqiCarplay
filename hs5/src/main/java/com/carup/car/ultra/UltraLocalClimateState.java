package com.carup.car.ultra;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 参照实现 {@code gf} 在 ATC binder 为空时的本地空调软件态，
 * 三段逻辑各自对应参照实现的一处：
 * <ol>
 *   <li>{@link #DEFAULTS}：默认表 {@code q0}（gf.java:36-48，21 键，含 ventMiddle、没有 fanOn）；</li>
 *   <li>{@link #accepted}：{@code gf.a(Map)} 本地分支的逐键过滤（gf.java:101-116）——只存与默认表类型相符的键，
 *       类型不符或非有限的键跳过，其余照存，恒回成功；</li>
 *   <li>{@link #readHal}：{@code gf.d()} 的 Car HAL 覆盖段（gf.java:189-271）——HVAC_* 属性读到就覆盖默认值 /
 *       prefs 值；</li>
 *   <li>{@link #source}：{@code gf.d()} 的 source / lastError 取值（gf，字节码 1006-1089）。</li>
 * </ol>
 * 纯函数、不碰 android 类：HAL 读取经 {@link Hal} 注入，单测用假实现。
 */
public final class UltraLocalClimateState {
    private UltraLocalClimateState() {
    }

    /** 参照实现 gf.q0：21 键默认表（键序同参照实现）。Boolean 的键有 12 个，其余 9 个是数值。 */
    public static final Map<String, Object> DEFAULTS;

    /** 默认表各键在 v2 LIVI 车道表里的 iid；没有独立 iid 的键不在表里（ventMiddle：LIVI 车道只有上 / 下两个出风口）。 */
    static final Map<String, Long> IIDS;

    static {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("on", Boolean.TRUE);
        d.put("auto", Boolean.TRUE);
        d.put("ac", Boolean.TRUE);
        d.put("maxAc", Boolean.FALSE);
        d.put("maxDefrost", Boolean.FALSE);
        d.put("recirculation", Boolean.FALSE);
        d.put("zonesSynced", Boolean.FALSE);
        d.put("driverTargetC", Double.valueOf(21.0d));
        d.put("passengerTargetC", Double.valueOf(21.0d));
        d.put("driverCabinC", Double.valueOf(21.0d));
        d.put("passengerCabinC", Double.valueOf(21.0d));
        d.put("fanLevel", Integer.valueOf(3));
        d.put("fanAuto", Boolean.TRUE);
        d.put("frontWindowHeating", Integer.valueOf(0));
        d.put("rearWindowHeating", Integer.valueOf(0));
        d.put("ventUpper", Boolean.FALSE);
        d.put("ventMiddle", Boolean.TRUE);
        d.put("ventLower", Boolean.FALSE);
        d.put("ventsAuto", Boolean.TRUE);
        d.put("driverSeatHeating", Integer.valueOf(0));
        d.put("passengerSeatHeating", Integer.valueOf(0));
        DEFAULTS = Collections.unmodifiableMap(d);

        Map<String, Long> m = new LinkedHashMap<>();
        m.put("on", 514L);
        m.put("ac", 515L);
        m.put("maxAc", 516L);
        m.put("maxDefrost", 517L);
        m.put("driverTargetC", 520L);
        m.put("driverCabinC", 521L);
        m.put("passengerTargetC", 534L);
        m.put("passengerCabinC", 535L);
        m.put("fanLevel", 525L);
        m.put("fanAuto", 526L);
        m.put("recirculation", 528L);
        m.put("auto", 530L);
        m.put("zonesSynced", 538L);
        m.put("frontWindowHeating", 541L);
        m.put("rearWindowHeating", 545L);
        m.put("ventUpper", 549L);
        m.put("ventsAuto", 550L);
        m.put("ventLower", 559L);
        m.put("driverSeatHeating", 1026L);
        m.put("passengerSeatHeating", 1030L);
        IIDS = Collections.unmodifiableMap(m);
    }

    /** 键名 → LIVI iid；没有独立 iid 回 null。 */
    public static Long iidOf(String name) {
        return name == null ? null : IIDS.get(name);
    }

    /** LIVI iid → 键名；不在表里回 null。 */
    public static String nameOfIid(long iid) {
        for (Map.Entry<String, Long> e : IIDS.entrySet()) {
            if (e.getValue().longValue() == iid) {
                return e.getKey();
            }
        }
        return null;
    }

    /** 参照实现 gf.a() 本地分支（gf.java:101-116）：按默认表键序取传入值，类型相符才保留。 */
    public static Map<String, Object> accepted(Map<String, ?> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (source == null) {
            return out;
        }
        for (Map.Entry<String, Object> d : DEFAULTS.entrySet()) {
            Object v = source.get(d.getKey());
            if (v == null) {
                continue;
            }
            boolean bool = d.getValue() instanceof Boolean;
            if (bool) {
                if (v instanceof Boolean) {
                    out.put(d.getKey(), v);
                }
            } else if (v instanceof Number && Math.abs(((Number) v).doubleValue()) <= Double.MAX_VALUE) {
                out.put(d.getKey(), v);
            }
        }
        return out;
    }

    /**
     * 参照实现 gf.d()（gf.java:174-188）：默认表铺底，prefs 里有非 null 值的键用它覆盖。
     * {@code saved} 是「键名 → 值」；v2 的 prefs 读取方负责把 iid_ / name_ 两种存法都折成键名。
     */
    public static Map<String, Object> withSaved(Map<String, ?> saved) {
        Map<String, Object> out = new LinkedHashMap<>(DEFAULTS);
        if (saved != null) {
            for (String key : DEFAULTS.keySet()) {
                Object v = saved.get(key);
                if (v != null) {
                    out.put(key, v);
                }
            }
        }
        return out;
    }

    /** Car HAL 读取面（参照实现 ef.d(prop, cls, area)）；读不到回 null。 */
    public interface Hal {
        Object read(String prop, Class<?> type, Integer area);
    }

    /** {@link #readHal} 的结果：values 是按参照实现键序排好的已读键，vehicle 见 {@link #halVehicle} 的说明。 */
    public static final class HalClimate {
        public final Map<String, Object> values = new LinkedHashMap<>();
        /** 读到了 on（Boolean）或驾驶员区目标温度（Number）——参照实现 l0，决定 source 是否为 "vehicle"。 */
        public final boolean vehicle;

        HalClimate(boolean vehicle) {
            this.vehicle = vehicle;
        }
    }

    /**
     * 参照实现 gf.d() 的 Car HAL 覆盖段（gf.java:189-271）。values 按参照实现键序，派生键
     * maxDefrost / frontWindowHeating / rearWindowHeating / ventUpper / ventMiddle / ventLower 一并在内。
     */
    public static HalClimate readHal(Hal hal) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (hal == null) {
            return new HalClimate(false);
        }
        Boolean on = bool(hal.read("HVAC_POWER_ON", Boolean.TYPE, null));
        Object driverSet = hal.read("HVAC_TEMPERATURE_SET", Float.TYPE, Integer.valueOf(1));
        boolean vehicle = on != null || driverSet instanceof Number;
        if (on != null) {
            out.put("on", on);
        }
        putBool(out, "ac", hal.read("HVAC_AC_ON", Boolean.TYPE, null));
        putBool(out, "auto", hal.read("HVAC_AUTO_ON", Boolean.TYPE, null));
        putBool(out, "recirculation", hal.read("HVAC_RECIRC_ON", Boolean.TYPE, null));
        Boolean front = bool(hal.read("HVAC_DEFROSTER", Boolean.TYPE, null));
        if (front != null) {
            out.put("maxDefrost", front);
            out.put("frontWindowHeating", Integer.valueOf(front.booleanValue() ? 1 : 0));
        }
        zone(out, hal, "driver", 1, driverSet);
        zone(out, hal, "passenger", 4, hal.read("HVAC_TEMPERATURE_SET", Float.TYPE, Integer.valueOf(4)));
        Number fan = number(hal.read("HVAC_FAN_SPEED", Integer.TYPE, null));
        if (fan != null) {
            out.put("fanLevel", Integer.valueOf(clamp(fan.intValue(), 0, 7)));
        }
        Boolean rear = bool(hal.read("HVAC_DEFROSTER", Boolean.TYPE, Integer.valueOf(2)));
        if (rear != null) {
            out.put("rearWindowHeating", Integer.valueOf(rear.booleanValue() ? 1 : 0));
        }
        Number dir = number(hal.read("HVAC_FAN_DIRECTION", Integer.TYPE, null));
        if (dir != null) {
            int bits = dir.intValue();
            out.put("ventUpper", Boolean.valueOf((bits & 4) != 0));
            out.put("ventMiddle", Boolean.valueOf((bits & 1) != 0));
            out.put("ventLower", Boolean.valueOf((bits & 2) != 0));
        }
        HalClimate r = new HalClimate(vehicle);
        r.values.putAll(out);
        return r;
    }

    private static void zone(Map<String, Object> out, Hal hal, String zone, int area, Object set) {
        Integer a = Integer.valueOf(area);
        if (set != null) {
            out.put(zone + "TargetC", set);
        }
        Object current = hal.read("HVAC_TEMPERATURE_CURRENT", Float.TYPE, a);
        if (current != null) {
            out.put(zone + "CabinC", current);
        }
        Number seat = number(hal.read("HVAC_SEAT_TEMPERATURE", Integer.TYPE, a));
        if (seat != null) {
            out.put(zone + "SeatHeating", Integer.valueOf(clamp(seat.intValue(), 0, 2)));
        }
    }

    private static void putBool(Map<String, Object> out, String key, Object v) {
        if (v instanceof Boolean) {
            out.put(key, v);
        }
    }

    private static Boolean bool(Object v) {
        return v instanceof Boolean ? (Boolean) v : null;
    }

    private static Number number(Object v) {
        return v instanceof Number ? (Number) v : null;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    /** 默认表里的键是否有独立 iid 的自检（静态初始化即生效，不依赖测试）。 */
    static {
        for (String name : IIDS.keySet()) {
            if (!DEFAULTS.containsKey(name)) {
                throw new IllegalStateException("iid table has unknown key " + name);
            }
        }
    }

    /**
     * 参照实现 gf.d() 的 source（gf，字节码 1006-1055）：读到 HAL 值 → "vehicle"；否则「没有 Car 类且没装适配服务」时
     * 车辆服务 binder 为空 → "local"，否则 "unavailable"；其余情况一律 "unavailable"。
     */
    public static String source(boolean vehicle, boolean carClassPresent, boolean adapterInstalled,
                                boolean vehicleBinderPresent) {
        if (vehicle) {
            return "vehicle";
        }
        if (!carClassPresent && !adapterInstalled) {
            return vehicleBinderPresent ? "unavailable" : "local";
        }
        return "unavailable";
    }

    /**
     * 参照实现 gf.d() 是否带 lastError（gf，字节码 1057-1089）：装了适配服务，或车辆服务 binder 不为空。
     * 文案是 vehicle.error.climate_unavailable。
     */
    public static boolean withLastError(boolean adapterInstalled, boolean vehicleBinderPresent) {
        return adapterInstalled || vehicleBinderPresent;
    }

    /** 默认表的键名（固定键序）。 */
    public static List<String> names() {
        return new ArrayList<>(DEFAULTS.keySet());
    }
}
