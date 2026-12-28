package com.carup.car.panel;

import android.content.Context;
import android.util.DisplayMetrics;

/**
 * Reference-aligned reference-canvas density adaptation (1:1 port of 22hs5play CarPlayHostActivity.A()).
 *
 * Uses a 1920x720 landscape reference canvas scaled by 1.6f with clamp [0.4, 4.0]:
 *   ratio = min(widthPx / 1920f, heightPx / 720f)
 *   adapted = clamp(ratio, 0.4f, 4.0f) * 1.6f
 *   landscape (w > h): adapted
 *   portrait / square (w <= h): max(adapted, rawDensity)
 */
public final class MerchantScreenAdapter {

    public static final float REFERENCE_WIDTH_PX = 1920.0f;
    public static final float REFERENCE_HEIGHT_PX = 720.0f;
    public static final float MIN_RATIO = 0.4f;
    public static final float MAX_RATIO = 4.0f;
    public static final float BASE_DENSITY = 1.6f;
    public static final float TWO_COLUMN_MIN_WIDTH_DP = 600.0f;

    private MerchantScreenAdapter() {
    }

    public static float adaptedDensity(int widthPx, int heightPx, float rawDensity) {
        float safeRaw = rawDensity > 0f ? rawDensity : 1f;
        if (widthPx <= 0 || heightPx <= 0) {
            return safeRaw;
        }
        float ratio = Math.min(widthPx / REFERENCE_WIDTH_PX, heightPx / REFERENCE_HEIGHT_PX);
        float clamped = Math.max(MIN_RATIO, Math.min(MAX_RATIO, ratio));
        float adapted = clamped * BASE_DENSITY;
        return widthPx > heightPx ? adapted : Math.max(adapted, safeRaw);
    }

    public static float adaptedDensity(DisplayMetrics dm) {
        if (dm == null) {
            return 1f;
        }
        return adaptedDensity(dm.widthPixels, dm.heightPixels, dm.density);
    }

    public static float adaptedDensity(Context ctx) {
        if (ctx == null || ctx.getResources() == null) {
            return 1f;
        }
        return adaptedDensity(ctx.getResources().getDisplayMetrics());
    }

    public static int dp(Context ctx, float value) {
        if (value <= 0f) {
            return 0;
        }
        return Math.max(1, Math.round(adaptedDensity(ctx) * value));
    }

    public static float spPx(Context ctx, float sp) {
        return Math.max(sp, 11f) * adaptedDensity(ctx);
    }

    public static float logicalWidthDp(DisplayMetrics dm) {
        if (dm == null || dm.widthPixels <= 0) {
            return 0f;
        }
        float d = adaptedDensity(dm);
        return d > 0f ? dm.widthPixels / d : dm.widthPixels;
    }

    public static float logicalHeightDp(DisplayMetrics dm) {
        if (dm == null || dm.heightPixels <= 0) {
            return 0f;
        }
        float d = adaptedDensity(dm);
        return d > 0f ? dm.heightPixels / d : dm.heightPixels;
    }

    public static boolean isTwoColumnLayout(DisplayMetrics dm) {
        if (dm == null) {
            return true;
        }
        return dm.widthPixels >= dm.heightPixels && logicalWidthDp(dm) >= TWO_COLUMN_MIN_WIDTH_DP;
    }
}
