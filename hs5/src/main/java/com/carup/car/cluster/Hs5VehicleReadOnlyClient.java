package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;

import com.carup.car.ultra.VehicleDataHub;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 1:1 port of reference implementation Q0.java + P0.java read-only HQVehicleService client.
 * Performs strictly read-only Binder queries (zero write transactions).
 */
public final class Hs5VehicleReadOnlyClient implements AutoCloseable {

    public static final String HQ_PKG = "com.faw.hqzl3.hqvehicleservice";
    public static final String HQ_CLS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    public static final String HQ_DESC = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    public static final int[] DOOR_MASKS = {1, 4, 16, 64};
    public static final String[] ZONE_NAMES = {"左前", "右前", "左后", "右后"};
    public static final String CSV_HEADER =
            "time,ign,gear,speed,remain_mileage,remain_fuel,total_mileage,"
                    + "doors,belts,tire_status,tire_pressure,windows,sunroof,trunk,bms,fcw,aeb,event\n";

    public static final class ReadOnlySnapshot {
        public long timestampMs = System.currentTimeMillis();
        public boolean fromHqBinder;

        // Driving / energy (Q0.java lines 81-102)
        public int ign = Integer.MIN_VALUE;           // TX 74
        public int gear = Integer.MIN_VALUE;          // TX 77
        public int speed = Integer.MIN_VALUE;         // TX 78
        public int battery = Integer.MIN_VALUE;       // TX 72
        public int remainMileage = Integer.MIN_VALUE; // TX 73
        public int remainElectric = Integer.MIN_VALUE;// TX 94
        public int totalMileage = Integer.MIN_VALUE;  // TX 95
        public float avgFuel = Float.NaN;             // TX 96
        public int remainFuel = Integer.MIN_VALUE;    // TX 106

        // Safety / warnings (Q0.java lines 103-110)
        public int bms = Integer.MIN_VALUE;           // TX 79
        public int fcw = Integer.MIN_VALUE;           // TX 80
        public int aeb = Integer.MIN_VALUE;           // TX 81
        public int brake = Integer.MIN_VALUE;         // TX 82
        public int dsm = Integer.MIN_VALUE;           // TX 92
        public int fatigue = Integer.MIN_VALUE;       // TX 107
        public int bsd = Integer.MIN_VALUE;           // TX 110
        public int ldw = Integer.MIN_VALUE;           // TX 112

        // Closure & chassis arrays (i = 0..3: 左前, 右前, 左后, 右后)
        public final int[] doors = initInt4();        // TX 76(DOOR_MASKS[i])
        public final int[] seatbelts = initInt4();    // TX 75(i)
        public final int[] tireStatus = initInt4();   // TX 97(i)
        public final float[] tirePressure = {Float.NaN, Float.NaN, Float.NaN, Float.NaN}; // TX 98(i)
        public final int[] windows = initInt4();      // TX 114(i)

        // Roof / trunk / climate / ambient / comfort
        public int trunk = Integer.MIN_VALUE;         // TX 103
        public int sunroof = Integer.MIN_VALUE;       // TX 118
        public int sunshade = Integer.MIN_VALUE;      // TX 122
        public int pm25 = Integer.MIN_VALUE;          // TX 61
        public int acOn = Integer.MIN_VALUE;          // TX 41(0)
        public float acTemp = Float.NaN;              // TX 44(0)
        public int acFan = Integer.MIN_VALUE;         // TX 46(0)
        public int acMode = Integer.MIN_VALUE;        // TX 48(0)
        public int rearDefog = Integer.MIN_VALUE;     // TX 124

        public int ambientSwitch = Integer.MIN_VALUE;     // TX 164(0)
        public int ambientBrightness = Integer.MIN_VALUE; // TX 166(0)
        public int ambientRhythm = Integer.MIN_VALUE;     // TX 168
        public int ambientColor = Integer.MIN_VALUE;      // TX 170(0)
        public int steeringHeat = Integer.MIN_VALUE;      // TX 187(0)
        public int soundEffect = Integer.MIN_VALUE;       // TX 211

        // Front seats (i = 0..1: 左前, 右前)
        public final int[] seatHeatA = {Integer.MIN_VALUE, Integer.MIN_VALUE};     // TX 171(i)
        public final int[] seatHeatB = {Integer.MIN_VALUE, Integer.MIN_VALUE};     // TX 172(i)
        public final int[] seatVentA = {Integer.MIN_VALUE, Integer.MIN_VALUE};     // TX 175(i)
        public final int[] seatVentB = {Integer.MIN_VALUE, Integer.MIN_VALUE};     // TX 176(i)
        public final int[] seatMassageA = {Integer.MIN_VALUE, Integer.MIN_VALUE};  // TX 179(i)
        public final int[] seatMassageB = {Integer.MIN_VALUE, Integer.MIN_VALUE};  // TX 181(i)
        public final int[] seatMassageC = {Integer.MIN_VALUE, Integer.MIN_VALUE};  // TX 183(i)

        private static int[] initInt4() {
            return new int[]{Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        }

        public static boolean isValidInt(int v) {
            return v != Integer.MIN_VALUE && v > -65000;
        }

        public static String fmtInt(int v) {
            return isValidInt(v) ? String.valueOf(v) : "N/A";
        }

        public static String fmtFloat(float f) {
            return (Float.isNaN(f) || f <= -65000f) ? "N/A" : String.format(Locale.ROOT, "%.1f", f);
        }

        public static String fmtIntZones(int[] arr) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(arr.length, ZONE_NAMES.length); i++) {
                if (i > 0) sb.append("  ");
                sb.append(ZONE_NAMES[i]).append('=').append(fmtInt(arr[i]));
            }
            return sb.toString();
        }

        public static String fmtFloatZones(float[] arr) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(arr.length, ZONE_NAMES.length); i++) {
                if (i > 0) sb.append("  ");
                sb.append(ZONE_NAMES[i]).append('=').append(fmtFloat(arr[i]));
            }
            return sb.toString();
        }

        public String stateSignature() {
            return ign + "|" + gear + "|" + speed + "|" + trunk + "|"
                    + Arrays.toString(doors) + "|" + Arrays.toString(seatbelts) + "|"
                    + Arrays.toString(tireStatus) + "|" + bms + "|" + fcw + "|" + aeb;
        }

        /**
         * Exact reference implementation P0.f() ignition-off exit reminder thresholds:
         *  windows[i] > 1, sunroof > 1, trunk > 0, doors[i] > 0 (ignoring sentinel negative values).
         */
        public String buildExitWarning() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(windows.length, ZONE_NAMES.length); i++) {
                if (isValidInt(windows[i]) && windows[i] > 1) {
                    appendToken(sb, ZONE_NAMES[i] + "窗=" + windows[i]);
                }
            }
            if (isValidInt(sunroof) && sunroof > 1) {
                appendToken(sb, "天窗=" + sunroof);
            }
            if (isValidInt(trunk) && trunk > 0) {
                appendToken(sb, "后备箱=" + trunk);
            }
            for (int i = 0; i < Math.min(doors.length, ZONE_NAMES.length); i++) {
                if (isValidInt(doors[i]) && doors[i] > 0) {
                    appendToken(sb, ZONE_NAMES[i] + "门=" + doors[i]);
                }
            }
            return sb.toString();
        }

        public String formatSummary() {
            String timeStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                    .format(new Date(timestampMs));
            return "更新 " + timeStr
                    + "\nIGN=" + fmtInt(ign)
                    + "  挡位=" + fmtInt(gear)
                    + "  车速=" + fmtInt(speed) + " km/h"
                    + "\n剩余里程=" + fmtInt(remainMileage)
                    + "  剩余油量=" + fmtInt(remainFuel)
                    + "  总里程=" + fmtInt(totalMileage)
                    + "\n电量=" + fmtInt(battery)
                    + "  剩余电量=" + fmtInt(remainElectric)
                    + "  平均油耗=" + fmtFloat(avgFuel)
                    + "\n车门: " + fmtIntZones(doors) + "  后备箱=" + fmtInt(trunk)
                    + "\n安全带: " + fmtIntZones(seatbelts)
                    + "\n轮胎状态: " + fmtIntZones(tireStatus)
                    + "\n轮胎压力: " + fmtFloatZones(tirePressure)
                    + "\n警示原始值 BMS=" + fmtInt(bms)
                    + " FCW=" + fmtInt(fcw)
                    + " AEB=" + fmtInt(aeb)
                    + " 制动=" + fmtInt(brake)
                    + " DSM=" + fmtInt(dsm)
                    + " 疲劳=" + fmtInt(fatigue)
                    + " BSD=" + fmtInt(bsd)
                    + " LDW=" + fmtInt(ldw);
        }

        public String formatComfortDetail() {
            StringBuilder sb = new StringBuilder();
            sb.append("四窗位置: ").append(fmtIntZones(windows));
            sb.append("\n天窗=").append(fmtInt(sunroof)).append("  遮阳帘=").append(fmtInt(sunshade));
            sb.append("\n空调=").append(fmtInt(acOn))
                    .append("  温度=").append(fmtFloat(acTemp))
                    .append("  风量=").append(fmtInt(acFan))
                    .append("  模式=").append(fmtInt(acMode));
            sb.append("\nPM2.5=").append(fmtInt(pm25))
                    .append("  后风挡加热=").append(fmtInt(rearDefog)).append('\n');
            for (int i = 0; i < 2; i++) {
                sb.append(i == 0 ? "左前座椅: " : "右前座椅: ")
                        .append("加热=").append(fmtInt(seatHeatA[i])).append('/').append(fmtInt(seatHeatB[i]))
                        .append(" 通风=").append(fmtInt(seatVentA[i])).append('/').append(fmtInt(seatVentB[i]))
                        .append(" 按摩=").append(fmtInt(seatMassageA[i])).append('/')
                        .append(fmtInt(seatMassageB[i])).append('/')
                        .append(fmtInt(seatMassageC[i])).append('\n');
            }
            sb.append("方向盘加热=").append(fmtInt(steeringHeat))
                    .append("  氛围灯=").append(fmtInt(ambientSwitch)).append('/')
                    .append(fmtInt(ambientBrightness)).append('/').append(fmtInt(ambientColor))
                    .append("  音乐律动=").append(fmtInt(ambientRhythm))
                    .append("  环境音效=").append(fmtInt(soundEffect));
            return sb.toString();
        }

        public String toCsvRow(String event) {
            String timeStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                    .format(new Date(timestampMs));
            return csvQuote(timeStr) + ','
                    + fmtInt(ign) + ','
                    + fmtInt(gear) + ','
                    + fmtInt(speed) + ','
                    + fmtInt(remainMileage) + ','
                    + fmtInt(remainFuel) + ','
                    + fmtInt(totalMileage) + ','
                    + csvQuote(Arrays.toString(doors)) + ','
                    + csvQuote(Arrays.toString(seatbelts)) + ','
                    + csvQuote(Arrays.toString(tireStatus)) + ','
                    + csvQuote(Arrays.toString(tirePressure)) + ','
                    + csvQuote(Arrays.toString(windows)) + ','
                    + fmtInt(sunroof) + ','
                    + fmtInt(trunk) + ','
                    + fmtInt(bms) + ','
                    + fmtInt(fcw) + ','
                    + fmtInt(aeb) + ','
                    + csvQuote(event == null ? "sample" : event) + '\n';
        }

        public static ReadOnlySnapshot unavailableNa() {
            ReadOnlySnapshot snap = new ReadOnlySnapshot();
            snap.fromHqBinder = false;
            snap.timestampMs = System.currentTimeMillis();
            return snap;
        }

        public static ReadOnlySnapshot fromFallbackHub(VehicleDataHub.Snapshot s) {
            ReadOnlySnapshot snap = new ReadOnlySnapshot();
            snap.fromHqBinder = false;
            if (s == null) {
                return snap;
            }
            snap.timestampMs = System.currentTimeMillis();
            snap.ign = s.ignition;
            snap.gear = s.gear;
            snap.speed = s.speed;
            snap.remainMileage = s.rangeKm;
            snap.totalMileage = s.mileageKm;
            if (!Float.isNaN(s.fuelPct)) snap.remainFuel = Math.round(s.fuelPct);
            if (!Float.isNaN(s.batteryPct)) snap.battery = Math.round(s.batteryPct);
            snap.doors[0] = s.doorFL ? 1 : 0;
            snap.doors[1] = s.doorFR ? 1 : 0;
            snap.doors[2] = s.doorRL ? 1 : 0;
            snap.doors[3] = s.doorRR ? 1 : 0;
            snap.trunk = s.trunk ? 1 : 0;
            snap.tirePressure[0] = s.tireFL;
            snap.tirePressure[1] = s.tireFR;
            snap.tirePressure[2] = s.tireRL;
            snap.tirePressure[3] = s.tireRR;
            return snap;
        }

        private static void appendToken(StringBuilder sb, String item) {
            if (sb.length() > 0) sb.append('、');
            sb.append(item);
        }

        private static String csvQuote(String s) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
    }

    private final Context appContext;
    private volatile IBinder remoteBinder;
    private volatile boolean bound;
    /** 每次新绑定换一个新的（参照实现 da4.onServiceDisconnected 同款），断连后重连不会再被旧的闩立即放行。 */
    private volatile CountDownLatch bindLatch = new CountDownLatch(1);
    /** 参照实现 Q0.java:33：b.await(5, SECONDS)。v2 改前 3 秒。 */
    static final long BIND_WAIT_MS = 5_000L;
    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            remoteBinder = service;
            bindLatch.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            remoteBinder = null;
        }

        @Override
        public void onBindingDied(ComponentName name) {
            remoteBinder = null;
        }

        @Override
        public void onNullBinding(ComponentName name) {
            // 参照实现 ServiceConnectionC0012g.java:46-51（O0 一路）—— 清 binder、标记未绑定、
            // 放行等待。v2 改前没有这个回调，只能干等满 3 秒才返回失败。
            remoteBinder = null;
            bound = false;
            bindLatch.countDown();
        }
    };

    public Hs5VehicleReadOnlyClient(Context context) {
        this.appContext = context != null ? context.getApplicationContext() : null;
    }

    public boolean connectSync() {
        if (remoteBinder != null && remoteBinder.isBinderAlive()) {
            return true;
        }
        if (appContext == null) {
            return false;
        }
        try {
            CountDownLatch latch = bindLatch;
            if (!bound) {
                Intent intent = new Intent(HQ_CLS).setComponent(new ComponentName(HQ_PKG, HQ_CLS));
                latch = new CountDownLatch(1);
                bindLatch = latch;
                bound = appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE);
                if (!bound) {
                    return false;
                }
            }
            if (remoteBinder == null) {
                latch.await(BIND_WAIT_MS, TimeUnit.MILLISECONDS);
            }
            return remoteBinder != null && remoteBinder.isBinderAlive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public ReadOnlySnapshot readSnapshot() {
        IBinder b = remoteBinder;
        if (b == null || !b.isBinderAlive()) {
            if (!connectSync()) {
                return null;
            }
            b = remoteBinder;
        }
        return readFromBinder(b);
    }

    public static ReadOnlySnapshot readFromBinder(IBinder b) {
        if (b == null || !b.isBinderAlive()) {
            return null;
        }
        ReadOnlySnapshot s = new ReadOnlySnapshot();
        s.timestampMs = System.currentTimeMillis();
        s.fromHqBinder = true;

        s.ign = txInt(b, 74, null);
        s.gear = txInt(b, 77, null);
        s.speed = txInt(b, 78, null);
        s.battery = txInt(b, 72, null);
        s.remainMileage = txInt(b, 73, null);
        s.remainElectric = txInt(b, 94, null);
        s.totalMileage = txInt(b, 95, null);
        s.avgFuel = txFloat(b, 96, null);
        txInt(b, 99, null); // reference implementation probe parity (ignored result)
        s.remainFuel = txInt(b, 106, null);

        s.bms = txInt(b, 79, null);
        s.fcw = txInt(b, 80, null);
        s.aeb = txInt(b, 81, null);
        s.brake = txInt(b, 82, null);
        s.dsm = txInt(b, 92, null);
        s.fatigue = txInt(b, 107, null);
        s.bsd = txInt(b, 110, null);
        s.ldw = txInt(b, 112, null);

        s.trunk = txInt(b, 103, null);
        s.sunroof = txInt(b, 118, null);
        s.sunshade = txInt(b, 122, null);
        s.pm25 = txInt(b, 61, null);
        s.acOn = txInt(b, 41, 0);
        s.acTemp = txFloat(b, 44, 0);
        s.acFan = txInt(b, 46, 0);
        s.acMode = txInt(b, 48, 0);
        s.rearDefog = txInt(b, 124, null);

        s.ambientSwitch = txInt(b, 164, 0);
        s.ambientBrightness = txInt(b, 166, 0);
        s.ambientRhythm = txInt(b, 168, null);
        s.ambientColor = txInt(b, 170, 0);
        s.steeringHeat = txInt(b, 187, 0);
        s.soundEffect = txInt(b, 211, null);

        for (int i = 0; i < 4; i++) {
            s.doors[i] = txInt(b, 76, DOOR_MASKS[i]);
            s.seatbelts[i] = txInt(b, 75, i);
            s.tireStatus[i] = txInt(b, 97, i);
            s.tirePressure[i] = txFloat(b, 98, i);
            s.windows[i] = txInt(b, 114, i);
        }
        for (int i = 0; i < 2; i++) {
            s.seatHeatA[i] = txInt(b, 171, i);
            s.seatHeatB[i] = txInt(b, 172, i);
            s.seatVentA[i] = txInt(b, 175, i);
            s.seatVentB[i] = txInt(b, 176, i);
            s.seatMassageA[i] = txInt(b, 179, i);
            s.seatMassageB[i] = txInt(b, 181, i);
            s.seatMassageC[i] = txInt(b, 183, i);
        }
        return s;
    }

    public static ReadOnlySnapshot readSnapshotOnce(Context ctx) {
        try (Hs5VehicleReadOnlyClient client = new Hs5VehicleReadOnlyClient(ctx)) {
            ReadOnlySnapshot snap = client.readSnapshot();
            if (snap != null) {
                return snap;
            }
        } catch (Throwable ignored) {
        }
        return ReadOnlySnapshot.fromFallbackHub(VehicleDataHub.get().snapshot());
    }

    private static int txInt(IBinder b, int code, Integer arg) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(HQ_DESC);
            if (arg != null) d.writeInt(arg);
            if (!b.transact(code, d, r, 0)) return Integer.MIN_VALUE;
            r.readException();
            return r.dataAvail() >= 4 ? r.readInt() : Integer.MIN_VALUE;
        } catch (Throwable ignored) {
            return Integer.MIN_VALUE;
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    private static float txFloat(IBinder b, int code, Integer arg) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(HQ_DESC);
            if (arg != null) d.writeInt(arg);
            if (!b.transact(code, d, r, 0)) return Float.NaN;
            r.readException();
            return r.dataAvail() >= 4 ? r.readFloat() : Float.NaN;
        } catch (Throwable ignored) {
            return Float.NaN;
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    @Override
    public void close() {
        if (bound && appContext != null) {
            try {
                appContext.unbindService(conn);
            } catch (Throwable ignored) {
            }
        }
        bound = false;
        remoteBinder = null;
    }
}
