package com.carup.car.ultra;

/**
 * 仪表盘文字换算（参照实现 gx1 里的纯计算部分，抽出来便于 JVM 单测）。
 *
 * 参照实现 gx1.java:632-637 —— 温度单位是华氏时，油温先 ×9/5+32 再取整拼 "°"；
 * 条形比例与过热告警（gx1.java:627 / :641）仍用原始摄氏值，不换算。
 */
public final class MerchantDashText {
    private MerchantDashText() {
    }

    /** 油温读数文字；没有读数时与参照实现一致显示 "—"。 */
    public static String oilTempText(Float oilC, String temperatureUnit) {
        if (oilC == null) {
            return "—";
        }
        float value = oilC;
        if ("fahrenheit".equals(temperatureUnit)) {
            value = ((value * 9.0f) / 5.0f) + 32.0f;
        }
        return Math.round(value) + "°";
    }
}
