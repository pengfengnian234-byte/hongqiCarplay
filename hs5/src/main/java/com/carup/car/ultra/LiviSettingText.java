package com.carup.car.ultra;

/**
 * 设置树「车辆」区几行读数与 Ultra create 配置 vehicleSettings 的文案。取值规则照参照实现
 * CarPlayHostActivity.java:1933-1951；
 * 中文取参照实现 assets/i18n/zh.json 里对应键的值（hs5 不依赖 :common，v2 这张表本来就是写死的中文）。
 */
public final class LiviSettingText {
    private LiviSettingText() {
    }

    /**
     * 参照实现 ga4.a(nx1.a)：按车型在 nx1.j 里找枚举名，转成 settings.vehicle.car_type.&lt;snake&gt; 再取文案。
     * 表外车型参照实现取不到文案，这里返回空串。
     */
    public static String powerType(int carType) {
        switch (carType) {
            case 1: return "汽油";
            case 3: return "冬季柴油";
            case 4: return "柴油";
            case 5: return "生物柴油";
            case 7: return "液化石油气 LPG";
            case 8: return "压缩天然气 CNG";
            case 9: return "液化天然气 LNG";
            case 10: return "纯电";
            case 11: return "氢能";
            case 12: return "其他";
            case 101: return "汽油混合动力";
            case 6: return "E85 乙醇汽油";
            case 102: return "柴油混合动力";
            default: return "";
        }
    }

    /** 参照实现：nx1.f.equals("mph") ? miles_per_hour : km_per_hour。 */
    public static String speedUnit(String speedUnit) {
        return "mph".equals(speedUnit) ? "英里/小时" : "千米/小时";
    }

    /** 参照实现：nx1.g.equals("fahrenheit") ? fahrenheit : celsius。 */
    public static String temperatureUnit(String temperatureUnit) {
        return "fahrenheit".equals(temperatureUnit) ? "华氏度（°F）" : "摄氏度（°C）";
    }

    /** 参照实现：nx1.i ? on : off。 */
    public static String climateControl(boolean on) {
        return on ? "开启" : "关闭";
    }

    /** 参照实现：nx1.h 等于 bottom / side 取对应文案，其余（auto）取 position.dock.auto。 */
    public static String dockPosition(String dockPosition) {
        if ("bottom".equals(dockPosition)) return "底部（默认）";
        if ("side".equals(dockPosition)) return "侧边";
        return "自动";
    }
}
