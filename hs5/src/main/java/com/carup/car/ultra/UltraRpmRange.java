package com.carup.car.ultra;

import java.util.Map;

/**
 * Ultra 转速量程的两条纯规则。
 *
 * 参照实现 Ultra 配置对象 o50（CarPlayUltraConfig）的构造不变量（o50.java:33-36，
 * CarPlayHostActivity.java:1995-1998 是同一条 require）：
 * {@code 0 <= rpmMax <= 30000 && 0 <= rpmRedline <= rpmMax}，不满足就不建会话。
 * 下界取闭区间：参照实现对无转速表的车型发 rpmMax = 0（CarPlayHostActivity.java:1775-1776）。
 *
 * v2 的转速值来自 LiviVehicleSettings（nx1.d() 已钳制到 3000..20000 / 0..rpmMax），
 * 所以正常来源下这条校验是空操作，只拦住外部写入的坏值。
 */
public final class UltraRpmRange {
    /** 参照实现 o50.java:33 的 {@code i >= 30001}。 */
    public static final int MERCHANT_RPM_MAX_LIMIT = 30000;

    private UltraRpmRange() {
    }

    /**
     * 配置里的 rpmMax / rpmRedline 合法时返回 null，否则返回原因。
     * 两个键都不带（空配置基线）时不判，交给 native 自己的默认值。
     */
    public static String rangeError(Map<String, Object> config) {
        if (config == null) {
            return null;
        }
        Object maxObj = config.get("rpmMax");
        Object redObj = config.get("rpmRedline");
        if (maxObj == null && redObj == null) {
            return null;
        }
        if (!(maxObj instanceof Number) || !(redObj instanceof Number)) {
            return "rpmMax=" + maxObj + " rpmRedline=" + redObj + " (not numeric)";
        }
        long max = ((Number) maxObj).longValue();
        long red = ((Number) redObj).longValue();
        if (max < 0L || max > MERCHANT_RPM_MAX_LIMIT) {
            return "rpmMax=" + max + " (expected 0.." + MERCHANT_RPM_MAX_LIMIT + ")";
        }
        if (red < 0L || red > max) {
            return "rpmRedline=" + red + " rpmMax=" + max + " (expected 0..rpmMax)";
        }
        return null;
    }

    /** 车辆设置树里最高 / 红线转速一行的读数文字，沿用 v2 该表原有的 "N RPM" 写法。 */
    public static String settingText(int rpm) {
        return rpm + " RPM";
    }

    /**
     * 参照实现 nx1.b()（nx1，字节码 349-403）：carType ∈ {1,3,4,5,6,7,8,9,101,102} 的车型有转速表；
     * 10 纯电 / 11 氢 / 12 其它 没有。
     */
    public static boolean hasTachometer(int carType) {
        return carType == 1 || carType == 3 || carType == 4 || carType == 5 || carType == 6
                || carType == 7 || carType == 8 || carType == 9 || carType == 101 || carType == 102;
    }

    /**
     * 参照实现 Ultra 配置对象 o50 的三个车辆字段（CarPlayHostActivity.java:1775-1778 → v50.java:55-57）：
     * 转速只在车型有转速表时取设置值，否则发 0 / 0；electric = nx1.c()。
     */
    public static void applyVehicleFlags(Map<String, Object> config, LiviVehicleSettings livi) {
        boolean tach = hasTachometer(livi.carType);
        config.put("rpmMax", tach ? livi.rpmMax : 0);
        config.put("rpmRedline", tach ? livi.redlineRpm : 0);
        config.put("electric", Boolean.valueOf(livi.isElectric()));
    }
}
