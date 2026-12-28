package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Qisi 空调控制桥（3092/3090，module 33 ICarATCManager）。
 *
 * 协议逐行复刻参照实现 l13.b(Map)/l()（ark_fixed.dex，实车验证过的调用链）：
 *   root binder: ltd.qisi.adapterproxy.IVehicleRemoteClienter tx1 queryBinder(33)
 *   module descriptor: ltd.qisi.adapterproxy.ICarATCManager
 *   data parcel: writeInterfaceToken(descriptor) + 字段参数；reply: readException 后
 *   writeInt 判定 —— 1=接受，其余=拒绝。
 *
 * 写事务表（参照实现同源）：
 *   on=2, auto=4, zonesSynced=6, ac=8（bool: writeInt(2=开/1=关)）
 *   vents 组合=10: writeInt(0)+writeInt(组合码 1/3/5/6/7)
 *   温度=12: writeInt(zone 0=driver/1=passenger)+writeFloat(15.0..35.0, 0.5 步进)
 *   fanLevel=14: writeInt(0..7)
 *   recirculation=16: writeInt(2/1)
 *   前窗加热=18 / 后窗加热=20（bool 同款）
 *
 * 读事务（参照实现 l13.a/d）：bool 读回 Integer 1/0；温度 tx11 返回 Float。
 *
 * 全 Throwable 捕获：服务不存在/权限拒绝/字段缺失 → 返回 false 静默降级。
 */
public final class QisiClimateBridge {
    private static final String TAG = "CARUP-QISI-CLIMATE";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String ATC_DESC = "ltd.qisi.adapterproxy.ICarATCManager";
    private static final int MODULE_ATC = 33;

    private static final int TX_ON = 2;
    private static final int TX_AUTO = 4;
    private static final int TX_ZONES_SYNCED = 6;
    private static final int TX_AC = 8;
    private static final int TX_VENTS = 10;
    private static final int TX_TEMPERATURE = 12;
    private static final int TX_FAN_LEVEL = 14;
    private static final int TX_RECIRCULATION = 16;
    private static final int TX_FRONT_HEAT = 18;
    private static final int TX_REAR_HEAT = 20;
    private static final int TX_READ_TEMPERATURE = 11;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder atc;
    private static boolean binding;
    private static Context app;
    private static volatile String lastError = "";

    private QisiClimateBridge() {
    }

    public static void start(Context context) {
        if (context == null) return;
        Context application = context.getApplicationContext();
        if (application == null) return;
        synchronized (LOCK) {
            app = application;
        }
        ensureBind(application);
    }

    public static void stop() {
        final Context context;
        synchronized (LOCK) {
            context = app;
            app = null;
            atc = null;
            binding = false;
        }
        if (context == null) return;
        MAIN.post(() -> {
            try { context.unbindService(CONNECTION); } catch (RuntimeException ignored) { }
        });
    }

    // ---- 写控制（全部返回 true=车机接受） ----

    public static String getLastError() {
        return lastError;
    }

    // ---- 本地化（参照实现 ej2.G：键 → 当前语言文案，{name} 占位替换）----

    private static volatile Method i18nText;
    private static volatile Object i18nOwner;
    private static volatile boolean i18nUnavailable;

    /**
     * 沿用 v2 的 i18n 入口 com.shilapi.xcertplay.ui.i18n.I18n.text(key, null)，占位替换与 I18nKt.tr 相同。
     * common 模块不在 hs5 的编译期类路径上，只能反射调用；入口不可用时回退键名
     * （参照实现 ej2.G 在 i18n 未就绪时同样只做占位替换）。
     */
    public static String i18n(String key, Object... args) {
        String value = key;
        try {
            Method text = i18nText;
            if (text == null && !i18nUnavailable) {
                Class<?> owner = Class.forName("com.shilapi.xcertplay.ui.i18n.I18n");
                Method found = owner.getMethod("text", String.class, String.class);
                Object instance = owner.getField("INSTANCE").get(null);
                i18nOwner = instance;
                i18nText = text = found;
            }
            if (text != null) {
                String resolved = (String) text.invoke(i18nOwner, key, null);
                if (resolved != null) {
                    value = resolved;
                }
            }
        } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException | IllegalAccessError unavailable) {
            i18nUnavailable = true;   // 入口不存在（common 没打进包）：不再查找，回退键名
        } catch (Throwable ignored) {
            // 查到了入口但这次调用失败（如 i18n 尚未就绪）：本次回退，下次再试
        }
        for (int i = 0; i + 1 < args.length; i += 2) {
            value = value.replace("{" + args[i] + "}", String.valueOf(args[i + 1]));
        }
        return value;
    }

    /**
     * 参照实现 l13.d()（l13.java:833-924）的空调状态图：source / available 固定出现，读到的键按参照实现键序，
     * lastError 排末位。live 是按参照实现键名的读取结果（缺键 = 该事务无响应）；ventRaw 是 tx9[0] 的原值，-1 = 无响应。
     */
    public static Map<String, Object> buildQisiState(java.util.Map<String, ?> live, int ventRaw,
                                                     String lastError) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("source", "qisi");
        state.put("available", Boolean.FALSE);
        putIfPresent(state, "on", live.get("on"));
        putIfPresent(state, "auto", live.get("auto"));
        putIfPresent(state, "zonesSynced", live.get("zonesSynced"));
        putIfPresent(state, "ac", live.get("ac"));
        if (live.get("maxDefrost") instanceof Boolean) {
            state.put("maxDefrost", live.get("maxDefrost"));
            state.put("frontWindowHeating", Integer.valueOf(
                    ((Boolean) live.get("maxDefrost")).booleanValue() ? 1 : 0));
        }
        if (live.get("rearWindowHeating") instanceof Boolean) {
            state.put("rearWindowHeating", Integer.valueOf(
                    ((Boolean) live.get("rearWindowHeating")).booleanValue() ? 1 : 0));
        }
        putIfPresent(state, "recirculation", live.get("recirculation"));
        if (live.get("driverTargetC") instanceof Number) {
            state.put("driverTargetC", Float.valueOf(((Number) live.get("driverTargetC")).floatValue()));
        }
        if (live.get("passengerTargetC") instanceof Number) {
            state.put("passengerTargetC", Float.valueOf(((Number) live.get("passengerTargetC")).floatValue()));
        }
        if (live.get("fanLevel") instanceof Number) {
            state.put("fanLevel", Integer.valueOf(((Number) live.get("fanLevel")).intValue()));
        }
        if (ventRaw >= 1 && ventRaw < 8) {
            // l13.java:914-916：middle={1,2,3,4} lower={3,4,5,6} upper={2,4,6,7}
            state.put("ventMiddle", Boolean.valueOf(ventRaw <= 4));
            state.put("ventLower", Boolean.valueOf(ventRaw >= 3 && ventRaw <= 6));
            state.put("ventUpper", Boolean.valueOf(
                    ventRaw == 2 || ventRaw == 4 || ventRaw == 6 || ventRaw == 7));
        }
        // 参照实现 l13.smali:2117-2142：两路分支 v4 均为 1，除 source/available 外读到任意键即 available=true（不强依赖 tx9 有响应）
        state.put("available", Boolean.valueOf(state.size() > 2));
        state.put("lastError", lastError == null ? "" : lastError);
        return state;
    }

    private static void putIfPresent(Map<String, Object> state, String key, Object value) {
        if (value != null) {
            state.put(key, value);
        }
    }

    public static boolean setOn(Context ctx, boolean on) {
        return boolCall(ctx, TX_ON, on);
    }

    public static boolean setZonesSynced(Context ctx, boolean on) {
        return boolCall(ctx, TX_ZONES_SYNCED, on);
    }

    public static boolean setAcOn(Context ctx, boolean on) {
        return boolCall(ctx, TX_AC, on);
    }

    public static boolean setAutoOn(Context ctx, boolean on) {
        return boolCall(ctx, TX_AUTO, on);
    }

    public static boolean setRecirculation(Context ctx, boolean on) {
        return boolCall(ctx, TX_RECIRCULATION, on);
    }

    public static boolean setFrontHeat(Context ctx, boolean on) {
        return boolCall(ctx, TX_FRONT_HEAT, on);
    }

    public static boolean setRearHeat(Context ctx, boolean on) {
        return boolCall(ctx, TX_REAR_HEAT, on);
    }

    /** 温度：zone 0=driver 1=passenger；15.0-35.0°C，0.5 步进（参照实现同校验）。 */
    public static boolean setTemperature(Context ctx, int zone, float celsius) {
        if (zone != 0 && zone != 1) return false;
        if (!Float.isFinite(celsius) || celsius < 15.0f || celsius > 35.0f) {
            lastError = i18n("climate.error.temperature_range");
            return false;
        }
        double doubled = 2.0d * celsius;
        if (doubled != (int) doubled) {
            lastError = i18n("climate.error.temperature_range");
            return false;
        }
        IBinder module = moduleOrBind(ctx);
        if (module == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            data.writeInt(zone);
            data.writeFloat(celsius);
            return transactExpectOne(module, TX_TEMPERATURE, data, reply, "temp zone=" + zone);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 风量：0-7 档（参照实现同校验）。 */
    public static boolean setFanLevel(Context ctx, int level) {
        if (level < 0 || level > 7) {
            lastError = i18n("climate.error.fan_range");
            return false;
        }
        IBinder module = moduleOrBind(ctx);
        if (module == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            data.writeInt(level);
            return transactExpectOne(module, TX_FAN_LEVEL, data, reply, "fan=" + level);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /**
     * Resolves Qisi 3-zone vent combination code (matching reference implementation l13.java / y24):
     * 1=middle only, 3=middle+lower, 5=lower only, 6=lower+upper, 7=upper only; -1 if invalid/incomplete.
     */
    public static int resolveVentCombination(Boolean middle, Boolean lower, Boolean upper) {
        if (middle == null || lower == null || upper == null) {
            return -1;
        }
        if (middle && !lower && !upper) return 1;
        if (middle && lower && !upper) return 3;
        if (!middle && lower && !upper) return 5;
        if (!middle && lower && upper) return 6;
        if (!middle && !lower && upper) return 7;
        return -1;
    }

    /**
     * Aligns with l13.b(Map): `fanAuto` / `ventsAuto` sub-toggles send TX_AUTO only when
     * `"auto"` is absent AND conflicting manual fan/vent keys are absent (or when toggling on=true).
     */
    public static boolean shouldSendAutoFromSubToggle(
            java.util.Map<String, ?> map, String field, boolean value) {
        if (map == null || map.containsKey("auto")) {
            return false;
        }
        if (value) {
            return true;
        }
        if ("fanAuto".equals(field) && map.containsKey("fanLevel")) {
            return false;
        }
        if ("ventsAuto".equals(field)
                && (map.containsKey("ventMiddle") || map.containsKey("ventLower") || map.containsKey("ventUpper"))) {
            return false;
        }
        return true;
    }

    public static boolean applyClimateMap(Context ctx, java.util.Map<String, ?> map) {
        if (map == null || map.isEmpty()) {
            // 参照实现 l13.b()：无事务直接 false，lastError 不变
            return false;
        }
        // 参照实现 l13（字节码 195-1486）：第一遍整表校验，任一非法即整批中止（一个都不写）
        String error = validateClimateMap(map);
        if (error != null) {
            lastError = error;
            return false;
        }
        // 第二遍：按表序生成事务（与手机下发的键序一致），风口组合固定排最后
        java.util.List<Object[]> ops = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            Object value = e.getValue();
            switch (key) {
                case "on":
                    ops.add(op(TX_ON, value));
                    break;
                case "auto":
                    ops.add(op(TX_AUTO, value));
                    break;
                case "zonesSynced":
                    ops.add(op(TX_ZONES_SYNCED, value));
                    break;
                case "ac":
                    ops.add(op(TX_AC, value));
                    break;
                case "recirculation":
                    ops.add(op(TX_RECIRCULATION, value));
                    break;
                case "maxDefrost":
                    ops.add(op(TX_FRONT_HEAT, value));
                    break;
                case "frontWindowHeating":
                    ops.add(op(TX_FRONT_HEAT, Boolean.valueOf(number(value) == 1.0d)));
                    break;
                case "rearWindowHeating":
                    ops.add(op(TX_REAR_HEAT, Boolean.valueOf(number(value) == 1.0d)));
                    break;
                case "driverTargetC":
                    ops.add(new Object[]{Integer.valueOf(TX_TEMPERATURE), Integer.valueOf(0),
                            Float.valueOf((float) number(value))});
                    break;
                case "passengerTargetC":
                    ops.add(new Object[]{Integer.valueOf(TX_TEMPERATURE), Integer.valueOf(1),
                            Float.valueOf((float) number(value))});
                    break;
                case "fanLevel":
                    ops.add(new Object[]{Integer.valueOf(TX_FAN_LEVEL),
                            Integer.valueOf((int) number(value))});
                    break;
                case "fanAuto":
                case "ventsAuto":
                    if (!map.containsKey("auto")
                            && shouldSendAutoFromSubToggle(map, key, (Boolean) value)) {
                        ops.add(op(TX_AUTO, value));
                    }
                    break;
                default:
                    // vent* 在下方合并成一条事务；其余键走不到这里（validateClimateMap 已按参照实现整批拒绝）
                    break;
            }
        }
        if (map.containsKey("ventUpper") || map.containsKey("ventMiddle") || map.containsKey("ventLower")) {
            Boolean mid = map.get("ventMiddle") instanceof Boolean ? (Boolean) map.get("ventMiddle") : null;
            Boolean low = map.get("ventLower") instanceof Boolean ? (Boolean) map.get("ventLower") : null;
            Boolean up = map.get("ventUpper") instanceof Boolean ? (Boolean) map.get("ventUpper") : null;
            if (mid == null || low == null || up == null) {
                // 参照实现 l13.b()：缺的位用当前状态 d() 补；补不齐即 vents_incomplete
                int vent = readRawArg(ctx, 9, 0);
                if (vent < 1 || vent > 7) {
                    lastError = i18n("climate.error.vents_incomplete");
                    return false;
                }
                if (mid == null) mid = Boolean.valueOf(vent >= 1 && vent <= 4);
                if (low == null) low = Boolean.valueOf(vent >= 3 && vent <= 6);
                if (up == null) up = Boolean.valueOf(vent == 2 || vent == 4 || vent == 6 || vent == 7);
            }
            int code = resolveVentCombination(mid, low, up);
            if (code < 0) {
                lastError = i18n("climate.error.vents_combination");
                return false;
            }
            ops.add(new Object[]{Integer.valueOf(TX_VENTS), Integer.valueOf(code)});
        }
        if (ops.isEmpty()) {
            return false;
        }
        for (Object[] op : ops) {
            // 参照实现 l13.b()：首个结果 ≠1 的事务写 rejected 并中止，后续项不再下发
            if (!sendOp(ctx, op)) {
                return false;
            }
        }
        lastError = "";
        return true;
    }

    /**
     * 参照实现 l13.b() 第一遍：整表校验，任一非法即返回本地化错误文案；全部合法返回 null。
     * 认识的键共 16 个：5 个布尔键（on / ac / auto / zonesSynced / maxDefrost，l13，字节码 292-436）、sparse-switch 的
     * 8 个（recirculation / frontWindowHeating / rearWindowHeating / fanAuto / ventsAuto / fanLevel /
     * driverTargetC / passengerTargetC，l13（字节码 1476-1485））与风口三键（第一遍跳过，l13（字节码 236-248））。
     * 参照实现是两轮循环（l13，字节码 249-287 与 :440-475）：先过 5 个布尔键，再按表序过其余键；
     * 两类键同时非法时先报布尔键的错误，这里保持同样次序。
     */
    static String validateClimateMap(java.util.Map<String, ?> map) {
        if (map == null) {
            return null;
        }
        for (int pass = 0; pass < 2; pass++) {
            for (java.util.Map.Entry<String, ?> e : map.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (isToggleKey(key) != (pass == 0)) {
                    continue;
                }
                String error = validateClimateEntry(key, e.getValue());
                if (error != null) {
                    return error;
                }
            }
        }
        return null;
    }

    /** l13（字节码 236-238）的 5 个布尔键。 */
    private static boolean isToggleKey(String key) {
        return "on".equals(key) || "ac".equals(key) || "auto".equals(key)
                || "zonesSynced".equals(key) || "maxDefrost".equals(key);
    }

    /** 单键校验：合法返回 null，否则返回本地化错误文案（包内可见供 HqClimateBridge 复用）。 */
    static String validateClimateEntry(String key, Object value) {
        switch (key) {
            case "on":
            case "ac":
            case "auto":
            case "zonesSynced":
            case "maxDefrost":
                if (!(value instanceof Boolean)) {
                    return i18n("climate.error.invalid_value", "field", key);
                }
                break;
            case "recirculation":
                // 参照实现 l13（字节码 611-624）：recirculation 走 sparse-switch，类型不对是 invalid_recirculation（不是 invalid_value）
                if (!(value instanceof Boolean)) {
                    return i18n("climate.error.invalid_recirculation");
                }
                break;
            case "ventUpper":
            case "ventMiddle":
            case "ventLower":
                // 第一遍不判；风口段按「缺位 / 类型不对 → vents_incomplete」处理（见 applyClimateMap）
                break;
            case "fanAuto":
            case "ventsAuto":
                if (!(value instanceof Boolean)) {
                    return i18n("climate.error.invalid_auto");
                }
                break;
            case "frontWindowHeating":
            case "rearWindowHeating":
                if (!(value instanceof Number)) {
                    return i18n("climate.error.invalid_defrost");
                }
                double level = number(value);
                if (level != 0.0d && level != 1.0d) {
                    return i18n("climate.error.defrost_on_off");
                }
                break;
            case "driverTargetC":
            case "passengerTargetC":
                if (!(value instanceof Number)) {
                    return i18n("climate.error.invalid_temperature");
                }
                float celsius = (float) number(value);
                float doubled = 2.0f * celsius;
                if (!Float.isFinite(celsius) || celsius < 15.0f || celsius > 35.0f
                        || doubled != (int) doubled) {
                    return i18n("climate.error.temperature_range");
                }
                break;
            case "fanLevel":
                if (!(value instanceof Number)) {
                    return i18n("climate.error.invalid_fan");
                }
                double fan = number(value);
                if (!Double.isFinite(fan) || fan < 0.0d || fan > 7.0d || fan != (int) fan) {
                    return i18n("climate.error.fan_range");
                }
                break;
            default:
                // 参照实现 l13.b() 对不认识的键整批拒绝——
                // l13（字节码 475）的 sparse-switch 默认分支与各 case 的「键名不等」出口都到 :goto_277，写
                // climate.error.unsupported{field: key} 并 return false，一个事务都不发。改前 v2 不判未知字段。
                // 这条路径的调用方只有 carplayUltra climate 命令（手机下发的具名键）；
                // LIVI 车道按编号写入走 VehicleStateResponder.applyToCar，不经过这里。
                return i18n("climate.error.unsupported", "field", key);
        }
        return null;
    }

    private static double number(Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
    }

    private static Object[] op(int tx, Object value) {
        return new Object[]{Integer.valueOf(tx), value};
    }

    private static boolean sendOp(Context ctx, Object[] op) {
        int tx = ((Integer) op[0]).intValue();
        if (tx == TX_TEMPERATURE) {
            return setTemperature(ctx, ((Integer) op[1]).intValue(), ((Float) op[2]).floatValue());
        }
        if (tx == TX_FAN_LEVEL) {
            return setFanLevel(ctx, ((Integer) op[1]).intValue());
        }
        if (tx == TX_VENTS) {
            return setVentMode(ctx, ((Integer) op[1]).intValue());
        }
        return boolCall(ctx, tx, ((Boolean) op[1]).booleanValue());
    }

    /** 风口组合码（参照实现 y24 映射）：1=中 3=中下 5=下 6=下上 7=上。 */
    public static boolean setVentMode(Context ctx, int code) {
        if (code != 1 && code != 3 && code != 5 && code != 6 && code != 7) return false;
        IBinder module = moduleOrBind(ctx);
        if (module == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            data.writeInt(0);
            data.writeInt(code);
            return transactExpectOne(module, TX_VENTS, data, reply, "vents=" + code);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    // ---- 读（诊断用） ----

    /** 温度读回（tx11）：zone 0=driver 1=passenger；失败返回 NaN。 */
    public static float readTemperature(Context ctx, int zone) {
        IBinder module = moduleOrBind(ctx);
        if (module == null) return Float.NaN;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            data.writeInt(zone == 0 ? 0 : 1);
            if (!module.transact(TX_READ_TEMPERATURE, data, reply, 0)) {
                return Float.NaN;
            }
            reply.readException();
            if (reply.dataAvail() < 4) return Float.NaN;
            return reply.readFloat();
        } catch (Throwable t) {
            Log.i(TAG, "readTemperature failed: " + t.getClass().getSimpleName());
            return Float.NaN;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 无参开关读（固件 getAC*State 系列，回 Integer 1/0）。 */
    public static boolean readSwitch(Context ctx, int tx) {
        IBinder module = moduleOrBind(ctx);
        if (module == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            if (!module.transact(tx, data, reply, 0)) return false;
            reply.readException();
            return reply.dataAvail() >= 4 && reply.readInt() == 1;
        } catch (Throwable t) {
            Log.i(TAG, "readSwitch tx" + tx + " failed: " + t.getClass().getSimpleName());
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** Qisi ATC binder 是否已就绪（参照实现 gf.d()：有 vehicle HAL 才走车辆状态源）。 */
    public static boolean isAvailable() {
        return atc != null;
    }

    /**
     * 参照实现 l13.d() 同款无参读事务（on=1/auto=3/zonesSynced=5/ac=7/fan=13/
     * recirc=15/maxDefrost=17/rearHeat=19）。成功返回 Integer 原值，失败 -1。
     */
    public static int readRaw(Context ctx, int tx) {
        IBinder module = moduleOrBind(ctx);
        if (module == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            if (!module.transact(tx, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : -1;
        } catch (Throwable t) {
            Log.i(TAG, "readRaw tx" + tx + " failed: " + t.getClass().getSimpleName());
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 带一个 int 参数的读事务（参照实现 l13.d() 风口组合 tx9 写 int 0）。失败 -1。 */
    public static int readRawArg(Context ctx, int tx, int arg) {
        IBinder module = moduleOrBind(ctx);
        if (module == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            data.writeInt(arg);
            if (!module.transact(tx, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : -1;
        } catch (Throwable t) {
            Log.i(TAG, "readRawArg tx" + tx + " failed: " + t.getClass().getSimpleName());
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 无参档位读（风量 tx13 / 吹风模式 tx9 等，回 Integer）。失败 -1。 */
    public static int readLevel(Context ctx, int tx) {
        IBinder module = moduleOrBind(ctx);
        if (module == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            if (!module.transact(tx, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : -1;
        } catch (Throwable t) {
            Log.i(TAG, "readLevel tx" + tx + " failed: " + t.getClass().getSimpleName());
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    // ---- 基础设施 ----

    private static boolean boolCall(Context ctx, int tx, boolean on) {
        IBinder module = moduleOrBind(ctx);
        if (module == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ATC_DESC);
            data.writeInt(on ? 2 : 1);
            return transactExpectOne(module, tx, data, reply, "tx" + tx + "=" + (on ? 2 : 1));
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean transactExpectOne(IBinder module, int tx,
                                             Parcel data, Parcel reply, String what) {
        try {
            if (!module.transact(tx, data, reply, 0)) {
                Log.i(TAG, what + " not handled");
                rejected(tx, -1);
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, what + " result=" + result + (result == 1 ? " (accepted)" : " (rejected)"));
            if (result != 1) {
                rejected(tx, result);
            }
            return result == 1;
        } catch (Throwable t) {
            rejected(tx, -1);
            Log.i(TAG, what + " failed: " + t.getClass().getSimpleName());
            atc = null;
            return false;
        }
    }

    /**
     * 参照实现 l13.b()：事务结果 ≠1 → climate.error.rejected{code, result}，code 是事务码；
     * 没有回包时 result 文案取 climate.error.no_response（l13.java:167-173）。
     */
    private static void rejected(int tx, int result) {
        lastError = i18n("climate.error.rejected", "code", String.valueOf(tx),
                "result", result < 0 ? i18n("climate.error.no_response") : String.valueOf(result));
    }

    private static IBinder moduleOrBind(Context ctx) {
        IBinder module = atc;
        if (module != null) return module;
        if (ctx != null) ensureBind(ctx.getApplicationContext());
        return null;
    }

    private static void ensureBind(Context context) {
        synchronized (LOCK) {
            if (atc != null || binding || app == null) return;
            binding = true;
        }
        try {
            boolean bound = context.bindService(new Intent().setComponent(SERVICE),
                    CONNECTION, Context.BIND_AUTO_CREATE);
            if (!bound) {
                synchronized (LOCK) { binding = false; }
                Log.i(TAG, "Qisi service not available");
            }
        } catch (Throwable failure) {
            synchronized (LOCK) { binding = false; }
            Log.i(TAG, "bind failed: " + failure.getClass().getSimpleName());
        }
    }

    private static IBinder queryModule(IBinder rootBinder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESC);
            data.writeInt(MODULE_ATC);
            if (!rootBinder.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder module = reply.readStrongBinder();
            if (module == null) return null;
            String desc = module.getInterfaceDescriptor();
            if (!ATC_DESC.equals(desc)) {
                Log.i(TAG, "module descriptor mismatch: " + desc);
                return null;
            }
            return module;
        } catch (Throwable failure) {
            Log.i(TAG, "module query failed: " + failure.getClass().getSimpleName());
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            IBinder module = queryModule(service);
            synchronized (LOCK) {
                binding = false;
                atc = module;
            }
            Log.i(TAG, "connected module=" + (module != null));
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (LOCK) { atc = null; binding = false; }
        }

        @Override
        public void onBindingDied(ComponentName name) {
            synchronized (LOCK) { atc = null; binding = false; }
        }
    };
}
