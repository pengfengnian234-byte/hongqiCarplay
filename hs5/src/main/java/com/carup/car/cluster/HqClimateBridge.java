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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HS5 3090/3110 原车空调控制桥（HQVehicleService / IVehicleRemoteClienter）。
 *
 * <p>事务码与载荷签名严格对齐本车固件 PATEO_HQVehicleService.apk（IVehicleRemoteClienter.Stub）：
 * <ul>
 *   <li>读：41=getAcState(zone)、44=getAcTemperture(zone)、46=getAcVolume(zone)、
 *       48=getAcBlowMode(zone)、50=getFRSRECMode()、53=getAcdefogStatus()、
 *       55=getAcZoneAutoSyncState(zone)、58=getAcAutoMode(zone)、
 *       124=getRearWindscreenHeatStatus()、172=getSeatHeatLevel(zone)。</li>
 *   <li>写：42=openAc(zone,bool)、43=closeAc(zone,bool)、45=setAcTemperture(zone,float)、
 *       47=setAcVolume(zone,int)、49=setAcBlowMode(zone,int)、51=setAcExCriculationOn(zone,bool)、
 *       52=setAcInCriculationOn(zone,bool)、54=setAcdefogStatus(zone,bool)、
 *       56=openAcZoneAutoSync(zone,bool)、57=closeAcZoneAutoSync(zone,bool)、
 *       59=openAcAutoMode(zone,bool)、60=closeAcAutoMode(zone,bool)、
 *       125=setRearWindscreenHeatStatus(bool)、174=setSeatHeat(zone,level 0..3)。</li>
 * </ul>
 * 仅在未接入 Qisi 适配服务的 HS5 3090/3110 车机启用；3092 Qisi 仍优先走 {@link QisiClimateBridge}。
 */
public final class HqClimateBridge {
    private static final String TAG = "CARUP-HQ-CLIMATE";
    static final String SERVICE_PACKAGE = "com.faw.hqzl3.hqvehicleservice";
    static final String SERVICE_CLASS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    static final String DESCRIPTOR = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";

    static final int TX_GET_AC_STATE = 41;
    static final int TX_OPEN_AC = 42;
    static final int TX_CLOSE_AC = 43;
    static final int TX_GET_AC_TEMPERATURE = 44;
    static final int TX_SET_AC_TEMPERATURE = 45;
    static final int TX_GET_AC_VOLUME = 46;
    static final int TX_SET_AC_VOLUME = 47;
    static final int TX_GET_AC_BLOW_MODE = 48;
    static final int TX_SET_AC_BLOW_MODE = 49;
    static final int TX_GET_FRSREC_MODE = 50;
    static final int TX_SET_EX_CIRCULATION = 51;
    static final int TX_SET_IN_CIRCULATION = 52;
    static final int TX_GET_AC_DEFOG = 53;
    static final int TX_SET_AC_DEFOG = 54;
    static final int TX_GET_ZONE_SYNC = 55;
    static final int TX_OPEN_ZONE_SYNC = 56;
    static final int TX_CLOSE_ZONE_SYNC = 57;
    static final int TX_GET_AUTO_MODE = 58;
    static final int TX_OPEN_AUTO_MODE = 59;
    static final int TX_CLOSE_AUTO_MODE = 60;
    static final int TX_GET_REAR_HEAT = 124;
    static final int TX_SET_REAR_HEAT = 125;
    static final int TX_GET_SEAT_HEAT_LEVEL = 172;
    static final int TX_SET_SEAT_HEAT = 174;

    static final int RESULT_OK = 1;
    static final int INVALID_INT = -65535;
    private static final int ZONE_DRIVER = 0;
    private static final int ZONE_PASSENGER = 1;

    /** 可替换的底层事务通道，供 JVM 单测验证所有事务码与参数顺序。 */
    interface Transport {
        boolean isAvailable();
        int readIntNoArg(int tx);
        int readIntZone(int tx, int zone);
        float readFloatZone(int tx, int zone);
        boolean writeBoolNoArg(int tx, boolean value);
        boolean writeZoneBool(int tx, int zone, boolean value);
        boolean writeZoneInt(int tx, int zone, int value);
        boolean writeZoneFloat(int tx, int zone, float value);
    }

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder remote;
    private static boolean binding;
    private static Context app;
    private static volatile String lastError = "";
    private static volatile Transport testTransport;

    private static final Transport BINDER_TRANSPORT = new Transport() {
        @Override
        public boolean isAvailable() {
            IBinder b = remote;
            return b != null && b.isBinderAlive();
        }

        @Override
        public int readIntNoArg(int tx) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return INVALID_INT;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (!b.transact(tx, data, reply, 0)) return INVALID_INT;
                reply.readException();
                return reply.dataAvail() >= 4 ? reply.readInt() : INVALID_INT;
            } catch (Throwable ignored) {
                return INVALID_INT;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public int readIntZone(int tx, int zone) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return INVALID_INT;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(zone);
                if (!b.transact(tx, data, reply, 0)) return INVALID_INT;
                reply.readException();
                return reply.dataAvail() >= 4 ? reply.readInt() : INVALID_INT;
            } catch (Throwable ignored) {
                return INVALID_INT;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public float readFloatZone(int tx, int zone) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return Float.NaN;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(zone);
                if (!b.transact(tx, data, reply, 0)) return Float.NaN;
                reply.readException();
                return reply.dataAvail() >= 4 ? reply.readFloat() : Float.NaN;
            } catch (Throwable ignored) {
                return Float.NaN;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean writeBoolNoArg(int tx, boolean value) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(value ? 1 : 0);
                if (!b.transact(tx, data, reply, 0)) return false;
                reply.readException();
                return reply.dataAvail() >= 4 && reply.readInt() == RESULT_OK;
            } catch (Throwable ignored) {
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean writeZoneBool(int tx, int zone, boolean value) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(zone);
                data.writeInt(value ? 1 : 0);
                if (!b.transact(tx, data, reply, 0)) return false;
                reply.readException();
                return reply.dataAvail() >= 4 && reply.readInt() == RESULT_OK;
            } catch (Throwable ignored) {
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean writeZoneInt(int tx, int zone, int value) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(zone);
                data.writeInt(value);
                if (!b.transact(tx, data, reply, 0)) return false;
                reply.readException();
                return reply.dataAvail() >= 4 && reply.readInt() == RESULT_OK;
            } catch (Throwable ignored) {
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean writeZoneFloat(int tx, int zone, float value) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(zone);
                data.writeFloat(value);
                if (!b.transact(tx, data, reply, 0)) return false;
                reply.readException();
                return reply.dataAvail() >= 4 && reply.readInt() == RESULT_OK;
            } catch (Throwable ignored) {
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
    };

    private HqClimateBridge() {
    }

    static void setTransportForTest(Transport transport) {
        testTransport = transport;
        lastError = "";
    }

    private static Transport activeTransport() {
        Transport t = testTransport;
        return t != null ? t : BINDER_TRANSPORT;
    }

    /** 供同包 22款原车服务桥（如 HqClusterMediaBridge）复用已连好的 HQVehicleService Binder。 */
    static IBinder rawBinder() {
        return remote;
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
            remote = null;
            binding = false;
        }
        if (context == null) return;
        MAIN.post(() -> {
            try {
                context.unbindService(CONNECTION);
            } catch (RuntimeException ignored) {
            }
        });
    }

    public static boolean isAvailable() {
        return activeTransport().isAvailable();
    }

    public static String getLastError() {
        return lastError;
    }

    private static void ensureBind(Context ctx) {
        if (ctx == null) return;
        synchronized (LOCK) {
            if (remote != null && remote.isBinderAlive()) return;
            if (binding) return;
            binding = true;
            if (app == null) app = ctx.getApplicationContext();
        }
        final Context target = ctx.getApplicationContext();
        MAIN.post(() -> {
            try {
                Intent intent = new Intent();
                intent.setComponent(new ComponentName(SERVICE_PACKAGE, SERVICE_CLASS));
                boolean ok = target.bindService(intent, CONNECTION, Context.BIND_AUTO_CREATE);
                if (!ok) {
                    synchronized (LOCK) {
                        binding = false;
                    }
                }
            } catch (Throwable ignored) {
                synchronized (LOCK) {
                    binding = false;
                }
            }
        });
    }

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            synchronized (LOCK) {
                remote = service;
                binding = false;
            }
            Log.i(TAG, "HQVehicleService climate bridge connected");
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (LOCK) {
                remote = null;
                binding = false;
            }
            Log.i(TAG, "HQVehicleService climate bridge disconnected");
        }
    };

    // ---- 单项写控制 ----

    public static boolean setOn(Context ctx, boolean on) {
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneBool(on ? TX_OPEN_AC : TX_CLOSE_AC, ZONE_DRIVER, on);
    }

    public static boolean setAcOn(Context ctx, boolean on) {
        // HQCarACManager 仅提供 openAc/closeAc（HU_SpeechReq_ACPower）
        return setOn(ctx, on);
    }

    public static boolean setAutoOn(Context ctx, boolean on) {
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneBool(on ? TX_OPEN_AUTO_MODE : TX_CLOSE_AUTO_MODE, ZONE_DRIVER, on);
    }

    public static boolean setZonesSynced(Context ctx, boolean on) {
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneBool(on ? TX_OPEN_ZONE_SYNC : TX_CLOSE_ZONE_SYNC, ZONE_DRIVER, on);
    }

    public static boolean setRecirculation(Context ctx, boolean recirc) {
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        // HQCarACManager: setAcInCriculationOn(0, true) 写 2（内循环）；setAcExCriculationOn(0, true) 写 1（外循环）
        return t.writeZoneBool(recirc ? TX_SET_IN_CIRCULATION : TX_SET_EX_CIRCULATION, ZONE_DRIVER, true);
    }

    public static boolean setFrontHeat(Context ctx, boolean on) {
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneBool(TX_SET_AC_DEFOG, ZONE_DRIVER, on);
    }

    public static boolean setRearHeat(Context ctx, boolean on) {
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeBoolNoArg(TX_SET_REAR_HEAT, on);
    }

    public static boolean setTemperature(Context ctx, int zone, float celsius) {
        if (zone != ZONE_DRIVER && zone != ZONE_PASSENGER) return false;
        if (!Float.isFinite(celsius) || celsius < 15.0f || celsius > 35.0f) {
            lastError = QisiClimateBridge.i18n("climate.error.temperature_range");
            return false;
        }
        double doubled = 2.0d * celsius;
        if (doubled != (int) doubled) {
            lastError = QisiClimateBridge.i18n("climate.error.temperature_range");
            return false;
        }
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneFloat(TX_SET_AC_TEMPERATURE, zone, celsius);
    }

    public static boolean setFanLevel(Context ctx, int level) {
        if (level < 0 || level > 7) {
            lastError = QisiClimateBridge.i18n("climate.error.fan_range");
            return false;
        }
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneInt(TX_SET_AC_VOLUME, ZONE_DRIVER, level);
    }

    /** 座椅加热档位（CarSeatManagerSDKImpl.setSeatHeat）：zone 0=主驾 / 1=副驾；0=关闭，1..3=对应档位。 */
    public static boolean setSeatHeatLevel(Context ctx, int zone, int level) {
        if (zone != ZONE_DRIVER && zone != ZONE_PASSENGER) return false;
        if (level < 0 || level > 3) {
            lastError = QisiClimateBridge.i18n("climate.error.invalid_value",
                    "field", zone == ZONE_DRIVER ? "driverSeatHeating" : "passengerSeatHeating");
            return false;
        }
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneInt(TX_SET_SEAT_HEAT, zone, level);
    }

    /** 风向组合码与 HQCarACManager / CarACModel.voiceToCar 完全一致：1=吹面, 3=面+脚, 5=吹脚, 6=脚+除霜, 7=除霜。 */
    public static boolean setVentMode(Context ctx, int voiceCode) {
        if (voiceCode != 1 && voiceCode != 3 && voiceCode != 5 && voiceCode != 6 && voiceCode != 7) {
            lastError = QisiClimateBridge.i18n("climate.error.vents_combination");
            return false;
        }
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) return false;
        return t.writeZoneInt(TX_SET_AC_BLOW_MODE, ZONE_DRIVER, voiceCode);
    }

    /**
     * 批量下发 CarPlay Ultra 空调命令（校验口径与 {@link QisiClimateBridge#applyClimateMap} 一致）。
     */
    public static boolean applyClimateMap(Context ctx, Map<String, ?> map) {
        if (map == null || map.isEmpty()) {
            return false;
        }
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            return false;
        }
        String error = validateHqClimateMap(map);
        if (error != null) {
            lastError = error;
            return false;
        }
        boolean anyExecuted = false;
        for (Map.Entry<String, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            Object value = e.getValue();
            boolean ok;
            switch (key) {
                case "on":
                    ok = setOn(ctx, ((Boolean) value).booleanValue());
                    anyExecuted = true;
                    break;
                case "ac":
                    ok = setAcOn(ctx, ((Boolean) value).booleanValue());
                    anyExecuted = true;
                    break;
                case "auto":
                    ok = setAutoOn(ctx, ((Boolean) value).booleanValue());
                    anyExecuted = true;
                    break;
                case "zonesSynced":
                    ok = setZonesSynced(ctx, ((Boolean) value).booleanValue());
                    anyExecuted = true;
                    break;
                case "recirculation":
                    ok = setRecirculation(ctx, ((Boolean) value).booleanValue());
                    anyExecuted = true;
                    break;
                case "maxDefrost":
                    ok = setFrontHeat(ctx, ((Boolean) value).booleanValue());
                    anyExecuted = true;
                    break;
                case "frontWindowHeating":
                    ok = setFrontHeat(ctx, ((Number) value).doubleValue() == 1.0d);
                    anyExecuted = true;
                    break;
                case "rearWindowHeating":
                    ok = setRearHeat(ctx, ((Number) value).doubleValue() == 1.0d);
                    anyExecuted = true;
                    break;
                case "driverTargetC":
                    ok = setTemperature(ctx, ZONE_DRIVER, ((Number) value).floatValue());
                    anyExecuted = true;
                    break;
                case "passengerTargetC":
                    ok = setTemperature(ctx, ZONE_PASSENGER, ((Number) value).floatValue());
                    anyExecuted = true;
                    break;
                case "fanLevel":
                    ok = setFanLevel(ctx, ((Number) value).intValue());
                    anyExecuted = true;
                    break;
                case "driverSeatHeating":
                    ok = setSeatHeatLevel(ctx, ZONE_DRIVER, ((Number) value).intValue());
                    anyExecuted = true;
                    break;
                case "passengerSeatHeating":
                    ok = setSeatHeatLevel(ctx, ZONE_PASSENGER, ((Number) value).intValue());
                    anyExecuted = true;
                    break;
                case "fanAuto":
                case "ventsAuto":
                    if (!map.containsKey("auto")
                            && QisiClimateBridge.shouldSendAutoFromSubToggle(map, key, ((Boolean) value).booleanValue())) {
                        ok = setAutoOn(ctx, ((Boolean) value).booleanValue());
                        anyExecuted = true;
                    } else {
                        ok = true;
                    }
                    break;
                default:
                    ok = true;
                    break;
            }
            if (!ok) {
                lastError = QisiClimateBridge.i18n("climate.error.rejected");
                Log.w(TAG, "HQ climate command rejected key=" + key);
                return false;
            }
        }
        if (map.containsKey("ventUpper") || map.containsKey("ventMiddle") || map.containsKey("ventLower")) {
            Boolean mid = map.get("ventMiddle") instanceof Boolean ? (Boolean) map.get("ventMiddle") : null;
            Boolean low = map.get("ventLower") instanceof Boolean ? (Boolean) map.get("ventLower") : null;
            Boolean up = map.get("ventUpper") instanceof Boolean ? (Boolean) map.get("ventUpper") : null;
            if (mid == null || low == null || up == null) {
                int vent = t.readIntZone(TX_GET_AC_BLOW_MODE, ZONE_DRIVER);
                if (vent < 1 || vent > 7) {
                    lastError = QisiClimateBridge.i18n("climate.error.vents_incomplete");
                    return false;
                }
                if (mid == null) mid = Boolean.valueOf(vent <= 4);
                if (low == null) low = Boolean.valueOf(vent >= 3 && vent <= 6);
                if (up == null) up = Boolean.valueOf(vent == 2 || vent == 4 || vent == 6 || vent == 7);
            }
            int code = QisiClimateBridge.resolveVentCombination(mid, low, up);
            if (code < 0) {
                lastError = QisiClimateBridge.i18n("climate.error.vents_combination");
                return false;
            }
            anyExecuted = true;
            if (!setVentMode(ctx, code)) {
                lastError = QisiClimateBridge.i18n("climate.error.rejected");
                return false;
            }
        }
        if (!anyExecuted) {
            return false;
        }
        lastError = "";
        return true;
    }

    // ---- 实时读取 ----

    /** 读取原车空调快照并折成 Ultra 车道 iid 表（与 VehicleStateResponder.liveClimateValues 同结构）。 */
    public static Map<Object, Object> readLiveClimateIids(Context ctx) {
        Map<Object, Object> v = new LinkedHashMap<>();
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            return v;
        }
        int on = t.readIntZone(TX_GET_AC_STATE, ZONE_DRIVER);
        if (on == 0 || on == 1) {
            Boolean onVal = Boolean.valueOf(on == 1);
            v.put(514L, onVal);
            v.put(515L, onVal);
        }
        int auto = t.readIntZone(TX_GET_AUTO_MODE, ZONE_DRIVER);
        if (auto == 0 || auto == 1) {
            v.put(530L, Boolean.valueOf(auto == 1));
        }
        int sync = t.readIntZone(TX_GET_ZONE_SYNC, ZONE_DRIVER);
        if (sync == 0 || sync == 1) {
            v.put(538L, Boolean.valueOf(sync == 1));
        }
        int recirc = t.readIntNoArg(TX_GET_FRSREC_MODE);
        if (recirc == 1 || recirc == 2) {
            v.put(528L, Boolean.valueOf(recirc == 2));
        }
        int fan = t.readIntZone(TX_GET_AC_VOLUME, ZONE_DRIVER);
        if (fan >= 0 && fan <= 7) {
            v.put(525L, Long.valueOf(fan));
            v.put(524L, Boolean.valueOf(fan > 0));
        }
        int front = t.readIntNoArg(TX_GET_AC_DEFOG);
        if (front == 0 || front == 1) {
            v.put(541L, Long.valueOf(front));
        }
        int rear = t.readIntNoArg(TX_GET_REAR_HEAT);
        if (rear == 0 || rear == 1) {
            v.put(545L, Long.valueOf(rear));
        }
        float driver = t.readFloatZone(TX_GET_AC_TEMPERATURE, ZONE_DRIVER);
        if (!Float.isNaN(driver) && driver >= 15.0f && driver <= 35.0f) {
            v.put(520L, Double.valueOf(driver));
        }
        float passenger = t.readFloatZone(TX_GET_AC_TEMPERATURE, ZONE_PASSENGER);
        if (!Float.isNaN(passenger) && passenger >= 15.0f && passenger <= 35.0f) {
            v.put(534L, Double.valueOf(passenger));
        }
        int vent = t.readIntZone(TX_GET_AC_BLOW_MODE, ZONE_DRIVER);
        if (vent >= 1 && vent <= 7) {
            v.put(549L, Boolean.valueOf(vent == 2 || vent == 4 || vent == 6 || vent == 7));
            v.put(559L, Boolean.valueOf(vent >= 3 && vent <= 6));
        }
        int driverSeat = t.readIntZone(TX_GET_SEAT_HEAT_LEVEL, ZONE_DRIVER);
        if (driverSeat >= 0 && driverSeat <= 3) {
            v.put(1026L, Long.valueOf(driverSeat));
            v.put(1027L, Boolean.valueOf(driverSeat > 0));
        }
        int passengerSeat = t.readIntZone(TX_GET_SEAT_HEAT_LEVEL, ZONE_PASSENGER);
        if (passengerSeat >= 0 && passengerSeat <= 3) {
            v.put(1030L, Long.valueOf(passengerSeat));
            v.put(1031L, Boolean.valueOf(passengerSeat > 0));
        }
        return v;
    }

    /** 读取原车空调快照并折成 Ultra 周期上报的公开字典（键名与 QisiClimateBridge.buildQisiState 完全一致）。 */
    public static Map<String, Object> readPublicClimateValues(Context ctx) {
        ensureBindIfNeeded(ctx);
        Transport t = activeTransport();
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("source", "hq");
        state.put("available", Boolean.FALSE);
        if (!t.isAvailable()) {
            state.put("lastError", lastError == null ? "" : lastError);
            return state;
        }
        int on = t.readIntZone(TX_GET_AC_STATE, ZONE_DRIVER);
        if (on == 0 || on == 1) {
            Boolean onVal = Boolean.valueOf(on == 1);
            state.put("on", onVal);
            state.put("ac", onVal);
        }
        int auto = t.readIntZone(TX_GET_AUTO_MODE, ZONE_DRIVER);
        if (auto == 0 || auto == 1) {
            state.put("auto", Boolean.valueOf(auto == 1));
        }
        int sync = t.readIntZone(TX_GET_ZONE_SYNC, ZONE_DRIVER);
        if (sync == 0 || sync == 1) {
            state.put("zonesSynced", Boolean.valueOf(sync == 1));
        }
        int front = t.readIntNoArg(TX_GET_AC_DEFOG);
        if (front == 0 || front == 1) {
            state.put("maxDefrost", Boolean.valueOf(front == 1));
            state.put("frontWindowHeating", Integer.valueOf(front));
        }
        int rear = t.readIntNoArg(TX_GET_REAR_HEAT);
        if (rear == 0 || rear == 1) {
            state.put("rearWindowHeating", Integer.valueOf(rear));
        }
        int recirc = t.readIntNoArg(TX_GET_FRSREC_MODE);
        if (recirc == 1 || recirc == 2) {
            state.put("recirculation", Boolean.valueOf(recirc == 2));
        }
        float driver = t.readFloatZone(TX_GET_AC_TEMPERATURE, ZONE_DRIVER);
        if (!Float.isNaN(driver) && driver >= 15.0f && driver <= 35.0f) {
            state.put("driverTargetC", Float.valueOf(driver));
        }
        float passenger = t.readFloatZone(TX_GET_AC_TEMPERATURE, ZONE_PASSENGER);
        if (!Float.isNaN(passenger) && passenger >= 15.0f && passenger <= 35.0f) {
            state.put("passengerTargetC", Float.valueOf(passenger));
        }
        int fan = t.readIntZone(TX_GET_AC_VOLUME, ZONE_DRIVER);
        if (fan >= 0 && fan <= 7) {
            state.put("fanLevel", Integer.valueOf(fan));
        }
        int vent = t.readIntZone(TX_GET_AC_BLOW_MODE, ZONE_DRIVER);
        if (vent >= 1 && vent <= 7) {
            state.put("ventMiddle", Boolean.valueOf(vent <= 4));
            state.put("ventLower", Boolean.valueOf(vent >= 3 && vent <= 6));
            state.put("ventUpper", Boolean.valueOf(vent == 2 || vent == 4 || vent == 6 || vent == 7));
        }
        int driverSeat = t.readIntZone(TX_GET_SEAT_HEAT_LEVEL, ZONE_DRIVER);
        if (driverSeat >= 0 && driverSeat <= 3) {
            state.put("driverSeatHeating", Integer.valueOf(driverSeat));
        }
        int passengerSeat = t.readIntZone(TX_GET_SEAT_HEAT_LEVEL, ZONE_PASSENGER);
        if (passengerSeat >= 0 && passengerSeat <= 3) {
            state.put("passengerSeatHeating", Integer.valueOf(passengerSeat));
        }
        state.put("available", Boolean.valueOf(state.size() > 2));
        state.put("lastError", lastError == null ? "" : lastError);
        return state;
    }

    /** HQ 专有校验：在 Qisi 16 键校验基础上放行 driverSeatHeating / passengerSeatHeating（0..3 整数）。 */
    static String validateHqClimateMap(Map<String, ?> map) {
        if (map == null) {
            return null;
        }
        for (int pass = 0; pass < 2; pass++) {
            for (Map.Entry<String, ?> e : map.entrySet()) {
                String key = String.valueOf(e.getKey());
                boolean toggle = "on".equals(key) || "ac".equals(key) || "auto".equals(key)
                        || "zonesSynced".equals(key) || "maxDefrost".equals(key);
                if (toggle != (pass == 0)) {
                    continue;
                }
                Object val = e.getValue();
                if ("driverSeatHeating".equals(key) || "passengerSeatHeating".equals(key)) {
                    if (!(val instanceof Number)) {
                        return QisiClimateBridge.i18n("climate.error.invalid_value", "field", key);
                    }
                    double d = ((Number) val).doubleValue();
                    if (!Double.isFinite(d) || d < 0.0d || d > 3.0d || d != (int) d) {
                        return QisiClimateBridge.i18n("climate.error.invalid_value", "field", key);
                    }
                    continue;
                }
                String err = QisiClimateBridge.validateClimateEntry(key, val);
                if (err != null) {
                    return err;
                }
            }
        }
        return null;
    }

    private static void ensureBindIfNeeded(Context ctx) {
        if (testTransport != null) return;
        if (ctx != null && (remote == null || !remote.isBinderAlive())) {
            ensureBind(ctx);
        }
    }
}
