package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/**
 * 主题渲染器：按主题 package.json 的布局渲染页面背景
 * （布局底色 + 分区卡片：圆形表盘槽 / 圆角矩形卡片槽）。
 *
 * 主题画布 1920x720，分区 frame=[[x,y],[w,h]]；zoneShape=circular|rectangular{cornerRadius}。
 * 拉伸映射到实际视图（背景结构用途，可接受非等比）。
 */
public final class UltraThemePageView extends android.view.View {
    private static final String TAG = "CARUP-ULTRA";
    private static final int THEME_W = 1920;
    private static final int THEME_H = 720;

    private static JSONObject cachedPackage;
    private static JSONObject cachedLayout;
    private static int cachedLayoutIndex = -1;

    private final Paint bgPaint = new Paint();
    private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cardStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneLabel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private JSONArray zones;
    private boolean showZoneNames;
    /** true=不画底色只画分区卡（视频直通页用）。 */
    private boolean transparentBg;

    public UltraThemePageView(Context context) {
        super(context);
        bgPaint.setColor(Color.rgb(5, 8, 13));
        cardPaint.setStyle(Paint.Style.FILL);
        cardPaint.setColor(0x14FFFFFF); // 材质卡：8% 白
        cardStroke.setStyle(Paint.Style.STROKE);
        cardStroke.setStrokeWidth(2f);
        cardStroke.setColor(0x2EFFFFFF); // 18% 白描边
        zoneLabel.setColor(0x55FFFFFF);
        zoneLabel.setTextAlign(Paint.Align.CENTER);
    }

    public void setTransparentBackground(boolean transparent) {
        transparentBg = transparent;
        invalidate();
    }

    /** 加载指定布局（index 对应主题 layouts 数组）；失败保持纯色底。 */
    public void loadLayout(int layoutIndex, boolean labelZones) {
        showZoneNames = labelZones;
        try {
            JSONObject pkg = themePackage(getContext());
            if (pkg == null) {
                return;
            }
            JSONObject display = pkg.getJSONArray("displays").getJSONObject(0);
            if (layoutIndex < 0 || layoutIndex >= display.getJSONArray("layouts").length()) {
                return;
            }
            JSONObject layout = display.getJSONArray("layouts").getJSONObject(layoutIndex);
            String bg = layout.optString("backgroundColor", null);
            if (bg != null && bg.length() >= 9) {
                bgPaint.setColor(parseHex(bg));
            }
            zones = layout.optJSONArray("zones");
            invalidate();
        } catch (Throwable t) {
            Log.w(TAG, "theme layout load failed: " + t.getClass().getSimpleName());
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (!transparentBg) {
            canvas.drawRect(0, 0, w, h, bgPaint);
        }
        if (zones == null) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        zoneLabel.setTextSize(10f * density);
        for (int i = 0; i < zones.length(); i++) {
            try {
                JSONObject z = zones.getJSONObject(i);
                JSONArray frame = z.optJSONArray("frame");
                if (frame == null || frame.length() < 2) {
                    continue;
                }
                JSONArray origin = frame.getJSONArray(0);
                JSONArray size = frame.getJSONArray(1);
                float x = (float) origin.getDouble(0) * w / THEME_W;
                float y = (float) origin.getDouble(1) * h / THEME_H;
                float zw = (float) size.getDouble(0) * w / THEME_W;
                float zh = (float) size.getDouble(1) * h / THEME_H;
                rect.set(x, y, x + zw, y + zh);
                JSONObject shape = z.optJSONObject("zoneShape");
                boolean circular = shape != null && shape.has("circular");
                float radius = 24f * density;
                if (!circular && shape != null) {
                    JSONObject r = shape.optJSONObject("rectangular");
                    if (r != null) {
                        radius = (float) r.optDouble("cornerRadius", 56) * w / THEME_W;
                    }
                }
                if (circular) {
                    canvas.drawOval(rect, cardPaint);
                    canvas.drawOval(rect, cardStroke);
                } else {
                    canvas.drawRoundRect(rect, radius, radius, cardPaint);
                    canvas.drawRoundRect(rect, radius, radius, cardStroke);
                }
                if (showZoneNames) {
                    String name = z.optString("displayName", "");
                    if (!name.isEmpty()) {
                        canvas.drawText(name, rect.centerX(), rect.centerY(), zoneLabel);
                    }
                }
            } catch (Throwable ignored) {
                // 单个分区异常不影响其余
            }
        }
    }

    private static JSONObject themePackage(Context context) {
        try {
            if (cachedPackage != null) {
                return cachedPackage;
            }
            File file = new File(context.getFilesDir(), "carplay_ultra_theme_package.json");
            FileInputStream in = null;
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try {
                in = new FileInputStream(file);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                cachedPackage = new JSONObject(out.toString("UTF-8"));
            } finally {
                if (in != null) {
                    in.close();
                }
            }
            return cachedPackage;
        } catch (Throwable t) {
            Log.w(TAG, "theme package read failed: " + t.getClass().getSimpleName()
                    + "（从 assets 复制一份即可启用主题背景）");
            return null;
        }
    }

    /** 从 assets 复制主题 package.json 到 filesDir（Window attach 时调一次）。 */
    public static void extractFromAssets(Context context) {
        try {
            File out = new File(context.getFilesDir(), "carplay_ultra_theme_package.json");
            if (out.isFile()) {
                return;
            }
            try (java.io.InputStream in = context.getAssets().open(
                    "carplay-ultra-theme/package.json");
                 java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fo.write(buf, 0, n);
                }
            }
            cachedPackage = null;
            Log.i(TAG, "theme package extracted to filesDir");
        } catch (Throwable t) {
            Log.w(TAG, "theme extract failed: " + t.getClass().getSimpleName());
        }
    }

    /** "#RRGGBB[AA]" → Color。 */
    static int parseHex(String s) {
        try {
            String hex = s.startsWith("#") ? s.substring(1) : s;
            if (hex.length() == 8) {
                return Color.argBga(hex);
            }
            if (hex.length() == 6) {
                return Color.rgb(
                        Integer.parseInt(hex.substring(0, 2), 16),
                        Integer.parseInt(hex.substring(2, 4), 16),
                        Integer.parseInt(hex.substring(4, 6), 16));
            }
        } catch (Throwable ignored) {
        }
        return Color.rgb(5, 8, 13);
    }

    private static final class Color {
        static int rgb(int r, int g, int b) {
            return android.graphics.Color.rgb(r, g, b);
        }

        static int argBga(String hex8) {
            long v = Long.parseLong(hex8, 16);
            int r = (int) ((v >> 24) & 0xff);
            int g = (int) ((v >> 16) & 0xff);
            int b = (int) ((v >> 8) & 0xff);
            int a = (int) (v & 0xff);
            return android.graphics.Color.argb(a, r, g, b);
        }
    }
}
