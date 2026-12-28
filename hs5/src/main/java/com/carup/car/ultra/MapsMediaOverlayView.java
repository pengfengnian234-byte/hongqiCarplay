package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/**
 * 官方 MapsMedia 界面叠加层（地图+媒体形态,全矢量,零贴图）。
 *
 * 复刻 Theme_Selector_MapsMedia.ca/main.caml 布局真值(2026-11-24 解析):
 *   底图: 111 地图视频流(由 UltraClusterWindow 的 TextureView 垫底,本 View 透明叠加)
 *   信息条: 顶部 y0-184/720,黑 50%(CAML Fill 0 0 0 opacity0.5;毛玻璃以半透明近似),
 *           圆角(CAML MTMaterialLayer cornerCurve=circular)
 *   左右仪表药丸: 槽 164x24 白 25%(plusL 近似为半透明白) 圆角 13,
 *                左槽 x120-284 右槽 x1636-1800, y80-104;
 *                激活丸 92x24 白色实心,槽内左对齐(左 120-212 右 1636-1728),
 *                内画迷你速度/挡位(黑字)
 *   hero 内容: 地图流自带导航指引,本层不重复绘制
 *
 * 官方交互组: P1 仪表界面(主题盘面) <-> P2 本界面(地图媒体),zone 导航激活自动切。
 * 喂数接口与 UltraThemeSkinView 一致(update/setDayNight),由 watchdog tickMerchant 喂。
 */
public final class MapsMediaOverlayView extends View {
    private static final String TAG = "CARUP-MAPSMEDIA";
    private static final int H = 720;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float speedKph = 0f;
    private String gearText = "P";
    private boolean dayNightDark = true;
    private float navGlassScale = 1.0f;

    public MapsMediaOverlayView(Context context) {
        super(context);
    }

    public void setNavGlassScale(float scale) {
        float clamped = Math.max(0.8f, Math.min(1.5f, Float.isNaN(scale) ? 1.0f : scale));
        if (Math.abs(clamped - this.navGlassScale) > 0.005f) {
            this.navGlassScale = clamped;
            invalidate();
        }
    }

    public void update(float speedKph, String gearText) {
        this.speedKph = speedKph;
        if (gearText != null) this.gearText = gearText;
        invalidate();
    }

    /** 车辆 nightMode 联动(地图界面条在 Dark/Light 下均为深色半透明,仅记录)。 */
    public void setDayNight(boolean dark) {
        this.dayNightDark = dark;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        // 8:3 官方内容区 letterbox(与 UltraThemeSkinView 同语义)
        float contentH = Math.min(h, w * H / 1920f);
        float contentTop = (h - contentH) / 2f;
        c.save();
        c.translate(0f, contentTop);
        float u = contentH / (float) H;

        // ---- 顶部信息条 y0-184,黑 50%,圆角 ----
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x80000000);
        float barH = 184 * u * navGlassScale;
        float barR = 40 * u * navGlassScale;
        c.drawRoundRect(0f, -barR, w, barH + barR, barR, barR, paint);
        // 上边缘超出以只露下圆角(条贴内容区顶)

        // ---- 左右仪表药丸 y80-104 ----
        float pillY = 80 * u * navGlassScale, pillH = 24 * u, pillR = 13 * u;
        float slotW = 164 * u, actW = 92 * u;
        float leftSlotX = 120 * u, rightSlotX = 1636 * u;

        // 槽(白 25%,即 CAML 0.25 白 + plusL 近似)
        paint.setColor(0x40FFFFFF);
        c.drawRoundRect(leftSlotX, pillY, leftSlotX + slotW, pillY + pillH, pillR, pillR, paint);
        c.drawRoundRect(rightSlotX, pillY, rightSlotX + slotW, pillY + pillH, pillR, pillR, paint);

        // 激活白丸(槽内左对齐)
        paint.setColor(0xFFFFFFFF);
        c.drawRoundRect(leftSlotX, pillY, leftSlotX + actW, pillY + pillH, pillR, pillR, paint);
        c.drawRoundRect(rightSlotX, pillY, rightSlotX + actW, pillY + pillH, pillR, pillR, paint);

        // 丸内迷你内容(黑字): 左=速度 右=挡位
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFF101418);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        textPaint.setTextSize(17 * u);
        c.drawText(String.valueOf(Math.round(speedKph)),
                leftSlotX + actW / 2f, pillY + pillH / 2f + 6 * u, textPaint);
        textPaint.setTextSize(17 * u);
        c.drawText(gearText == null ? "--" : gearText,
                rightSlotX + actW / 2f, pillY + pillH / 2f + 6 * u, textPaint);

        c.restore();
    }
}
