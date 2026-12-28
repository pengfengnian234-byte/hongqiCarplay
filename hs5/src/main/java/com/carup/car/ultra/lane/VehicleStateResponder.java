package com.carup.car.ultra.lane;

import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * VS-PROBE 阶段3：LIVI vehicle state 应答状态机（移植自 ultra-lite
 * VehicleState.handle，精简版——先保证五命令正确应答让手机不超时，
 * rules.rs 的联动规则与真车写入暂不接入）。
 *
 * 线程模型：lane 连接线程内单线程调用 handle，无并发；每次连接 new 一个。
 */
public final class VehicleStateResponder implements VehicleLaneBridge.Handler {
    private static final String TAG = "CARUP-VS-LANE";
    private static final long PLUGIN_ID = 0;
    private static final long NO_VALUE = -6727;
    private static final long WRITTEN = 0;
    private static final long NO_SUCH_COMMAND = -6735;

    private final TreeMap<Long, Object> values = new TreeMap<Long, Object>();
    private final HashSet<Long> writable = new HashSet<Long>();
    private final HashSet<Long> followed = new HashSet<Long>();
    private final OpackCodec.Raw accessories;
    private boolean notified;
    private int fmIndex = 0;

    private static final String[] FM_IDS = {"fm1", "fm2", "fm3"};
    private static final long[] FM_FREQS = {94200L, 89800L, 97100L};

    /**
     * 运行时切换集群 zone 内容（LIVI cluster.rs show_in_zone 同构）。
     * zone 0/1 → iid 3074/3080 contentURL + 3075/3081 on，updateNotify 推 lane1。
     * url 空 = 关闭该 zone。
     */
    public static boolean showInZone(int zone, String url) {
        try {
            int base = 3073 + 6 * zone;
            Map<Object, Object> changed = new LinkedHashMap<Object, Object>();
            changed.put(Integer.valueOf(base + 1), url == null ? "" : url);
            changed.put(Integer.valueOf(base + 2),
                    Boolean.valueOf(url != null && url.length() > 0));
            Map<Object, Object> inner = dict("command", "updateNotify", "values", changed);
            Map<Object, Object> outer = new LinkedHashMap<Object, Object>();
            outer.put("pluginID", PLUGIN_ID);
            outer.put("pluginData", OpackCodec.encode(inner));
            boolean ok = VehicleLaneBridge.sendAsync(OpackCodec.encode(outer));
            Log.i(TAG, "showInZone zone=" + zone + " url='" + url + "' ok=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "showInZone failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** updateNotify 内层（ultra-lite wire.rs updateNotify 同构）。 */
    private Map<Object, Object> updateNotify(Map<Object, Object> changed) {
        // 同步进本地状态树，后续 read/register 返回一致值
        for (Map.Entry<Object, Object> e : changed.entrySet()) {
            values.put(OpackCodec.asLong(e.getKey()), e.getValue());
        }
        return dict("command", "updateNotify", "values", changed);
    }

    /** "空调开启"演示状态（平板无真车；实车接 QisiClimateBridge 后换真值）。 */
    private Map<Object, Object> climateAlive() {
        // 参照实现 gf.d()：X.k != null（Qisi ATC binder 就绪）→ 只返回 l13.d() 读取成功的键，
        // 不叠加默认值 / 本地 prefs / 历史写入值。
        if (com.carup.car.cluster.QisiClimateBridge.isAvailable()) {
            Map<Object, Object> live = new LinkedHashMap<Object, Object>();
            live.putAll(liveClimateValues());
            live.putAll(vehicleTelemetryValues());
            Log.i(TAG, "-> updateNotify climateAlive (Qisi live keys=" + live.size() + ")");
            return live;
        }
        if (com.carup.car.cluster.HqClimateBridge.isAvailable()) {
            Map<Object, Object> live = new LinkedHashMap<Object, Object>();
            live.putAll(liveClimateValues());
            live.putAll(vehicleTelemetryValues());
            Log.i(TAG, "-> updateNotify climateAlive (HQ live keys=" + live.size() + ")");
            return live;
        }
        Map<Object, Object> v = new LinkedHashMap<Object, Object>();
        // 参照实现 gf.java q0 默认表（无车辆 HAL / 本地软件状态分支）
        v.put(514L, Boolean.TRUE);            // on
        v.put(530L, Boolean.TRUE);            // auto
        v.put(515L, Boolean.TRUE);            // ac
        v.put(516L, Boolean.FALSE);           // maxAc
        v.put(517L, Boolean.FALSE);           // maxDefrost
        v.put(528L, Boolean.FALSE);           // recirculation
        v.put(538L, Boolean.FALSE);           // zonesSynced
        // dock 温度控件所需的区域/温度开关组（CarPlay ClimateMap 语义）
        v.put(564L, Boolean.TRUE);            // driverZoneOn
        v.put(567L, Boolean.TRUE);            // passengerZoneOn
        v.put(519L, Boolean.TRUE);            // driverTemperatureOn
        v.put(533L, Boolean.TRUE);            // passengerTemperatureOn
        v.put(520L, Double.valueOf(21.0));    // driverTargetC
        v.put(521L, Double.valueOf(21.0));    // driverCabinC
        v.put(534L, Double.valueOf(21.0));    // passengerTargetC
        v.put(535L, Double.valueOf(21.0));    // passengerCabinC
        v.put(524L, Boolean.TRUE);            // fanOn（fanLevel=3）
        v.put(525L, Long.valueOf(3));         // fanLevel
        v.put(526L, Boolean.TRUE);            // fanAuto
        v.put(541L, Long.valueOf(0));         // frontWindowHeating
        v.put(545L, Long.valueOf(0));         // rearWindowHeating
        v.put(549L, Boolean.FALSE);           // ventUpper
        v.put(550L, Boolean.TRUE);            // ventsAuto（upper）
        v.put(559L, Boolean.FALSE);           // ventLower
        v.put(560L, Boolean.TRUE);            // ventsAuto（lower）
        v.put(554L, Boolean.FALSE);           // 手机订阅过的 auto 位（兼容保留）
        v.put(1026L, Long.valueOf(0));        // driverSeatHeating
        v.put(1027L, Boolean.FALSE);
        v.put(1030L, Long.valueOf(0));        // passengerSeatHeating
        v.put(1031L, Boolean.FALSE);
        // 参照实现 gf.d() 同款状态源：已写入值 + 本地 LIVI 持久状态覆盖默认值
        for (Map.Entry<Long, Object> e : values.entrySet()) {
            if (v.containsKey(e.getKey())) {
                v.put(e.getKey(), e.getValue());
            }
        }
        try {
            android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
            if (ctx != null) {
                android.content.SharedPreferences sp =
                        ctx.getSharedPreferences("hqplay_livi_climate", 0);
                for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                    String key = e.getKey();
                    if (key == null || !key.startsWith("iid_")) {
                        continue;
                    }
                    try {
                        Long iid = Long.valueOf(key.substring(4));
                        Object val = e.getValue();
                        if (v.containsKey(iid) && val != null) {
                            v.put(iid, val instanceof Float
                                    ? Double.valueOf(((Float) val).doubleValue()) : val);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 参照实现 gf.d()：HAL 读回值覆盖本地软件状态
        v.putAll(liveClimateValues());
        v.putAll(vehicleTelemetryValues());
        Log.i(TAG, "-> updateNotify climateAlive (dock 温度控件 + 车辆遥测激活)");
        return v;
    }

    /**
     * 参照实现 l13.d()/gf.d() 同款真车气候快照（只含读取成功的键）。
     * 读事务码逐条来自 reference implementation l13.d()：
     *   on=1, auto=3, zonesSynced=5, ac=7（1/2=开）, 风口=9[0],
     *   温度=11[zone]、fan=13、recirc=15（2=内循环 1=外循环）、
     *   前窗=17、后窗=19。
     */
    /** 最近一次 tx9[0]（风口组合）的原值：参照实现 l13.d() 用它同时判定 available；-1 = 无响应。 */
    private static volatile int lastVentRaw = -1;

    static Map<Object, Object> liveClimateValues() {
        Map<Object, Object> v = new LinkedHashMap<Object, Object>();
        android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
        if (ctx == null) {
            lastVentRaw = -1;
            return v;
        }
        if (!com.carup.car.cluster.QisiClimateBridge.isAvailable()) {
            lastVentRaw = -1;
            if (com.carup.car.cluster.HqClimateBridge.isAvailable()) {
                v.putAll(com.carup.car.cluster.HqClimateBridge.readLiveClimateIids(ctx));
                return v;
            }
            // 首次调用触发 bindService；ATC 事务读这次没有值
            com.carup.car.cluster.QisiClimateBridge.readRaw(ctx, 1);
            // ATC 为空时另有 Car HAL 覆盖段，读到的 HVAC_* 属性同样进表
            putHalClimate(v, halClimate().values);
            return v;
        }
        int on = com.carup.car.cluster.QisiClimateBridge.readRaw(ctx, 1);
        if (on == 0 || on == 1) {
            v.put(514L, Boolean.valueOf(on == 1));
        }
        int ac = com.carup.car.cluster.QisiClimateBridge.readRawArg(ctx, 7, 0);
        if (ac >= 0 && ac <= 2) {
            v.put(515L, Boolean.valueOf(ac != 0));
        }
        int auto = com.carup.car.cluster.QisiClimateBridge.readRawArg(ctx, 3, 0);
        if (auto == 0 || auto == 1) {
            v.put(530L, Boolean.valueOf(auto == 1));
        }
        int zones = com.carup.car.cluster.QisiClimateBridge.readRawArg(ctx, 5, 0);
        if (zones == 0 || zones == 1) {
            v.put(538L, Boolean.valueOf(zones == 1));
        }
        int recirc = com.carup.car.cluster.QisiClimateBridge.readRaw(ctx, 15);
        if (recirc == 1 || recirc == 2) {
            v.put(528L, Boolean.valueOf(recirc == 2));
        }
        int fan = com.carup.car.cluster.QisiClimateBridge.readRaw(ctx, 13);
        if (fan >= 0 && fan <= 7) {
            v.put(525L, Long.valueOf(fan));
            v.put(524L, Boolean.valueOf(fan > 0));
        }
        int front = com.carup.car.cluster.QisiClimateBridge.readRaw(ctx, 17);
        if (front == 0 || front == 1) {
            v.put(541L, Long.valueOf(front));
        }
        int rear = com.carup.car.cluster.QisiClimateBridge.readRaw(ctx, 19);
        if (rear == 0 || rear == 1) {
            v.put(545L, Long.valueOf(rear));
        }
        float driver = com.carup.car.cluster.QisiClimateBridge.readTemperature(ctx, 0);
        if (!Float.isNaN(driver) && driver >= 15.0f && driver <= 35.0f) {
            v.put(520L, Double.valueOf(driver));
        }
        float passenger = com.carup.car.cluster.QisiClimateBridge.readTemperature(ctx, 1);
        if (!Float.isNaN(passenger) && passenger >= 15.0f && passenger <= 35.0f) {
            v.put(534L, Double.valueOf(passenger));
        }
        int vent = com.carup.car.cluster.QisiClimateBridge.readRawArg(ctx, 9, 0);
        lastVentRaw = vent;
        if (vent >= 1 && vent <= 7) {
            // 参照实现 l13.d() 风口组合分组：upper={2,4,6,7} lower={3,4,5,6}
            v.put(549L, Boolean.valueOf(vent == 2 || vent == 4 || vent == 6 || vent == 7));
            v.put(559L, Boolean.valueOf(vent == 3 || vent == 4 || vent == 5 || vent == 6));
        }
        return v;
    }

    /**
     * 参照实现 gf.d() 的 Car HAL 空调读取，1s 内复用（同一个读句柄，带 TTL）。
     * HAL 读句柄取不到（没有 Context）回空结果。
     */
    static com.carup.car.ultra.UltraLocalClimateState.HalClimate halClimate() {
        return com.carup.car.ultra.UltraLocalClimateState.readHal(
                new com.carup.car.ultra.UltraLocalClimateState.Hal() {
                    @Override
                    public Object read(String prop, Class<?> type, Integer area) {
                        return com.carup.car.ultra.UltraEapBridge.readHal(prop, type, area, HAL_READ_TTL_MS);
                    }
                });
    }

    private static final long HAL_READ_TTL_MS = 1000L;

    /**
     * 把 {@link #halClimate()} 的键折成 v2 LIVI 车道 iid，值类型同 ATC 路径（温度 Double、档位 Long、开关 Boolean）。
     * 包私有，供同包单测直接调用（JVM 里没有 android.car，走不到真 HAL）。
     */
    static void putHalClimate(Map<Object, Object> v, Map<String, Object> hal) {
        if (hal == null || hal.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Object> e : hal.entrySet()) {
            Long iid = com.carup.car.ultra.UltraLocalClimateState.iidOf(e.getKey());
            Object value = e.getValue();
            if (iid == null || value == null) {
                continue;
            }
            long id = iid.longValue();
            if (id == 525L || id == 541L || id == 545L || id == 1026L || id == 1030L) {
                v.put(iid, Long.valueOf(((Number) value).longValue()));
            } else if (value instanceof Number) {
                v.put(iid, Double.valueOf(((Number) value).doubleValue()));
            } else {
                v.put(iid, value);
            }
            if (id == 525L) {
                v.put(524L, Boolean.valueOf(((Number) value).longValue() > 0L));
            }
        }
    }

    /**
     * 参照实现 gf.d()（gf.java:164-278、gf，字节码 1006-1089）在 ATC binder 为空时的整张表：默认表 q0 →
     * 本地软件态（prefs hqplay_livi_climate）→ Car HAL 覆盖 → source（与 lastError）。
     * 改前这里回空表，没有 ATC 的车机上 climate 流不下发。
     */
    static Map<String, Object> localClimateValues() {
        Map<String, Object> out = com.carup.car.ultra.UltraLocalClimateState.withSaved(savedClimate());
        com.carup.car.ultra.UltraLocalClimateState.HalClimate hal = halClimate();
        for (Map.Entry<String, Object> e : hal.values.entrySet()) {
            Object value = e.getValue();
            // HAL 温度是 Float：与 ATC 路径、默认表一致用 Double
            out.put(e.getKey(), value instanceof Float ? Double.valueOf(((Float) value).doubleValue()) : value);
        }
        android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
        boolean adapter = ctx != null
                && com.carup.car.ultra.UltraLocalClimateGate.adapterInstalled(ctx);
        boolean vehicleBinder = com.carup.car.ultra.UltraEapBridge.hasVehicleBinder();
        out.put("source", com.carup.car.ultra.UltraLocalClimateState.source(hal.vehicle,
                com.carup.car.ultra.UltraLocalClimateGate.carClassPresent(), adapter, vehicleBinder));
        if (com.carup.car.ultra.UltraLocalClimateState.withLastError(adapter, vehicleBinder)) {
            out.put("lastError",
                    com.carup.car.cluster.QisiClimateBridge.i18n("vehicle.error.climate_unavailable"));
        }
        return out;
    }

    /** prefs hqplay_livi_climate 里的本地空调软件态，折成「键名 → 值」（iid_ 存法的数值是 Float，折成 Double）。 */
    static Map<String, Object> savedClimate() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        try {
            android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
            if (ctx == null) {
                return out;
            }
            android.content.SharedPreferences sp = ctx.getSharedPreferences("hqplay_livi_climate", 0);
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                String key = e.getKey();
                Object val = e.getValue();
                if (key == null || val == null) {
                    continue;
                }
                String name;
                if (key.startsWith("iid_")) {
                    name = com.carup.car.ultra.UltraLocalClimateState.nameOfIid(
                            Long.parseLong(key.substring(4)));
                } else if (key.startsWith("name_")) {
                    name = key.substring(5);
                } else {
                    continue;
                }
                if (name != null && com.carup.car.ultra.UltraLocalClimateState.DEFAULTS.containsKey(name)) {
                    out.put(name, val instanceof Float ? Double.valueOf(((Float) val).doubleValue()) : val);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 参照实现 d84.d() = gf.d() 整张表，供 Ultra 周期 climate 推送（ze.java:93-97）。
     * ATC binder 就绪：参照实现 l13.d() 格式的真车快照（source / available / lastError 固定出现，读到的键按参照实现键序）；
     * 未就绪：{@link #localClimateValues()}。
     */
    public static Map<String, Object> publicClimateValues() {
        Map<String, Object> live = new LinkedHashMap<String, Object>();
        if (!com.carup.car.cluster.QisiClimateBridge.isAvailable()) {
            if (com.carup.car.cluster.HqClimateBridge.isAvailable()) {
                android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
                return com.carup.car.cluster.HqClimateBridge.readPublicClimateValues(ctx);
            }
            return localClimateValues();
        }
        Map<Object, Object> raw = liveClimateValues();
        live.put("on", raw.get(514L));
        live.put("auto", raw.get(530L));
        live.put("zonesSynced", raw.get(538L));
        live.put("ac", raw.get(515L));
        Object front = raw.get(541L);
        live.put("maxDefrost", front instanceof Number
                ? Boolean.valueOf(((Number) front).intValue() == 1) : null);
        Object rear = raw.get(545L);
        live.put("rearWindowHeating", rear instanceof Number
                ? Boolean.valueOf(((Number) rear).intValue() == 1) : null);
        live.put("recirculation", raw.get(528L));
        live.put("driverTargetC", raw.get(520L));
        live.put("passengerTargetC", raw.get(534L));
        live.put("fanLevel", raw.get(525L));
        return com.carup.car.cluster.QisiClimateBridge.buildQisiState(
                live, lastVentRaw, com.carup.car.cluster.QisiClimateBridge.getLastError());
    }

    /**
     * ATC 不可用时按参照实现 gf.a(Map) 本地分支的口径保存空调软件态，并把有 iid 的键回推给订阅端。
     *
     * <p>
     * <ul>
     *   <li>键集改用参照实现默认表（{@link com.carup.car.ultra.UltraLocalClimateState#DEFAULTS}，21 键）：去掉参照实现表里没有的
     *       {@code fanOn}，补上漏掉的 {@code ventMiddle}（LIVI 车道没有中区出风口的 iid，只存 prefs，键
     *       {@code name_ventMiddle}，不进 updateNotify）。</li>
     *   <li>参照实现 gf.java:101-116 是逐键过滤：不在默认表里的键、类型与默认值不符的键、非有限的数值跳过，其余照存。
     *       改前任一键非法整表回 false（一处越界连带其余合法键都不保存）。v2 自有的范围校验
     *       （{@link #validClimateValue}：温度 15–35 / 0.5 步进、风量 0–7、除雾 0/1）保留，同样改成越界的键跳过。</li>
     *   <li>没有可存的键回 true（参照实现空表也回 true）；{@code source} 为 null 回 false（v2 自有）。</li>
     *   <li>{@code apply()} 落盘（参照实现同款），不再用 {@code commit()} 阻塞调用线程。</li>
     * </ul>
     */
    public static boolean persistClimateMap(Map<String, ?> source) {
        if (source == null) {
            return false;
        }
        Map<String, Object> accepted = climateChangesFor(source);
        if (accepted.isEmpty()) {
            return true;
        }
        try {
            android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
            if (ctx == null) {
                return false;
            }
            android.content.SharedPreferences.Editor editor =
                    ctx.getSharedPreferences("hqplay_livi_climate", 0).edit();
            Map<Object, Object> changed = new LinkedHashMap<Object, Object>();
            for (Map.Entry<String, Object> entry : accepted.entrySet()) {
                Long iid = com.carup.car.ultra.UltraLocalClimateState.iidOf(entry.getKey());
                String key = iid != null ? "iid_" + iid : "name_" + entry.getKey();
                Object value = entry.getValue();
                if (value instanceof Boolean) {
                    editor.putBoolean(key, ((Boolean) value).booleanValue());
                } else {
                    editor.putFloat(key, ((Number) value).floatValue());
                }
                if (iid != null) {
                    changed.put(iid, value);
                    if ("ventsAuto".equals(entry.getKey())) {
                        changed.put(Long.valueOf(560L), value);
                    }
                }
            }
            editor.apply();
            pushClimateUpdate(changed);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "persist climate map failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 参照实现 gf.a() 逐键过滤 + v2 自有范围校验后真正要存的键（默认表键序）。 */
    static Map<String, Object> climateChangesFor(Map<String, ?> source) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> e
                : com.carup.car.ultra.UltraLocalClimateState.accepted(source).entrySet()) {
            Long iid = com.carup.car.ultra.UltraLocalClimateState.iidOf(e.getKey());
            if (iid != null && !validClimateValue(iid.longValue(), e.getValue())) {
                continue;
            }
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    /** 主动推一条气候 updateNotify（参照实现 native 侧轮询 gf.d() 后 diff 推送同构）。 */
    static boolean pushClimateUpdate(Map<Object, Object> changed) {
        try {
            Map<Object, Object> inner = dict("command", "updateNotify", "values", changed);
            Map<Object, Object> outer = new LinkedHashMap<Object, Object>();
            outer.put("pluginID", PLUGIN_ID);
            outer.put("pluginData", OpackCodec.encode(inner));
            boolean ok = VehicleLaneBridge.sendAsync(OpackCodec.encode(outer));
            Log.i(TAG, "-> updateNotify live climate " + changed + " ok=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "pushClimateUpdate failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static volatile Thread climatePoller;
    private static volatile boolean climatePolling;

    /** 参照实现 native 轮询同构：会话期每 2s 读真车气候，变化才推。 */
    public static void startClimatePolling() {
        synchronized (VehicleStateResponder.class) {
            if (climatePolling) {
                return;
            }
            climatePolling = true;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    climatePollLoop();
                }
            }, "carup-climate-poll");
            t.setDaemon(true);
            climatePoller = t;
            t.start();
            Log.i(TAG, "climate poller started");
        }
    }

    public static void stopClimatePolling() {
        synchronized (VehicleStateResponder.class) {
            climatePolling = false;
            Thread t = climatePoller;
            climatePoller = null;
            if (t != null) {
                t.interrupt();
            }
            Log.i(TAG, "climate poller stopped");
        }
    }

    private static void climatePollLoop() {
        Map<Object, Object> last = new LinkedHashMap<Object, Object>();
        while (climatePolling) {
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException interrupted) {
                return;
            }
            if (!climatePolling) {
                return;
            }
            try {
                Map<Object, Object> live = liveClimateValues();
                if (live.isEmpty()) {
                    last.clear();
                    continue;
                }
                Map<Object, Object> changed = new LinkedHashMap<Object, Object>();
                for (Map.Entry<Object, Object> e : live.entrySet()) {
                    Object prev = last.get(e.getKey());
                    if (prev == null ? e.getValue() != null : !prev.equals(e.getValue())) {
                        changed.put(e.getKey(), e.getValue());
                    }
                }
                if (changed.isEmpty()) {
                    continue;
                }
                if (pushClimateUpdate(changed)) {
                    last.putAll(live);
                }
            } catch (Throwable t) {
                Log.w(TAG, "climate poll failed: " + t.getClass().getSimpleName());
            }
        }
    }

    /**
     * 读取实车快照（VehicleDataHub）并填入油量/续航/里程/四轮胎压/发动机转速。
     * 无实车数据或字段无效时不生成对应键——与参照实现一致：只推真实车辆数据，不伪造演示值
     * （旧的 75%/480km/12680km/240kPa/8200 等假默认值已删除）。
     *
     * <p>参照实现 gs1.u 按逐键有效期清理快照——转速 1000ms、
     * 油量 / 续航 / 里程 / 胎压 10000ms。改前这里读 {@code snapshot()}，整份快照只有 1500ms 一个门控，数据源一断
     * 油量这些慢变值跟着一起撤回。现在读按组补齐过的 {@link com.carup.car.ultra.VehicleDataHub#lastTieredState}，
     * 每个键按自身所属的组判断是否过期。包内可见供单测。
     */
    static Map<Object, Object> vehicleTelemetryValues() {
        Map<Object, Object> v = new LinkedHashMap<Object, Object>();
        try {
            com.carup.car.ultra.VehicleDataHub hub = com.carup.car.ultra.VehicleDataHub.get();
            com.carup.car.ultra.UltraVehicleState tiered = hub.lastTieredState();
            com.carup.car.ultra.VehicleDataHub.Snapshot snap = hub.tieredSnapshot();
            if (tiered == null || snap == null || !snap.live) {
                return v;
            }
            long now = System.currentTimeMillis();
            // 快变组：转速（参照实现 gf.i 的 flag 16 → 1000ms）；慢变组：油量 / 续航 / 里程 / 胎压（10000ms）
            boolean fast = tiered.freshLive(now);
            boolean slow = tiered.slowFresh(now);
            if (slow) {
                if (snap.hasFuel()) {
                    int fuelPct = Math.max(0, Math.min(100, Math.round(snap.fuelPct)));
                    v.put(1538L, Long.valueOf(fuelPct));
                }
                boolean hasRange = snap.rangeKm != com.carup.car.ultra.UltraVehicleState.NA && snap.rangeKm >= 0;
                boolean hasOdo = snap.mileageKm != com.carup.car.ultra.UltraVehicleState.NA && snap.mileageKm >= 0;
                long rangeKm = hasRange ? snap.rangeKm : 0L;
                long rangeMiles = Math.round(rangeKm * 0.621371);
                long odometerKm = hasOdo ? snap.mileageKm : 0L;
                long odoMiles = Math.round(odometerKm * 0.621371);
                // 1536 燃油与能耗（仅真实快照字段）
                if (hasRange) {
                    v.put(1541L, Long.valueOf(rangeKm));
                    v.put(1542L, Long.valueOf(rangeMiles));
                    v.put(1543L, Boolean.FALSE);          // fuelRangeHidden
                }
                // 1792 续航与总里程
                if (hasRange) {
                    v.put(1794L, Long.valueOf(rangeKm));
                    v.put(1795L, Long.valueOf(rangeMiles));
                    v.put(1796L, Boolean.FALSE);          // remainingRangeHidden
                }
                if (hasOdo) {
                    v.put(1798L, Long.valueOf(odometerKm));
                    v.put(1799L, Long.valueOf(odoMiles));
                }
                // 2048 四轮胎压 (kPa + 压力状态 0=正常 + 传感器状态 0=正常就绪)
                long[] tireBases = {2049L, 2054L, 2059L, 2064L};
                float[] tireRaw = {snap.tireFL, snap.tireFR, snap.tireRL, snap.tireRR};
                for (int i = 0; i < tireBases.length; i++) {
                    long b = tireBases[i];
                    Long kpa = normalizeTireKpaOrNull(tireRaw[i]);
                    if (kpa != null) {
                        v.put(b + 1L, kpa);
                        v.put(b + 3L, Long.valueOf(0L));
                        v.put(b + 4L, Long.valueOf(0L));
                    }
                }
            }
            // 2560 发动机转速
            if (fast && snap.hasRpm()) {
                v.put(2562L, Long.valueOf(Math.max(0L, Math.min(8000L, snap.rpm))));
            }
        } catch (Throwable ignored) {
        }
        return v;
    }

    private static Long normalizeTireKpaOrNull(float raw) {
        if (Float.isNaN(raw) || raw <= 0f) {
            return null;
        }
        // HQ 3110/3092 若上报 bar (如 2.4)，转为 kPa (240)；若已为 kPa (>10) 则直接使用
        long kpa = raw < 10f ? Math.round(raw * 100f) : Math.round(raw);
        if (kpa < 50 || kpa > 600) {
            return null;
        }
        return Long.valueOf(kpa);
    }

    /**
     * 收音机（广播 App）数据激活（DiPlay libhqplay_ultra 同构：
     * nowPlaying/frequency/mediaItems 走 LIVI 媒体 accessory 2306 段）。
     * 白板根因=车机侧从不推这些字段，iPhone 收音机界面拿不到
     * frequency/mediaItems 即空白。演示值：FM 96.3 MHz + 一个电台条目；
     * 实车接 QisiRadioService 后换真值。
     */
    /**
     * 收音机真协议推送（ultra-lite media.rs / 22hs5 native 双重实证）。
     * FM 源服务 iid 4112：4113 identifier="FM"、4114 semanticType=2、4115 disabled、
     * 4116 currentMediaItem、4117 currentFrequency（Uint32 kHz，87500-108000 步进100）、
     * 4118 mediaItems（Array）。DAB 源 4097 段暂不推（国内主体是 FM）。
     * 旧版误推 2306 段（音量/主媒体源）——那是音量条不是收音机。
     */
    private Map<Object, Object> radioAlive() {
        Map<Object, Object> v = new LinkedHashMap<Object, Object>();
        com.carup.car.cluster.QisiRadioBridge.Snapshot qisi = null;
        try {
            android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
            if (ctx != null) {
                com.carup.car.cluster.QisiRadioBridge.get().start(ctx);
                qisi = com.carup.car.cluster.QisiRadioBridge.get().snapshot();
            }
        } catch (Throwable ignored) {
        }
        if (qisi != null && qisi.available && (qisi.current != null || !qisi.stations.isEmpty())) {
            com.carup.car.cluster.QisiRadioBridge.Station cur = qisi.current != null
                    ? qisi.current : qisi.stations.get(0);
            v.put(4113L, cur.band == com.carup.car.cluster.QisiRadioBridge.BAND_FM ? "FM" : "AM");
            v.put(4114L, Long.valueOf(cur.band == com.carup.car.cluster.QisiRadioBridge.BAND_FM ? 2L : 1L));
            v.put(4115L, Boolean.FALSE);
            v.put(4116L, cur.text.isEmpty() ? cur.displayName() : cur.text);
            v.put(4117L, Long.valueOf(cur.khz));
            v.put(4118L, fmStationsFromQisi(qisi.stations));
            v.put(4103L, new ArrayList<Object>());
            v.put(4100L, Boolean.TRUE);
            v.put(4098L, "DAB");
            v.put(4099L, "DAB+");
            v.put(4354L, cur.band == com.carup.car.cluster.QisiRadioBridge.BAND_FM ? "FM" : "AM");
            v.put(4355L, cur.displayName());
            v.put(4359L, Long.valueOf(qisi.playing ? 1L : 0L));
            Log.i(TAG, "-> updateNotify radioAlive (Qisi live stations=" + qisi.stations.size() + " freq=" + cur.khz + ")");
            return v;
        }
        // Qisi 电台不可用时不上报假电台，回报禁用/空列表（对齐 reference implementation gf）
        v.put(4113L, "FM");
        v.put(4114L, Long.valueOf(2));
        v.put(4115L, Boolean.TRUE);
        v.put(4116L, "");
        v.put(4117L, Long.valueOf(0L));
        v.put(4118L, java.util.Collections.emptyList());
        v.put(4103L, java.util.Collections.emptyList());
        v.put(4100L, Boolean.TRUE);
        v.put(4098L, "DAB");
        v.put(4099L, "DAB+");
        Log.i(TAG, "-> updateNotify radioAlive (Qisi unavailable -> disabled empty radio)");
        return v;
    }

    /**
     * 2026-11-29: 参照实现 nowPlaying accessory（iid 4352 / service 4353）字段——
     * 4354 currentMediaSource / 4355 title / 4356 artist / 4357 album / 4359 playbackState。
     * 数据源 = QisiMediaBridge 解析的 0x5001（手机推什么就带什么，与参照实现同构）。
     */
    static Map<Object, Object> nowPlayingValues() {
        Map<Object, Object> v = new LinkedHashMap<Object, Object>();
        String title = com.carup.car.media.QisiMediaBridge.mediaTitle();
        String artist = com.carup.car.media.QisiMediaBridge.mediaArtist();
        String album = com.carup.car.media.QisiMediaBridge.mediaAlbum();
        String appName = com.carup.car.media.QisiMediaBridge.mediaAppName();
        int status = com.carup.car.media.QisiMediaBridge.mediaStatus();
        v.put(4354L, appName == null || appName.isEmpty() ? "CarPlay" : appName);
        v.put(4355L, title == null ? "" : title);
        v.put(4356L, artist == null ? "" : artist);
        v.put(4357L, album == null ? "" : album);
        v.put(4359L, Long.valueOf(status == 1 ? 1L : 0L));
        return v;
    }

    /** 0x5001 更新时实时推给手机（lane 未连接时 sendAsync 返回 false，幂等安全）。 */
    public static boolean pushNowPlaying() {
        try {
            Map<Object, Object> inner = dict("command", "updateNotify",
                    "values", nowPlayingValues());
            Map<Object, Object> outer = new LinkedHashMap<Object, Object>();
            outer.put("pluginID", PLUGIN_ID);
            outer.put("pluginData", OpackCodec.encode(inner));
            boolean ok = VehicleLaneBridge.sendAsync(OpackCodec.encode(outer));
            Log.i(TAG, "-> updateNotify nowPlaying ok=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "pushNowPlaying failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static List<Object> fmStationsFromQisi(List<com.carup.car.cluster.QisiRadioBridge.Station> stations) {
        List<Object> list = new ArrayList<>();
        for (com.carup.car.cluster.QisiRadioBridge.Station st : stations) {
            String type = st.band == com.carup.car.cluster.QisiRadioBridge.BAND_FM ? "fm" : "am";
            Map<Object, Object> d = new LinkedHashMap<>();
            d.put("identifier", st.identifier());
            d.put("mediaItemName", st.displayName());
            d.put("mediaItemShortName", type.toUpperCase(java.util.Locale.US));
            d.put("mediaItemType", type);
            d.put("mediaItemCategory", Long.valueOf(0));
            d.put("frequency", Long.valueOf(st.khz));
            list.add(d);
        }
        return list;
    }

    /** FM 电台列表（radio_item 结构，media.rs radioItem 同构；Qisi 就绪时优先真实列表）。 */
    static List<Object> fmStations() {
        try {
            com.carup.car.cluster.QisiRadioBridge.Snapshot qisi =
                    com.carup.car.cluster.QisiRadioBridge.get().snapshot();
            if (qisi.available && !qisi.stations.isEmpty()) {
                return fmStationsFromQisi(qisi.stations);
            }
        } catch (Throwable ignored) {
        }
        return java.util.Collections.emptyList();
    }

    /**
     * 修复通知历史 10 槽 IID +1 错位 Bug (base=3586+8n)。
     * 正确字段映射：+0 historyLabel / +1 historyDescription / +2 historyTimestamp(秒) /
     * +3 historySymbol(SF Symbol 字符串) / +4 historySeverity / +5 historyDismissible / +6 historyHidden。
     */
    private Map<Object, Object> historyAlive() {
        Map<Object, Object> v = new LinkedHashMap<Object, Object>();
        long now = System.currentTimeMillis() / 1000L;
        String[][] entries = {
                {"机油保养提醒", "距下次保养还有 1200 公里", "wrench.and.screwdriver.fill"},
                {"胎压监测", "四轮胎压 2.4 bar，状态正常", "gauge.with.dots.needle.67percent"},
                {"车辆状态正常", "系统自检完成，可以出发", "checkmark.circle.fill"},
        };
        for (int n = 0; n < 10; n++) {
            long base = 3586L + 8L * n;
            if (n < entries.length) {
                v.put(base, entries[n][0]);
                v.put(base + 1L, entries[n][1]);
                v.put(base + 2L, Long.valueOf(now - 3600L * (n + 1)));
                v.put(base + 3L, entries[n][2]);
                v.put(base + 4L, Long.valueOf(0L));
                v.put(base + 5L, Boolean.TRUE);
                v.put(base + 6L, Boolean.FALSE);
            } else {
                v.put(base, "");
                v.put(base + 1L, "");
                v.put(base + 2L, Long.valueOf(0L));
                v.put(base + 3L, "");
                v.put(base + 4L, Long.valueOf(0L));
                v.put(base + 5L, Boolean.FALSE);
                v.put(base + 6L, Boolean.TRUE);   // 空槽隐藏
            }
        }
        return v;
    }

    /** radio_item 结构（media.rs radioItem 同构）。 */
    private static Map<Object, Object> radioItem(String id, String name, String shortName, long freqKhz) {
        Map<Object, Object> d = new LinkedHashMap<Object, Object>();
        d.put("identifier", id);
        d.put("mediaItemName", name);
        d.put("mediaItemShortName", shortName);
        d.put("mediaItemType", "fm");
        d.put("mediaItemCategory", Long.valueOf(0));
        d.put("frequency", Long.valueOf(freqKhz));
        return d;
    }

    private static boolean hasAny(List<Object> iids, long... targets) {
        for (Object o : iids) {
            Long iid = OpackCodec.asLong(o);
            if (iid == null) {
                continue;
            }
            for (long t : targets) {
                if (iid == t) {
                    return true;
                }
            }
        }
        return false;
    }

    VehicleStateResponder() {
        // 初始值表：VsData.VALUES 解码为 iid→value
        Object initial = OpackCodec.decode(VsData.bytes(VsData.VALUES));
        if (initial instanceof Map) {
            for (Object e : ((Map<?, ?>) initial).entrySet()) {
                Map.Entry<?, ?> en = (Map.Entry<?, ?>) e;
                Long iid = OpackCodec.asLong(en.getKey());
                if (iid != null) {
                    values.put(iid, en.getValue());
                }
            }
        }
        for (int iid : VsData.WRITABLE) {
            writable.add((long) iid);
        }
        // 完整 LIVI 配件树（含手机订阅的空调 514-567、油量/里程 1536/1792、胎压 2048+ 等）
        // ultra-lite 实测形态 variant="DBX"；v492 修复 withVariant 二次编码 Bug，
        // 链式追加发动机 2560、红旗官方设置项 1280 与通知/遥测初值，仅最终 encode 一次。
        byte[] acc = VsData.bytes(VsData.ACCESSORIES);
        Object decoded = OpackCodec.decode(acc);
        Object varied = withVariant(decoded, "DBX", values);
        if (varied != null) {
            Log.i(TAG, "variant DBX applied");
        } else {
            Log.w(TAG, "variant DBX not applied (no interiorStyle service)");
        }
        Object curList = varied != null ? varied : decoded;
        Object withEng = withEngine(curList, values);
        if (withEng != null) {
            curList = withEng;
            Log.i(TAG, "engine 2560 added");
        }
        applyOfficialSettingsAndLabels(curList, values);
        putAllLong(values, vehicleTelemetryValues());
        putAllLong(values, historyAlive());
        acc = OpackCodec.encode(curList);
        accessories = new OpackCodec.Raw(acc);
        Log.i(TAG, "responder ready: values=" + values.size()
                + " writable=" + writable.size() + " accessories=" + accessories.b.length + "B");
    }

    /**
     * 处理一条已解密的 APTransport body（外层 OPACK），返回 0..N 条应答的
     * 完整外层 OPACK 字节（调用方逐条 pack+seal 发回）。
     */
    @Override
    public List<byte[]> handle(byte[] body) {
        List<byte[]> answers = new ArrayList<byte[]>();
        Object outerObj;
        try {
            outerObj = OpackCodec.decode(body);
        } catch (RuntimeException e) {
            Log.w(TAG, "outer OPACK decode failed: " + e.getMessage());
            return answers;
        }
        if (!(outerObj instanceof Map)) {
            return answers;
        }
        Map<?, ?> outer = (Map<?, ?>) outerObj;
        Long plugin = OpackCodec.asLong(outer.get("pluginID"));
        Object pluginData = outer.get("pluginData");
        if (plugin == null || plugin != PLUGIN_ID || !(pluginData instanceof byte[])) {
            Log.w(TAG, "drop: pluginID=" + plugin + " hasData=" + (pluginData instanceof byte[]));
            return answers;
        }
        Object innerObj;
        try {
            innerObj = OpackCodec.decode((byte[]) pluginData);
        } catch (RuntimeException e) {
            Log.w(TAG, "inner OPACK decode failed: " + e.getMessage());
            return answers;
        }
        if (!(innerObj instanceof Map)) {
            return answers;
        }
        Map<?, ?> inner = (Map<?, ?>) innerObj;
        Object command = inner.get("command");
        Object txn = inner.get("transactionID");
        Object given = inner.get("values");

        if ("configRequest".equals(command)) {
            Map<Object, Object> v = new LinkedHashMap<Object, Object>();
            v.put("accessories", accessories);
            answers.add(wrap(dict("command", "configResponse",
                    "transactionID", txn, "values", v)));
            Log.i(TAG, "-> configResponse (accessories " + accessories.b.length + "B)");
        } else if ("registerRequest".equals(command)) {
            List<Object> targetIids = "*".equals(given)
                    ? new ArrayList<Object>(values.keySet())
                    : asList(given);
            answers.add(wrap(follow(targetIids, txn)));
            // 订阅空调组后立即 updateNotify 推"空调开启"状态——
            // 手机拿到 hvacOn=false 的初始值时 CarPlay 不渲染 dock 温度控件
            // （ultra-lite M4 同理：连接后每秒推真实空调状态）。
            if (!notified && hasAny(targetIids, 520L, 534L)) {
                notified = true;
                answers.add(wrap(updateNotify(climateAlive())));
            }
            // 手机对 large 字段是**单独订阅**的（实测 seq=6 只订 4118、
            // seq=7 只订 4103/4104、seq=8 只订 4358）——radioAlive 若只在基础字段
            // 订阅时推一次，mediaItems(电台列表)的数据到不了手机=广播 App 空白。
            // 每种订阅各自推对应数据。
            if (hasAny(targetIids, 4113L, 4117L, 4116L)) {
                answers.add(wrap(updateNotify(radioAlive())));
                Log.i(TAG, "radio base fields subscribed -> radioAlive pushed");
            }
            if (hasAny(targetIids, 4118L)) {
                Map<Object, Object> fm = new LinkedHashMap<Object, Object>();
                fm.put(4118L, fmStations());
                answers.add(wrap(updateNotify(fm)));
                Log.i(TAG, "-> updateNotify FM mediaItems (3 stations)");
            }
            if (hasAny(targetIids, 4103L, 4104L)) {
                Map<Object, Object> dab = new LinkedHashMap<Object, Object>();
                dab.put(4103L, new ArrayList<Object>());
                dab.put(4104L, new ArrayList<Object>());
                answers.add(wrap(updateNotify(dab)));
                Log.i(TAG, "-> updateNotify DAB items/images (empty)");
            }
            if (hasAny(targetIids, 4358L)) {
                Map<Object, Object> aw = new LinkedHashMap<Object, Object>();
                aw.put(4358L, new byte[0]);
                answers.add(wrap(updateNotify(aw)));
                Log.i(TAG, "-> updateNotify artwork (empty)");
            }
            // 2026-11-29: nowPlaying 基础字段订阅（参照实现 media.rs 4353 服务）
            if (hasAny(targetIids, 4354L, 4355L, 4356L, 4357L, 4359L)) {
                answers.add(wrap(updateNotify(nowPlayingValues())));
                Log.i(TAG, "nowPlaying subscribed -> title/artist/album/state pushed");
            }
            // 通知历史内容推送 (base=3586+8n)
            if (hasAny(targetIids, 3586L, 3587L, 3592L, 3594L)) {
                answers.add(wrap(updateNotify(historyAlive())));
                Log.i(TAG, "-> updateNotify historyAlive (3 entries + 7 hidden)");
            }
            if (hasAny(targetIids, 1538L, 1541L, 1794L, 1798L, 2050L, 2055L, 2060L, 2065L, 2562L)) {
                answers.add(wrap(updateNotify(vehicleTelemetryValues())));
            }
        } else if ("unregisterRequest".equals(command)) {
            List<Object> targetIids = "*".equals(given)
                    ? new ArrayList<Object>(followed)
                    : asList(given);
            answers.add(wrap(unfollow(targetIids, txn)));
        } else if ("readRequest".equals(command)) {
            answers.add(wrap(read(asList(given), txn)));
        } else if ("writeRequest".equals(command)) {
            answers.add(wrap(write(asMap(given), txn)));
        } else if ("controlRequest".equals(command)) {
            List<byte[]> extra = new ArrayList<byte[]>();
            answers.add(wrap(control(asMap(given), txn, extra)));
            answers.addAll(extra);
        } else {
            Log.w(TAG, "unhandled command=" + command);
        }
        return answers;
    }

    private Map<Object, Object> follow(List<Object> iids, Object txn) {
        Map<Object, Object> held = new LinkedHashMap<Object, Object>();
        Map<Object, Object> missing = new LinkedHashMap<Object, Object>();
        for (Object o : iids) {
            Long iid = OpackCodec.asLong(o);
            if (iid == null) {
                continue;
            }
            followed.add(iid);
            if (values.containsKey(iid)) {
                held.put(iid, values.get(iid));
            } else {
                missing.put(iid, NO_VALUE);
            }
        }
        Log.i(TAG, "-> registerResponse iids=" + iids.size()
                + " held=" + held.size() + " missing=" + missing.size());
        Map<Object, Object> answer = dict("command", "registerResponse",
                "transactionID", txn, "values", held);
        if (!missing.isEmpty()) {
            answer.put("errors", missing);
        }
        return answer;
    }

    private Map<Object, Object> unfollow(List<Object> iids, Object txn) {
        for (Object o : iids) {
            Long iid = OpackCodec.asLong(o);
            if (iid != null) {
                followed.remove(iid);
            }
        }
        Log.i(TAG, "-> unregisterResponse iids=" + iids.size() + " remaining=" + followed.size());
        return dict("command", "unregisterResponse", "transactionID", txn);
    }

    private Map<Object, Object> read(List<Object> iids, Object txn) {
        Map<Object, Object> held = new LinkedHashMap<Object, Object>();
        Map<Object, Object> missing = new LinkedHashMap<Object, Object>();
        for (Object o : iids) {
            Long iid = OpackCodec.asLong(o);
            if (iid == null) {
                continue;
            }
            if (values.containsKey(iid)) {
                held.put(iid, values.get(iid));
            } else {
                missing.put(iid, NO_VALUE);
            }
        }
        Log.i(TAG, "-> readResponse iids=" + iids.size() + " missing=" + missing.size());
        Map<Object, Object> answer = dict("command", "readResponse",
                "transactionID", txn, "values", held);
        if (!missing.isEmpty()) {
            answer.put("errors", missing);
        }
        return answer;
    }

    private Map<Object, Object> write(Map<Object, Object> written, Object txn) {
        // LIVI 约定：errors map 里成功码也是 WRITTEN(0)，不可写放 NO_VALUE。
        // 参照实现 l13（字节码 195-1486）：第一遍整表校验，任一非法即整批中止（一个都不写）；
        // 第二遍才统一落值/控车。
        Map<Object, Object> results = new LinkedHashMap<Object, Object>();
        java.util.List<Long> order = new java.util.ArrayList<>();
        java.util.Map<Long, Object> accepted = new LinkedHashMap<>();
        for (Map.Entry<Object, Object> e : written.entrySet()) {
            Long iid = OpackCodec.asLong(e.getKey());
            if (iid == null) {
                continue;
            }
            if (!writable.contains(iid)) {
                results.clear();
                results.put(iid, NO_VALUE);
                Log.w(TAG, "write iid " + iid + " not writable (batch aborted)");
                return dict("command", "writeResponse", "transactionID", txn, "errors", results);
            }
            Object value = e.getValue();
            if (!validClimateValue(iid.longValue(), value)) {
                results.clear();
                results.put(iid, NO_VALUE);
                Log.w(TAG, "write iid " + iid + " rejected by climate validation (batch aborted)");
                return dict("command", "writeResponse", "transactionID", txn, "errors", results);
            }
            results.put(iid, WRITTEN);
            order.add(iid);
            accepted.put(iid, value);
        }
        android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
        boolean qisiBound = com.carup.car.cluster.QisiClimateBridge.isAvailable();
        boolean hqBound = !qisiBound && com.carup.car.cluster.HqClimateBridge.isAvailable();
        boolean carBound = qisiBound || hqBound;
        // 原车空调服务不可用时才更新本地软件态；不写 Android Car HAL。
        boolean localMode = !carBound;
        for (Long iidObj : order) {
            long iid = iidObj.longValue();
            Object value = accepted.get(iidObj);
            Log.i(TAG, "write iid " + iid + " = " + value);
            boolean applied = applyToCar(iid, value);
            if (carBound) {
                if (!applied) {
                    // 首个事务失败即中止，后续项不再下发；失败不写 prefs
                    Log.w(TAG, "write iid " + iid + " rejected by car; abort remaining");
                    break;
                }
                values.put(iidObj, value);
            } else {
                values.put(iidObj, value);
                if (!applied && localMode) {
                    persistClimate(iid, value);
                }
            }
        }
        return dict("command", "writeResponse", "transactionID", txn, "errors", results);
    }

    private Map<Object, Object> control(Map<Object, Object> commands, Object txn, List<byte[]> extraNotify) {
        Map<Object, Object> results = new LinkedHashMap<Object, Object>();
        Map<Object, Object> changed = new LinkedHashMap<Object, Object>();
        for (Map.Entry<Object, Object> e : commands.entrySet()) {
            Long iid = OpackCodec.asLong(e.getKey());
            if (iid == null) {
                results.put(e.getKey(), NO_SUCH_COMMAND);
                continue;
            }
            long c = iid.longValue();
            Map<Object, Object> params = asMap(e.getValue());
            if (c == 4360L) {
                // 参照实现 ze.case0 radio "play"：gf.g 失败 → 拒绝（不发假频率、不回 WRITTEN）
                com.carup.car.cluster.QisiRadioBridge.Snapshot qisi = com.carup.car.cluster.QisiRadioBridge.get().snapshot();
                boolean ok = false;
                if (qisi.available && qisi.current != null) {
                    ok = com.carup.car.cluster.QisiRadioBridge.get().play(qisi.current.band, qisi.current.khz);
                }
                if (ok) {
                    changed.put(4359L, Long.valueOf(1L));
                    results.put(e.getKey(), WRITTEN);
                } else {
                    com.carup.car.ultra.UltraEapBridge.pushRadioNotice(
                            "radio.action_failed", "radio.action_failed.support");
                    results.put(e.getKey(), NO_SUCH_COMMAND);
                }
            } else if (c == 4361L) {
                boolean ok = com.carup.car.cluster.QisiRadioBridge.get().pause();
                if (ok) {
                    changed.put(4359L, Long.valueOf(0L));
                    results.put(e.getKey(), WRITTEN);
                } else {
                    com.carup.car.ultra.UltraEapBridge.pushRadioNotice(
                            "radio.action_failed", "radio.action_failed.support");
                    results.put(e.getKey(), NO_SUCH_COMMAND);
                }
            } else if (c == 4362L || c == 4363L) {
                // 参照实现语义：失败/不可用 → 拒绝；不再用 FM_FREQS 假列表推进
                boolean next = (c == 4362L);
                boolean ok = com.carup.car.cluster.QisiRadioBridge.get().step(next);
                com.carup.car.cluster.QisiRadioBridge.Snapshot qisi = com.carup.car.cluster.QisiRadioBridge.get().snapshot();
                if (ok && qisi.available && qisi.current != null) {
                    changed.put(4117L, Long.valueOf(qisi.current.khz));
                    changed.put(4116L, qisi.current.identifier());
                    changed.put(4354L, "FM");
                    changed.put(4359L, Long.valueOf(1L));
                    results.put(e.getKey(), WRITTEN);
                } else {
                    com.carup.car.ultra.UltraEapBridge.pushRadioNotice(
                            "radio.action_failed", "radio.action_failed.support");
                    results.put(e.getKey(), NO_SUCH_COMMAND);
                }
            } else if (c == 4364L) {
                String ident = findStringParam(params, "identifier");
                if (ident != null &&
                        com.carup.car.cluster.QisiRadioBridge.get().tuneByIdentifier(ident)) {
                    com.carup.car.cluster.QisiRadioBridge.Snapshot qisi =
                            com.carup.car.cluster.QisiRadioBridge.get().snapshot();
                    if (qisi.current != null) {
                        changed.put(4117L, Long.valueOf(qisi.current.khz));
                        changed.put(4116L, qisi.current.identifier());
                    } else {
                        changed.put(4116L, ident);
                    }
                    changed.put(4354L, "FM");
                    changed.put(4359L, Long.valueOf(1L));
                    results.put(e.getKey(), WRITTEN);
                } else {
                    com.carup.car.ultra.UltraEapBridge.pushRadioNotice(
                            "radio.action_failed", "radio.action_failed.support");
                    results.put(e.getKey(), NO_SUCH_COMMAND);
                }
            } else if (c == 4365L) {
                // Reference implementation controlRequest semantics (same as 4360-4364): a failed tune must be rejected with
                // radio.action_failed notice + NO_SUCH_COMMAND, never reported as WRITTEN/playing.
                Long freq = findNumberParam(params, "frequency");
                boolean ok = freq != null
                        && com.carup.car.cluster.QisiRadioBridge.get().tune(
                                com.carup.car.cluster.QisiRadioBridge.BAND_FM, freq.intValue());
                com.carup.car.cluster.QisiRadioBridge.Snapshot qisi =
                        com.carup.car.cluster.QisiRadioBridge.get().snapshot();
                if (ok) {
                    changed.put(4117L, qisi.current != null ? Long.valueOf(qisi.current.khz) : freq);
                    changed.put(4116L, qisi.current != null ? qisi.current.identifier() : "");
                    changed.put(4354L, "FM");
                    changed.put(4359L, Long.valueOf(1L));
                    results.put(e.getKey(), WRITTEN);
                } else {
                    com.carup.car.ultra.UltraEapBridge.pushRadioNotice(
                            "radio.action_failed", "radio.action_failed.support");
                    results.put(e.getKey(), NO_SUCH_COMMAND);
                }
            } else if (c == 4366L) {
                String src = findStringParam(params, "identifier");
                if (src != null) {
                    changed.put(4354L, src);
                }
                results.put(e.getKey(), WRITTEN);
            } else {
                results.put(e.getKey(), NO_SUCH_COMMAND);
            }
        }
        if (!changed.isEmpty()) {
            extraNotify.add(wrap(updateNotify(changed)));
            Log.i(TAG, "controlRequest -> updated " + changed.keySet());
        }
        Map<Object, Object> answer = dict("command", "controlResponse",
                "transactionID", txn, "values", changed);
        if (!results.isEmpty()) {
            answer.put("errors", results);
        }
        return answer;
    }

    private static String findStringParam(Map<Object, Object> params, String key) {
        Object v = params.get(key);
        if (v instanceof String) {
            return (String) v;
        }
        for (Object val : params.values()) {
            if (val instanceof String) {
                return (String) val;
            }
        }
        return null;
    }

    private static Long findNumberParam(Map<Object, Object> params, String key) {
        Long n = OpackCodec.asLong(params.get(key));
        if (n != null) {
            return n;
        }
        for (Object val : params.values()) {
            Long candidate = OpackCodec.asLong(val);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private byte[] wrap(Map<Object, Object> inner) {
        Map<Object, Object> outer = new LinkedHashMap<Object, Object>();
        outer.put("pluginID", PLUGIN_ID);
        outer.put("pluginData", OpackCodec.encode(inner));
        return OpackCodec.encode(outer);
    }

    /**
     * 动态插入汽油发动机 accessory(iid 2560,ultra-lite engines.rs
     * combustion_engine 同构): rotationalSpeed(2562,Uint32,RPM)/max(2563)/
     * redline(2564)。初值同步进 values。找到即重编码返回,否则 null。
     */
    @SuppressWarnings("unchecked")
    private static Object withEngine(Object accessoriesObj, TreeMap<Long, Object> values) {
        try {
            if (!(accessoriesObj instanceof List)) {
                return null;
            }
            List<Object> list = (List<Object>) accessoriesObj;
            for (Object a : list) {
                if (!(a instanceof Map)) {
                    continue;
                }
                Long existIid = OpackCodec.asLong(((Map<Object, Object>) a).get("iid"));
                if (existIid != null && existIid == 2560L) {
                    return accessoriesObj; // 已存在
                }
            }
            Map<Object, Object> chars1 = new LinkedHashMap<Object, Object>();
            chars1.put("iid", Long.valueOf(2562L));
            chars1.put("type", Long.valueOf(0x30000024L));
            chars1.put("format", Long.valueOf(4L));
            chars1.put("mutable", Boolean.TRUE);
            chars1.put("writable", Boolean.FALSE);
            chars1.put("oemWritable", Boolean.TRUE);
            chars1.put("priority", Long.valueOf(1L));
            chars1.put("minimumValue", Long.valueOf(0L));
            chars1.put("maximumValue", Long.valueOf(8000L));
            chars1.put("stepValue", Long.valueOf(1L));
            chars1.put("units", Long.valueOf(72L));
            chars1.put("initialValue", Long.valueOf(0L));
            Map<Object, Object> chars2 = new LinkedHashMap<Object, Object>();
            chars2.put("iid", Long.valueOf(2563L));
            chars2.put("type", Long.valueOf(0x3000004EL));
            chars2.put("format", Long.valueOf(4L));
            chars2.put("mutable", Boolean.FALSE);
            chars2.put("writable", Boolean.FALSE);
            chars2.put("oemWritable", Boolean.TRUE);
            chars2.put("priority", Long.valueOf(1L));
            chars2.put("minimumValue", Long.valueOf(0L));
            chars2.put("maximumValue", Long.valueOf(8000L));
            chars2.put("stepValue", Long.valueOf(1L));
            chars2.put("initialValue", Long.valueOf(6500L));
            Map<Object, Object> chars3 = new LinkedHashMap<Object, Object>();
            chars3.put("iid", Long.valueOf(2564L));
            chars3.put("type", Long.valueOf(0x3000004FL));
            chars3.put("format", Long.valueOf(4L));
            chars3.put("mutable", Boolean.FALSE);
            chars3.put("writable", Boolean.FALSE);
            chars3.put("oemWritable", Boolean.TRUE);
            chars3.put("priority", Long.valueOf(1L));
            chars3.put("minimumValue", Long.valueOf(0L));
            chars3.put("maximumValue", Long.valueOf(8000L));
            chars3.put("stepValue", Long.valueOf(1L));
            chars3.put("initialValue", Long.valueOf(5500L));
            Map<Object, Object> service = new LinkedHashMap<Object, Object>();
            service.put("iid", Long.valueOf(2561L));
            service.put("type", Long.valueOf(0x1A00000FL));
            service.put("characteristics", new ArrayList<Object>(
                    java.util.Arrays.asList(chars1, chars2, chars3)));
            Map<Object, Object> engine = new LinkedHashMap<Object, Object>();
            engine.put("iid", Long.valueOf(2560L));
            engine.put("type", Long.valueOf(0x09000005L));
            engine.put("version", "1.0");
            engine.put("services", new ArrayList<Object>(java.util.Arrays.asList(service)));
            list.add(engine);
            values.put(2562L, Long.valueOf(0L));
            values.put(2563L, Long.valueOf(6500L));
            values.put(2564L, Long.valueOf(5500L));
            return list;
        } catch (Throwable t) {
            Log.w(TAG, "withEngine failed: " + t + " at " 
                    + (t.getStackTrace().length > 0 ? t.getStackTrace()[0] : "?"));
            return null;
        }
    }

    /**
     * ultra-lite VehicleState.withVariant 移植：找到含 interiorStyle(iid 770)
     * 特征的服务，把它的 characteristics 替换为 exteriorStyle(771)/
     * interiorStyle(770)/vehicleLayout(772) 三特征（type 0x48000003/04/05，
     * 只读，initialValue=模型名），并写入 values。返回重编码后的配件树，
     * 找不到该服务返回 null。
     */
    @SuppressWarnings("unchecked")
    private static Object withVariant(Object accessoriesObj, String model, TreeMap<Long, Object> values) {
        try {
            if (!(accessoriesObj instanceof List)) {
                return null;
            }
            List<Object> list = (List<Object>) accessoriesObj;
            for (Object a : list) {
                Object services = a instanceof Map ? ((Map<Object, Object>) a).get("services") : null;
                if (!(services instanceof List)) {
                    continue;
                }
                for (Object s : (List<Object>) services) {
                    if (!(s instanceof Map) || !(((Map<Object, Object>) s).get("characteristics") instanceof List)) {
                        continue;
                    }
                    List<Object> chars = (List<Object>) ((Map<Object, Object>) s).get("characteristics");
                    Map<Object, Object> style = null;
                    for (Object c : chars) {
                        if (c instanceof Map && Long.valueOf(770L).equals(
                                OpackCodec.asLong(((Map<Object, Object>) c).get("iid")))) {
                            style = (Map<Object, Object>) c;
                        }
                    }
                    if (style == null) {
                        continue;
                    }
                    List<Object> three = new ArrayList<Object>();
                    long[][] kinds = {
                            {771L, 0x48000003L}, {770L, 0x48000004L}, {772L, 0x48000005L}
                    };
                    for (long[] k : kinds) {
                        Map<Object, Object> c = new LinkedHashMap<Object, Object>(style);
                        c.put("iid", Long.valueOf(k[0]));
                        c.put("type", Long.valueOf(k[1]));
                        c.put("mutable", Boolean.FALSE);
                        c.put("initialValue", model);
                        three.add(c);
                        values.put(k[0], model);
                    }
                    ((Map<Object, Object>) s).put("characteristics", three);
                    return list;
                }
            }
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "withVariant failed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 同步把 accessories 树里的 1280 替换为 12 项红旗官方车辆/系统设置与 2 个分组，
     * 并去掉 256/2304 内的 LIVI/Musik 占位字串，与 vspi.bplist 100% 对齐。
     */
    @SuppressWarnings("unchecked")
    private static void applyOfficialSettingsAndLabels(
            Object accessoriesObj, TreeMap<Long, Object> values) {
        try {
            if (!(accessoriesObj instanceof List)) {
                return;
            }
            List<Object> list = (List<Object>) accessoriesObj;
            for (Object a : list) {
                if (!(a instanceof Map)) {
                    continue;
                }
                Map<Object, Object> acc = (Map<Object, Object>) a;
                Long accIid = OpackCodec.asLong(acc.get("iid"));
                if (accIid == null) {
                    continue;
                }
                if (accIid == 256L) {
                    updateInitialStrings(acc, values, new long[]{263L, 274L, 275L},
                            new String[]{"红旗", "红旗", "红旗"});
                } else if (accIid == 2304L) {
                    updateInitialStrings(acc, values, new long[]{2308L, 2319L},
                            new String[]{"主音量", "媒体"});
                } else if (accIid == 1280L) {
                    List<Object> oldSvcs = asList(acc.get("services"));
                    if (oldSvcs.size() >= 3 && oldSvcs.get(0) instanceof Map
                            && oldSvcs.get(2) instanceof Map) {
                        Map<Object, Object> tplItem = (Map<Object, Object>) oldSvcs.get(0);
                        Map<Object, Object> tplSec = (Map<Object, Object>) oldSvcs.get(2);
                        List<Object> nextSvcs = new ArrayList<Object>();
                        // 参照实现设置树的最高 / 红线转速读数取自 LiviVehicleSettings
                        // （CarPlayHostActivity.java:1936-1937 → nx1.d/e），不再写死 6500 / 5500
                        com.carup.car.ultra.LiviVehicleSettings liviRpm = com.carup.car.ultra.VehicleDataHub.livi();
                        String maxRpmText = com.carup.car.ultra.UltraRpmRange.settingText(liviRpm.rpmMax);
                        String redlineText = com.carup.car.ultra.UltraRpmRange.settingText(liviRpm.redlineRpm);
                        // 最高车速读数同样取 LiviVehicleSettings（参照实现 CarPlayHostActivity.java:1934 → nx1.b），
                        // 不再写死 240 km/h
                        String maxSpeedText = com.carup.car.ultra.MerchantDashConf.maxSpeedSettingText(liviRpm.maxSpeedKph);
                        // 动力类型、车速单位、温度单位、空调控制四行同样读 Livi 设置
                        // （参照实现 CarPlayHostActivity.java:1933-1951：ga4.a(nx1.a)、nx1.f、nx1.g、nx1.i），不再写死
                        String powerTypeText = com.carup.car.ultra.LiviSettingText.powerType(liviRpm.carType);
                        String speedUnitText = com.carup.car.ultra.LiviSettingText.speedUnit(liviRpm.speedUnit);
                        String tempUnitText = com.carup.car.ultra.LiviSettingText.temperatureUnit(liviRpm.temperatureUnit);
                        String climateText = com.carup.car.ultra.LiviSettingText.climateControl(liviRpm.climateControls);
                        Object[][] items = {
                                {1281L, "PowerType",      "动力类型",   powerTypeText, "engine.combustion",                0L, "Vehicle"},
                                {1289L, "VehicleModel",   "车型",       "红旗 HS5",    "car.fill",                         1L, "Vehicle"},
                                {1301L, "MaxSpeed",       "最高车速",   maxSpeedText,  "speedometer",                      2L, "Vehicle"},
                                {1309L, "MaxRpm",         "最高转速",   maxRpmText,    "gauge.with.dots.needle.67percent", 3L, "Vehicle"},
                                {1317L, "RedlineRpm",     "红线转速",   redlineText,   "gauge.high",                       4L, "Vehicle"},
                                {1325L, "SpeedUnit",      "车速单位",   speedUnitText, "ruler",                            5L, "Vehicle"},
                                {1333L, "TempUnit",       "温度单位",   tempUnitText,  "thermometer.medium",               6L, "Vehicle"},
                                {1341L, "ClimateControl", "空调控制",   climateText,   "fanblades.fill",                   7L, "Vehicle"},
                                {1349L, "ClusterTheme",   "仪表主题",   "红旗 Ultra",  "paintpalette.fill",                8L, "Vehicle"},
                                {1357L, "DockPosition",   "停靠栏位置", "底部",        "dock.rectangle",                   9L, "Vehicle"},
                                {1365L, "SystemVersion",  "版本",       "CarUp 2.9.3", "info.circle",                      0L, "System"},
                                {1373L, "SystemBuild",    "系统固件",   "HS5 Ultra",   "hammer",                           1L, "System"},
                        };
                        for (Object[] it : items) {
                            nextSvcs.add(buildSettingService(tplItem,
                                    (Long) it[0], (String) it[1], (String) it[2], (String) it[3],
                                    (String) it[4], (Long) it[5], (String) it[6], values));
                        }
                        nextSvcs.add(buildSectionService(tplSec, 1297L, "Vehicle", 0L, "红旗 HS5 车辆设置", values));
                        nextSvcs.add(buildSectionService(tplSec, 1381L, "System", 1L, "系统信息", values));
                        acc.put("services", nextSvcs);
                        Log.i(TAG, "official settings applied: 12 items + 2 sections");
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyOfficialSettingsAndLabels failed: " + t.getClass().getSimpleName());
        }
    }

    @SuppressWarnings("unchecked")
    private static void updateInitialStrings(
            Map<Object, Object> acc, TreeMap<Long, Object> values, long[] targetIids, String[] labels) {
        for (Object sObj : asList(acc.get("services"))) {
            if (!(sObj instanceof Map)) {
                continue;
            }
            for (Object cObj : asList(((Map<Object, Object>) sObj).get("characteristics"))) {
                if (!(cObj instanceof Map)) {
                    continue;
                }
                Map<Object, Object> ch = (Map<Object, Object>) cObj;
                Long cid = OpackCodec.asLong(ch.get("iid"));
                if (cid == null) {
                    continue;
                }
                for (int i = 0; i < targetIids.length; i++) {
                    if (cid.longValue() == targetIids[i]) {
                        ch.put("initialValue", labels[i]);
                        values.put(cid, labels[i]);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> buildSettingService(
            Map<Object, Object> tpl, long svcIid, String ident, String label, String val,
            String symbol, long order, String section, TreeMap<Long, Object> values) {
        Map<Object, Object> s = new LinkedHashMap<Object, Object>(tpl);
        s.put("iid", Long.valueOf(svcIid));
        List<Object> srcChars = asList(tpl.get("characteristics"));
        Object[] inits = {ident, label, val, Long.valueOf(0L), symbol, Long.valueOf(order), section};
        List<Object> newChars = new ArrayList<Object>(srcChars.size());
        for (int i = 0; i < srcChars.size() && i < inits.length; i++) {
            Map<Object, Object> c = new LinkedHashMap<Object, Object>((Map<Object, Object>) srcChars.get(i));
            long cid = svcIid + 1L + i;
            c.put("iid", Long.valueOf(cid));
            c.put("initialValue", inits[i]);
            newChars.add(c);
            values.put(Long.valueOf(cid), inits[i]);
        }
        s.put("characteristics", newChars);
        return s;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> buildSectionService(
            Map<Object, Object> tpl, long svcIid, String ident, long order, String name,
            TreeMap<Long, Object> values) {
        Map<Object, Object> s = new LinkedHashMap<Object, Object>(tpl);
        s.put("iid", Long.valueOf(svcIid));
        List<Object> srcChars = asList(tpl.get("characteristics"));
        Object[] inits = {ident, Long.valueOf(order), name};
        List<Object> newChars = new ArrayList<Object>(srcChars.size());
        for (int i = 0; i < srcChars.size() && i < inits.length; i++) {
            Map<Object, Object> c = new LinkedHashMap<Object, Object>((Map<Object, Object>) srcChars.get(i));
            long cid = svcIid + 1L + i;
            c.put("iid", Long.valueOf(cid));
            c.put("initialValue", inits[i]);
            newChars.add(c);
            values.put(Long.valueOf(cid), inits[i]);
        }
        s.put("characteristics", newChars);
        return s;
    }

    /** Qisi / HQ 原车空调服务可用时写车；不可用时由 write() 保存软件态。 */
    private boolean applyToCar(long iid, Object value) {
        try {
            android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
            if (ctx == null) {
                return false;
            }
            boolean qisiBound = com.carup.car.cluster.QisiClimateBridge.isAvailable();
            boolean hqBound = !qisiBound && com.carup.car.cluster.HqClimateBridge.isAvailable();
            boolean ok;
            if (hqBound) {
                if (iid == 514L && value instanceof Boolean) {
                    ok = com.carup.car.cluster.HqClimateBridge.setOn(ctx, (Boolean) value);
                } else if (iid == 538L && value instanceof Boolean) {
                    ok = com.carup.car.cluster.HqClimateBridge.setZonesSynced(ctx, (Boolean) value);
                } else if (iid == 515L && value instanceof Boolean) {
                    ok = com.carup.car.cluster.HqClimateBridge.setAcOn(ctx, (Boolean) value);
                } else if (iid == 530L && value instanceof Boolean) {
                    ok = com.carup.car.cluster.HqClimateBridge.setAutoOn(ctx, (Boolean) value);
                } else if (iid == 528L && value instanceof Boolean) {
                    ok = com.carup.car.cluster.HqClimateBridge.setRecirculation(ctx, (Boolean) value);
                } else if (iid == 541L && value instanceof Number) {
                    ok = com.carup.car.cluster.HqClimateBridge.setFrontHeat(ctx, ((Number) value).longValue() > 0);
                } else if (iid == 545L && value instanceof Number) {
                    ok = com.carup.car.cluster.HqClimateBridge.setRearHeat(ctx, ((Number) value).longValue() > 0);
                } else if (iid == 520L && value instanceof Number) {
                    ok = com.carup.car.cluster.HqClimateBridge.setTemperature(ctx, 0, ((Number) value).floatValue());
                } else if (iid == 534L && value instanceof Number) {
                    ok = com.carup.car.cluster.HqClimateBridge.setTemperature(ctx, 1, ((Number) value).floatValue());
                } else if (iid == 525L && value instanceof Number) {
                    ok = com.carup.car.cluster.HqClimateBridge.setFanLevel(ctx, ((Number) value).intValue());
                } else if (iid == 549L || iid == 559L) {
                    boolean upper = iid == 549L
                            ? Boolean.TRUE.equals(value)
                            : Boolean.TRUE.equals(values.get(549L));
                    boolean lower = iid == 559L
                            ? Boolean.TRUE.equals(value)
                            : Boolean.TRUE.equals(values.get(559L));
                    int code = com.carup.car.cluster.QisiClimateBridge.resolveVentCombination(
                            Boolean.valueOf(!upper && !lower), Boolean.valueOf(lower), Boolean.valueOf(upper));
                    ok = code > 0 && com.carup.car.cluster.HqClimateBridge.setVentMode(ctx, code);
                } else if (iid == 1026L && value instanceof Number) {
                    ok = com.carup.car.cluster.HqClimateBridge.setSeatHeatLevel(ctx, 0, ((Number) value).intValue());
                } else if (iid == 1027L && value instanceof Boolean) {
                    int target = Boolean.TRUE.equals(value) ? seatHeatOnLevel(values.get(1026L)) : 0;
                    ok = com.carup.car.cluster.HqClimateBridge.setSeatHeatLevel(ctx, 0, target);
                } else if (iid == 1030L && value instanceof Number) {
                    ok = com.carup.car.cluster.HqClimateBridge.setSeatHeatLevel(ctx, 1, ((Number) value).intValue());
                } else if (iid == 1031L && value instanceof Boolean) {
                    int target = Boolean.TRUE.equals(value) ? seatHeatOnLevel(values.get(1030L)) : 0;
                    ok = com.carup.car.cluster.HqClimateBridge.setSeatHeatLevel(ctx, 1, target);
                } else {
                    return true;
                }
                Log.i(TAG, "HQ car apply iid=" + iid + " -> " + (ok ? "OK" : "FAIL"));
                return ok;
            }
            if (iid == 514L && value instanceof Boolean) {
                ok = com.carup.car.cluster.QisiClimateBridge.setOn(ctx, (Boolean) value);
            } else if (iid == 538L && value instanceof Boolean) {
                ok = com.carup.car.cluster.QisiClimateBridge.setZonesSynced(ctx, (Boolean) value);
            } else if (iid == 515L && value instanceof Boolean) {
                ok = com.carup.car.cluster.QisiClimateBridge.setAcOn(ctx, (Boolean) value);
            } else if (iid == 530L && value instanceof Boolean) {
                ok = com.carup.car.cluster.QisiClimateBridge.setAutoOn(ctx, (Boolean) value);
            } else if (iid == 528L && value instanceof Boolean) {
                ok = com.carup.car.cluster.QisiClimateBridge.setRecirculation(ctx, (Boolean) value);
            } else if (iid == 541L && value instanceof Number) {
                ok = com.carup.car.cluster.QisiClimateBridge.setFrontHeat(ctx, ((Number) value).longValue() > 0);
            } else if (iid == 545L && value instanceof Number) {
                ok = com.carup.car.cluster.QisiClimateBridge.setRearHeat(ctx, ((Number) value).longValue() > 0);
            } else if (iid == 520L && value instanceof Number) {
                ok = com.carup.car.cluster.QisiClimateBridge.setTemperature(ctx, 0, ((Number) value).floatValue());
            } else if (iid == 534L && value instanceof Number) {
                ok = com.carup.car.cluster.QisiClimateBridge.setTemperature(ctx, 1, ((Number) value).floatValue());
            } else if (iid == 525L && value instanceof Number) {
                ok = com.carup.car.cluster.QisiClimateBridge.setFanLevel(ctx, ((Number) value).intValue());
            } else if (iid == 549L || iid == 559L) {
                boolean upper = iid == 549L
                        ? Boolean.TRUE.equals(value)
                        : Boolean.TRUE.equals(values.get(549L));
                boolean lower = iid == 559L
                        ? Boolean.TRUE.equals(value)
                        : Boolean.TRUE.equals(values.get(559L));
                int code = com.carup.car.cluster.QisiClimateBridge.resolveVentCombination(
                        Boolean.valueOf(!upper && !lower), Boolean.valueOf(lower), Boolean.valueOf(upper));
                ok = code > 0 && com.carup.car.cluster.QisiClimateBridge.setVentMode(ctx, code);
            } else {
                return qisiBound;
            }
            Log.i(TAG, "car apply iid=" + iid + " -> " + (ok ? "OK" : "FAIL"));
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "car apply iid=" + iid + " failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 参照实现 l13 同款气候写入校验（温度 15–35°C、0.5°C 步进、fan 范围、布尔类型）。 */
    static boolean validClimateValue(long iid, Object value) {
        switch ((int) iid) {
            case 520: // 主驾目标温度
            case 534: { // 副驾目标温度
                if (!(value instanceof Number)) {
                    return false;
                }
                float t = ((Number) value).floatValue();
                if (!Float.isFinite(t) || t < 15.0f || t > 35.0f) {
                    return false;
                }
                float doubled = t * 2.0f;
                return doubled == (int) doubled;
            }
            case 525: { // 风量
                if (!(value instanceof Number)) {
                    return false;
                }
                double d = ((Number) value).doubleValue();
                if (!Double.isFinite(d) || d != Math.rint(d)) {
                    return false;
                }
                long fan = (long) d;
                return fan >= 0L && fan <= 7L;
            }
            case 541: // 前除雾
            case 545: { // 后除雾
                // 参照实现 l13.b()：只接受 0.0 / 1.0；改前按 longValue() 取整，0.5 / 1.5 会被放过
                if (!(value instanceof Number)) {
                    return false;
                }
                double level = ((Number) value).doubleValue();
                return level == 0.0d || level == 1.0d;
            }
            case 1026: // 主驾座椅加热档位（0..3）
            case 1030: { // 副驾座椅加热档位（0..3）
                if (!(value instanceof Number)) {
                    return false;
                }
                double d = ((Number) value).doubleValue();
                if (!Double.isFinite(d) || d != Math.rint(d)) {
                    return false;
                }
                long level = (long) d;
                return level >= 0L && level <= 3L;
            }
            case 514: case 515: case 519: case 524: case 526: case 528: case 530:
            case 533: case 538: case 549: case 550: case 554: case 559: case 560:
            case 1027: case 1031:
                return value instanceof Boolean;
            default:
                return true;
        }
    }

    private static int seatHeatOnLevel(Object currentLevel) {
        if (currentLevel instanceof Number) {
            int n = ((Number) currentLevel).intValue();
            if (n >= 1 && n <= 3) {
                return n;
            }
        }
        return 1;
    }

    /** 参照实现 gf.a(Map) 无车辆 HAL 分支同款：把接受的请求值持久化为本地 LIVI 状态。 */
    private static void persistClimate(long iid, Object value) {
        try {
            android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
            if (ctx == null || value == null) {
                return;
            }
            android.content.SharedPreferences sp =
                    ctx.getSharedPreferences("hqplay_livi_climate", 0);
            android.content.SharedPreferences.Editor ed = sp.edit();
            String key = "iid_" + iid;
            if (value instanceof Boolean) {
                ed.putBoolean(key, ((Boolean) value).booleanValue());
            } else if (value instanceof Number) {
                ed.putFloat(key, ((Number) value).floatValue());
            } else {
                return;
            }
            ed.apply();
            Log.i(TAG, "persisted local LIVI climate iid=" + iid);
        } catch (Throwable t) {
            Log.w(TAG, "persist climate failed: " + t.getClass().getSimpleName());
        }
    }

    private static void putAllLong(TreeMap<Long, Object> dst, Map<Object, Object> src) {
        for (Map.Entry<Object, Object> e : src.entrySet()) {
            Long k = OpackCodec.asLong(e.getKey());
            if (k != null) {
                dst.put(k, e.getValue());
            }
        }
    }

    private static Map<Object, Object> dict(Object... kv) {
        Map<Object, Object> m = new LinkedHashMap<Object, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object v) {
        return v instanceof List ? (List<Object>) v : new ArrayList<Object>();
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> asMap(Object v) {
        return v instanceof Map ? (Map<Object, Object>) v : new LinkedHashMap<Object, Object>();
    }
}
