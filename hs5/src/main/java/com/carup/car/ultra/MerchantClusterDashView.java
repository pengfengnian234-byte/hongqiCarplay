package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.content.res.AssetManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import org.xmlpull.v1.XmlPullParser;

import com.shilapi.xcertplay.airplay.ultra.LiviUltraNative;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 参照实现 gx1（仪表绘制，非抬头显）的移植（gx1.java，2026-12-17）。
 *
 * 结构原样保留：
 *   - 先在 1280×720 的虚拟画布上画，再整体等比居中缩放到实际控件尺寸（gx1.onDraw 同款）；
 *   - 左右表盘几何来自 native：LiviUltraNative.dashboard({max,step,rpm,redline})（参照实现 g32.G 同款调用）；
 *   - 表盘绘制顺序：阴影 → minor → major → redMinor(140) → redMajor → caps → trail → 指针 → 刻度数字；
 *   - 车速大字 + 单位、挡位、油温/油量条、页码点、灯光/转向等 telltale。
 *
 * 第一阶段（本文件）：表盘 + 车速/挡位/油温/油量 + 页码点 + 背景。
 * 第二阶段：lx1 的 SVG 图标（导航卡、灯光图标）与 Roboto 字形。
 */
public final class MerchantClusterDashView extends View {
    private static final String TAG = "CARUP-CLUSTER";

    private static final float CANVAS_W = 1280f;
    private static final float CANVAS_H = 720f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface font;
    private final Paint needlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 参照实现 lx1 构造里的画笔（lx1.java:756-758）：抗锯齿，描边圆头圆角。图标专用，不动表盘的 paint。 */
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 参照实现 nx1：车型/最高车速/刻度步长/最高转速/红区转速/单位/温度单位。 */
    private int maxSpeedKph = 200;
    private int speedScaleStep = 40;
    private int rpmMax = 5000;
    private int redlineRpm = 4500;
    private String speedUnit = "kmh";
    private String tempUnit = "celsius";
    private int carType = 1;

    private Gauge speedGauge;
    private Gauge rpmGauge;
    private String gaugeKey = "";
    private float gearShiftX = 0f;

    /** 参照实现 gx1 的动画状态：l0/m0 当前显示值，n0/o0 起点，p0/q0 目标，r0/s0 起始时刻。 */
    private float dispSpeed, dispRpm;
    private float fromSpeed, fromRpm, toSpeed, toRpm;
    private long speedAnimStart, rpmAnimStart;

    private final Map<String, Object> data = new LinkedHashMap<>();
    /**
     * 参照实现 gx1 的 t0 / u0 / v0（gx1.java:46-47）。
     * t0 = 已附着（gx1 构造里就是 true，gx1.java:66；附着 / 分离时改写），u0 = 动画续帧已排队，v0 = 500ms 心跳已排队。
     */
    private boolean attached = true;
    private boolean framePending;
    private boolean heartbeatPending;
    /** 参照实现 w0：下一帧续画；参照实现 x0：500ms 心跳（dx1 的 case 0 / 1，都是清标志 + invalidate）。 */
    private final Runnable frameTick = new Runnable() {
        @Override
        public void run() {
            framePending = false;
            invalidate();
        }
    };
    private final Runnable heartbeatTick = new Runnable() {
        @Override
        public void run() {
            heartbeatPending = false;
            invalidate();
        }
    };
    private boolean night = true;
    private boolean fullMap;
    private String layout = "livi.clusterFull";
    private int accent = 0xFF4FC3F7;
    private final List<String> pageIds = new ArrayList<>();
    private final Map<String, SvgIcon> iconCache = new java.util.HashMap<>();
    private long lastNavLog;
    private int currentPage;

    public MerchantClusterDashView(Context context) {
        super(context);
        Typeface f;
        try {
            f = Typeface.createFromAsset(context.getAssets(), "livi-ui/fonts/Roboto-400.ttf");
        } catch (Throwable t) {
            f = Typeface.DEFAULT;
        }
        font = f;
        textPaint.setTypeface(font);
        needlePaint.setStyle(Paint.Style.FILL);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        pageIds.add("livi.clusterFull");
        pageIds.add("livi.clusterOnly");
        pageIds.add("livi.navFull");
        pageIds.add("livi.navMini");
    }

    // ---------------------------------------------------------------- 数据/主题

    public void setLayout(String id) {
        if (id == null || id.equals(layout)) {
            return;
        }
        layout = id;
        fullMap = "livi.navFull".equals(id);
        currentPage = Math.max(0, pageIds.indexOf(id));
        invalidate();
    }

    public void setNightMode(boolean on) {
        if (night != on) {
            night = on;
            invalidate();
        }
    }

    public void setAccent(int color) {
        accent = color;
        invalidate();
    }

    /** 手动覆盖量程（当前没有调用方）。setData 会用数据表的同名键覆盖，数据表优先。 */
    public void setVehicleConf(int maxKph, int step, int maxRpm, int redline, String unit) {
        maxSpeedKph = maxKph > 0 ? maxKph : maxSpeedKph;
        speedScaleStep = step > 0 ? step : speedScaleStep;
        rpmMax = maxRpm > 0 ? maxRpm : rpmMax;
        redlineRpm = redline > 0 ? redline : redlineRpm;
        speedUnit = unit != null ? unit : speedUnit;
        invalidate();
    }

    public void setData(Map<String, Object> values) {
        if (values == null) {
            return;
        }
        // 参照实现 bg（字节码 2231-2362） —— synchronized (gx1) 里只收「不以 _ 开头且值有变」的键，
        // 一个都没变就不再启动动画、不排重绘（数值按 doubleValue 比，其余按 equals）。
        // v2 保留原有的一点：新表里没有的键仍从数据表移除（参照实现是 putAll、不删键），有键被移除同样算有变。
        if (!dataChanged(values)) {
            return;
        }
        data.clear();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key == null || !key.startsWith("_")) {
                data.put(key, entry.getValue());
            }
        }
        // 参照实现 gx1 的温度单位与车型来自 nx1（gf.f() putAll 进数据表的 temperatureUnit / carType），
        // v2 数据表同样带这两个键（UltraClusterWindow.java:1419-1420），读进来，否则华氏度与电池图标永远不生效。
        Object temperatureUnit = values.get("temperatureUnit");
        if (temperatureUnit instanceof String && !((String) temperatureUnit).isEmpty()) {
            tempUnit = (String) temperatureUnit;
        }
        Object carTypeValue = values.get("carType");
        if (carTypeValue instanceof Number) {
            carType = ((Number) carTypeValue).intValue();
        }
        // 参照实现 gx1.java:553-561 —— 车速单位 / 最高车速 / 刻度步长取 gx1.d0（nx1，bg.java:701 从 Livi
        // 设置更新），最高 / 红线转速取数据表的 rpmMax / redlineRpm（gx1.g）。nx1.e() 把同一组值放进数据表，
        // v2 的数据表也带（VehicleDataHub.c0()），从数据表读，否则 mph 与自定义量程不生效；
        // 量程键（ensureGauges）变了才重算几何，与参照实现一致。
        MerchantDashConf conf = MerchantDashConf.read(values,
                MerchantDashConf.of(maxSpeedKph, speedScaleStep, rpmMax, redlineRpm, speedUnit));
        maxSpeedKph = conf.maxSpeedKph;
        speedScaleStep = conf.speedScaleStep;
        rpmMax = conf.rpmMax;
        redlineRpm = conf.redlineRpm;
        speedUnit = conf.speedUnit;
        long now = SystemClock.uptimeMillis();
        Object sp = data.get("speedKph");
        if (sp instanceof Number) {
            setTarget(true, ((Number) sp).floatValue(), now);
        }
        Object rpm = data.get("rpm");
        if (rpm instanceof Number) {
            setTarget(false, ((Number) rpm).floatValue(), now);
        }
        // 参照实现 bg（字节码 2468-2486）：c0.putAll 后 t0 && !u0 → u0 = true、postOnAnimation(w0)，与动画续帧共用一个排队位
        scheduleFrame();
    }

    /** 新表相对数据表有没有变化：有非内部键的值变了 / 新增了，或数据表里有键要从新表里消失。包内可见，供 JVM 单测。 */
    boolean dataChanged(Map<String, Object> values) {
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key != null && key.startsWith("_")) {
                continue;
            }
            if (!data.containsKey(key) || !sameValue(data.get(key), entry.getValue())) {
                return true;
            }
        }
        for (String key : data.keySet()) {
            if (!values.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    /** 参照实现 bg（字节码 2318-2339）：两边都是数按 doubleValue 比（cmpg-double：NaN 恒不等、+0 与 -0 不等），其余按 equals。 */
    static boolean sameValue(Object old, Object value) {
        if (old instanceof Number && value instanceof Number) {
            double a = ((Number) old).doubleValue();
            double b = ((Number) value).doubleValue();
            return !Double.isNaN(a) && !Double.isNaN(b) && Double.compare(a, b) == 0;
        }
        return old == value || (old != null && old.equals(value));
    }

    /** 参照实现 bg（字节码 2472-2486）：已附着且没有续帧在排队才排下一帧。 */
    private void scheduleFrame() {
        if (attached && !framePending) {
            framePending = true;
            postOnAnimation(frameTick);
        }
    }

    /** 参照实现 gx1（字节码 3799-3818）：已附着且没有心跳在排队才排 500ms 心跳。 */
    private void scheduleHeartbeat() {
        if (attached && !heartbeatPending) {
            heartbeatPending = true;
            postDelayed(heartbeatTick, 500L);
        }
    }

    /** 参照实现 gx1（字节码 3674-3715）：显示值还没到目标，且动画起点距今不到 420ms。 */
    static boolean animating(float displayed, float target, long start, long now) {
        return displayed != target && now - start < 420L;
    }

    /**
     * 参照实现 gx1（字节码 3717-3797）的心跳条件：turnSignal 是 left / right，或 turnLeft / turnRight / hazards 为真，
     * 或布局是 livi.navMini（无导航时画时钟）。参照实现三个开关只认 Boolean.TRUE；v2 的数据表也用 1 / 0 表示，
     * 所以这里与 drawTelltales 一样按「Boolean 或非 0 的数」判，保证图标可能亮着时心跳一定在跑。
     */
    static boolean heartbeatNeeded(String turnSignal, Object turnLeft, Object turnRight, Object hazards, String layout) {
        return "left".equals(turnSignal) || "right".equals(turnSignal)
                || truthy(turnLeft) || truthy(turnRight) || truthy(hazards)
                || "livi.navMini".equals(layout);
    }

    static boolean truthy(Object v) {
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        return v instanceof Number && ((Number) v).intValue() != 0;
    }

    private void setTarget(boolean speed, float value, long now) {
        if (speed) {
            if (value == toSpeed) {
                return;
            }
            fromSpeed = dispSpeed;
            toSpeed = value;
            speedAnimStart = now;
        } else {
            if (value == toRpm) {
                return;
            }
            fromRpm = dispRpm;
            toRpm = value;
            rpmAnimStart = now;
        }
    }

    // ---------------------------------------------------------------- 表盘几何

    /** 参照实现 g32.G：几何由 native 的 dashboard() 计算，参数是 bplist {max, step, rpm, redline}。 */
    private static Map<String, Object> geometry(int max, int step, int redline, boolean rpm) {
        try {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("max", max);
            req.put("step", step);
            req.put("rpm", rpm);
            req.put("redline", redline);
            byte[] out = LiviUltraNative.dashboard(com.carup.car.ultra.nativecore.UltraBplist.encode(req));
            Object parsed = out != null ? com.carup.car.ultra.nativecore.UltraBplist.parse(out) : null;
            if (parsed instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) parsed;
                return typed;
            }
        } catch (Throwable t) {
            Log.w(TAG, "dashboard geometry failed: " + t.getClass().getSimpleName());
        }
        return null;
    }

    /**
     * 参照实现 ex1 的解析结果：路径 + 每段 trail 的 index + 刻度文字位置 + 表心阴影（ex1.k / ex1.l）。
     */
    static final class Gauge {
        float max, overflow, labelSize;
        float cx, cy, radius, fit, ticks, redlineIndex;
        /** shadowHalf 与 ALPHA_8 阴影位图；三个键不齐全时 shadow 为 null，不画。 */
        float shadowHalf;
        Bitmap shadow;
        Path minor, major, redMinor, redMajor;
        final List<Path> caps = new ArrayList<>();
        final List<Float> capOpacity = new ArrayList<>();
        final List<Path> trail = new ArrayList<>();
        final List<Float> trailIndex = new ArrayList<>();
        final List<float[]> labels = new ArrayList<>();
        final List<String> labelText = new ArrayList<>();

        static Gauge from(Map<String, Object> geo) {
            if (geo == null) {
                return null;
            }
            Gauge g = new Gauge();
            g.max = num(geo.get("max"), 1f);
            g.overflow = num(geo.get("overflow"), 0f);
            g.labelSize = num(geo.get("labelSize"), 22f);
            g.cx = num(geo.get("cx"), 0f);
            g.cy = num(geo.get("cy"), 0f);
            g.radius = num(geo.get("radius"), 100f);
            g.fit = num(geo.get("fit"), 1f);
            g.ticks = num(geo.get("ticks"), 0f);
            g.redlineIndex = num(geo.get("redlineIndex"), 0f);
            g.shadowHalf = num(geo.get("shadowHalf"), 0f);
            g.shadow = shadowBitmap(geo.get("shadowHalf"), geo.get("shadowSize"), geo.get("shadowAlpha"));
            g.minor = svgPath(geo.get("minor"));
            g.major = svgPath(geo.get("major"));
            g.redMinor = svgPath(geo.get("redMinor"));
            g.redMajor = svgPath(geo.get("redMajor"));
            Object caps = geo.get("caps");
            if (caps instanceof List) {
                for (Object item : (List<?>) caps) {
                    if (!(item instanceof Map)) {
                        continue;
                    }
                    Map<?, ?> m = (Map<?, ?>) item;
                    Path p = svgPath(m.get("path"));
                    if (p != null) {
                        g.caps.add(p);
                        g.capOpacity.add(num(m.get("opacity"), 1f));
                    }
                }
            }
            Object trail = geo.get("trail");
            if (trail instanceof List) {
                for (Object item : (List<?>) trail) {
                    if (!(item instanceof Map)) {
                        continue;
                    }
                    Map<?, ?> m = (Map<?, ?>) item;
                    Path p = svgPath(m.get("path"));
                    if (p != null) {
                        g.trail.add(p);
                        g.trailIndex.add(num(m.get("index"), 0f));
                    }
                }
            }
            Object labels = geo.get("labels");
            if (labels instanceof List) {
                for (Object item : (List<?>) labels) {
                    if (!(item instanceof Map)) {
                        continue;
                    }
                    Map<?, ?> m = (Map<?, ?>) item;
                    Object x = m.get("x");
                    Object y = m.get("y");
                    Object text = m.get("text");
                    if (x instanceof Number && y instanceof Number && text != null) {
                        g.labels.add(new float[]{((Number) x).floatValue(), ((Number) y).floatValue()});
                        g.labelText.add(String.valueOf(text));
                    }
                }
            }
            return g;
        }

        private static float num(Object o, float dflt) {
            return o instanceof Number ? ((Number) o).floatValue() : dflt;
        }
    }

    /**
     * 参照实现 ex1.k / ex1.l —— 表心阴影位图。三个键齐全、合法才建 ALPHA_8 位图，否则返回 null（不画）。
     * 参照实现把 shadowHalf / shadowSize / shadowAlpha 当必填，缺键或字节数不足会空指针 / 越界（ex1.java:22,34-45）；
     * 这里有意不照抄：仪表不能因为主题包少一个键而崩。
     */
    private static Bitmap shadowBitmap(Object half, Object size, Object alpha) {
        int side = shadowSize(half, size, alpha);
        if (side <= 0) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ALPHA_8);
        byte[] src = (byte[]) alpha;
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(bitmap.getHeight() * bitmap.getRowBytes());
        for (int row = 0; row < bitmap.getHeight(); row++) {
            buffer.position(bitmap.getRowBytes() * row);
            buffer.put(src, bitmap.getWidth() * row, bitmap.getWidth());
        }
        buffer.rewind();
        bitmap.copyPixelsFromBuffer(buffer);
        return bitmap;
    }

    /**
     * 阴影位图边长：shadowHalf、shadowSize 是数，shadowSize 取整后 ≥ 1，shadowAlpha 是 byte[] 且不少于 side*side 字节；
     * 否则 0 = 不画。
     */
    static int shadowSize(Object half, Object size, Object alpha) {
        if (!(half instanceof Number) || !(size instanceof Number) || !(alpha instanceof byte[])) {
            return 0;
        }
        float value = ((Number) size).floatValue();
        int side = (int) value;
        if (!Float.isFinite(value) || side < 1 || ((byte[]) alpha).length < (long) side * side) {
            return 0;
        }
        return side;
    }

    /** 参照实现 gx1.a()：深色主题阴影 0x8C000000（-1946157056），浅色 0xB8FFFFFF（-1191182337）。 */
    static int shadowColor(boolean dark) {
        return dark ? 0x8C000000 : 0xB8FFFFFF;
    }

    private static void releaseShadow(Gauge g) {
        if (g != null && g.shadow != null) {
            g.shadow.recycle();
            g.shadow = null;
        }
    }

    /** 参照实现 cs2.g：SVG path 字符串 → Path（M L H V C S Q T A Z）。 */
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
            float[] a = new float[8];
            float cx = 0f, cy = 0f, sx = 0f, sy = 0f;
            char verb = 0;
            int argc = 0, need = 0, i = 0, n = s.length();
            while (i < n) {
                char c = s.charAt(i);
                if (Character.isLetter(c)) {
                    verb = c;
                    need = argc(Character.toUpperCase(c));
                    if (need < 0) {
                        return null;
                    }
                    argc = 0;
                    i++;
                    if (need == 0) {
                        path.close();
                        cx = sx;
                        cy = sy;
                    }
                    continue;
                }
                if (Character.isWhitespace(c) || c == ',') {
                    i++;
                    continue;
                }
                int start = i;
                if (c == '-' || c == '+') {
                    i++;
                }
                boolean dot = false;
                while (i < n) {
                    char ch = s.charAt(i);
                    if (Character.isDigit(ch)) {
                        i++;
                    } else if (ch == '.' && !dot) {
                        dot = true;
                        i++;
                    } else {
                        break;
                    }
                }
                boolean exp = i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E');
                if (exp) {
                    i++;
                    if (i < n && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
                        i++;
                    }
                    while (i < n && Character.isDigit(s.charAt(i))) {
                        i++;
                    }
                }
                if (i == start) {
                    i++;
                    continue;
                }
                a[argc++] = Float.parseFloat(s.substring(start, i));
                if (argc < need) {
                    continue;
                }
                switch (Character.toUpperCase(verb)) {
                    case 'M':
                        cx = a[0];
                        cy = a[1];
                        sx = cx;
                        sy = cy;
                        path.moveTo(cx, cy);
                        verb = 'L';
                        break;
                    case 'L':
                        cx = a[0];
                        cy = a[1];
                        path.lineTo(cx, cy);
                        break;
                    case 'H':
                        cx = a[0];
                        path.lineTo(cx, cy);
                        break;
                    case 'V':
                        cy = a[0];
                        path.lineTo(cx, cy);
                        break;
                    case 'C':
                        path.cubicTo(a[0], a[1], a[2], a[3], a[4], a[5]);
                        cx = a[4];
                        cy = a[5];
                        break;
                    case 'S':
                        path.cubicTo(cx, cy, a[0], a[1], a[2], a[3]);
                        cx = a[2];
                        cy = a[3];
                        break;
                    case 'Q':
                        path.quadTo(a[0], a[1], a[2], a[3]);
                        cx = a[2];
                        cy = a[3];
                        break;
                    case 'T':
                        path.quadTo(cx, cy, a[0], a[1]);
                        cx = a[0];
                        cy = a[1];
                        break;
                    case 'A':
                        path.rQuadTo(0f, 0f, 0f, 0f);
                        cx = a[5];
                        cy = a[6];
                        path.lineTo(cx, cy);
                        break;
                    default:
                        break;
                }
                argc = 0;
            }
            return path;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int argc(char v) {
        switch (v) {
            case 'M':
            case 'L':
            case 'T':
                return 2;
            case 'H':
            case 'V':
                return 1;
            case 'C':
                return 6;
            case 'S':
            case 'Q':
                return 4;
            case 'A':
                return 7;
            case 'Z':
                return 0;
            default:
                return -1;
        }
    }

    private void ensureGauges() {
        // 量程键与车速几何上限走 MerchantDashConf（gx1.java:557-559 同式），字段由 setData 读数据表更新
        String key = MerchantDashConf.gaugeKey(maxSpeedKph, speedScaleStep, speedUnit, rpmMax, redlineRpm);
        if (key.equals(gaugeKey)) {
            return;
        }
        int max = MerchantDashConf.speedGaugeMax(maxSpeedKph, speedUnit);
        // 旧表盘的阴影位图随旧表盘一起换掉，先回收再建新的（每张 ALPHA_8 = 边长² 字节）
        releaseShadow(speedGauge);
        releaseShadow(rpmGauge);
        speedGauge = Gauge.from(geometry(max, speedScaleStep, 0, false));
        rpmGauge = Gauge.from(geometry(rpmMax, 1000, redlineRpm, true));
        gaugeKey = key;
        if (speedGauge != null) {
            Log.i(TAG, "gauge speed geom cx=" + speedGauge.cx + " cy=" + speedGauge.cy
                    + " r=" + speedGauge.radius + " fit=" + speedGauge.fit + " ticks=" + speedGauge.ticks
                    + " label=" + speedGauge.labelSize + " overflow=" + speedGauge.overflow
                    + " labels=" + speedGauge.labels.size() + " trail=" + speedGauge.trail.size());
        }
        if (rpmGauge != null) {
            Log.i(TAG, "gauge rpm geom cx=" + rpmGauge.cx + " cy=" + rpmGauge.cy
                    + " r=" + rpmGauge.radius + " fit=" + rpmGauge.fit + " ticks=" + rpmGauge.ticks
                    + " label=" + rpmGauge.labelSize + " overflow=" + rpmGauge.overflow
                    + " labels=" + rpmGauge.labels.size() + " trail=" + rpmGauge.trail.size());
        }
    }

    // ---------------------------------------------------------------- 绘制

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        dispSpeed = anim(dispSpeed, toSpeed, speedAnimStart, now);
        dispRpm = anim(dispRpm, toRpm, rpmAnimStart, now);

        int bg = ("livi.clusterFull".equals(layout) || "livi.clusterOnly".equals(layout)) ? 0
                : (night ? Color.BLACK : 0xFFF6F7F9);
        canvas.drawColor(bg);

        float scale = Math.min(w / CANVAS_W, h / CANVAS_H);
        if (scale < 0.01f) {
            scale = 0.01f;
        }
        canvas.save();
        canvas.translate((w - CANVAS_W * scale) / 2f, (h - CANVAS_H * scale) / 2f);
        canvas.scale(scale, scale);

        if (!"livi.clusterOnly".equals(layout)) {
            ensureGauges();
            int textColor = night ? Color.WHITE : Color.BLACK;
            int dim = night ? 0xFFBDBDBD : 0xFF616161;
            int dim2 = night ? 0xFF555555 : 0xFFBDBDBD;
            float unitScale = MerchantDashConf.unitScale(speedUnit);
            float maxOverflow = Math.max(speedGauge != null ? speedGauge.overflow : 0f,
                    rpmGauge != null ? rpmGauge.overflow : 0f);
            float centerGap = 0f;

            if (speedGauge != null) {
                drawGauge(canvas, speedGauge, (-32f + maxOverflow) - centerGap,
                        dispSpeed * unitScale, false, textColor, dim, dim2);
            }
            if (rpmGauge != null) {
                drawGauge(canvas, rpmGauge, (850f) - maxOverflow + centerGap,
                        dispRpm, true, textColor, dim, dim2);
            }

            // 车速大字 + 单位（参照实现 i(...)）
            String speedText = formatSpeed(dispSpeed * unitScale);
            // 单位小字的颜色是参照实现的 i5（gx1.java:609 的 i8 = i5，:617 的 i10 = i5），即 dim。
            // gx1（字节码 3180） / :3195,3226 两处 invoke 前 move v8, v15，v15 = i5（:2516-2527）；改前传的是 dim2（i6）
            drawBigValue(canvas, (137f + maxOverflow) - centerGap, speedText,
                    "mph".equals(speedUnit) ? "MPH" : "KPH", true, textColor, dim);
            // 挡位（参照实现 c(...)）
            drawBigValue(canvas, (951f + maxOverflow) - centerGap, gearText(), "GEAR",
                    false, textColor, dim);

            // 油温 / 油量条（参照实现 e(...)）
            Object oil = data.get("oilC");
            float oilRatio = oil instanceof Number
                    ? clamp((Math.round(((Number) oil).floatValue()) - 40) / 110f, 0f, 1f) : 0f;
            // 华氏度时 ×9/5+32 再取整（gx1.java:632-637）；比例与告警仍用摄氏原值
            String oilText = MerchantDashText.oilTempText(
                    oil instanceof Number ? Float.valueOf(((Number) oil).floatValue()) : null, tempUnit);
            // 图标字形代替文字标签（gx1.java:641）
            drawBar(canvas, 140f, "DeviceThermostat", oilRatio, oilText,
                    oil instanceof Number && ((Number) oil).floatValue() >= 125f, textColor, dim2, dim);
            Object fuel = data.get("fuelPct");
            float fuelRatio = fuel instanceof Number ? ((Number) fuel).floatValue() / 100f : 0f;
            String fuelText = fuel instanceof Number ? Math.round(((Number) fuel).floatValue()) + "%" : "—";
            // 车型 == 10 用电池图标（gx1.java:643）
            drawBar(canvas, 895f, carType == 10 ? "BatteryHorizontal" : "LocalGasStation", fuelRatio, fuelText,
                    fuel instanceof Number && ((Number) fuel).floatValue() <= 12f, textColor, dim2, dim);

            // 导航卡（参照实现 gx1.f）与顶部 telltale（参照实现 gx1.j）
            drawNavCard(canvas, textColor, dim, "livi.navFull".equals(layout));
            drawTelltales(canvas, textColor, dim);

            // 页码点（参照实现 onDraw 末尾）
            for (int i = 0; i < pageIds.size(); i++) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(pageIds.get(i).equals(layout) ? textColor : dim2);
                canvas.drawCircle((i * 24) + 604f, 700f, 4f, paint);
            }
        }

        canvas.restore();

        // 参照实现 gx1.onDraw 末尾（gx1.java:673-695、gx1，字节码 3671-3836）。
        // 车速或转速还在 420ms 动画里 → 下一帧续画；否则转向灯 / 双闪亮着或布局是 navMini → 500ms 心跳；
        // 其余情况不自主重绘。闪烁相位是 uptimeMillis / 500，所以转向灯闪烁与 navMini 的时钟不再跟着车辆数据推送走。
        if (animating(dispSpeed, toSpeed, speedAnimStart, now) || animating(dispRpm, toRpm, rpmAnimStart, now)) {
            scheduleFrame();
        } else if (heartbeatNeeded(str("turnSignal"), data.get("turnLeft"), data.get("turnRight"),
                data.get("hazards"), layout)) {
            scheduleHeartbeat();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // 参照实现 gx1.java:479-483
        attached = true;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        // 参照实现 gx1.java:486-493：撤掉排队中的续帧与心跳，标志复位，避免分离后还在排重绘
        attached = false;
        removeCallbacks(frameTick);
        removeCallbacks(heartbeatTick);
        framePending = false;
        heartbeatPending = false;
        super.onDetachedFromWindow();
    }

    /** 参照实现 d()：420ms ease-out-cubic 插值。 */
    private static float anim(float from, float to, long start, long now) {
        if (from == to) {
            return to;
        }
        float t = clamp((now - start) / 420f, 0f, 1f);
        return (1f - (float) Math.pow(1f - t, 3)) * (to - from) + from;
    }

    // ---------------------------------------------------------------- SVG 图标（参照实现 lx1.y / lx1.d 的等价实现）

    /** 参照实现 ix1（Glyph）：viewBox 的 minX / minY / 宽 / 高 + 形状列表。 */
    static final class SvgIcon {
        float minX, minY, vbW = 24f, vbH = 24f;
        final List<IconShape> shapes = new ArrayList<>();
        /** 解析失败或宽高无效的字形同样缓存（参照实现 lx1.d 缓存 null），valid = false 表示不画。 */
        boolean valid;
    }

    /** 参照实现 jx1（Shape）：一条路径 + 是否填充 + 描边宽度（viewBox 单位）。 */
    static final class IconShape {
        final Path path;
        final boolean fill;
        final float strokeWidth;

        IconShape(Path path, boolean fill, float strokeWidth) {
            this.path = path;
            this.fill = fill;
            this.strokeWidth = strokeWidth;
        }
    }

    private SvgIcon icon(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        SvgIcon cached = iconCache.get(name);
        if (cached != null) {
            return cached.valid ? cached : null;
        }
        SvgIcon out = new SvgIcon();
        try (InputStream in = getContext().getAssets().open("livi-ui/icons/" + name + ".svg")) {
            XmlPullParser xp = android.util.Xml.newPullParser();
            xp.setInput(in, "UTF-8");
            final XmlPullParser parser = xp;
            MerchantSvgIcon.Tag tag = new MerchantSvgIcon.Tag() {
                @Override
                public String name() {
                    return parser.getName();
                }

                @Override
                public String attr(String attribute) {
                    return parser.getAttributeValue(null, attribute);
                }
            };
            MerchantSvgIcon parsed = new MerchantSvgIcon();
            for (int event = xp.getEventType(); event != XmlPullParser.END_DOCUMENT; event = xp.next()) {
                if (event == XmlPullParser.START_TAG) {
                    parsed.startTag(tag);
                } else if (event == XmlPullParser.END_TAG) {
                    parsed.endTag();
                }
            }
            if (parsed.finish()) {
                out.minX = parsed.minX;
                out.minY = parsed.minY;
                out.vbW = parsed.width;
                out.vbH = parsed.height;
                for (MerchantSvgIcon.Shape shape : parsed.shapes) {
                    Path path = iconPath(shape);
                    if (path != null) {
                        out.shapes.add(new IconShape(path, shape.fill, shape.strokeWidth));
                    }
                }
                out.valid = true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "icon " + name + " failed: " + t.getClass().getSimpleName());
        }
        iconCache.put(name, out);
        return out.valid ? out : null;
    }

    /** MerchantSvgIcon 的一条形状 → Android Path（circle / line / rect 按参照实现 lx1，字节码 3203-3374 的构造方式）。 */
    private static Path iconPath(MerchantSvgIcon.Shape shape) {
        switch (shape.type) {
            case MerchantSvgIcon.PATH:
                return svgPath(shape.d);
            case MerchantSvgIcon.CIRCLE:
                Path circle = new Path();
                circle.addCircle(shape.geom[0], shape.geom[1], shape.geom[2], Path.Direction.CW);
                return circle;
            case MerchantSvgIcon.LINE:
                Path line = new Path();
                line.moveTo(shape.geom[0], shape.geom[1]);
                line.lineTo(shape.geom[2], shape.geom[3]);
                return line;
            case MerchantSvgIcon.RECT:
                Path rect = new Path();
                rect.addRect(shape.geom[0], shape.geom[1], shape.geom[2], shape.geom[3], Path.Direction.CW);
                return rect;
            default:
                return null;
        }
    }

    /**
     * 参照实现 lx1.d（lx1.java:141-188）：按 (x, y) 左上角、size 见方绘制图标，颜色整体替换。
     * 先 translate(x, y)，按 size / 宽、size / 高各自缩放，再 translate(-minX, -minY)；
     * 每条形状「有填充画一遍 FILL，描边宽度 > 0 再画一遍 STROKE」。
     */
    private void drawIcon(Canvas canvas, String name, float x, float y, float size, int color) {
        SvgIcon ic = icon(name);
        if (ic == null || size <= 0f) {
            return;
        }
        canvas.save();
        canvas.translate(x, y);
        canvas.scale(size / ic.vbW, size / ic.vbH);
        canvas.translate(-ic.minX, -ic.minY);
        iconPaint.setColor(color);
        for (int i = 0; i < ic.shapes.size(); i++) {
            IconShape shape = ic.shapes.get(i);
            if (shape.fill) {
                iconPaint.setStyle(Paint.Style.FILL);
                canvas.drawPath(shape.path, iconPaint);
            }
            if (shape.strokeWidth > 0f) {
                iconPaint.setStyle(Paint.Style.STROKE);
                iconPaint.setStrokeWidth(shape.strokeWidth);
                canvas.drawPath(shape.path, iconPaint);
            }
        }
        canvas.restore();
    }

    // ---------------------------------------------------------------- 导航卡（参照实现 gx1.f）

    private void drawNavCard(Canvas canvas, int textColor, int dim, boolean navFull) {
        String road = str("navRoad");
        String distance = str("navDistance");
        String maneuver = str("navManeuver");
        if (SystemClock.uptimeMillis() - lastNavLog > 5000L) {
            lastNavLog = SystemClock.uptimeMillis();
            Log.i(TAG, "nav card data road='" + road + "' dist='" + distance
                    + "' maneuver='" + maneuver + "' icon='" + str("navIcon") + "'");
        }
        if (road.isEmpty() && distance.isEmpty() && maneuver.isEmpty()) {
            if (navFull) {
                drawIcon(canvas, "NavigationOutlined", 598f, 418f, 84f, dim);
                return;
            }
            String clock = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                    .format(new java.util.Date());
            drawText(canvas, clock, 640f, 460f, 44f, dim, Paint.Align.CENTER, true);
            return;
        }
        String navIcon = str("navIcon");
        if (navIcon.isEmpty()) {
            navIcon = "NavigationOutlined";
        }
        float iconX = navFull ? 430f : 598f;
        float iconY = navFull ? 408f : 385f;
        float iconSize = navFull ? 72f : 84f;
        drawIcon(canvas, navIcon, iconX, iconY, iconSize, dim);

        drawText(canvas, distance.isEmpty() ? maneuver : distance,
                navFull ? 466f : 640f, navFull ? 505f : 501f, 22f, dim, Paint.Align.CENTER, true);

        if (navFull) {
            drawText(canvas, trim(maneuver, 28), 530f, 454f, 24f, dim, Paint.Align.LEFT, false);
            drawText(canvas, trim(road, 40), 530f, 490f, 16f, dim, Paint.Align.LEFT, false);
        }

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(dim);
        paint.setAlpha(90);
        canvas.drawRect(navFull ? 340f : 500f, 532f, navFull ? 940f : 780f, 533.4f, paint);
        paint.setAlpha(255);

        String timeLeft = str("navTimeLeft");
        String destDistance = str("navDestinationDistance");
        if (!navFull) {
            drawIcon(canvas, timeLeft.isEmpty() ? "Signpost" : "AccessTime", 500f, 545f, 22f, dim);
            drawText(canvas, trim(timeLeft.isEmpty() ? road : timeLeft, 16),
                    530f, 561f, 20f, dim, Paint.Align.LEFT, false);
            drawIcon(canvas, "Route", 686f, 545f, 24f, dim);
            drawText(canvas, destDistance.isEmpty() ? "—" : destDistance,
                    780f, 561f, 20f, dim, Paint.Align.RIGHT, false);
        } else {
            String dest = str("navDestination");
            StringBuilder tail = new StringBuilder();
            for (String part : new String[]{timeLeft, destDistance, dest}) {
                if (!part.isEmpty()) {
                    if (tail.length() > 0) {
                        tail.append("    ");
                    }
                    tail.append(part);
                }
            }
            drawText(canvas, trim(tail.toString(), 60), 640f, 561f, 16f, dim, Paint.Align.CENTER, true);
        }
    }

    // ---------------------------------------------------------------- telltale（参照实现 gx1.j 的子集）

    private void drawTelltales(Canvas canvas, int textColor, int dim) {
        boolean blink = (SystemClock.uptimeMillis() / 500L) % 2L == 0L;
        boolean hazard = bool("hazards");
        String signal = str("turnSignal");
        boolean left = hazard || bool("turnLeft") || "left".equals(signal);
        boolean right = hazard || bool("turnRight") || "right".equals(signal);
        if (left && blink) {
            canvas.save();
            canvas.rotate(180f, 95.5f, 26.5f);
            drawIcon(canvas, "PlayArrow", 70f, 1f, 51f, 0xFFFAE04B);
            canvas.restore();
        }
        if (right && blink) {
            drawIcon(canvas, "PlayArrow", 1159f, 1f, 51f, 0xFFFAE04B);
        }
        if (bool("lights")) {
            drawIcon(canvas, "TelltaleLowBeam", 548.5f, 12f, 30f, 0xFF1A9B8C);
        }
        if (bool("highBeam")) {
            drawIcon(canvas, "TelltaleHighBeam", 599.5f, 12f, 30f, 0xFF2B77BF);
        }
        if (hazard && blink) {
            drawIcon(canvas, "TelltaleHazard", 650.5f, 12f, 30f, 0xFFF44336);
        }
        if (bool("parkingBrake")) {
            drawIcon(canvas, "TelltaleParkingRing", 701.5f, 12f, 30f, 0xFFF44336);
            drawText(canvas, "P", 716.5f, 27f, 12f, 0xFFF44336, Paint.Align.CENTER, true);
        }
        Object ambient = data.get("ambientC");
        if (ambient instanceof Number) {
            float c = ((Number) ambient).floatValue();
            String unit = "celsius".equals(tempUnit) ? "°C" : "°F";
            if ("fahrenheit".equals(tempUnit)) {
                c = c * 9f / 5f + 32f;
            }
            drawText(canvas, Math.round(c) + unit, 1117f, 27f, 20f, textColor, Paint.Align.RIGHT, true);
        }
    }

    private String str(String key) {
        Object v = data.get(key);
        return v instanceof String ? (String) v : "";
    }

    private boolean bool(String key) {
        return truthy(data.get(key));
    }

    private static String trim(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() > max ? text.substring(0, max) : text;
    }

    /** 参照实现 gx1.k：统一文字绘制（可选垂直居中）。 */
    private void drawText(Canvas canvas, String text, float x, float y, float size,
                          int color, Paint.Align align, boolean centerVertical) {
        textPaint.setTypeface(font);
        textPaint.setColor(color);
        textPaint.setTextSize(size);
        textPaint.setTextAlign(align);
        textPaint.setStyle(Paint.Style.FILL);
        float dy = centerVertical ? -(textPaint.descent() + textPaint.ascent()) / 2f : 0f;
        canvas.drawText(text, x, y + dy, textPaint);
    }

    /** 参照实现 y21.C(14, fit, 38*fit, 2)：指针半长。 */
    private static float halfLine(float len) {
        return len / 2f + 14f;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 入参是显示单位下的车速（gx1.java:593：l22.G(l0 × 系数) 后 ft2.g(…, 0, 999)）。包内可见，供 JVM 单测。 */
    static String formatSpeed(float kph) {
        if (kph <= 0.5f) {
            return "0";
        }
        return String.valueOf(Math.round(clamp(kph, 0f, 999f)));
    }

    private String gearText() {
        Object gear = data.get("gear");
        if (!(gear instanceof String)) {
            return "—";
        }
        String g = ((String) gear).trim().toUpperCase();
        if (g.isEmpty() || "UNKNOWN".equals(g)) {
            return "—";
        }
        if ("PARK".equals(g)) {
            return "P";
        }
        if ("REVERSE".equals(g)) {
            return "R";
        }
        if ("NEUTRAL".equals(g)) {
            return "N";
        }
        if ("DRIVE".equals(g)) {
            return "D";
        }
        return g;
    }

    /** 参照实现 a(canvas, ex1, x, value, isRpm, ...)：表盘 + 指针 + 刻度数字。 */
    private void drawGauge(Canvas canvas, Gauge g, float x, float value,
                           boolean rpm, int textColor, int dim, int dim2) {
        canvas.save();
        canvas.translate(x, 60f);
        // 参照实现 gx1.java:534,567-580 / gx1（字节码 675-700）：仪表布局（clusterFull / clusterOnly）先画表心阴影，
        // 颜色随昼夜切换，画在 minor / major 刻度路径之前。
        if (g.shadow != null
                && ("livi.clusterFull".equals(layout) || "livi.clusterOnly".equals(layout))) {
            paint.setColor(shadowColor(night));
            canvas.drawBitmap(g.shadow, g.cx - g.shadowHalf, g.cy - g.shadowHalf, paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f);

        paint.setColor(dim2);
        if (g.minor != null) {
            canvas.drawPath(g.minor, paint);
        }
        paint.setColor(textColor);
        if (g.major != null) {
            canvas.drawPath(g.major, paint);
        }
        paint.setColor(0xFFF44336);
        paint.setAlpha(255);
        if (g.redMinor != null) {
            canvas.drawPath(g.redMinor, paint);
        }
        paint.setAlpha(140);
        if (g.redMajor != null) {
            canvas.drawPath(g.redMajor, paint);
        }
        paint.setAlpha(255);

        for (int i = 0; i < g.caps.size(); i++) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(textColor);
            paint.setAlpha((int) (clamp(g.capOpacity.get(i), 0f, 1f) * 255f));
            canvas.drawPath(g.caps.get(i), paint);
        }

        float ratio = clamp(value / g.max, 0f, 1f);
        // 进度弧（trail）：参照实现 (ticks-1)*ratio 之前的段全部点亮，alpha 按比例
        float limit = (g.ticks > 0 ? g.ticks - 1f : 1f) * ratio;
        for (int i = 0; i < g.trail.size(); i++) {
            float idx = g.trailIndex.get(i);
            if (limit > 0f && idx <= limit) {
                boolean red = g.redlineIndex > 0f && idx >= g.redlineIndex;
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(red ? 0xFFF44336 : textColor);
                paint.setAlpha((int) ((127f * idx) / limit));
                canvas.drawPath(g.trail.get(i), paint);
                paint.setAlpha(255);
            }
        }
        paint.setStyle(Paint.Style.FILL);

        // 指针：参照实现 gx1.a() 原式
        //   radians = (ratio*180+90)°
        //   cos/sin = radius*cos / radius*sin（isRpm 时 cos 取反）
        //   长度 38*fit，半宽 (38*fit-14*fit)/2，粗细 ±2*fit
        double radians = Math.toRadians(ratio * 180.0 + 90.0);
        float cos = (float) Math.cos(radians) * g.radius;
        float sin = (float) Math.sin(radians) * g.radius;
        if (rpm) {
            cos = -cos;
        }
        canvas.save();
        canvas.translate(g.cx + cos, g.cy + sin);
        canvas.rotate(rpm ? 180f - (float) Math.toDegrees(radians) : (float) Math.toDegrees(radians));
        float len = 38f * g.fit;
        float half = (len - 14f * g.fit) / 2f;
        boolean redZone = g.redlineIndex > 0f && limit >= g.redlineIndex;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(redZone ? 0xFFF44336 : textColor);
        canvas.drawRect(-half - len / 2f, -2f * g.fit, -half + len / 2f, 2f * g.fit, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.STROKE);

        // 刻度数字
        textPaint.setColor(textColor);
        textPaint.setTypeface(font);
        textPaint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < g.labels.size(); i++) {
            float[] pos = g.labels.get(i);
            textPaint.setTextSize(g.labelSize);
            canvas.drawText(g.labelText.get(i), pos[0], pos[1], textPaint);
        }

        canvas.restore();
    }

    /** 参照实现 i(...)：数值大字 + 单位小字。 */
    private void drawBigValue(Canvas canvas, float x, String value, String unit,
                              boolean alignRight, int textColor, int dim) {
        textPaint.setTypeface(font);
        textPaint.setColor(textColor);
        textPaint.setTextAlign(alignRight ? Paint.Align.RIGHT : Paint.Align.LEFT);
        float vx = alignRight ? x + 180f : x;
        textPaint.setTextSize(96f);
        canvas.drawText(value, vx, 365f, textPaint);
        textPaint.setColor(dim);
        textPaint.setTextSize(10f);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(unit, vx, 406f, textPaint);
    }

    /**
     * 参照实现 e(...)（gx1.java:319-333）：图标 + 8 段条形 + 数值。
     * 图标字形代替文字标签，告警色同时用于图标、点亮的段和数值；
     * iconColor 是参照实现的 i10（= dim），dim 是未点亮的段（参照实现的 i6 = dim2）。
     */
    private void drawBar(Canvas canvas, float x, String iconName, float ratio, String text,
                         boolean warn, int textColor, int dim, int iconColor) {
        // gx1.java:321 F0.d(canvas, 图标名, x, 660, 22, 告警 ? -769226 : i10)
        drawIcon(canvas, iconName, x, 660f, 22f, warn ? 0xFFF44336 : iconColor);

        int lit = (int) Math.round(clamp(ratio, 0f, 1f) * 8f);
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 8; i++) {
            paint.setColor(i < lit ? (warn ? 0xFFF44336 : textColor) : dim);
            float left = x + 31f + i * 16f;
            canvas.drawRoundRect(left, 668f, left + 12f, 676f, 2f, 2f, paint);
        }
        // gx1.java:332 k(canvas, 数值, x + 236, 672, 22, 告警 ? -769226 : i9, RIGHT, true)
        textPaint.setTypeface(font);
        textPaint.setColor(warn ? 0xFFF44336 : textColor);
        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setTextSize(22f);
        canvas.drawText(text, x + 236f, 672f, textPaint);
    }
}
