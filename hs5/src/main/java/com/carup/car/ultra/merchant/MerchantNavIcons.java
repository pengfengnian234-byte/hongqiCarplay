package com.carup.car.ultra.merchant;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import com.carup.car.ultra.ClusterNavIconCatalog;

/** wo.s maneuver 映射与资源绘制子集；只使用 cluster-visual 导航图标。 */
public final class MerchantNavIcons {
    private final Context app;
    public MerchantNavIcons(Context context) { app = context.getApplicationContext(); }

    public static int iconIndex(int code, int roundaboutExit) {
        switch (code) {
            case 2: return 2;
            case 3: return 3;
            case 4: return 71;
            case 5: return 70;
            case 6: return 6;
            case 7: return 7;
            case 8: return 8;
            case 9: return 9;
            case 10: return 15;
            case 11: return 11;
            case 12: return roundaboutExit >= 1 && roundaboutExit < 11 ? roundaboutExit + 49 : 12;
            case 13: return 4;
            case 14: return 5;
            default: return 0;
        }
    }

    /** 参照实现 wo.s：按 ze1.b 映射图标，在 44×44 盒内 translate((44-w*s)/2+18, (44-h*s)/2+16) 后 scale(s) 画矢量路径。 */
    public void drawManeuver(Canvas canvas, MerchantNavRoute route) {
        if (route == null) return;
        int index = iconIndex(route.maneuverClass, route.roundaboutExit);
        if (index <= 0) return;
        String key = "autosdk_hud_sou" + index;
        ClusterNavIconCatalog.IconSpec spec = ClusterNavIconCatalog.load(app).get(key);
        if (spec == null || spec.layers.isEmpty()) return;
        java.util.List<Path> paths = ClusterNavIconCatalog.pathsFor(app, key, spec);
        if (paths == null || paths.isEmpty()) return;
        float fMax = 44f / Math.max(spec.width, spec.height);
        int save = canvas.save();
        canvas.translate(((44f - (spec.width * fMax)) / 2f) + 18f,
                ((44f - (spec.height * fMax)) / 2f) + 16f);
        canvas.scale(fMax, fMax);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        paint.setColor(0xFFFFFFFF);
        for (Path path : paths) canvas.drawPath(path, paint);
        canvas.restoreToCount(save);
    }

    /** 旧接口（预渲染位图）：仅保留给现有单测，不再被 r64 绘制路径使用。 */
    public void drawManeuver(Canvas canvas, MerchantNavRoute route, RectF target) {
        if (route == null) return;
        int index = iconIndex(route.maneuverClass, route.roundaboutExit);
        if (index <= 0) return;
        String key = "autosdk_hud_sou" + index;
        if (!ClusterNavIconCatalog.load(app).containsKey(key)) return;
        Bitmap bitmap = ClusterNavIconCatalog.renderBitmap(app, key, 44, 0xffffffff);
        if (bitmap == null || bitmap.isRecycled()) return;
        int save = canvas.save();
        canvas.translate(target.left + 18f, target.top + 16f);
        canvas.drawBitmap(bitmap, 0f, 0f, null);
        canvas.restoreToCount(save);
    }

    public static String formatDistance(int meters) {
        int d = Math.max(0, meters);
        if (d >= 1000 && d % 1000 == 0) return (d / 1000) + "公里";
        if (d >= 1000) return String.format(java.util.Locale.US, "%.1f公里", d / 1000f);
        return d + "米";
    }

    public static String formatTime(long seconds) {
        long s = Math.max(0L, seconds);
        if (s >= 3600) return (s / 3600) + "小时" + ((s % 3600) / 60) + "分钟";
        return (s / 60) + "分钟";
    }
}
