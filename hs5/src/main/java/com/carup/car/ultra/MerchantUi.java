package com.carup.car.ultra;

import android.content.Context;
import android.view.View;

import com.carup.car.ultra.nativecore.UltraBplist;

import java.util.Map;

/**
 * Ultra 主题/布局偏好与 bplist 工具，不加载外部字节码。
 */
public final class MerchantUi {

    public static final String PREFS_ULTRA = "hqplay_ultra";
    public static final String KEY_LAYOUT = "localLayout";
    public static final String KEY_ACCENT_IDX = "accent_idx";

    public static final String[] LAYOUT_IDS = {
            "livi.clusterFull", "livi.clusterOnly", "livi.navFull", "livi.navMini"
    };
    public static final String[] LAYOUT_NAMES = {
            "地图+双表盘", "纯全屏地图", "详细导航", "极简时钟"
    };

    private static final String[][] THEME_ACCENTS = {
            {"#63d2ffff", "#57aaffff"},
            {"#f0250eff", "#b01a0aff"},
            {"#eded63ff", "#266771ff"},
            {"#ec5b36ff", "#ec5b36ff"},
            {"#c0ea67ff", "#577711ff"},
            {"#cfc5bdff", "#6d5a4fff"},
            {"#7c88a2ff", "#596181ff"},
            {"#ffbdcdff", "#a43c68ff"},
    };
    public static final int[] THEME_PREVIEW_COLORS = {
            0xFF63D2FF, 0xFFF0250E, 0xFFEDED63, 0xFFEC5B36,
            0xFFC0EA67, 0xFFCFC5BD, 0xFF7C88A2, 0xFFFFBDCD
    };
    public static final String[] THEME_NAMES = {
            "冰川蓝", "红旗红", "极光黄", "竞速橙", "生态绿", "星光银", "午夜蓝", "玫瑰粉"
    };

    private MerchantUi() {
    }

    public static boolean ensureLoaded(Context context) {
        return false;
    }

    public static View createGaugeView(Context context, String mode) {
        return null;
    }

    public static byte[] encodeBplist(Context context, Map<String, Object> map) {
        if (map == null) {
            return null;
        }
        try {
            return UltraBplist.encode(map);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void feed(View gaugeView, Map<String, Object> data) {
    }

    public static String getSavedLayout(Context ctx) {
        if (ctx == null) {
            return LAYOUT_IDS[3];
        }
        try {
            String v = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_ULTRA, 0)
                    .getString(KEY_LAYOUT, LAYOUT_IDS[3]);
            for (String id : LAYOUT_IDS) {
                if (id.equals(v)) {
                    return id;
                }
            }
        } catch (Throwable ignored) {
        }
        return LAYOUT_IDS[3];
    }

    public static void saveLayout(Context ctx, String mode) {
        if (ctx == null || mode == null) {
            return;
        }
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_ULTRA, 0)
                    .edit()
                    .putString(KEY_LAYOUT, mode)
                    .apply();
            UltraEapBridge.onClusterLayoutSelected(mode);
        } catch (Throwable ignored) {
        }
    }

    public static int getSavedThemeIndex(Context ctx) {
        if (ctx == null) {
            return 1;
        }
        try {
            int idx = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_ULTRA, 0)
                    .getInt(KEY_ACCENT_IDX, 1);
            if (idx >= 0 && idx < THEME_ACCENTS.length) {
                return idx;
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    public static void saveThemeIndex(Context ctx, int idx) {
        if (ctx == null || idx < 0 || idx >= THEME_ACCENTS.length) {
            return;
        }
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_ULTRA, 0)
                    .edit()
                    .putInt(KEY_ACCENT_IDX, idx)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean applyLayout(View gaugeView, String mode) {
        return false;
    }

    public static int getAccentColor(Context ctx) {
        int idx = getSavedThemeIndex(ctx);
        if (idx >= 0 && idx < THEME_PREVIEW_COLORS.length) {
            return THEME_PREVIEW_COLORS[idx];
        }
        return THEME_PREVIEW_COLORS[1];
    }

    public static String applyThemeIndex(View gaugeView, int idx) {
        if (idx < 0 || idx >= THEME_NAMES.length) {
            return null;
        }
        return THEME_NAMES[idx];
    }

    public static String cycleTheme(View gaugeView) {
        return null;
    }
}
