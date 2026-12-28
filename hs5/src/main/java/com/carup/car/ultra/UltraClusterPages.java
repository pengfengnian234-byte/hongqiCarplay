package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 多页仪表：6 页切换（对应主题 6 布局精神）。
 * P1 仪表（双表盘，UltraGaugeView 组合，窗口层直接构建）
 * P2 车辆信息 / P3 空调 / P4 数字仪表 / P5 胎压 —— 本文件
 * P6 MapsMedia = 隐藏本层，露出底层 TextureView（手机画布/地图）
 */
public final class UltraClusterPages {

    private UltraClusterPages() {
    }

    /** 通用数据页：标题 + 两列键值行。 */
    public static final class SignalPageView extends View {
        private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint value = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<String[]> rows = new ArrayList<>();
        private String pageTitle = "";
        private UltraClusterTheme theme;

        public SignalPageView(Context context, UltraClusterTheme t) {
            super(context);
            theme(t);
        }

        public void theme(UltraClusterTheme t) {
            theme = t;
            setBackgroundColor(t.background);
            title.setColor(t.text);
            title.setTextAlign(Paint.Align.CENTER);
            title.setFakeBoldText(true);
            label.setColor(t.tick);
            label.setTextAlign(Paint.Align.LEFT);
            value.setColor(t.text);
            value.setTextAlign(Paint.Align.RIGHT);
            invalidate();
        }

        public void page(String p) {
            pageTitle = p;
            invalidate();
        }

        /** rows: {label, value} 列表。 */
        public void update(List<String[]> data) {
            rows.clear();
            if (data != null) {
                rows.addAll(data);
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float density = getResources().getDisplayMetrics().density;
            title.setTextSize(15f * density);
            canvas.drawText(pageTitle, w / 2f, 26f * density, title);
            if (rows.isEmpty()) {
                label.setTextSize(12f * density);
                label.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("等待车辆数据…", w / 2f, h / 2f, label);
                label.setTextAlign(Paint.Align.LEFT);
                return;
            }
            label.setTextSize(13f * density);
            value.setTextSize(15f * density);
            float pad = 24f * density;
            float rowH = Math.min(34f * density, (h - 40f * density) / Math.max(1, rows.size()));
            float y = 48f * density;
            for (String[] row : rows) {
                canvas.drawText(row.length > 0 ? row[0] : "", pad, y, label);
                canvas.drawText(row.length > 1 ? row[1] : "", w - pad, y, value);
                y += rowH;
            }
        }
    }

    /** 数字仪表页（DigiBand 精神）：巨大速度数字 + 底部小表。 */
    public static final class DigitalPageView extends View {
        private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint unit = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gear = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float speed;
        private boolean has;
        private String gearText = "";
        private UltraClusterTheme theme;

        public DigitalPageView(Context context, UltraClusterTheme t) {
            super(context);
            theme(t);
        }

        public void theme(UltraClusterTheme t) {
            theme = t;
            setBackgroundColor(t.background);
            big.setColor(t.text);
            big.setTextAlign(Paint.Align.CENTER);
            big.setFakeBoldText(true);
            unit.setColor(t.tick);
            unit.setTextAlign(Paint.Align.CENTER);
            gear.setColor(t.trail);
            gear.setTextAlign(Paint.Align.CENTER);
            gear.setFakeBoldText(true);
            badge.setColor(t.accent);
            badge.setTextAlign(Paint.Align.LEFT);
            invalidate();
        }

        public void update(float v, boolean present, String g) {
            speed = v;
            has = present;
            gearText = g == null ? "" : g;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float density = getResources().getDisplayMetrics().density;
            big.setTextSize(Math.min(w * 0.34f, h * 0.5f));
            unit.setTextSize(14f * density);
            gear.setTextSize(20f * density);
            float shown = has ? speed : demoValue();
            canvas.drawText(String.valueOf(Math.round(shown)), w / 2f, h * 0.52f, big);
            canvas.drawText("km/h", w / 2f, h * 0.64f, unit);
            if (gearText.length() > 0) {
                canvas.drawText(gearText, w / 2f, h * 0.84f, gear);
            }
            if (!has) {
                badge.setTextSize(10f * density);
                canvas.drawText("DEMO", 8f * density, 16f * density, badge);
                if (isAttachedToWindow() && getWindowVisibility() == View.VISIBLE) {
                    postInvalidateOnAnimation();
                }
            }
        }

        private float demoValue() {
            float t = (android.os.SystemClock.elapsedRealtime() % 8000f) / 8000f;
            float f = t < 0.5f ? t * 2f : (1f - t) * 2f;
            return 240f * f;
        }
    }

    /** 胎压页：四角布局。 */
    public static final class TirePageView extends View {
        private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint corner = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint name = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float fl = -1f, fr = -1f, rl = -1f, rr = -1f;

        public TirePageView(Context context, UltraClusterTheme t) {
            super(context);
            setBackgroundColor(t.background);
            title.setColor(t.text);
            title.setTextAlign(Paint.Align.CENTER);
            title.setFakeBoldText(true);
            corner.setColor(t.trail);
            corner.setTextAlign(Paint.Align.CENTER);
            corner.setFakeBoldText(true);
            name.setColor(t.tick);
            name.setTextAlign(Paint.Align.CENTER);
        }

        public void update(float frontLeft, float frontRight, float rearLeft, float rearRight) {
            fl = frontLeft;
            fr = frontRight;
            rl = rearLeft;
            rr = rearRight;
            invalidate();
        }

        private String fmt(float bar) {
            return bar < 0 ? "--" : String.format(java.util.Locale.US, "%.2f bar", bar);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float density = getResources().getDisplayMetrics().density;
            title.setTextSize(15f * density);
            canvas.drawText("胎压", w / 2f, 26f * density, title);
            corner.setTextSize(17f * density);
            name.setTextSize(11f * density);
            boolean any = fl >= 0 || fr >= 0 || rl >= 0 || rr >= 0;
            if (!any) {
                name.setTextSize(12f * density);
                canvas.drawText("等待车辆数据…", w / 2f, h / 2f, name);
                return;
            }
            float xL = w * 0.28f;
            float xR = w * 0.72f;
            float yT = h * 0.36f;
            float yB = h * 0.74f;
            drawCorner(canvas, xL, yT, fmt(fl), "左前", density);
            drawCorner(canvas, xR, yT, fmt(fr), "右前", density);
            drawCorner(canvas, xL, yB, fmt(rl), "左后", density);
            drawCorner(canvas, xR, yB, fmt(rr), "右后", density);
        }

        private void drawCorner(Canvas c, float x, float y, String val, String label, float density) {
            c.drawText(val, x, y, corner);
            c.drawText(label, x, y + 16f * density, name);
        }
    }

    /** 媒体页：CarPlay NowPlaying（歌名/歌手），数据源 QisiMediaBridge(0x5001)。 */
    public static final class MediaPageView extends View {
        private final Paint header = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint artist = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String titleText = "";
        private String artistText = "";

        public MediaPageView(Context context, UltraClusterTheme t) {
            super(context);
            setBackgroundColor(t.background);
            header.setColor(t.tick);
            header.setTextAlign(Paint.Align.CENTER);
            title.setColor(t.text);
            title.setTextAlign(Paint.Align.CENTER);
            title.setFakeBoldText(true);
            artist.setColor(t.trail);
            artist.setTextAlign(Paint.Align.CENTER);
        }

        public void update(String t, String a) {
            titleText = t == null ? "" : t;
            artistText = a == null ? "" : a;
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0) {
                return;
            }
            title.setTextSize(Math.min(20f * getResources().getDisplayMetrics().density, w * 0.09f));
            artist.setTextSize(Math.min(14f * getResources().getDisplayMetrics().density, w * 0.06f));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float density = getResources().getDisplayMetrics().density;
            header.setTextSize(12f * density);
            canvas.drawText("正在播放 · CarPlay", w / 2f, 26f * density, header);
            if (titleText.isEmpty() && artistText.isEmpty()) {
                artist.setTextSize(12f * density);
                canvas.drawText("iPhone 播放媒体后显示", w / 2f, h / 2f, artist);
                return;
            }
            // 歌名过长截断
            String t = titleText;
            while (t.length() > 3 && title.measureText(t) > w * 0.9f) {
                t = t.substring(0, t.length() - 4) + "…";
            }
            canvas.drawText(t, w / 2f, h * 0.5f, title);
            canvas.drawText(artistText, w / 2f, h * 0.65f, artist);
        }
    }

    /** MapsMedia 页占位：全透明露出底层视频画布；无图时给轻提示。 */
    public static final class MapsMediaPageView extends View {
        private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public MapsMediaPageView(Context context, UltraClusterTheme t) {
            super(context);
            // 半透明底：视频可见，同时留提示
            setBackgroundColor(Color.TRANSPARENT);
            hint.setColor(0x66FFFFFF);
            hint.setTextAlign(Paint.Align.CENTER);
            hint.setTextSize(11f * getResources().getDisplayMetrics().density);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawText("MapsMedia · 手机画布直通（地图通道就绪后显示导航）",
                    getWidth() / 2f, 18f * getResources().getDisplayMetrics().density, hint);
        }
    }
}
