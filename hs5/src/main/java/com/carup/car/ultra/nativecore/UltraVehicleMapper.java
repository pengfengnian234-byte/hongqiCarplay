package com.carup.car.ultra.nativecore;

import com.carup.car.ultra.LiviVehicleSettings;
import com.carup.car.ultra.UltraVehicleState;
import com.carup.car.ultra.VehicleDataHub;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 3110 HQVehicleService 原始值 → Ultra 原生车辆状态字段映射。
 *
 * 实测修正（探测页二分 2026-11-19）：
 *  - 当时记录：native call() 解析器不支持 ≥15 字节字符串（0x5F 扩展长度标记 → "unsupported
 *    object type 0xf"），故 action 名与全部字段名必须 <15 字符；
 *    "vehicleStateUpdate"(18) 不可能作为请求 action（native 字符串表里的该串是其
 *    内部/回复侧使用；参照实现 Java 也从未发送它）。
 *    2026-12-23 静态读库（arm64-v8a/libhqplay_ultra.so）：
 *    唯一的 bplist 解析器 0x3edf0 经 0x3f9ac 读长度——低半字节为 0xF 时再读 1<<n 个字节当长度，
 *    即静态上支持 0x5F 扩展长度的 ≥15 字节 ASCII 串，与上面的实车记录矛盾；且 v2 生产路径一直在发
 *    15 字符的 "Cluster_Display"。哪一方为准要一次实车 A/B，实车 A/B 之前这里不新增 ≥15 字节的键。
 *  - native 字符串表 action 词表：message/uiMessage/gauges/radio/notice/hideNotice/
 *    history/rememberLayout/followLayout/display...；车辆仪表值对应短 action
 *    "gauges"（与样本 gf/b9 车辆字段表 speedKmh/rpm/gear/ignitionOn/fuelPct 一致）
 *  - 请求形状：v50.java:186-187 是「params 的键 + action」，gauges 的 params 是 {values: 表}
 *    （v6.java:421-423）→ 请求 = {values: {...}, action: "gauges"}
 *  - 类型支持（bisect3 实测）：double/boolean/int/嵌套 map 均可
 *
 * 3110 原始值单位未校准，保守转换；NA → 不写该字段（native 端有默认值）。
 */
public final class UltraVehicleMapper {
    private UltraVehicleMapper() {
    }

    /**
     * 参照实现 gf.f() 的车辆信号表（gf.java:285-389）：信号键按 b9.e0（b9.java:21）的顺序出现，
     * 末尾 putAll(nx1.e()) 的 7 个车辆设置键（gf.java:304-305，nx1.java:115）。
     * 参照实现读不到的信号留 null；参照实现编码器 or.c 把 null 写成指向根节点的引用（or.java:113、218-220），
     * 而 v2 的 UltraBplist 把 null 编成 0x40、native 对它的行为没有实测，所以这里读不到的键不写（native 用默认值）。
     * batteryLevelKwh / batteryCapacityKwh：v2 没有原始 Wh 字段，暂未补。
     * 空调不在此表内：参照实现由独立的 climate 动作下发（ze.java:93-97 → v6 case5）。
     *
     * <p>新鲜度按组判断，对齐参照实现逐键 TTL（gf.java:307-389）——
     * 车速 / 挡位 / 点火 / 转速 / 手刹 / 夜间一组，三处温度一组，油量 / 续航 / 里程 / 胎压一组
     * （有效期见 {@link UltraVehicleState#TTL_FAST_MS}）。改前整表只看一个 1500ms 总门控，
     * 数据源一卡顿就把慢变值和车速一起撤回。输入应是 VehicleDataHub.lastTieredState() 给的补齐帧。
     */
    public static Map<String, Object> buildGaugesValues(UltraVehicleState s, LiviVehicleSettings lv) {
        Map<String, Object> vehicle = new LinkedHashMap<>();
        if (s != null) {
            long now = System.currentTimeMillis();
            boolean fast = s.freshLive(now);
            boolean temp = s.tempFresh(now);
            boolean slow = s.slowFresh(now);
            if (fast) {
                if (s.speed >= 0) {
                    // af.java:26-50：speedKph / speedKmh 同值（HAL m/s×3.6 的浮点，或 QISI tx7 整数）
                    float kph = UltraVehicleState.has(s.speedKph) ? s.speedKph : (float) s.speed;
                    vehicle.put("speedKph", kph);
                    vehicle.put("speedKmh", kph);
                }
                if (UltraVehicleState.has(s.rpm)) {
                    vehicle.put("rpm", (float) s.rpm);
                }
                String gear = gearLabel(s);
                if (gear != null) {
                    vehicle.put("gear", gear);
                }
                if (UltraVehicleState.has(s.ignition)) {
                    vehicle.put("ignitionOn", s.ignition == 1);
                }
            }
            if (slow) {
                if (s.fuel >= 0 && s.fuel <= 100) {
                    vehicle.put("fuelPct", (double) s.fuel);
                }
                if (s.range >= 0) {
                    vehicle.put("rangeKm", (double) s.range);
                }
                if (s.mileage >= 0) {
                    vehicle.put("odometerKm", (float) s.mileage);
                }
            }
            if (temp) {
                if (UltraVehicleState.has(s.ambientTempC)) {
                    vehicle.put("ambientC", s.ambientTempC);
                }
                if (UltraVehicleState.has(s.oilTempC)) {
                    vehicle.put("oilC", s.oilTempC);
                }
                if (UltraVehicleState.has(s.coolantTempC)) {
                    vehicle.put("coolantC", s.coolantTempC);
                }
            }
            if (fast) {
                // gf.java:370-373：PARKING_BRAKE_ON 读到才下发；缺读是 null，不写
                if (UltraVehicleState.has(s.parkingBrake)) {
                    vehicle.put("parkingBrake", Boolean.valueOf(s.parkingBrake == 1));
                }
                if (UltraVehicleState.has(s.nightMode)) {
                    vehicle.put("nightMode", s.nightMode == 1);
                }
            }
            // gf.java:378-389：4 个轮位读到才建子表，值取 HAL 原值（kPa）
            Map<String, Object> tires = new LinkedHashMap<>();
            if (slow) {
                if (UltraVehicleState.has(s.tireFrontLeft)) {
                    tires.put("frontLeftKpa", s.tireFrontLeft);
                }
                if (UltraVehicleState.has(s.tireFrontRight)) {
                    tires.put("frontRightKpa", s.tireFrontRight);
                }
                if (UltraVehicleState.has(s.tireRearLeft)) {
                    tires.put("rearLeftKpa", s.tireRearLeft);
                }
                if (UltraVehicleState.has(s.tireRearRight)) {
                    tires.put("rearRightKpa", s.tireRearRight);
                }
            }
            if (!tires.isEmpty()) {
                vehicle.put("tirePressure", tires);
            }
        }
        if (lv != null) {
            vehicle.put("maxSpeedKph", Integer.valueOf(lv.maxSpeedKph));
            vehicle.put("speedScaleStep", Integer.valueOf(lv.speedScaleStep));
            vehicle.put("rpmMax", Integer.valueOf(lv.rpmMax));
            vehicle.put("redlineRpm", Integer.valueOf(lv.redlineRpm));
            vehicle.put("speedUnit", lv.speedUnit);
            vehicle.put("temperatureUnit", lv.temperatureUnit);
            vehicle.put("carType", Integer.valueOf(lv.carType));
        }
        return vehicle;
    }

    /** 参照实现 af.java:52-105 的挡位文案：P/R/N/D 或手动挡数字；其余不写（留 null）。 */
    static String gearLabel(UltraVehicleState s) {
        if (s.gearText != null && !s.gearText.isEmpty()) {
            return "—".equals(s.gearText) ? null : s.gearText;
        }
        if (s.gear == 0) {
            return "P";
        }
        if (s.gear >= 101 && s.gear <= 109) {
            return String.valueOf(s.gear - 100);
        }
        switch (s.gear) {
            case 1: return "R";
            case 2: return "N";
            case 3: return "D";
            default: return null;
        }
    }

    /**
     * 构建 gauges 请求。参照实现 v6.java:421-423：v50.f("gauges", {values: 表})，
     * v50.java:186-187 再把 action 放到表后 → 请求形状是 {values: {...}, action: "gauges"}。
     */
    public static Map<String, Object> buildVehicleStateUpdate(UltraVehicleState s) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("values", buildGaugesValues(s, VehicleDataHub.livi()));
        request.put("action", "gauges");
        return request;
    }

    /** 构建 info 请求（native 回包含 vehicleStateProtocolInfo）。 */
    public static Map<String, Object> buildInfoRequest() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("action", "info");
        return request;
    }

    /** 构建仪表几何请求。 */
    public static Map<String, Object> buildDashboardRequest(
            int max, int step, boolean rpm, int redline) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("max", max);
        request.put("step", step);
        request.put("rpm", rpm);
        request.put("redline", redline);
        return request;
    }
}
