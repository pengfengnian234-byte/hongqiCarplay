package com.carup.car.ultra;

/**
 * 只读车辆信号快照。
 *
 * 所有数值均为 3110 HQVehicleService 的原始返回值，字段单位尚待实车校准；
 * NA 表示该次读取失败或服务未提供该字段。不得据此推断单位或进行安全相关决策。
 */
public final class UltraVehicleState {
    public static final int NA = Integer.MIN_VALUE;

    public final boolean live;
    public final int speed;
    public final int fuel;
    public final int range;
    public final int mileage;
    public final int avgFuel;
    public final int ignition;
    public final int acOn;
    public final float acTemp;
    public final int acVolume;
    public final int acBlowMode;
    public final int acAuto;
    public final int acDefog;
    public final int gear;
    /** 参照实现 af.java 对齐：HAL/QISI 原始挡位文案（如 P/R/N/D 或 1..9）；可选。 */
    public String gearText;
    public final int battery;
    public final int electric;
    public final int pm25;
    public final float tireFrontLeft;
    public final float tireFrontRight;
    public final float tireRearLeft;
    public final float tireRearRight;
    /** 3092 HAL 扩展：油温/水温/环境温度，℃。 */
    public final float oilTempC;
    public final float coolantTempC;
    public final float ambientTempC;
    /** 夜间模式（NIGHT_MODE 属性，0=昼 1=夜，NA=未知）。 */
    public final int nightMode;
    /** 转速（3092 HAL ENGINE_RPM，NA=无源）。 */
    public final int rpm;
    public final String note;
    public final long timestampMs;

    /** 车辆告警真值（索引固定：0 刹车 1 安全带 2 胎压告警 3 充电口盖
     *  4 FCW 前碰撞 5 AEB 6 疲劳驾驶 7 LDW 车道偏离 8 BSD 盲区 9 BMS）。
     *  1=告警/激活 0=正常 NA=未知（3110 tx 82/75/97/100/80/81/107/112/110/79；
     *  3092 HAL PARKING_BRAKE_ON 等）。非 final——构造后由客户端填充。 */
    public int[] alarms;

    // ================= 故障告警灯系统（红旗 HS5 告警灯清单） =================
    /** 故障灯状态：true=亮 false=灭 null=不可用（网关未转发）。 */
    public Boolean[] lamps;

    /** 故障灯 lampKey 索引（与 lamps[] 数组一一对应）。 */
    public static final String[] LAMP_KEYS = {
            // 🔥 发动机 ECM 组（红色/黄色高危）
            "MIL",              // 0: MIL 排放故障灯（黄色，闪烁=严重缺火）
            "SVS",              // 1: SVS 发动机系统故障灯（高于MIL，限扭限速）
            "OIL_PRESS",        // 2: 机油压力告警灯（红色，立刻熄火）
            "ENG_TEMP_HIGH",    // 3: 发动机水温过高（红色）
            // 🛞 制动 & 底盘
            "ABS",              // 4: ABS 故障灯（黄色）
            "ESC",              // 5: ESC 车身稳定（常亮=故障，闪烁=介入）
            "BRAKE_SYS",        // 6: 制动总系统告警（红色）
            "EPB_FAULT",        // 7: 电子驻车 EPB 故障（黄色）
            // 🛞 胎压、电源、气囊
            "TPMS",             // 8: 胎压告警灯（黄色）
            "BAT_CHARGE",       // 9: 充电系统故障（红色）
            "SRS_AIRBAG",       // 10: 安全气囊 SRS 故障（红色）
            // 🧠 ADAS 辅助告警
            "FCW",              // 11: 前碰撞预警（黄色）
            "LDW",              // 12: 车道偏离告警（黄色）
            "BSD",              // 13: 盲区监测告警（黄色）
            "DMS_FAULT",        // 14: DMS 驾驶员监测故障（黄色）
            // 🚪 车身 BCM 类
            "SEAT_BELT_DRIVER", // 15: 主驾安全带未系
            "SEAT_BELT_PASS",   // 16: 副驾安全带未系
            "DOOR_OPEN",        // 17: 车门开启告警
            "HOOD_OPEN",        // 18: 引擎盖开启告警
            "TRUNK_OPEN",       // 19: 后备箱开启告警
            // 📌 变速箱
            "TCU_FAULT",        // 20: 变速箱故障灯（黄色，限扭）
            // 📌 其它通用
            "LOW_FUEL",         // 21: 燃油低位告警（黄色）
            "WASH_FLUID",       // 22: 洗涤液液位低（蓝色）
            "LAMP_FAULT",       // 23: 外部灯光故障（黄色）
    };

    /** 故障灯级别：true=红色高危（弹窗强提醒） false=黄色/普通。 */
    public static final boolean[] LAMP_RED = {
            true,  true,  true,  true,   // MIL(黄闪烁红), SVS, OIL_PRESS, ENG_TEMP_HIGH
            false, false, true,  false,  // ABS, ESC, BRAKE_SYS, EPB_FAULT
            false, true,  true,          // TPMS, BAT_CHARGE, SRS_AIRBAG
            false, false, false, false,  // FCW, LDW, BSD, DMS_FAULT
            false, false, false, false, false, // seatbelt/door/hood/trunk
            false,                      // TCU_FAULT
            false, false, false,        // LOW_FUEL, WASH_FLUID, LAMP_FAULT
    };

    /** 故障灯中文名。 */
    public static final String[] LAMP_NAMES = {
            "发动机故障灯", "发动机系统故障", "机油压力低", "水温过高",
            "ABS故障", "车身稳定控制", "制动系统故障", "电子驻车故障",
            "胎压异常", "充电系统故障", "安全气囊故障",
            "前碰撞预警", "车道偏离", "盲区监测", "驾驶员监测故障",
            "主驾安全带未系", "副驾安全带未系", "车门未关", "引擎盖未关", "后备箱未关",
            "变速箱故障",
            "燃油不足", "洗涤液不足", "灯光故障",
    };

    /** 初始化故障灯数组（全 null=不可用）。 */
    public void initLamps() {
        if (lamps == null) {
            lamps = new Boolean[LAMP_KEYS.length];
        }
    }

    public UltraVehicleState(boolean live,
                             int speed,
                             int fuel,
                             int range,
                             int mileage,
                             int avgFuel,
                             int ignition,
                             int acOn,
                             float acTemp,
                             int acVolume,
                             int acBlowMode,
                             int acAuto,
                             int acDefog,
                             int gear,
                             int battery,
                             int electric,
                             int pm25,
                             float tireFrontLeft,
                             float tireFrontRight,
                             float tireRearLeft,
                             float tireRearRight,
                             String note,
                             long timestampMs) {
        this(live, speed, fuel, range, mileage, avgFuel, ignition,
                acOn, acTemp, acVolume, acBlowMode, acAuto, acDefog,
                gear, battery, electric, pm25,
                tireFrontLeft, tireFrontRight, tireRearLeft, tireRearRight,
                Float.NaN, Float.NaN, Float.NaN,
                NA, note, timestampMs);
    }

    public UltraVehicleState(boolean live,
                             int speed,
                             int fuel,
                             int range,
                             int mileage,
                             int avgFuel,
                             int ignition,
                             int acOn,
                             float acTemp,
                             int acVolume,
                             int acBlowMode,
                             int acAuto,
                             int acDefog,
                             int gear,
                             int battery,
                             int electric,
                             int pm25,
                             float tireFrontLeft,
                             float tireFrontRight,
                             float tireRearLeft,
                             float tireRearRight,
                             float oilTempC,
                             float coolantTempC,
                             float ambientTempC,
                             int nightMode,
                             String note,
                             long timestampMs) {
        this(live, speed, fuel, range, mileage, avgFuel, ignition,
                acOn, acTemp, acVolume, acBlowMode, acAuto, acDefog,
                gear, battery, electric, pm25,
                tireFrontLeft, tireFrontRight, tireRearLeft, tireRearRight,
                oilTempC, coolantTempC, ambientTempC, nightMode, NA,
                note, timestampMs);
    }

    public UltraVehicleState(boolean live,
                             int speed,
                             int fuel,
                             int range,
                             int mileage,
                             int avgFuel,
                             int ignition,
                             int acOn,
                             float acTemp,
                             int acVolume,
                             int acBlowMode,
                             int acAuto,
                             int acDefog,
                             int gear,
                             int battery,
                             int electric,
                             int pm25,
                             float tireFrontLeft,
                             float tireFrontRight,
                             float tireRearLeft,
                             float tireRearRight,
                             float oilTempC,
                             float coolantTempC,
                             float ambientTempC,
                             int nightMode,
                             int rpm,
                             String note,
                             long timestampMs) {
        this.live = live;
        this.speed = speed;
        this.fuel = fuel;
        this.range = range;
        this.mileage = mileage;
        this.avgFuel = avgFuel;
        this.ignition = ignition;
        this.acOn = acOn;
        this.acTemp = acTemp;
        this.acVolume = acVolume;
        this.acBlowMode = acBlowMode;
        this.acAuto = acAuto;
        this.acDefog = acDefog;
        this.gear = gear;
        this.battery = battery;
        this.electric = electric;
        this.pm25 = pm25;
        this.tireFrontLeft = tireFrontLeft;
        this.tireFrontRight = tireFrontRight;
        this.tireRearLeft = tireRearLeft;
        this.tireRearRight = tireRearRight;
        this.oilTempC = oilTempC;
        this.coolantTempC = coolantTempC;
        this.ambientTempC = ambientTempC;
        this.nightMode = nightMode;
        this.rpm = rpm;
        this.note = note;
        this.timestampMs = timestampMs;
    }

    public static UltraVehicleState unavailable(String note) {
        return new UltraVehicleState(false, NA, NA, NA, NA, NA, NA, NA, Float.NaN,
                NA, NA, NA, NA, NA, NA, NA, NA, Float.NaN, Float.NaN, Float.NaN, Float.NaN,
                note, System.currentTimeMillis());
    }

    /** 平板/无车辆服务时的演示数据；live=false，界面必须显示“模拟”。 */
    public static UltraVehicleState simulated(long nowMs) {
        double phase = (nowMs % 24000L) / 24000.0d * Math.PI * 2.0d;
        int speed = (int) Math.round(62.0d + 48.0d * Math.sin(phase));
        if (speed < 0) {
            speed = 0;
        }
        return new UltraVehicleState(false, speed, 62, 418, 38123, 79, 1, 1, 22.5f,
                3, 1, 1, 0, 3, 87, 12, 7, 2.4f, 2.5f, 2.3f, 2.6f,
                "simulated", nowMs);
    }

    public static final long MAX_AGE_MS = 1500L;

    // ================= 分组有效期 =================
    /**
     * 分组有效期 = 参照实现逐键 TTL + 轮询余量。参照实现 gf.f() 经 tk.d(key, ttl, …) 取值，取值时同步回源、TTL 只决定
     * 是否重读（gf.java:307-389）：车速 / 挡位 / 点火 / 转速 1000ms（gf.i 的 flag 16）、三处温度 5000ms、
     * 油量 / 电池 / 续航 / 里程 / 胎压 10000ms。v2 是 1s 轮询 + 消费方读最近一帧，相邻两帧间隔恒大于 1000ms，
     * 不留余量的话每轮采样间隙快组都会判过期（车速 / 挡位随推送相位时有时无），所以每组加 {@link #POLL_SKEW_MS}。
     * 快组因此仍是改前的 1500ms，不引入回退。
     */
    public static final long POLL_SKEW_MS = 500L;
    public static final long TTL_FAST_MS = 1000L + POLL_SKEW_MS;
    public static final long TTL_TEMP_MS = 5000L + POLL_SKEW_MS;
    public static final long TTL_SLOW_MS = 10000L + POLL_SKEW_MS;

    /**
     * 分组采样时刻（墙钟 ms，0 = 未填）。由 VehicleDataHub.submit 在补齐沿用值后填写；0 时三个组都按
     * {@link #timestampMs} 算（直接构造的状态三组同龄）。
     */
    public long fastSampleMs;
    public long tempSampleMs;
    public long slowSampleMs;

    /**
     * 参照实现 af.java:26-40 的 HAL 路径把 v * 3.6f 的浮点值直接下发到 speedKph /
     * speedKmh，QISI 路径才是整数。{@link #speed}（int，取整）继续给仪表 / LIVI 等既有消费方，
     * Ultra gauges 表用这个值；NaN = 无浮点值，回退到 speed。
     */
    public float speedKph = Float.NaN;

    /**
     * 参照实现 gf.java:370-373 的 parkingBrake 是独立信号（PARKING_BRAKE_ON），
     * 缺读时下发 null。1 = 拉起 0 = 放开 {@link #NA} = 缺读。{@link #alarms}[0] 缺读记 0，不能当它用。
     */
    public int parkingBrake = NA;

    /** Client samples use wall time. Never renew an old sample on delivery. */
    public long sampleAgeMs(long nowMs) {
        return timestampMs > 0 && timestampMs <= nowMs ? nowMs - timestampMs : Long.MAX_VALUE;
    }

    public boolean freshLive(long nowMs) {
        return live && ageUnder(fastSampleMs, timestampMs, nowMs, TTL_FAST_MS);
    }

    /** 温度组（油温 / 水温 / 环境温度）是否在有效期内。 */
    public boolean tempFresh(long nowMs) {
        return live && ageUnder(tempSampleMs, timestampMs, nowMs, TTL_TEMP_MS);
    }

    /** 慢变组（油量 / 电量 / 续航 / 里程 / 胎压）是否在有效期内。 */
    public boolean slowFresh(long nowMs) {
        return live && ageUnder(slowSampleMs, timestampMs, nowMs, TTL_SLOW_MS);
    }

    /** 任一组仍在有效期内（断流后慢变值比快变值多留几秒）。 */
    public boolean anyFresh(long nowMs) {
        return freshLive(nowMs) || tempFresh(nowMs) || slowFresh(nowMs);
    }

    private static boolean ageUnder(long sampleMs, long frameMs, long nowMs, long ttlMs) {
        long base = sampleMs > 0 ? sampleMs : frameMs;
        return base > 0 && base <= nowMs && nowMs - base < ttlMs;
    }

    public static boolean has(int value) {
        return value != NA;
    }

    public static boolean has(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    public static String format(int value) {
        return has(value) ? String.valueOf(value) : "--";
    }

    public static String format(float value, int digits) {
        if (!has(value)) {
            return "--";
        }
        return String.format(java.util.Locale.US, "%." + digits + "f", value);
    }
}
