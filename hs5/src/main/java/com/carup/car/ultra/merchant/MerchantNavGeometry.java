package com.carup.car.ultra.merchant;

import android.graphics.RectF;

/** 参照实现 lx1 的导航安全区、显示区与底图缩放几何。 */
public final class MerchantNavGeometry {
    public final RectF safeRect;
    public final RectF videoRect;
    public final RectF visibleRect;
    /** r64 主卡和紧凑卡都使用 lx1.Y。 */
    public final RectF cardRect;

    public MerchantNavGeometry(MerchantNavSettings settings, boolean hasLaneOrLight) {
        float[] y = safeRectCoordinates(settings, hasLaneOrLight);
        safeRect = new RectF(y[0], y[1], y[2], y[3]);
        videoRect = new RectF(0f, 0f, 1920f, 720f);
        visibleRect = new RectF(64f, 112f, 1856f, 646f);
        cardRect = new RectF(safeRect);
    }

    /** 纯数值形式，便于逐值测试 lx1 构造函数。 */
    public static float[] safeRectCoordinates(MerchantNavSettings settings, boolean hasLaneOrLight) {
        MerchantNavSettings s = settings == null ? MerchantNavSettings.defaults() : settings;
        float scale = clamp(s.navigationScale, 0.8f, 1.5f);
        if (hasLaneOrLight) {
            float half = Math.min(1180f * scale, 1584f) * 0.5f;
            return new float[]{960f - half, 88f, 960f + half, 150f * scale + 88f};
        }
        float half = (scale <= 1f ? 680f * scale : 680f - (scale - 1f) * 160f) * 0.5f;
        float cardHeight = (scale <= 1f ? 76f : 92f) * scale;
        return new float[]{960f - half, 88f, 960f + half, cardHeight + 88f};
    }

    /** 精确复刻 lx1.D：物理源按最大维度 cover，zoom 增大时矩形变大并居中裁切。 */
    public static RectF mapRect(float zoom, int width, int height) {
        float[] r = mapRectCoordinates(zoom, width, height);
        return new RectF(r[0], r[1], r[2], r[3]);
    }

    public static float[] mapRectCoordinates(float zoom, int width, int height) {
        float iw = Math.max(1, width);
        float ih = Math.max(1, height);
        float factor = clamp(zoom, 1f, 1.6f) * Math.max(1920f / iw, 720f / ih);
        float outWidth = iw * factor;
        float outHeight = ih * factor;
        return new float[]{(1920f - outWidth) * 0.5f, (720f - outHeight) * 0.5f,
                (1920f + outWidth) * 0.5f, (720f + outHeight) * 0.5f};
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, Float.isFinite(value) ? value : 1f));
    }
}
