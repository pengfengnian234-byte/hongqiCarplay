package com.carup.car.ultra;

import android.content.Context;

/**
 * 空调「存本地软件态并回成功」的三条件门控，照参照实现 gf.a(Map)
 * （gf.java:94-122）：ATC binder 就绪就写车；否则只有「没有 android.car.Car 类（!Y.b）、没装
 * ltd.qisi.adapterservice（!k0）、车辆服务 binder 为空（X.d == null）」三者同时成立，才把表存进 prefs
 * hqplay_livi_climate 并回 true，其余情况回 false。
 *
 * 改前 v2（UltraEapBridge 的 climate 分支）只要 QisiClimateBridge.isAvailable() 为假就调 persistClimateMap：
 * 装了适配服务但空调模块没就绪、或带 Car HAL 的车机上，手机点空调回「成功」，车没动作，面板随后显示本地假状态。
 *
 * 三个谓词的现场取值与参照实现一致：ef 构造器（ef，Class.forName 抛 Throwable 即视为没有 Car 类）、
 * gf 构造器（gf.java:66-71，getApplicationInfo 抛 Throwable 即视为没装）。
 * 纯谓词 {@link #allowed(boolean, boolean, boolean)} 不碰 android 类，供单测直接驱动。
 */
public final class UltraLocalClimateGate {
    static final String CAR_CLASS = "android.car.Car";
    static final String ADAPTER_PACKAGE = "ltd.qisi.adapterservice";

    private UltraLocalClimateGate() {
    }

    /** 参照实现 gf.java:101-103：!Y.b &amp;&amp; !k0 &amp;&amp; X.d == null。 */
    public static boolean allowed(boolean carClassPresent, boolean adapterInstalled,
                                  boolean vehicleBinderPresent) {
        return !carClassPresent && !adapterInstalled && !vehicleBinderPresent;
    }

    /**
     * 现场取值版。ctx 为 null 时不放行：取不到包管理器就无法断定「没装适配服务」。
     *
     * @param vehicleBinderPresent 车辆服务根 binder（参照实现 a13.d）是否在手
     */
    public static boolean allowed(Context ctx, boolean vehicleBinderPresent) {
        if (ctx == null) {
            return false;
        }
        return allowed(carClassPresent(), adapterInstalled(ctx), vehicleBinderPresent);
    }

    /** 参照实现 ef 构造器：Class.forName("android.car.Car") 抛 Throwable 即视为没有 Car 类。 */
    public static boolean carClassPresent() {
        try {
            Class.forName(CAR_CLASS);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 参照实现 gf 构造器（gf.java:66-71）：getApplicationInfo 抛 Throwable 即视为没装适配服务。 */
    public static boolean adapterInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getApplicationInfo(ADAPTER_PACKAGE, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
