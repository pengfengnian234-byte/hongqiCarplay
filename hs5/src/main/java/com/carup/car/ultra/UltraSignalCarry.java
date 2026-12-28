package com.carup.car.ultra;

/**
 * 按组沿用上次有效值（参照实现 tk.d 的语义——键在 TTL 内回旧值，过期才丢）。
 *
 * 参照实现每个信号各带有效期，取值时同步回源；某一次读不到（HAL 状态非 0、binder 抖动）只要上次有效值还在 TTL 内
 * 就照常下发。v2 是帧模型：读不到的键在那一帧里是 NA，改前整表又只看一个 1500ms 的总门控，于是慢变值
 * （油量 / 续航 / 里程 / 水温 / 胎压）跟着车速一起在 1.5 秒内被撤回。
 *
 * 这里在 {@code VehicleDataHub.submit} 入口把每一帧补齐：本帧有值的键更新缓存；没有值的键在自身 TTL 内沿用
 * 上次有效值，否则置 NA。同时填好三组的采样时刻（组内可下发值的最新时刻），供
 * {@link UltraVehicleMapper#buildGaugesValues} 逐组判断新鲜度——断流后快组 1.5s、温度组 5.5s、慢变组 10.5s 过期。
 * 沿用值的真实年龄不会超过自身 TTL（沿用条件保证），组门控按组内最新样本算，所以沿用值最多比参照实现多留
 * 「一帧的跨度」。
 */
final class UltraSignalCarry {

    private static final class Cell {
        long bits;
        long ts;
        boolean has;

        void set(long value, long ts) {
            this.bits = value;
            this.ts = ts;
            this.has = true;
        }

        boolean valid(long nowMs, long ttlMs) {
            return has && nowMs - ts < ttlMs;
        }
    }

    private final Cell speed = new Cell();
    private final Cell speedKph = new Cell();
    private final Cell gear = new Cell();
    private final Cell ignition = new Cell();
    private final Cell rpm = new Cell();
    private final Cell nightMode = new Cell();
    private final Cell parkingBrake = new Cell();
    private final Cell oil = new Cell();
    private final Cell coolant = new Cell();
    private final Cell ambient = new Cell();
    private final Cell fuel = new Cell();
    private final Cell battery = new Cell();
    private final Cell range = new Cell();
    private final Cell mileage = new Cell();
    private final Cell tireFl = new Cell();
    private final Cell tireFr = new Cell();
    private final Cell tireRl = new Cell();
    private final Cell tireRr = new Cell();

    /** 最近一帧补齐后的结果；从未提交过是 null。 */
    private volatile UltraVehicleState last;

    UltraVehicleState last() {
        return last;
    }

    synchronized UltraVehicleState apply(UltraVehicleState s, long nowMs) {
        final int NA = UltraVehicleState.NA;
        long ts = s.timestampMs;
        long fast = UltraVehicleState.TTL_FAST_MS;
        long temp = UltraVehicleState.TTL_TEMP_MS;
        long slow = UltraVehicleState.TTL_SLOW_MS;
        long fastTs = 0L;
        long tempTs = 0L;
        long slowTs = 0L;

        int vSpeed = intOf(speed, s.speed, ts, nowMs, fast);
        if (UltraVehicleState.has(vSpeed)) fastTs = Math.max(fastTs, speed.ts);
        float vSpeedKph = floatOf(speedKph, s.speedKph, ts, nowMs, fast);
        if (UltraVehicleState.has(vSpeedKph)) fastTs = Math.max(fastTs, speedKph.ts);
        int vGear = intOf(gear, s.gear, ts, nowMs, fast);
        if (UltraVehicleState.has(vGear)) fastTs = Math.max(fastTs, gear.ts);
        int vIgnition = intOf(ignition, s.ignition, ts, nowMs, fast);
        if (UltraVehicleState.has(vIgnition)) fastTs = Math.max(fastTs, ignition.ts);
        int vRpm = intOf(rpm, s.rpm, ts, nowMs, fast);
        if (UltraVehicleState.has(vRpm)) fastTs = Math.max(fastTs, rpm.ts);
        int vNight = intOf(nightMode, s.nightMode, ts, nowMs, fast);
        if (UltraVehicleState.has(vNight)) fastTs = Math.max(fastTs, nightMode.ts);
        int vBrake = intOf(parkingBrake, s.parkingBrake, ts, nowMs, fast);
        if (UltraVehicleState.has(vBrake)) fastTs = Math.max(fastTs, parkingBrake.ts);

        float vOil = floatOf(oil, s.oilTempC, ts, nowMs, temp);
        if (UltraVehicleState.has(vOil)) tempTs = Math.max(tempTs, oil.ts);
        float vCoolant = floatOf(coolant, s.coolantTempC, ts, nowMs, temp);
        if (UltraVehicleState.has(vCoolant)) tempTs = Math.max(tempTs, coolant.ts);
        float vAmbient = floatOf(ambient, s.ambientTempC, ts, nowMs, temp);
        if (UltraVehicleState.has(vAmbient)) tempTs = Math.max(tempTs, ambient.ts);

        int vFuel = intOf(fuel, s.fuel, ts, nowMs, slow);
        if (UltraVehicleState.has(vFuel)) slowTs = Math.max(slowTs, fuel.ts);
        int vBattery = intOf(battery, s.battery, ts, nowMs, slow);
        if (UltraVehicleState.has(vBattery)) slowTs = Math.max(slowTs, battery.ts);
        int vRange = intOf(range, s.range, ts, nowMs, slow);
        if (UltraVehicleState.has(vRange)) slowTs = Math.max(slowTs, range.ts);
        int vMileage = intOf(mileage, s.mileage, ts, nowMs, slow);
        if (UltraVehicleState.has(vMileage)) slowTs = Math.max(slowTs, mileage.ts);
        float vFl = floatOf(tireFl, s.tireFrontLeft, ts, nowMs, slow);
        if (UltraVehicleState.has(vFl)) slowTs = Math.max(slowTs, tireFl.ts);
        float vFr = floatOf(tireFr, s.tireFrontRight, ts, nowMs, slow);
        if (UltraVehicleState.has(vFr)) slowTs = Math.max(slowTs, tireFr.ts);
        float vRl = floatOf(tireRl, s.tireRearLeft, ts, nowMs, slow);
        if (UltraVehicleState.has(vRl)) slowTs = Math.max(slowTs, tireRl.ts);
        float vRr = floatOf(tireRr, s.tireRearRight, ts, nowMs, slow);
        if (UltraVehicleState.has(vRr)) slowTs = Math.max(slowTs, tireRr.ts);

        UltraVehicleState out = new UltraVehicleState(
                s.live, vSpeed, vFuel, vRange, vMileage, s.avgFuel, vIgnition,
                s.acOn, s.acTemp, s.acVolume, s.acBlowMode, s.acAuto, s.acDefog,
                vGear, vBattery, s.electric, s.pm25,
                vFl, vFr, vRl, vRr, vOil, vCoolant, vAmbient, vNight, vRpm,
                s.note, ts);
        out.gearText = s.gearText;
        out.alarms = s.alarms;
        out.lamps = s.lamps;
        out.speedKph = vSpeedKph;
        out.parkingBrake = vBrake;
        out.fastSampleMs = fastTs;
        out.tempSampleMs = tempTs;
        out.slowSampleMs = slowTs;
        last = out;
        return out;
    }

    private static int intOf(Cell c, int frame, long ts, long nowMs, long ttlMs) {
        if (frame != UltraVehicleState.NA) {
            c.set(frame, ts);
            return frame;
        }
        if (c.valid(nowMs, ttlMs)) {
            return (int) c.bits;
        }
        c.has = false;
        return UltraVehicleState.NA;
    }

    private static float floatOf(Cell c, float frame, long ts, long nowMs, long ttlMs) {
        if (UltraVehicleState.has(frame)) {
            c.set(Float.floatToIntBits(frame), ts);
            return frame;
        }
        if (c.valid(nowMs, ttlMs)) {
            return Float.intBitsToFloat((int) c.bits);
        }
        c.has = false;
        return Float.NaN;
    }
}
