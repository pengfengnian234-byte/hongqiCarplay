package com.carup.car.ultra;

import java.util.Map;

/**
 * 参照实现 gx1 读车辆量程的纯计算部分，抽出来便于 JVM 单测。
 *
 * 参照实现 gx1.java:553-561：
 *   - 车速单位 / 最高车速 / 刻度步长取 gx1.d0（nx1，bg.java:701 从 Livi 车辆设置更新）；
 *   - 最高 / 红线转速取数据表的 rpmMax / redlineRpm，不是有限数值时回落到 d0.d / d0.e（gx1.g）；
 *   - 这几项拼成量程键，变了才重算表盘几何；车速几何的第一个参数是 l22.G(d0.b × 单位系数)。
 * nx1.e()（nx1.java:115）把同一组值 putAll 进数据表，v2 的数据表（VehicleDataHub.c0()）也带这七个键，
 * 所以视图统一从数据表读。只收 gx1 用到的五个。
 */
public final class MerchantDashConf {
    public final int maxSpeedKph;
    public final int speedScaleStep;
    public final int rpmMax;
    public final int redlineRpm;
    public final String speedUnit;

    private MerchantDashConf(int maxSpeedKph, int speedScaleStep, int rpmMax, int redlineRpm, String speedUnit) {
        this.maxSpeedKph = maxSpeedKph;
        this.speedScaleStep = speedScaleStep;
        this.rpmMax = rpmMax;
        this.redlineRpm = redlineRpm;
        this.speedUnit = speedUnit;
    }

    public static MerchantDashConf of(int maxSpeedKph, int speedScaleStep, int rpmMax, int redlineRpm,
                                     String speedUnit) {
        return new MerchantDashConf(maxSpeedKph, speedScaleStep, rpmMax, redlineRpm, speedUnit);
    }

    /**
     * 从数据表读；缺键 / 类型不符 / 非有限值的项沿用 fallback（参照实现 g(Object, float) 的回退语义）。
     * 数据表里的类型（VehicleDataHub.java:278-282）：maxSpeedKph / speedScaleStep 是 Integer，
     * rpmMax / redlineRpm 是 Float，speedUnit 是 String。
     */
    public static MerchantDashConf read(Map<String, Object> values, MerchantDashConf fallback) {
        if (values == null) {
            return fallback;
        }
        return new MerchantDashConf(
                number(values.get("maxSpeedKph"), fallback.maxSpeedKph),
                number(values.get("speedScaleStep"), fallback.speedScaleStep),
                number(values.get("rpmMax"), fallback.rpmMax),
                number(values.get("redlineRpm"), fallback.redlineRpm),
                unit(values.get("speedUnit"), fallback.speedUnit));
    }

    /** 参照实现 gx1.g（gx1.java:182-192）+ gx1:554-555 的 (int)：Number 且 |floatValue| ≤ Float.MAX_VALUE 才采用，否则取默认值。 */
    static int number(Object value, int dflt) {
        if (value instanceof Number) {
            float f = ((Number) value).floatValue();
            if (Math.abs(f) <= Float.MAX_VALUE) {
                return (int) f;
            }
        }
        return dflt;
    }

    /** 车速单位：只接受非空字符串。参照实现 nx1.d() 已把单位限制在 kmh / mph，gx1 里用 "mph".equals 判断，其它值按 kmh 处理。 */
    static String unit(Object value, String dflt) {
        return value instanceof String && !((String) value).isEmpty() ? (String) value : dflt;
    }

    /** 参照实现 gx1.java:553：单位系数。 */
    public static float unitScale(String speedUnit) {
        return "mph".equals(speedUnit) ? 0.621371f : 1.0f;
    }

    /** 参照实现 gx1.java:559 车速几何的第一个参数：l22.G(d0.b × 系数)，l22.G = Math.round。 */
    public static int speedGaugeMax(int maxSpeedKph, String speedUnit) {
        return Math.round(maxSpeedKph * unitScale(speedUnit));
    }

    /** 参照实现 gx1.java:557 的量程键：d0.b + "/" + d0.c + "/" + d0.f + "/" + rpmMax + "/" + redlineRpm。 */
    public static String gaugeKey(int maxSpeedKph, int speedScaleStep, String speedUnit, int rpmMax, int redlineRpm) {
        return maxSpeedKph + "/" + speedScaleStep + "/" + speedUnit + "/" + rpmMax + "/" + redlineRpm;
    }

    /**
     * 设置树「最高车速」一行的值。参照实现 CarPlayHostActivity.java:1934 是本地化键
     * settings.vehicle.speed_value（zh「{value} 千米/小时」/ en「{value} km/h」），value = nx1.b，
     * 文案不随车速单位变（nx1.b 恒为千米/小时，mph 只在 gx1 绘制时乘系数）。沿用 v2 该表原有的写法。
     */
    public static String maxSpeedSettingText(int maxSpeedKph) {
        return maxSpeedKph + " km/h";
    }
}
