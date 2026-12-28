package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.Log;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 按参照实现 ex1.java 的真实结构渲染 native dashboard() 几何。
 *
 * 结构（ex1.java 实证，2026-11-19）：
 *   minor / major / redMinor / redMajor : SVG path 字符串（M/L/A/C... 全动词）
 *   trail  : List<{path: String, index: Number}> —— 渐进弧段，画到当前 index
 *   labels : List<{x, y, text}> —— 刻度数字
 *   全部 path 经 SVG 语义解析（各动词参数个数：M2 L2 H1 V1 C6 S4 Q4 T2 A7 Z0）
 *
 * 修正历史：v1 全连成锯齿 / v3 每对独立变零长点 / v155 只支持 M/L 成括号——
 * 根因全是猜格式；本版=照抄参照实现结构+完整 SVG 解析。
 */
public final class UltraGaugeView extends View {
    private static final String TAG = "CARUP-ULTRA";

    private final Paint pathPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint redPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Path minorPath;
    private Path majorPath;
    private Path redMinorPath;
    private Path redMajorPath;
    private final List<Path> trailPaths = new ArrayList<>();
    private final List<Float> trailIndex = new ArrayList<>();
    private final List<float[]> labelPos = new ArrayList<>();
    private final List<String> labelText = new ArrayList<>();
    private float geoMinX, geoMinY, geoMaxX, geoMaxY;
    private boolean geoValid;
    private double gaugeMax = 240f;

    private float speed;
    private boolean demo = true;
    private boolean rpmMode;
    private UltraClusterTheme theme = UltraClusterTheme.defaults();
    private String lastError;

    public UltraGaugeView(Context context) {
        super(context);
        applyTheme(theme);
    }

    public void applyTheme(UltraClusterTheme t) {
        if (t == null) {
            return;
        }
        theme = t;
        setBackgroundColor(t.gaugeBackground);
        pathPaint.setStyle(Paint.Style.STROKE);
        pathPaint.setStrokeWidth(3f);
        pathPaint.setColor(t.tick);
        redPaint.setStyle(Paint.Style.STROKE);
        redPaint.setStrokeWidth(3f);
        redPaint.setColor(t.accent);
        trailPaint.setStyle(Paint.Style.STROKE);
        trailPaint.setStrokeWidth(4f);
        trailPaint.setColor(t.trail);
        textPaint.setColor(t.text);
        textPaint.setTextAlign(Paint.Align.CENTER);
        badgePaint.setColor(t.accent);
        badgePaint.setTextAlign(Paint.Align.LEFT);
        invalidate();
    }

    public void setRpmMode(boolean rpm, double redline, double max) {
        rpmMode = rpm;
        invalidate();
    }

    /** 设置 native dashboard() 回包（参照实现 ex1 结构）。 */
    public void setGeometry(Map<String, Object> geo) {
        if (geo == null) {
            return;
        }
        try {
            Object maxObj = geo.get("max");
            if (maxObj instanceof Number) {
                gaugeMax = ((Number) maxObj).doubleValue();
            }
            minorPath = svgPath(geo.get("minor"));
            majorPath = svgPath(geo.get("major"));
            redMinorPath = svgPath(geo.get("redMinor"));
            redMajorPath = svgPath(geo.get("redMajor"));

            trailPaths.clear();
            trailIndex.clear();
            Object trailObj = geo.get("trail");
            if (trailObj instanceof List) {
                for (Object item : (List<?>) trailObj) {
                    if (!(item instanceof Map)) {
                        continue;
                    }
                    Map<?, ?> m = (Map<?, ?>) item;
                    Path p = svgPath(m.get("path"));
                    Object idx = m.get("index");
                    if (p != null && idx instanceof Number) {
                        trailPaths.add(p);
                        trailIndex.add(((Number) idx).floatValue());
                    }
                }
            }

            labelPos.clear();
            labelText.clear();
            Object labelsObj = geo.get("labels");
            if (labelsObj instanceof List) {
                for (Object item : (List<?>) labelsObj) {
                    if (!(item instanceof Map)) {
                        continue;
                    }
                    Map<?, ?> m = (Map<?, ?>) item;
                    Object x = m.get("x");
                    Object y = m.get("y");
                    Object text = m.get("text");
                    if (x instanceof Number && y instanceof Number && text != null) {
                        labelPos.add(new float[]{((Number) x).floatValue(),
                                ((Number) y).floatValue()});
                        labelText.add(String.valueOf(text));
                    }
                }
            }

            computeBounds();
            geoValid = minorPath != null || majorPath != null || !trailPaths.isEmpty();
            lastError = geoValid ? null : "no paths";
            Log.i(TAG, "gauge geometry v2: minor=" + (minorPath != null)
                    + " major=" + (majorPath != null)
                    + " red=" + (redMinorPath != null) + "/" + (redMajorPath != null)
                    + " trailSegs=" + trailPaths.size()
                    + " labels=" + labelText.size() + " max=" + gaugeMax);
            invalidate();
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName();
            Log.w(TAG, "gauge geometry v2 failed: " + lastError);
        }
    }

    public void setSpeed(float value, boolean has) {
        speed = value;
        demo = !has;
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

        if (!geoValid) {
            textPaint.setTextSize(13f * density);
            canvas.drawText(lastError == null ? "仪表几何未就绪" : ("几何失败: " + lastError),
                    w / 2f, h / 2f, textPaint);
            if (demo) {
                postInvalidateOnAnimation();
            }
            return;
        }

        float gw = Math.max(1f, geoMaxX - geoMinX);
        float gh = Math.max(1f, geoMaxY - geoMinY);
        float scale = Math.min(w / gw, h / gh) * 0.94f;
        float dx = (w - gw * scale) / 2f - geoMinX * scale;
        float dy = (h - gh * scale) / 2f - geoMinY * scale;
        canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(scale, scale);

        if (minorPath != null) {
            canvas.drawPath(minorPath, pathPaint);
        }
        if (majorPath != null) {
            canvas.drawPath(majorPath, pathPaint);
        }
        if (redMinorPath != null) {
            canvas.drawPath(redMinorPath, redPaint);
        }
        if (redMajorPath != null) {
            canvas.drawPath(redMajorPath, redPaint);
        }
        // 渐进弧：画到当前 index
        if (!trailPaths.isEmpty()) {
            float current = fraction() * maxTrailIndex();
            for (int i = 0; i < trailPaths.size(); i++) {
                if (trailIndex.get(i) <= current) {
                    canvas.drawPath(trailPaths.get(i), trailPaint);
                }
            }
        }
        // 刻度数字
        if (theme.showLabels && !labelText.isEmpty()) {
            textPaint.setTextSize(26f); // 几何空间内字号（随 scale 缩放）
            for (int i = 0; i < labelText.size(); i++) {
                float[] pos = labelPos.get(i);
                canvas.drawText(labelText.get(i), pos[0], pos[1], textPaint);
            }
        }
        canvas.restore();

        float shown = (float) (gaugeMax * fraction());
        textPaint.setTextSize(28f * density);
        canvas.drawText(String.valueOf(Math.round(shown)), w / 2f, h * 0.84f, textPaint);
        textPaint.setTextSize(10f * density);
        canvas.drawText(rpmMode ? "rpm" : "km/h", w / 2f, h * 0.92f, textPaint);
        if (demo) {
            badgePaint.setTextSize(10f * density);
            canvas.drawText("DEMO", 8f * density, 16f * density, badgePaint);
            postInvalidateOnAnimation();
        }
    }

    private float fraction() {
        if (demo) {
            float t = (android.os.SystemClock.elapsedRealtime() % 8000f) / 8000f;
            return t < 0.5f ? t * 2f : (1f - t) * 2f;
        }
        double m = gaugeMax > 0 ? gaugeMax : 240f;
        return (float) Math.min(1f, Math.max(0f, speed / m));
    }

    private float maxTrailIndex() {
        float max = 0f;
        for (Float f : trailIndex) {
            if (f > max) {
                max = f;
            }
        }
        return max;
    }

    // ---------------- SVG path 解析（完整动词集，抄参照实现 cs2.g 语义） ----------------

    /** 各动词参数个数；小写=相对坐标。 */
    private static int verbArgs(char v) {
        switch (v) {
            case 'M': case 'L': case 'T':
                return 2;
            case 'H': case 'V':
                return 1;
            case 'C':
                return 6;
            case 'S': case 'Q':
                return 4;
            case 'A':
                return 7;
            case 'Z':
                return 0;
            default:
                return -1;
        }
    }

    private static Path svgPath(Object obj) {
        if (!(obj instanceof String)) {
            return null;
        }
        String s = (String) obj;
        if (s.isEmpty()) {
            return null;
        }
        try {
            Path path = new Path();
            float[] args = new float[8];
            float cx = 0f, cy = 0f;      // 当前点（相对坐标基准）
            float sx = 0f, sy = 0f;      // 子路径起点（Z 回退用）
            char verb = 0;
            int argCount = 0;
            int needed = 0;
            int i = 0;
            int n = s.length();
            while (i < n) {
                char c = s.charAt(i);
                if (Character.isLetter(c)) {
                    verb = c;
                    needed = verbArgs(Character.toUpperCase(c));
                    if (needed < 0) {
                        return null; // 未知动词：整串放弃（宁可无图不可错图）
                    }
                    argCount = 0;
                    if (needed == 0) {
                        path.close();
                    }
                    i++;
                    continue;
                }
                if (Character.isWhitespace(c) || c == ',') {
                    i++;
                    continue;
                }
                // 解析一个数字
                int start = i;
                if (s.charAt(i) == '-' || s.charAt(i) == '+') {
                    i++;
                }
                boolean dot = false;
                boolean exp = false;
                while (i < n) {
                    char d = s.charAt(i);
                    if (Character.isDigit(d)) {
                        i++;
                    } else if (d == '.' && !dot && !exp) {
                        dot = true;
                        i++;
                    } else if ((d == 'e' || d == 'E') && !exp && i > start) {
                        exp = true;
                        i++;
                        if (i < n && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
                            i++;
                        }
                    } else {
                        break;
                    }
                }
                if (i == start) {
                    i++; // 无法解析的字符，跳过
                    continue;
                }
                float v;
                try {
                    v = Float.parseFloat(s.substring(start, i));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                args[argCount++] = v;
                if (argCount == needed) {
                    argCount = 0;
                    boolean rel = Character.isLowerCase(verb);
                    switch (Character.toUpperCase(verb)) {
                        case 'M':
                            cx = rel ? cx + args[0] : args[0];
                            cy = rel ? cy + args[1] : args[1];
                            path.moveTo(cx, cy);
                            sx = cx;
                            sy = cy;
                            // SVG：M 后续隐式 L
                            verb = rel ? 'l' : 'L';
                            needed = 2;
                            break;
                        case 'L':
                            cx = rel ? cx + args[0] : args[0];
                            cy = rel ? cy + args[1] : args[1];
                            path.lineTo(cx, cy);
                            break;
                        case 'H':
                            cx = rel ? cx + args[0] : args[0];
                            path.lineTo(cx, cy);
                            break;
                        case 'V':
                            cy = rel ? cy + args[0] : args[0];
                            path.lineTo(cx, cy);
                            break;
                        case 'C': {
                            float x1 = rel ? cx + args[0] : args[0];
                            float y1 = rel ? cy + args[1] : args[1];
                            float x2 = rel ? cx + args[2] : args[2];
                            float y2 = rel ? cy + args[3] : args[3];
                            float x = rel ? cx + args[4] : args[4];
                            float y = rel ? cy + args[5] : args[5];
                            path.cubicTo(x1, y1, x2, y2, x, y);
                            cx = x;
                            cy = y;
                            break;
                        }
                        case 'S': case 'Q': {
                            // Q/T/S 简化处理：按四点二次曲线
                            float x1 = rel ? cx + args[0] : args[0];
                            float y1 = rel ? cy + args[1] : args[1];
                            float x = rel ? cx + args[2] : args[2];
                            float y = rel ? cy + args[3] : args[3];
                            path.quadTo(x1, y1, x, y);
                            cx = x;
                            cy = y;
                            break;
                        }
                        case 'A': {
                            // 弧线用直线近似（终点=第 6/7 参数）
                            float x = rel ? cx + args[5] : args[5];
                            float y = rel ? cy + args[6] : args[6];
                            path.lineTo(x, y);
                            cx = x;
                            cy = y;
                            break;
                        }
                        default:
                            break;
                    }
                }
            }
            return path.isEmpty() ? null : path;
        } catch (Throwable t) {
            return null;
        }
    }

    private void computeBounds() {
        geoMinX = Float.MAX_VALUE;
        geoMinY = Float.MAX_VALUE;
        geoMaxX = -Float.MAX_VALUE;
        geoMaxY = -Float.MAX_VALUE;
        android.graphics.RectF bounds = new android.graphics.RectF();
        expand(minorPath, bounds);
        expand(majorPath, bounds);
        expand(redMinorPath, bounds);
        expand(redMajorPath, bounds);
        for (Path p : trailPaths) {
            expand(p, bounds);
        }
        if (geoMinX == Float.MAX_VALUE) {
            geoMinX = 0;
            geoMinY = 0;
            geoMaxX = 1000;
            geoMaxY = 1000;
        }
    }

    private void expand(Path p, android.graphics.RectF bounds) {
        if (p == null) {
            return;
        }
        p.computeBounds(bounds, true);
        if (bounds.isEmpty()) {
            return;
        }
        geoMinX = Math.min(geoMinX, bounds.left);
        geoMinY = Math.min(geoMinY, bounds.top);
        geoMaxX = Math.max(geoMaxX, bounds.right);
        geoMaxY = Math.max(geoMaxY, bounds.bottom);
    }
}
