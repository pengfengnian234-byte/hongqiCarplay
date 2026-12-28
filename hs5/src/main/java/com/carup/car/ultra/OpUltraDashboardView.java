package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * OP-Ultra 形态单页仪表（1920x720，仪表娱乐页）。
 *
 * 布局照抄 OP-Ultra UltraDashboardView（GPL-3.0，heavendoorx7/OP-Ultra）：
 * 地图铺底（本类透明，111 流 TextureView 在下层透出）+ 左右横向渐变 +
 * 左玻璃卡（车速大数字/油耗/行程/导航行）+ 右玻璃卡轮换
 * （音乐/车辆[四胎压+油量水温]/能耗油车版），卡片 alpha 渐变切换。
 *
 * 数据源全部 CarUp 现有链路：
 *  - 车辆：UltraVehicleState（watchdog tick 喂）
 *  - 媒体：QisiMediaBridge.mediaTitle/mediaArtist
 *  - 导航：BydHudRouteState（主 dex 反射，tryAppendNavData 同款）
 */
public final class OpUltraDashboardView extends View {

    private static final int W = 1920, H = 720;
    private static final int CARD_W = 480, CARD_H = 560, TOP = 80;
    private static final float LEFT = 40f, RIGHT = W - CARD_W - 40f;
    private static final long CARD_SWITCH_MS = 20000L, CARD_ANIM_MS = 240L;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final android.graphics.Rect srcRect = new android.graphics.Rect();
    private final SimpleDateFormat etaFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final Date etaDate = new Date();
    private LinearGradient leftShadeShader;
    private LinearGradient rightShadeShader;
    private Boolean cachedShadeNight;

    private Typeface ui, bold, number;

    // 日夜配色
    private int base, ink, muted, accent, line, glassFill;
    private boolean lightsOn = true; // 灯光状态(演示循环)
    private boolean night = true;
    private int accentOverride = 0;

    // 数据（tick 刷新）
    private float speed = -1, fuelPct = -1, rangeKm = -1, avgFuel = -1, coolantC = -1;
    private float tpFl = -1, tpFr = -1, tpRl = -1, tpRr = -1;
    private String songTitle = "", songArtist = "";
    private float navRemainingKm = -1; private long navRemainingMin = -1; private String navEta = "";
    private String navInstruction = "", navRoad = ""; private int navIcon = -1; private double navTurnMeters = -1;
    private long receivedAt;

    private int card = 0, previousCard = 0; // 0=车辆 1=能耗 2=音乐
    private long cardChangedAt;
    private boolean cardsSwapped = false;

    public OpUltraDashboardView(Context context) {
        super(context);
        setLayerType(View.LAYER_TYPE_HARDWARE, null);
        try { ui = Typeface.create("sans-serif", Typeface.NORMAL); } catch (Throwable t) { ui = Typeface.DEFAULT; }
        try { bold = Typeface.create("sans-serif-medium", Typeface.BOLD); } catch (Throwable t) { bold = Typeface.DEFAULT_BOLD; }
        try { number = Typeface.create("sans-serif-light", Typeface.NORMAL); } catch (Throwable t) { number = Typeface.DEFAULT; }
        applyTheme(true);
    }

    /** 数据喂入（v401: 统一从 VehicleDataHub/CarPlayDataHub 读取——一处解析多处渲染）。 */
    public void tick(android.content.Context context) {
        // 车辆数据 → VehicleDataHub（演示/实车统一管道）
        VehicleDataHub.Snapshot vs = VehicleDataHub.get().snapshot();
        if (vs != null) {
            if (vs.hasSpeed()) speed = vs.speed;
            if (vs.hasFuel()) fuelPct = vs.fuelPct;
            if (vs.rangeKm != UltraVehicleState.NA && vs.rangeKm >= 0) rangeKm = vs.rangeKm;
            if (!Float.isNaN(vs.coolantC)) coolantC = vs.coolantC;
            if (!Float.isNaN(vs.tireFL)) tpFl = vs.tireFL;
            if (!Float.isNaN(vs.tireFR)) tpFr = vs.tireFR;
            if (!Float.isNaN(vs.tireRL)) tpRl = vs.tireRL;
            if (!Float.isNaN(vs.tireRR)) tpRr = vs.tireRR;
            night = vs.nightMode;
            applyTheme(night);
        }
        // 媒体 → CarPlayDataHub
        CarPlayDataHub.MediaSnapshot ms = CarPlayDataHub.get().media();
        if (ms != null) {
            songTitle = ms.title;
            songArtist = ms.artist;
        }
        // 导航 → CarPlayDataHub
        CarPlayDataHub.NavSnapshot nav = CarPlayDataHub.get().nav();
        if (nav != null && nav.active) {
            navRoad = nav.road;
            navTurnMeters = nav.distanceMeters;
            navRemainingKm = nav.remainingMeters > 0 ? nav.remainingMeters / 1000f : -1;
            navRemainingMin = nav.remainingSeconds > 0
                    ? (nav.remainingSeconds + 59) / 60 : -1;
            if (nav.arrivalEpoch > 0) {
                etaDate.setTime(nav.arrivalEpoch * 1000L);
                navEta = etaFmt.format(etaDate);
            } else {
                navEta = "";
            }
            navIcon = nav.maneuverType;
            navInstruction = navIcon >= 0 ? maneuverText(navIcon) : "正在导航";
        } else {
            navInstruction = "";
            navRemainingKm = -1;
            navEta = "";
            navRoad = "";
        }
        receivedAt = SystemClock.elapsedRealtime();
        long now = SystemClock.elapsedRealtime();
        if (now - cardChangedAt > CARD_SWITCH_MS) {
            selectCard((card + 1) % 3);
        }
        postInvalidateOnAnimation();
    }

    public synchronized void selectCard(int next) {
        if (next == card) return;
        previousCard = card; card = next; cardChangedAt = SystemClock.elapsedRealtime();
        postInvalidateOnAnimation();
    }

    private void readNav() {
        try {
            // 读 FawNavigationBridge.navState（0x5201 解析产物；旧
            // BydHudBridge.route 字段不存在,反射恒 NoSuchFieldException 静默空）
            Object route = com.carup.car.cluster.FawNavigationBridge.navState;
            if (route == null) { navInstruction = ""; navRemainingKm = -1; navEta = ""; return; }
            Class<?> rc = route.getClass();
            if (!rc.getField("routeActive").getBoolean(route)) {
                navInstruction = ""; navRemainingKm = -1; navEta = ""; navRoad = "";
                return;
            }
            Object road = rc.getField("currentRoad").get(route);
            navRoad = road instanceof String ? (String) road : "";
            navTurnMeters = rc.getField("distanceMeters").getInt(route);
            Object remM = rc.getField("remainingMeters").get(route);
            if (remM instanceof Number) navRemainingKm = ((Number) remM).longValue() / 1000f;
            Object remS = rc.getField("remainingSeconds").get(route);
            if (remS instanceof Number) navRemainingMin = (((Number) remS).longValue() + 59) / 60;
            Object eta = rc.getField("arrivalEpochSeconds").get(route);
            navEta = eta instanceof Number
                    ? new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(((Number) eta).longValue() * 1000))
                    : "";
            navIcon = readManeuverType(route);
            navInstruction = navIcon >= 0 ? maneuverText(navIcon) : "正在导航";
        } catch (Throwable ignored) {
            // 反射失败保持上次数据（tryAppendNavData 同款策略）
        }
    }

    /** currentApple() maneuver type（171 映射同源；失败 -1）。 */
    private int readManeuverType(Object route) {
        try {
            Object current = route.getClass().getMethod("currentApple").invoke(route);
            if (current == null) return -1;
            Object type = current.getClass().getField("type").get(current);
            return type instanceof Integer ? (Integer) type : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String maneuverText(int type) {
        switch (type) {
            case 1: case 17: case 18: case 20: case 21: return "左转";
            case 2: case 13: case 14: case 25: case 26: case 27: return "右转";
            case 3: return "直行";
            case 4: return "稍向左";
            case 5: return "稍向右";
            case 8: return "掉头";
            case 28: return "靠左";
            case 29: return "靠右";
            case 47: return "驶出高速";
            case 48: return "进入环岛";
            default: return "";
        }
    }

    public void setAccentOverride(int color) {
        if (this.accentOverride != color) {
            this.accentOverride = color;
            applyTheme(night);
            postInvalidateOnAnimation();
        }
    }

    private void applyTheme(boolean dark) {
        if (dark) {
            base = Color.TRANSPARENT;
            ink = 0xFFE8EEF6; muted = 0xFF93A0B4; accent = accentOverride != 0 ? accentOverride : 0xFF4FC3F7;
            line = 0x33E1E8F0; glassFill = 0x80101418;
        } else {
            base = Color.TRANSPARENT;
            ink = 0xFF17222E; muted = 0xFF5B6B7E; accent = accentOverride != 0 ? accentOverride : 0xFF0288D1;
            line = 0x2E23303F; glassFill = 0x66FFFFFF;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min(getWidth() / (float) W, getHeight() / (float) H);
        canvas.save();
        canvas.translate((getWidth() - W * scale) / 2f, (getHeight() - H * scale) / 2f);
        canvas.scale(scale, scale);
        drawDashboard(canvas);
        canvas.restore();
    }

    private void drawDashboard(Canvas canvas) {
        // 左右渐变（地图边缘可读性）
        shade(canvas, 0, 0, 560, H, true);
        shade(canvas, 1300, 0, W, H, false);

        float speedX = cardsSwapped ? RIGHT : LEFT;
        float infoX = cardsSwapped ? LEFT : RIGHT;

        glass(canvas, speedX);
        canvas.save();
        canvas.translate(speedX - LEFT, 0);
        drawLeft(canvas);
        canvas.restore();

        glass(canvas, infoX);
        canvas.save();
        canvas.translate(infoX - RIGHT, 0);
        float t = Math.min(1f, Math.max(0f, (SystemClock.elapsedRealtime() - cardChangedAt) / (float) CARD_ANIM_MS));
        t = t * t * (3 - 2 * t);
        if (t < 1 && previousCard != card) {
            int save = canvas.saveLayerAlpha(RIGHT, TOP, RIGHT + CARD_W, TOP + CARD_H, Math.round(255 * (1 - t)));
            drawCard(canvas, previousCard);
            canvas.restoreToCount(save);
            save = canvas.saveLayerAlpha(RIGHT, TOP, RIGHT + CARD_W, TOP + CARD_H, Math.round(255 * t));
            drawCard(canvas, card);
            canvas.restoreToCount(save);
            if (isAttachedToWindow()) postInvalidateOnAnimation();
        } else {
            drawCard(canvas, card);
        }
        canvas.restore();
    }

    private void shade(Canvas c, float l, float t, float r, float b, boolean leftSide) {
        if (cachedShadeNight == null || cachedShadeNight.booleanValue() != night
                || leftShadeShader == null || rightShadeShader == null) {
            cachedShadeNight = Boolean.valueOf(night);
            int a = night ? 0xB8 : 0x9E;
            int c0 = Color.argb(a, night ? 8 : 250, night ? 12 : 251, night ? 18 : 255);
            int c1 = Color.argb(0, night ? 8 : 250, night ? 12 : 251, night ? 18 : 255);
            leftShadeShader = new LinearGradient(0, 0, 560, 0, c0, c1, Shader.TileMode.CLAMP);
            rightShadeShader = new LinearGradient(W, 0, 1300, 0, c0, c1, Shader.TileMode.CLAMP);
        }
        paint.reset(); paint.setAntiAlias(true);
        paint.setShader(leftSide ? leftShadeShader : rightShadeShader);
        c.drawRect(l, t, r, b, paint);
        paint.setShader(null);
    }

    private void glass(Canvas c, float x) {
        paint.reset(); paint.setAntiAlias(true);
        paint.setColor(glassFill);
        rect.set(x, TOP, x + CARD_W, TOP + CARD_H);
        c.drawRoundRect(rect, 26, 26, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f);
        paint.setColor(night ? 0x30E1F1FB : 0x50FFFFFF);
        rect.set(x + .5f, TOP + .5f, x + CARD_W - .5f, TOP + CARD_H - .5f);
        c.drawRoundRect(rect, 26, 26, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawLeft(Canvas c) {
        float x = LEFT + 30;
        String speedText = speed >= 0 ? String.valueOf(Math.round(speed)) : "—";
        paint.reset(); paint.setAntiAlias(true);
        paint.setTypeface(number); paint.setColor(ink); paint.setTextSize(128);
        c.drawText(speedText, x, TOP + 146, paint);
        float nw = paint.measureText(speedText);
        paint.setTypeface(ui); paint.setColor(muted); paint.setTextSize(20);
        c.drawText("km/h", x + nw + 18, TOP + 124, paint);

        float energyRight = LEFT + 450;
        rightText(c, "平均油耗", energyRight, TOP + 68, 16, muted, ui);
        rightText(c, avgFuel >= 0 ? String.format(Locale.ROOT, "%.1f", avgFuel) : "—", energyRight, TOP + 106, 29, ink, bold);
        rightText(c, "L/100km", energyRight, TOP + 132, 12, muted, ui);

        float tripY = TOP + 228;
        stroke(c, x, tripY - 39, LEFT + 450, tripY - 39);
        metric(c, "续航", rangeKm >= 0 ? String.valueOf(Math.round(rangeKm)) : "—", "km", x, tripY, 130);
        metric(c, "油量", fuelPct >= 0 ? Math.round(fuelPct) + "%" : "—", "", x + 144, tripY, 130);
        metric(c, "水温", coolantC > -200 ? String.valueOf(Math.round(coolantC)) + "°" : "—", "", x + 288, tripY, 132);
        stroke(c, x, TOP + 313, LEFT + 450, TOP + 313);

        // 导航行
        float navY = TOP + 347;
        if (navInstruction.isEmpty() && navRoad.isEmpty()) {
            text(c, "未开始导航", x, navY, 22, muted, ui);
        } else {
            drawTurnIcon(c, x + 9, navY - 9, navIcon);
            String label = navInstruction;
            if (navTurnMeters >= 0) label = distance(navTurnMeters) + " " + label;
            fitted(c, label + (navRoad.isEmpty() ? "" : " · " + navRoad), x + 32, navY, 382, 22, ink, bold);
        }
        metric(c, "到目的地", navRemainingKm >= 0 ? String.format(Locale.ROOT, "%.1f", navRemainingKm) : "—", "km", x, TOP + 386, 190, 36);
        metric(c, "剩余时间", navRemainingMin >= 0 ? String.valueOf(navRemainingMin) : "—", "分钟", x + 220, TOP + 386, 190, 36);

        text(c, "预计到达", x, TOP + 484, 17, muted, ui);
        text(c, navEta.isEmpty() ? "—" : navEta, x + 88, TOP + 484, 20, ink, bold);
    }

    private void drawCard(Canvas c, int type) {
        if (type == 2) drawMusic(c); else if (type == 0) drawVehicle(c); else drawEnergy(c);
    }

    private void drawMusic(Canvas c) {
        float cx = RIGHT + 240, artX = cx - 110, artY = TOP + 40;
        android.graphics.Bitmap cover = com.carup.car.media.QisiMediaBridge.mediaCover();
        paint.reset(); paint.setAntiAlias(true);
        rect.set(artX, artY, artX + 220, artY + 220);
        if (cover != null && !cover.isRecycled()) {
            c.save();
            path.reset();
            path.addRoundRect(rect, 18, 18, Path.Direction.CW);
            c.clipPath(path);
            int side = Math.min(cover.getWidth(), cover.getHeight());
            srcRect.set(
                    (cover.getWidth() - side) / 2, (cover.getHeight() - side) / 2,
                    (cover.getWidth() + side) / 2, (cover.getHeight() + side) / 2);
            c.drawBitmap(cover, srcRect, rect, paint);
            c.restore();
        } else {
            paint.setColor(alpha(ink, 20));
            c.drawRoundRect(rect, 18, 18, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(4); paint.setColor(muted);
            c.drawCircle(cx, artY + 110, 42, paint);
            c.drawCircle(cx, artY + 110, 9, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        String primary = songTitle.isEmpty() ? (songArtist.isEmpty() ? "等待音乐" : songArtist) : songTitle;
        String secondary = songTitle.isEmpty() ? (songArtist.isEmpty() ? "在 iPhone 播放后显示" : "") : songArtist;
        centerFitted(c, primary, cx, TOP + 372, 416, 30, ink, bold);
        centerFitted(c, secondary, cx, TOP + 409, 416, 24, muted, ui);

        // 播放进度（elapsed/duration 实值；无 duration 退 5 分钟循环）
        long elapsedMs = com.carup.car.media.QisiMediaBridge.mediaElapsedMs();
        long durationMs = com.carup.car.media.QisiMediaBridge.mediaDurationMs();
        int status = com.carup.car.media.QisiMediaBridge.mediaStatus();
        if (elapsedMs >= 0) {
            long sec = elapsedMs / 1000;
            String played = sec >= 3600
                    ? String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60)
                    : String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60);
            float py = TOP + 452;
            paint.reset(); paint.setAntiAlias(true);
            paint.setColor(line);
            rect.set(RIGHT + 42, py, RIGHT + 438, py + 3);
            c.drawRoundRect(rect, 2, 2, paint);
            float frac = durationMs > 0
                    ? Math.min(1f, elapsedMs / (float) durationMs)
                    : (elapsedMs % 300000f) / 300000f;
            paint.setColor(accent);
            rect.set(RIGHT + 42, py, RIGHT + 42 + 396 * frac, py + 3);
            c.drawRoundRect(rect, 2, 2, paint);
            text(c, played, RIGHT + 42, TOP + 486, 17, muted, ui);
            if (durationMs > 0) {
                long ds = durationMs / 1000;
                String dur = ds >= 3600
                        ? String.format(Locale.ROOT, "%d:%02d:%02d", ds / 3600, (ds % 3600) / 60, ds % 60)
                        : String.format(Locale.ROOT, "%d:%02d", ds / 60, ds % 60);
                rightText(c, dur, RIGHT + 438, TOP + 486, 17, muted, ui);
            }
            // 播放/暂停图标居中于两端时间之间（进度条正中）
            if (status == 1 || status == 2) {
                float cx2 = RIGHT + 240, iy = TOP + 486;
                paint.reset(); paint.setAntiAlias(true);
                paint.setColor(status == 1 ? accent : muted);
                paint.setStyle(Paint.Style.FILL);
                path.reset();
                if (status == 1) { // 实机语义：1=播放 → 双竖条（用户实测对调）
                    rect.set(cx2 - 5, iy - 10, cx2 - 1, iy + 2);
                    c.drawRoundRect(rect, 1, 1, paint);
                    rect.set(cx2 + 3, iy - 10, cx2 + 7, iy + 2);
                    c.drawRoundRect(rect, 1, 1, paint);
                } else { // 暂停 → 三角
                    path.moveTo(cx2 - 5, iy - 10);
                    path.lineTo(cx2 - 5, iy + 2);
                    path.lineTo(cx2 + 7, iy - 4);
                    path.close();
                    c.drawPath(path, paint);
                }
            }
        }

        text(c, "音乐", RIGHT + 32, TOP + 30, 16, muted, ui);
    }

    private void drawVehicle(Canvas c) {
        text(c, "车辆信息", RIGHT + 32, TOP + 44, 19, muted, ui);
        // 胎压区(压缩到上半)
        String[][] tp = {
                {"左前", fmtBar(tpFl)}, {"右前", fmtBar(tpFr)},
                {"左后", fmtBar(tpRl)}, {"右后", fmtBar(tpRr)},
        };
        for (int i = 0; i < 4; i++) {
            float x = RIGHT + (i % 2 == 0 ? 46 : 368);
            float y = TOP + (i < 2 ? 110 : 215);
            text(c, tp[i][0], x, y - 46, 16, muted, ui);
            text(c, tp[i][1], x, y, 30, ink, bold);
            text(c, "bar", x, y + 20, 14, muted, ui);
        }
        stroke(c, RIGHT + 32, TOP + 260, RIGHT + 448, TOP + 260);
        // 车门/尾门状态行(演示循环开闭;实车接 Qisi 车门 tx 换真值)
        long now = System.currentTimeMillis();
        boolean flOpen = (now / 9000L) % 6 == 0;
        boolean frOpen = (now / 9000L) % 6 == 2;
        boolean rlOpen = false;
        boolean trunkOpen = (now / 13000L) % 4 == 0;
        float dy = TOP + 296;
        text(c, "车门", RIGHT + 34, dy, 17, muted, ui);
        String doorTxt = (flOpen || frOpen || rlOpen) ? "有车门未关" : "全部关闭";
        int doorCol = (flOpen || frOpen || rlOpen) ? 0xFFFF5252 : ink;
        text(c, doorTxt, RIGHT + 120, dy, 17, doorCol, ui);
        float dy2 = dy + 44;
        text(c, "尾门", RIGHT + 34, dy2, 17, muted, ui);
        int trunkCol = trunkOpen ? 0xFFFF5252 : ink;
        text(c, trunkOpen ? "未关" : "已关", RIGHT + 120, dy2, 17, trunkCol, ui);
        text(c, "灯光", RIGHT + 300, dy2, 17, muted, ui);
        int lightCol = lightsOn ? accent : ink;
        text(c, lightsOn ? "开启" : "关闭", RIGHT + 380, dy2, 17, lightCol, ui);
        stroke(c, RIGHT + 32, TOP + 439, RIGHT + 448, TOP + 439);
        text(c, "油量", RIGHT + 34, TOP + 478, 18, muted, ui);
        rightText(c, fuelPct >= 0 ? Math.round(fuelPct) + "%" : "—", RIGHT + 446, TOP + 478, 18, ink, ui);
    }

    private void drawEnergy(Canvas c) {
        text(c, "能耗", RIGHT + 32, TOP + 44, 19, muted, ui);
        float x = RIGHT + 42, end = RIGHT + 446;

        text(c, "平均油耗", x, TOP + 102, 23, muted, ui);
        text(c, avgFuel >= 0 ? String.format(Locale.ROOT, "%.1f", avgFuel) : "—", x, TOP + 193, 77, ink, number);
        text(c, "L/100km", x, TOP + 226, 18, muted, ui);

        text(c, "续航里程", x, TOP + 274, 16, muted, ui);
        text(c, rangeKm >= 0 ? Math.round(rangeKm) + " km" : "—", x, TOP + 316, 40, ink, bold);

        // 油量条
        float by = TOP + 400;
        stroke(c, x, by, end, by);
        paint.reset(); paint.setAntiAlias(true); paint.setColor(alpha(accent, 60));
        rect.set(x, by + 14, end, by + 30);
        c.drawRoundRect(rect, 8, 8, paint);
        if (fuelPct >= 0) {
            paint.setColor(accent);
            rect.set(x, by + 14, x + (end - x) * Math.min(1f, fuelPct / 100f), by + 30);
            c.drawRoundRect(rect, 8, 8, paint);
        }
        text(c, fuelPct >= 0 ? Math.round(fuelPct) + "% 燃油" : "—", x, by + 62, 18, muted, ui);
        text(c, "水温 " + (coolantC > -200 ? Math.round(coolantC) + "°C" : "—"), x, by + 92, 16, muted, ui);
    }

    // ---- 绘制原语（OP-Ultra 同款语义） ----

    private void drawTurnIcon(Canvas c, float x, float y, int type) {
        if (type < 0) {
            paint.reset(); paint.setAntiAlias(true); paint.setStyle(Paint.Style.FILL);
            paint.setColor(muted);
            c.drawCircle(x + 8, y, 5, paint);
            paint.setStrokeWidth(2);
            c.drawLine(x + 8, y, x + 8, y + 14, paint);
            c.drawLine(x + 8, y + 14, x + 16, y + 14, paint);
            return;
        }
        c.save(); c.translate(x - 13, y - 13);
        paint.reset(); paint.setAntiAlias(true); paint.setColor(accent);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2.8f);
        paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
        path.reset();
        boolean mirror = type == 1 || type == 17 || type == 4 || type == 8;
        if (mirror) c.scale(-1, 1, 13, 13);
        switch (type) {
            case 1: case 2: case 17: case 18: case 20: case 21: case 22: // 左右转
                path.moveTo(5, 25); path.lineTo(5, 13); path.quadTo(5, 6, 12, 6); path.lineTo(24, 6);
                path.moveTo(18, 0); path.lineTo(24, 6); path.lineTo(18, 12);
                break;
            case 4: case 5: // 稍转
                path.moveTo(5, 25); path.lineTo(5, 19); path.quadTo(5, 15, 9, 11); path.lineTo(23, 1);
                path.moveTo(13, 1); path.lineTo(23, 1); path.lineTo(23, 11);
                break;
            case 8: // 掉头
                path.moveTo(22, 25); path.lineTo(22, 9); path.cubicTo(22, -1, 5, -1, 5, 9); path.lineTo(5, 21);
                path.moveTo(0, 16); path.lineTo(5, 21); path.lineTo(10, 16);
                break;
            case 48: // 环岛
                c.drawCircle(12, 13, 7, paint);
                path.moveTo(12, 26); path.lineTo(12, 20); path.moveTo(19, 13); path.lineTo(26, 13);
                path.moveTo(22, 9); path.lineTo(26, 13); path.lineTo(22, 17);
                break;
            default: // 直行
                path.moveTo(13, 26); path.lineTo(13, 1);
                path.moveTo(5, 9); path.lineTo(13, 1); path.lineTo(21, 9);
        }
        c.drawPath(path, paint);
        c.restore();
        paint.setStrokeCap(Paint.Cap.BUTT); paint.setStrokeJoin(Paint.Join.MITER);
        paint.setStyle(Paint.Style.FILL);
    }

    private String distance(double meters) {
        if (meters < 1000) return Math.round(meters) + "m";
        return String.format(Locale.ROOT, "%.1fkm", meters / 1000d);
    }

    private String fmtBar(float v) { return v > 0 ? String.format(Locale.ROOT, "%.1f", v) : "—"; }

    private static int alpha(int color, int a) { return (color & 0xffffff) | (a << 24); }

    private void text(Canvas c, String s, float x, float y, float size, int color, Typeface tf) {
        paint.reset(); paint.setAntiAlias(true);
        paint.setTypeface(tf); paint.setColor(color); paint.setTextSize(size);
        c.drawText(s == null ? "" : s, x, y, paint);
    }

    private void rightText(Canvas c, String s, float right, float y, float size, int color, Typeface tf) {
        paint.reset(); paint.setAntiAlias(true);
        paint.setTypeface(tf); paint.setColor(color); paint.setTextSize(size);
        c.drawText(s == null ? "" : s, right - paint.measureText(s), y, paint);
    }

    private void centerFitted(Canvas c, String s, float cx, float y, float maxW, float size, int color, Typeface tf) {
        if (s == null || s.isEmpty()) return;
        paint.reset(); paint.setAntiAlias(true);
        paint.setTypeface(tf); paint.setTextSize(size);
        float w = paint.measureText(s);
        if (w > maxW) paint.setTextSize(size * maxW / w);
        paint.setColor(color);
        c.drawText(s, cx - paint.measureText(s) / 2, y, paint);
    }

    private void fitted(Canvas c, String s, float x, float y, float maxW, float size, int color, Typeface tf) {
        if (s == null || s.isEmpty()) return;
        paint.reset(); paint.setAntiAlias(true);
        paint.setTypeface(tf); paint.setTextSize(size);
        float w = paint.measureText(s);
        if (w > maxW) paint.setTextSize(size * maxW / w);
        paint.setColor(color);
        c.drawText(s, x, y, paint);
    }

    private void metric(Canvas c, String label, String value, String unit, float x, float y, float width) {
        metric(c, label, value, unit, x, y, width, 28);
    }

    private void metric(Canvas c, String label, String value, String unit, float x, float y, float width, float size) {
        text(c, label, x, y, 17, muted, ui);
        paint.reset(); paint.setAntiAlias(true);
        paint.setTypeface(bold); paint.setTextSize(size);
        float rawW = paint.measureText(value);
        paint.setTypeface(ui); paint.setTextSize(14);
        float unitW = paint.measureText(unit);
        float fit = Math.max(18, Math.min(size, (width - unitW - 6) / Math.max(1, rawW) * size));
        text(c, value, x, y + 39, fit, ink, bold);
        paint.setTypeface(bold); paint.setTextSize(fit);
        float w = paint.measureText(value);
        text(c, unit, x + w + 6, y + 39, 14, muted, ui);
    }

    private void stroke(Canvas c, float x1, float y1, float x2, float y2) {
        paint.reset(); paint.setAntiAlias(true);
        paint.setColor(line); paint.setStrokeWidth(1f);
        c.drawLine(x1, y1, x2, y2, paint);
    }
}
