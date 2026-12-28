package com.carup.car.ultra.theme;

import android.content.Context;

/**
 * 手机经 Ultra 事件下发的「外观偏好」。
 *
 * <p>参照实现（主机包 {@code lc.java:221-228}）：事件 {@code appearance} 的 {@code preference} 为数字时取 intValue，
 * 1 → "light"、2 → "dark"、其余 → "auto"；结果同时写进 StateFlow 与偏好文件 {@code hqplay_ultra} 的
 * {@code appearance} 键，读取方是仪表宿主面（{@code bg.java:696}）。v2 原先只写自有键（{@code diplay/appearance}
 * 与 {@code xcertplay_airplay/appearance_mode}），另同值加写参照实现的键；自有键保留给
 * {@code Hs5DevicePolicy.readAppearanceMode}。
 */
public final class ThemeAppearance {

    /** 参照实现偏好文件名（与主题选择 hqplay_ultra 同一个文件）。 */
    public static final String MERCHANT_PREFS = "hqplay_ultra";
    /** 参照实现键名。 */
    public static final String MERCHANT_KEY = "appearance";

    private ThemeAppearance() {
    }

    /** 参照实现 lc.java:223-224 的同款映射：1 → light，2 → dark，其余（缺省、非数字、其它数值）→ auto。 */
    public static String merchantMode(Object preference) {
        if (!(preference instanceof Number)) {
            return "auto";
        }
        int preferenceInt = ((Number) preference).intValue();
        if (preferenceInt == 1) {
            return "light";
        }
        if (preferenceInt == 2) {
            return "dark";
        }
        return "auto";
    }

    /**
     * 参照实现 {@code p74.b.edit().putString("appearance", mode).apply()} 的同款写入。
     * 只接受 light / dark / auto 三态（参照实现写入前同样先做白名单）；参数不合法时静默不写，不抛。
     */
    public static void saveMerchant(Context context, String mode) {
        if (context == null || !isMerchantMode(mode)) {
            return;
        }
        context.getSharedPreferences(MERCHANT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(MERCHANT_KEY, mode)
                .apply();
    }

    private static boolean isMerchantMode(String mode) {
        return "light".equals(mode) || "dark".equals(mode) || "auto".equals(mode);
    }
}
