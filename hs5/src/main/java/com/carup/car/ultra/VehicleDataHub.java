package com.carup.car.ultra;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 车辆数据全局单例——一份原始信号，一处解析校验，多处渲染。
 *
 * 数据流（单向）：
 *   UltraVehicleClient(3110) ─┐
 *   QisiVehicleClient(3092) ──┤→ submit() → 校验 → Snapshot → 分发 → 渲染层
 *   订阅回调(tx3 Binder) ─────┘
 *
 * 渲染消费者（只读 Snapshot，不做数据校验）：
 *   gx1 表盘 / 皮肤页 / 告警浮层 / 信息页 / 胎压页
 */
public final class VehicleDataHub {
    private static final String TAG = "CARUP-VEHHUB";
    private static final long MAX_AGE_MS = UltraVehicleState.MAX_AGE_MS;

    private static volatile VehicleDataHub sInstance;
    private static final Object LOCK = new Object();

    public static VehicleDataHub get() {
        if (sInstance == null) {
            synchronized (LOCK) {
                if (sInstance == null) sInstance = new VehicleDataHub();
            }
        }
        return sInstance;
    }

    private VehicleDataHub() { }

    // ================= Livi 车辆参数 =================

    /** 参照实现 gf.f()（gf.java:301-302）每次构建 Map 时 putAll(nx1.e())；v2 由 UltraClusterWindow 注入 prefs 读值。 */
    private static volatile LiviVehicleSettings livi = LiviVehicleSettings.defaults();

    /** 注入 prefs 读值；null 或未注入时保持默认（= 接通前硬编码）。 */
    public static void setLiviSettings(LiviVehicleSettings s) {
        livi = s != null ? s : LiviVehicleSettings.defaults();
    }

    public static LiviVehicleSettings livi() {
        return livi;
    }

    // ================= 不可变快照 =================

    public static final class Snapshot {
        public final long ts;
        public final boolean live;
        public final int speed, gear, ignition, rangeKm, mileageKm, rpm;
        public final float fuelPct, batteryPct, coolantC, oilC, ambientC;
        public final float tireFL, tireFR, tireRL, tireRR;
        public final boolean doorFL, doorFR, doorRL, doorRR, hood, trunk;
        public final Boolean[] lamps;
        public final boolean nightMode;
        public final String gearLabel;

        Snapshot(long ts, boolean live, int speed, int gear, int ign,
                 int range, int mileage, int rpm,
                 float fuel, float battery, float coolant, float oil, float ambient,
                 float tFL, float tFR, float tRL, float tRR,
                 boolean dFL, boolean dFR, boolean dRL, boolean dRR,
                 boolean hood, boolean trunk, Boolean[] lamps, boolean night) {
            this(ts, live, speed, gear, ign, range, mileage, rpm, fuel, battery, coolant, oil, ambient,
                    tFL, tFR, tRL, tRR, dFL, dFR, dRL, dRR, hood, trunk, lamps, night, null);
        }

        Snapshot(long ts, boolean live, int speed, int gear, int ign,
                 int range, int mileage, int rpm,
                 float fuel, float battery, float coolant, float oil, float ambient,
                 float tFL, float tFR, float tRL, float tRR,
                 boolean dFL, boolean dFR, boolean dRL, boolean dRR,
                 boolean hood, boolean trunk, Boolean[] lamps, boolean night, String gearLabel) {
            this.ts = ts; this.live = live;
            this.speed = speed; this.gear = gear; this.ignition = ign;
            this.rangeKm = range; this.mileageKm = mileage; this.rpm = rpm;
            this.fuelPct = fuel; this.batteryPct = battery;
            this.coolantC = coolant; this.oilC = oil; this.ambientC = ambient;
            this.tireFL = tFL; this.tireFR = tFR; this.tireRL = tRL; this.tireRR = tRR;
            this.doorFL = dFL; this.doorFR = dFR; this.doorRL = dRL; this.doorRR = dRR;
            this.hood = hood; this.trunk = trunk;
            this.lamps = lamps; this.nightMode = night;
            this.gearLabel = gearLabel;
        }

        public boolean fresh() {
            long age = SystemClock.elapsedRealtime() - ts;
            return age >= 0 && age < MAX_AGE_MS;
        }
        public boolean hasSpeed() { return speed != UltraVehicleState.NA; }
        public boolean hasFuel() { return !Float.isNaN(fuelPct); }
        public boolean hasBattery() { return !Float.isNaN(batteryPct); }
        public boolean hasRpm() { return rpm != UltraVehicleState.NA; }
        public String gearText() {
            if (gearLabel != null && !gearLabel.isEmpty()) {
                return gearLabel;
            }
            // 参照实现 af（字节码 200-235）：0 → P，1..8 → 挡位数字，其余无效
            if (gear >= 101 && gear <= 109) {
                return String.valueOf(gear - 100);
            }
            if (gear == 0) {
                return "P";
            }
            if (gear >= 1 && gear <= 8) {
                return String.valueOf(gear);
            }
            return "—";
        }
        /** 任一灯亮（红色优先）。 */
        public boolean anyLampOn() {
            if (lamps == null) return false;
            for (Boolean b : lamps) if (Boolean.TRUE.equals(b)) return true;
            return false;
        }
        /** 任一红色灯亮。 */
        public boolean anyRedLampOn() {
            if (lamps == null) return false;
            for (int i = 0; i < lamps.length && i < UltraVehicleState.LAMP_RED.length; i++) {
                if (Boolean.TRUE.equals(lamps[i]) && UltraVehicleState.LAMP_RED[i]) return true;
            }
            return false;
        }
    }

    // ================= 监听器 =================

    public interface Listener {
        void onVehicleUpdate(Snapshot s);
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Snapshot snapshot;
    /** 最近一帧通过新鲜度校验的原始信号（经 UltraSignalCarry 补齐沿用值，分组采样时刻已填）。 */
    private volatile UltraVehicleState lastState;
    /** 按组沿用上次有效值（参照实现 tk.d 语义）。 */
    private final UltraSignalCarry carry = new UltraSignalCarry();

    // ================= 唯一写入入口 =================

    /** 车辆客户端/订阅回调写入（校验+快照+分发一步完成）。 */
    public void submit(UltraVehicleState s) {
        if (s == null) return;
        long now = System.currentTimeMillis();
        if (!s.freshLive(now)) return;
        // 渲染层拿到的 Snapshot 仍按原帧算（快组口径不变）；gauges 表读的 lastState 换成补齐帧
        lastState = carry.apply(s, now);
        publish(s, -1);
    }

    /**
     * 仍在有效期内的最近一帧原始信号，过期返回 null。
     * 供 UltraVehicleMapper.buildGaugesValues 组参照实现 gf.f() 同构的 gauges 表（参照实现每秒直接读 d84.f()）。
     */
    public UltraVehicleState lastState() {
        UltraVehicleState s = lastState;
        return s != null && s.freshLive(System.currentTimeMillis()) ? s : null;
    }

    /**
     * 最近一帧（已按组沿用上次有效值），不做整体过期判断——
     * 快组过期后温度组 / 慢变组可能还在有效期内，由 UltraVehicleMapper.buildGaugesValues 逐组判断。
     * 没有提交过是 null。
     */
    public UltraVehicleState lastTieredState() {
        return lastState;
    }

    /**
     * {@link #lastTieredState} 过一遍与 {@link #snapshot()} 相同的字段范围校验
     * （油量 0..100、转速 &lt; 10000 等），字段含义同 Snapshot；整体是否可用不在这里判，调用方按字段所属的组
     * 看 {@link UltraVehicleState#freshLive} / {@link UltraVehicleState#slowFresh}。没有提交过是 null。
     */
    public Snapshot tieredSnapshot() {
        UltraVehicleState s = lastState;
        return s != null && s.live ? validate(s, -1) : null;
    }

    private void publish(UltraVehicleState s, long demoPhase) {
        try {
            Snapshot snap = validate(s, demoPhase);
            snapshot = snap;
            main.post(() -> {
                if (snapshot != snap || !snap.fresh()) return;
                for (Listener l : listeners) {
                    try { l.onVehicleUpdate(snap); } catch (Throwable ignored) { }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "submit fail: " + t.getClass().getSimpleName());
        }
    }

    // ================= 校验（唯一校验点） =================

    private Snapshot validate(UltraVehicleState s, long demoPhase) {
        boolean gearOk = (s.gear >= 0 && s.gear <= 10)
                || (s.gear >= 101 && s.gear <= 109)
                || (s.gearText != null && !s.gearText.isEmpty());
        return new Snapshot(
                SystemClock.elapsedRealtime() - s.sampleAgeMs(System.currentTimeMillis()), s.live,
                (s.speed >= 0 && s.speed <= 400) ? s.speed : UltraVehicleState.NA,
                gearOk ? s.gear : UltraVehicleState.NA,
                s.ignition,
                s.range, s.mileage,
                (s.rpm >= 0 && s.rpm < 10000) ? s.rpm : UltraVehicleState.NA,
                (s.fuel >= 0 && s.fuel <= 100) ? (float) s.fuel : Float.NaN,
                (s.battery >= 0 && s.battery <= 100) ? (float) s.battery : Float.NaN,
                (s.coolantTempC > -40 && s.coolantTempC < 150) ? s.coolantTempC : Float.NaN,
                (s.oilTempC > -40 && s.oilTempC < 200) ? s.oilTempC : Float.NaN,
                (s.ambientTempC > -40 && s.ambientTempC < 90) ? s.ambientTempC : Float.NaN,
                s.tireFrontLeft, s.tireFrontRight, s.tireRearLeft, s.tireRearRight,
                demoPhase >= 0 ? demoPhase == 0 : UltraVehicleClient.lastFl, demoPhase >= 0 ? demoPhase == 1 : UltraVehicleClient.lastFr,
                demoPhase >= 0 ? demoPhase == 2 : UltraVehicleClient.lastRl, demoPhase >= 0 ? demoPhase == 3 : UltraVehicleClient.lastRr,
                demoPhase >= 0 ? demoPhase == 4 : UltraVehicleClient.lastHood, demoPhase >= 0 ? demoPhase == 5 : UltraVehicleClient.lastTrunk,
                s.lamps != null ? s.lamps.clone() : null,
                s.nightMode == 1,
                s.gearText);
    }

    // ================= 演示数据（平板/调试环境，走同一管道保证一致性） =================

    private long demoStartMs;

    /**
     * 演示模式：生成模拟 UltraVehicleState 并提交（走同一 validate/Snapshot/分发管道）。
     * 平板上无车辆服务时调用——渲染层无需区分真值/演示，统一从 Hub 消费。
     */
    public void submitDemo() {
        if (demoStartMs == 0) demoStartMs = SystemClock.elapsedRealtime();
        long elapsed = SystemClock.elapsedRealtime() - demoStartMs;

        UltraVehicleState demo = new UltraVehicleState(
                false, demoSpeed(elapsed), 65, 480, 12580, 8, 1,
                1, 24f, 35, 0, 1, 0, 3, 80, UltraVehicleState.NA, UltraVehicleState.NA,
                245f, 243f, 241f, 244f,
                92f, 88f, 23f,               // oil/coolant/ambient
                0,                            // nightMode
                demoRpm(elapsed),             // rpm
                "DEMO", System.currentTimeMillis());
        // 故障灯演示（多个同时亮——展示"3个故障同时显示"效果）
        demo.initLamps();
        if (demo.lamps != null) {
            long phase = (elapsed / 6000L) % 4L; // 6s 一组
            if (phase == 0) { // 第一组：安全带 + 胎压 + FCW
                demo.lamps[15] = true; demo.lamps[8] = true; demo.lamps[11] = true;
            } else if (phase == 1) { // 第二组：LDW + BSD + 低油量
                demo.lamps[12] = true; demo.lamps[13] = true; demo.lamps[21] = true;
            } else if (phase == 2) { // 第三组：车门 + 引擎盖 + 后备箱
                demo.lamps[17] = true; demo.lamps[18] = true; demo.lamps[19] = true;
            }
            // phase 3：全灭（正常态）
        }
        // 门/盖/尾箱演示（周期轮换：左前门→右前门→左后门→右后门→引擎盖→尾箱）
        long doorPhase = (elapsed / 4000L) % 6L;
        publish(demo, doorPhase);

    }

    /** 演示速度：0→120→0 循环扫针（30s 周期）。 */
    private static int demoSpeed(long elapsedMs) {
        float t = (elapsedMs % 30000f) / 30000f;
        float f = t < 0.5f ? t * 2f : (1f - t) * 2f;
        return Math.round(f * 120f);
    }

    /** 演示转速：800→4500→800 循环（20s 周期）。 */
    private static int demoRpm(long elapsedMs) {
        float t = (elapsedMs % 20000f) / 20000f;
        float f = t < 0.5f ? t * 2f : (1f - t) * 2f;
        return Math.round(800f + f * 3700f);
    }

    // ================= 渲染层读取 =================

    public Snapshot snapshot() {
        Snapshot s = snapshot;
        return (s != null && s.fresh()) ? s : null;
    }

    /** gx1 c0 兼容 Map（一次构建，多处消费）。含车辆数据 + CarPlay 导航。 */
    public Map<String, Object> c0() {
        Snapshot s = snapshot();
        Map<String, Object> d = new ConcurrentHashMap<>();
        // 对齐参照实现 gf.f() putAll(nx1.e())（nx1.java:115）——量程/单位从 hqplay_livi_vehicle 读。
        // 这 7 个键不依赖车辆快照（参照实现 nx1.e() 同理），所以放在「没有快照就返回」之前：
        // 首个车辆快照到达前，仪表视图也要拿到设置值而不是构造默认值。
        LiviVehicleSettings lv = livi;
        d.put("maxSpeedKph", lv.maxSpeedKph);
        d.put("speedScaleStep", lv.speedScaleStep);
        d.put("rpmMax", (float) lv.rpmMax);
        d.put("redlineRpm", (float) lv.redlineRpm);
        d.put("speedUnit", lv.speedUnit);
        d.put("temperatureUnit", lv.temperatureUnit);
        d.put("carType", lv.carType);
        if (s == null) return d;
        if (s.hasSpeed()) {
            d.put("speedKph", (float) s.speed);
            d.put("speedKmh", (float) s.speed);
        }
        if (s.gear != UltraVehicleState.NA) d.put("gear", s.gearText());
        if (s.hasFuel()) d.put("fuelPct", s.fuelPct);
        if (s.hasBattery()) d.put("batteryPct", s.batteryPct);
        if (s.rangeKm != UltraVehicleState.NA) d.put("rangeKm", (float) s.rangeKm);
        if (s.mileageKm != UltraVehicleState.NA) d.put("odometerKm", (float) s.mileageKm);
        if (!Float.isNaN(s.coolantC)) d.put("coolantC", s.coolantC);
        if (!Float.isNaN(s.oilC)) d.put("oilC", s.oilC);
        if (!Float.isNaN(s.ambientC)) d.put("ambientC", s.ambientC);
        if (s.hasRpm()) d.put("rpm", (float) s.rpm);
        d.put("nightMode", s.nightMode);
        // CarPlay 导航（从 CarPlayDataHub 读取——统一数据源）
        CarPlayDataHub.NavSnapshot nav = CarPlayDataHub.get().nav();
        if (nav != null && nav.active) {
            d.put("navRoad", nav.road);
            d.put("navDistance", nav.distanceText());
            // 参照实现 maneuverText()：Apple 转向类型 → 中文说明 + 图标名（TurnLeft/TurnRight/…）
            String[] maneuver = maneuverText(nav.maneuverType);
            if (maneuver[0] != null) {
                d.put("navManeuver", maneuver[0]);
            }
            if (maneuver[1] != null) {
                d.put("navIcon", maneuver[1]);
            }
            if (!nav.timeText().isEmpty()) d.put("navTimeLeft", nav.timeText());
            if (!nav.remainingText().isEmpty()) {
                d.put("navDestinationDistance", nav.remainingText());
            }
        } else {
            d.put("navRoad", "");
            d.put("navDistance", "");
        }
        return d;
    }

    /** 参照实现 UltraClusterWindow.maneuverText()：返回 {中文说明, 图标名}。 */
    static String[] maneuverText(int type) {
        switch (type) {
            case 1: return new String[]{"左转", "TurnLeft"};
            case 2: return new String[]{"右转", "TurnRight"};
            case 3: return new String[]{"稍向左", "TurnSlightLeft"};
            case 4: return new String[]{"稍向右", "TurnSlightRight"};
            case 5:
            case 6:
            case 7:
            case 11:
            case 12: return new String[]{"直行", "Straight"};
            case 8: return new String[]{"掉头", "UturnLeft"};
            case 9: return new String[]{"靠左行驶", "MergeLeft"};
            case 10: return new String[]{"靠右行驶", "MergeRight"};
            case 13:
            case 20:
            case 22: return new String[]{"左转进入", "TurnLeft"};
            case 14:
            case 21:
            case 23: return new String[]{"右转进入", "TurnRight"};
            case 24:
            case 25:
            case 27: return new String[]{"驶入道路", "AltRoute"};
            case 47: return new String[]{"左侧驶出", "ExitLeft"};
            case 48: return new String[]{"右侧驶出", "ExitRight"};
            default: return new String[]{null, null};
        }
    }

    // ================= 订阅 =================

    public void subscribe(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void unsubscribe(Listener l) { listeners.remove(l); }
}
