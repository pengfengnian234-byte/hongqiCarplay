package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import java.util.Locale;

/**
 * 咱们自己的矢量仪表皮肤（零资产依赖，全 Canvas 自绘）。
 *
 * 布局/配色 = 官方 DigiBand CAML 实测复刻：双环盘（盘心 330/1590,358 r278）、
 * 主进度弧 -90° 起顺时针 300°、ChargeFuel 底部弧 131°→49° 经底部（官方
 * ChargeFuelTrack/ProgressBar slot 源码实测）、12 刻度；18 组官方 LKState 真值
 * 色表内嵌（Dark_X hero=#5 白 / Light_X hero=#6 黑，theme_pack 提取）。
 *
 * 元素：左盘=速度主弧+速度数字+水温小字+油量底弧；右盘=转速主弧（6500 红区
 * 暗层+过线亮红，官方 redMinor/redMajor 语义）或电量主弧（无转速时）+挡位+电量%
 * +电量底弧；顶部状态排（转向灯 500ms 方波绿/近光/远光/手刹 P/双闪/环境温度）；
 * 中央导航区（maneuver/距离/路名/ETA/全空时钟）。
 *
 * 交互：长按=9 配色循环（Toast 中文名）；setDayNight=Dark/Light 组切换（iPhone
 * 夜昼同步）；420ms ease-out 指针动画+重锚定+postOnAnimation 自旋（gx1 同款）。
 * 真实数据：tickMerchant 真值优先（3092 Qisi module15 + 3110 HAL），演示兜底。
 */
public final class UltraThemeSkinView extends View {
    private static final String TAG = "CARUP-SKIN";
    private static final int W = 1920, H = 720;

    // ================= 18 态官方色表（theme_pack.json DigiBand LKState 真值） =================
    // 每组 {active 主弧, inactive 环槽(ARGB 含透明度), secondary 副弧, hero 文字}
    private static final int[][] STATES = {
            // Dark_Blue
            {0xFF438BA8, 0x4C438BA8, 0xFF64D2FF, 0xE6FFFFFF},
            // Dark_Red
            {0xFFB01B0B, 0x4DB01B0B, 0xFFFFFFFF, 0xE6FFFFFF},
            // Dark_Yellow
            {0xFFEDED64, 0x406AC0CC, 0xFF6AC0CC, 0xE6FFFFFF},
            // Dark_Orange
            {0xFFEC5C36, 0x4D877F7C, 0xFFA99F9B, 0xE6FFFFFF},
            // Dark_Green
            {0xFF767E60, 0x4D767E60, 0xFFC0EA68, 0xE6FFFFFF},
            // Dark_Starlight
            {0xFFCFC5BD, 0x33CFC5BD, 0xFFCFC5BD, 0xE6FFFFFF},
            // Dark_Midnight
            {0xFF7C88A2, 0x4D7C88A2, 0xFFA8B5D2, 0xE6FFFFFF},
            // Dark_Rose
            {0xFFB59CA2, 0x40B59CA2, 0xFFDB9DB6, 0xE6FFFFFF},
            // Dark_Vibrant（plus 混合近似白）
            {0xE6FFFFFF, 0x33FFFFFF, 0xFFFFFFFF, 0xE6FFFFFF},
            // Light_Blue
            {0xFF1E6683, 0x261E6683, 0xFF004B6A, 0xE6000000},
            // Light_Red
            {0xFFB01B0B, 0x4D757575, 0xFF000000, 0xE6000000},
            // Light_Yellow
            {0xFFD0C95A, 0x33628A99, 0xFF346171, 0xE6000000},
            // Light_Orange
            {0xFFEC5C36, 0x40625A57, 0xFF625A57, 0xE6000000},
            // Light_Green
            {0xFF57613B, 0x4D57613B, 0xFF8A5F39, 0xE6000000},
            // Light_Starlight
            {0xFF564E48, 0x40564E48, 0xFF564E48, 0xE6000000},
            // Light_Midnight
            {0xFF404C66, 0x40404C66, 0xFF404C66, 0xE6000000},
            // Light_Rose
            {0xFF7D6066, 0x4D7D6066, 0xFF7D6066, 0xE6000000},
            // Light_Vibrant（plus 混合近似黑）
            {0xB3000000, 0x26000000, 0x99000000, 0xE6000000},
    };
    private static final String[] PALETTE_NAMES = {
            "蓝色", "红色", "黄色", "橙色", "绿色", "星光色", "午夜蓝", "玫瑰色", "鲜明",
    };

    private int colorIdx = 5; // 默认星光色（官方 defaultPaletteIDs）
    private boolean dark = true;

    // ---- 喂数 ----
    private float speed = 0f;
    private boolean speedHas;
    private String gear = "—";
    private float fuel = Float.NaN;
    private float battery = Float.NaN;
    private float coolant = Float.NaN;
    private float rpm = Float.NaN;
    private float rpmMax = Float.NaN;
    private float rpmRedline = Float.NaN;
    private String navManeuver = "";
    private String navRoad = "";
    private String navDistance = "";
    private String navEta = "";
    private String navTimeLeft = "";
    private String navDestDist = "";
    private boolean sigLeft, sigRight, sigHazard, sigLow, sigHigh, sigPark;
    private float ambientC = Float.NaN;
    private static final int COLOR_TURN = 0xFF19E04B;
    private static final int COLOR_HIGH = 0xFF2B8CFF;
    private static final int COLOR_LIGHT_BG = 0xFFF5F5F5;
    private static final int ALERT = 0xFFF44336;

    // ---- 420ms ease-out 动画（gx1/bg.java 同款）----
    private static final long ANIM_MS = 420;
    private float spdFrom, spdTo = 0f;
    private float rgtFrom, rgtTo = 0f;
    private long spdStart, rgtStart;
    private boolean animQueued;
    private final Runnable animTick = new Runnable() {
        @Override
        public void run() {
            animQueued = false;
            invalidate();
            long now = android.os.SystemClock.uptimeMillis();
            boolean busy = Math.abs(easeOut(spdFrom, spdTo, spdStart, now) - spdTo) > 0.0005f
                    || Math.abs(easeOut(rgtFrom, rgtTo, rgtStart, now) - rgtTo) > 0.0005f;
            if (busy && isAttachedToWindow()
                    && getWindowVisibility() == android.view.View.VISIBLE) {
                queueAnim();
            }
        }
    };
    private boolean blinkQueued;
    private final Runnable blinkTick = new Runnable() {
        @Override
        public void run() {
            blinkQueued = false;
            invalidate();
            if ((sigLeft || sigRight || sigHazard) && isAttachedToWindow()) {
                blinkQueued = true;
                postDelayed(this, 500L);
            }
        }
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    // Typeface 静态缓存（每帧 Typeface.create 是已知 janky 源,一次创建全局复用）
    private static final Typeface TF_LIGHT_BOLD =
            Typeface.create("sans-serif-light", Typeface.BOLD);
    private static final Typeface TF_LIGHT =
            Typeface.create("sans-serif-light", Typeface.NORMAL);
    private static final Typeface TF_NORMAL = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface TF_MEDIUM_BOLD =
            Typeface.create("sans-serif-medium", Typeface.BOLD);

    public UltraThemeSkinView(Context context) {
        super(context);
        text.setTextAlign(Paint.Align.CENTER);
    }

    // ================= 数据 API =================

    public void update(float speedKph, boolean hasSpeed, String gearText,
                       float fuelPct, float batteryPct, float coolantC) {
        this.speed = speedKph;
        this.speedHas = hasSpeed;
        this.gear = (gearText == null || gearText.length() == 0) ? "—" : gearText;
        this.fuel = fuelPct;
        this.battery = batteryPct;
        if (!Float.isNaN(coolantC)) {
            this.coolant = coolantC;
        }
        float spd = hasSpeed && !Float.isNaN(speedKph) && speedKph >= 0f
                ? speedKph / 240f : 0f;
        float rgt;
        if (rpmMode()) {
            rgt = clamp01(rpm / rpmMax);
        } else if (!Float.isNaN(batteryPct) && batteryPct >= 0f) {
            rgt = batteryPct / 100f;
        } else if (!Float.isNaN(fuelPct) && fuelPct >= 0f) {
            rgt = fuelPct / 100f;
        } else {
            rgt = 0f;
        }
        retarget(true, spd);
        retarget(false, rgt);
        invalidate();
    }

    public void setRpm(float rpmNow, float max, float redline) {
        this.rpm = rpmNow;
        this.rpmMax = max;
        this.rpmRedline = redline;
        if (!Float.isNaN(rpmNow) && !Float.isNaN(max) && max > 0f) {
            retarget(false, clamp01(rpmNow / max));
            invalidate();
        }
    }

    private boolean rpmMode() {
        return !Float.isNaN(rpm) && !Float.isNaN(rpmMax) && rpmMax > 0f
                && !Float.isNaN(rpmRedline);
    }

    public void setNav(String maneuver, String road, String distance, String eta) {
        this.navManeuver = maneuver == null ? "" : maneuver;
        this.navRoad = road == null ? "" : road;
        this.navDistance = distance == null ? "" : distance;
        this.navEta = eta == null ? "" : eta;
        invalidate();
    }

    public void setNavFooter(String timeLeft, String destinationDistance) {
        this.navTimeLeft = timeLeft == null ? "" : timeLeft;
        this.navDestDist = destinationDistance == null ? "" : destinationDistance;
        invalidate();
    }

    public void setSignals(boolean left, boolean right, boolean hazard, boolean low,
                           boolean high, boolean park, float ambient) {
        this.sigLeft = left;
        this.sigRight = right;
        this.sigHazard = hazard;
        this.sigLow = low;
        this.sigHigh = high;
        this.sigPark = park;
        this.ambientC = ambient;
        boolean blinkOn = left || right || hazard;
        if (blinkOn && !blinkQueued && isAttachedToWindow()) {
            blinkQueued = true;
            postDelayed(blinkTick, 500L);
        } else if (!blinkOn && blinkQueued) {
            removeCallbacks(blinkTick);
            blinkQueued = false;
        }
        invalidate();
    }

    public void setDayNight(boolean darkNow) {
        if (this.dark != darkNow) {
            this.dark = darkNow;
            invalidate();
        }
    }

    /** 长按：9 配色循环（Dark/Light 组随夜昼自动切换）。 */
    public void cycleStyle(Context ctx) {
        colorIdx = (colorIdx + 1) % PALETTE_NAMES.length;
        invalidate();
        try {
            Toast.makeText(ctx, PALETTE_NAMES[colorIdx], Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "cycleColor -> " + PALETTE_NAMES[colorIdx]);
    }

    public String currentLabel() {
        return PALETTE_NAMES[colorIdx] + (dark ? " · 深色" : " · 浅色");
    }

    // ================= 动画 =================

    private static float easeOut(float from, float to, long start, long now) {
        float t = (now - start) / (float) ANIM_MS;
        t = Math.max(0f, Math.min(1f, t));
        return from + (to - from) * (float) (1.0 - Math.pow(1.0 - t, 3.0));
    }

    private void retarget(boolean left, float newFrac) {
        newFrac = clamp01(newFrac);
        long now = android.os.SystemClock.uptimeMillis();
        if (left) {
            if (Math.abs(newFrac - spdTo) < 0.0005f) {
                return;
            }
            spdFrom = easeOut(spdFrom, spdTo, spdStart, now);
            spdTo = newFrac;
            spdStart = now;
        } else {
            if (Math.abs(newFrac - rgtTo) < 0.0005f) {
                return;
            }
            rgtFrom = easeOut(rgtFrom, rgtTo, rgtStart, now);
            rgtTo = newFrac;
            rgtStart = now;
        }
        queueAnim();
    }

    private void queueAnim() {
        if (!animQueued && isAttachedToWindow()) {
            animQueued = true;
            postOnAnimation(animTick);
        }
    }

    private float spdFracNow() {
        return easeOut(spdFrom, spdTo, spdStart, android.os.SystemClock.uptimeMillis());
    }

    private float rgtFracNow() {
        return easeOut(rgtFrom, rgtTo, rgtStart, android.os.SystemClock.uptimeMillis());
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static long clamp999(float v) {
        return Math.max(0L, Math.min(999L, Math.round(v)));
    }

    private static int applyOpacity(int argb, float op) {
        int a = Math.round(((argb >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, op)));
        return (a << 24) | (argb & 0xFFFFFF);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(animTick);
        removeCallbacks(blinkTick);
        animQueued = false;
        blinkQueued = false;
        super.onDetachedFromWindow();
    }

    // ================= 绘制 =================

    /** 当前组色：[0]=主弧 [1]=环槽 [2]=副弧 [3]=hero 文字。 */
    private int[] palette() {
        int idx = (dark ? 0 : 9) + colorIdx;
        return STATES[Math.min(idx, STATES.length - 1)];
    }

    @Override
    protected void onDraw(Canvas c) {
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) {
            return;
        }
        c.drawColor(dark ? Color.BLACK : COLOR_LIGHT_BG);
        float cw = Math.min(vw, vh * (W / (float) H));
        float ch = cw * (H / (float) W);
        c.save();
        c.translate((vw - cw) / 2f, (vh - ch) / 2f);
        c.scale(cw / W, ch / H);
        try {
            int[] pal = palette();
            int hero = pal[3];
            renderGauge(c, 330f, 358f, 278f, spdFracNow(), pal, false);
            renderGauge(c, 1590f, 358f, 278f, rgtFracNow(), pal, rpmMode());
            renderChargeFuel(c, pal[2], hero);
            renderOverlays(c, hero);
            renderHeroText(c, hero);
            renderNav(c, hero);
        } catch (Throwable t) {
            Log.w(TAG, "draw failed: " + t);
        }
        c.restore();
    }

    /** 单盘矢量渲染（官方 gauges 实测几何 + redMinor/redMajor 红区语义）。 */
    private void renderGauge(Canvas c, float cx, float cy, float r,
                             float frac, int[] pal, boolean isTach) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(46f);
        paint.setColorFilter(null);

        // 环槽
        paint.setColor((pal[1] >>> 24) == 0 ? 0x2EFFFFFF : pal[1]);
        c.drawCircle(cx, cy, r, paint);

        // 主进度弧（-90° 顺时针 300°）；转速模式含红区
        float sweepMax = 300f;
        if (isTach) {
            float redFrac = clamp01(rpmRedline / rpmMax);
            // 红区暗层常显（官方 redMinor alpha140）
            paint.setColor(0x8CF44336);
            arcRect.set(cx - r, cy - r, cx + r, cy + r);
            c.drawArc(arcRect, -90f + sweepMax * redFrac,
                    sweepMax * (1f - redFrac), false, paint);
            // 主弧（进红区变红）
            paint.setColor(frac >= redFrac ? ALERT : pal[0]);
            c.drawArc(arcRect, -90f, sweepMax * frac, false, paint);
            // 过线亮层（官方 redMajor）
            if (frac > redFrac) {
                paint.setColor(ALERT);
                c.drawArc(arcRect, -90f + sweepMax * redFrac,
                        sweepMax * (frac - redFrac), false, paint);
            }
        } else {
            paint.setColor(pal[0]);
            arcRect.set(cx - r, cy - r, cx + r, cy + r);
            c.drawArc(arcRect, -90f, sweepMax * frac, false, paint);
        }

        // 外缘 12 刻度
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(8f);
        paint.setColor(applyOpacity(pal[0], 0.5f));
        for (int i = 0; i < 12; i++) {
            double ang = Math.toRadians(-90f + i * 30f);
            float x1 = cx + (float) Math.cos(ang) * (r + 34f);
            float y1 = cy + (float) Math.sin(ang) * (r + 34f);
            float x2 = cx + (float) Math.cos(ang) * (r + 56f);
            float y2 = cy + (float) Math.sin(ang) * (r + 56f);
            c.drawLine(x1, y1, x2, y2, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeWidth(0f);

        // 盘内文字
        int hero = pal[3];
        text.setColor(hero);
        if (cx < 960f) { // 左盘：速度
            text.setTypeface(TF_LIGHT_BOLD);
            text.setTextSize(150f);
            c.drawText(speedHas ? String.valueOf(clamp999(speed)) : "—", cx, cy + 50f, text);
            text.setTypeface(TF_NORMAL);
            text.setTextSize(24f);
            text.setColor(applyOpacity(hero, 0.7f));
            c.drawText("km/h", cx, cy + 92f, text);
            if (!Float.isNaN(coolant)) {
                c.drawText(Math.round(coolant) + "°C", cx, cy + 130f, text);
            }
        } else { // 右盘：挡位+油/电%
            text.setTypeface(TF_LIGHT_BOLD);
            text.setTextSize(120f);
            c.drawText(gear, cx, cy + 42f, text);
            text.setTypeface(TF_NORMAL);
            text.setTextSize(24f);
            text.setColor(applyOpacity(hero, 0.7f));
            float right = !Float.isNaN(battery) && battery >= 0f ? battery
                    : (!Float.isNaN(fuel) && fuel >= 0f ? fuel : Float.NaN);
            if (!Float.isNaN(right)) {
                c.drawText(Math.round(right) + "%", cx, cy + 92f, text);
            }
        }
    }

    /** ChargeFuel 底部弧（官方 slot 源码实测 131°→49° 经底部）：左=油，右=电。 */
    private void renderChargeFuel(Canvas c, int secondary, int hero) {
        float fuelFrac = (!Float.isNaN(fuel) && fuel >= 0f) ? clamp01(fuel / 100f) : 0f;
        float batFrac = (!Float.isNaN(battery) && battery >= 0f) ? clamp01(battery / 100f) : 0f;
        if (fuelFrac <= 0f && batFrac <= 0f) {
            return;
        }
        boolean fuelLow = !Float.isNaN(fuel) && fuel >= 0f && fuel <= 12f;
        boolean batLow = !Float.isNaN(battery) && battery >= 0f && battery <= 12f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(6f); // 官方 trackWidth=6
        paint.setColorFilter(null);
        // 轨道（30% 副弧色）
        paint.setColor(applyOpacity(secondary, 0.3f));
        arcRect.set(330f - 284f, 358f - 284f, 330f + 284f, 358f + 284f);
        c.drawArc(arcRect, 131f, -82f, false, paint);
        arcRect.set(1590f - 284f, 358f - 284f, 1590f + 284f, 358f + 284f);
        c.drawArc(arcRect, 131f, -82f, false, paint);
        // 进度（低量转告警红）
        paint.setColor(fuelLow ? ALERT : secondary);
        arcRect.set(330f - 284f, 358f - 284f, 330f + 284f, 358f + 284f);
        c.drawArc(arcRect, 131f, -82f * fuelFrac, false, paint);
        paint.setColor(batLow ? ALERT : secondary);
        arcRect.set(1590f - 284f, 358f - 284f, 1590f + 284f, 358f + 284f);
        c.drawArc(arcRect, 131f, -82f * batFrac, false, paint);
        paint.setStrokeWidth(0f);
    }

    /** 顶部状态排（gx1.j() 同源）。 */
    private void renderOverlays(Canvas c, int hero) {
        boolean blink = (android.os.SystemClock.uptimeMillis() / 500L) % 2L == 0;
        float yRow = 30f;
        if ((sigLeft || sigHazard) && blink) {
            drawArrow(c, 110f, yRow, -1f);
        }
        if ((sigRight || sigHazard) && blink) {
            drawArrow(c, 1810f, yRow, 1f);
        }
        if (sigLow && !sigHigh) {
            drawBeam(c, 190f, yRow, COLOR_TURN, 34f);
        }
        if (sigHigh) {
            drawBeam(c, 190f, yRow, COLOR_HIGH, 52f);
        }
        if (sigPark) {
            float px = sigLow || sigHigh ? 250f : 190f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(4f);
            paint.setColor(ALERT);
            c.drawCircle(px, yRow, 18f, paint);
            text.setColor(ALERT);
            text.setTypeface(TF_NORMAL);
            text.setFakeBoldText(true);
            text.setTextSize(20f);
            c.drawText("P", px, yRow + 7f, text);
            text.setFakeBoldText(false);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeWidth(0f);
        }
        if (!Float.isNaN(ambientC) && ambientC > -100f) {
            text.setColor(applyOpacity(hero, 0.85f));
            text.setTypeface(TF_NORMAL);
            text.setTextSize(26f);
            text.setTextAlign(Paint.Align.RIGHT);
            c.drawText(Math.round(ambientC) + "°C", 1810f, yRow + 10f, text);
            text.setTextAlign(Paint.Align.CENTER);
        }
    }

    /** hero 数字在 renderGauge 内画；此处保留空实现以防外部调用。 */
    private void renderHeroText(Canvas c, int hero) {
    }

    private final java.text.SimpleDateFormat clockFmt =
            new java.text.SimpleDateFormat("HH:mm", Locale.getDefault());
    private final java.util.Date clockDate = new java.util.Date();
    private final Path arrowPath = new Path();

    /** 中央导航区（全空=时钟，gx1.f() 同款）。 */
    private void renderNav(Canvas c, int hero) {
        if (navRoad.isEmpty() && navDistance.isEmpty() && navManeuver.isEmpty()
                && navTimeLeft.isEmpty() && navDestDist.isEmpty() && navEta.isEmpty()) {
            clockDate.setTime(System.currentTimeMillis());
            String now = clockFmt.format(clockDate);
            text.setColor(hero);
            text.setTypeface(TF_LIGHT);
            text.setTextSize(44f);
            c.drawText(now, W / 2f, 380f, text);
            return;
        }
        float cx = W / 2f;
        text.setColor(hero);
        if (!navManeuver.isEmpty()) {
            text.setTypeface(TF_MEDIUM_BOLD);
            text.setTextSize(40f);
            c.drawText(navManeuver, cx, 120f, text);
        }
        text.setTypeface(TF_LIGHT_BOLD);
        text.setTextSize(64f);
        c.drawText(navDistance, cx, 210f, text);
        text.setTypeface(TF_NORMAL);
        text.setTextSize(34f);
        c.drawText(navRoad.length() > 16 ? navRoad.substring(0, 15) + "…" : navRoad,
                cx, 268f, text);
        if (!navEta.isEmpty() || !navDestDist.isEmpty()) {
            text.setTextSize(28f);
            text.setColor(applyOpacity(hero, 0.7f));
            String footer = navEta;
            if (!navDestDist.isEmpty()) {
                footer = footer.isEmpty() ? navDestDist : footer + "  ·  " + navDestDist;
            }
            c.drawText(footer.length() > 24 ? footer.substring(0, 23) + "…" : footer,
                    cx, 310f, text);
        }
    }

    private void drawArrow(Canvas c, float cx, float cy, float dir) {
        float s = 20f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COLOR_TURN);
        arrowPath.reset();
        arrowPath.moveTo(cx + dir * s, cy);
        arrowPath.lineTo(cx - dir * s, cy - s * 0.8f);
        arrowPath.lineTo(cx - dir * s, cy + s * 0.8f);
        arrowPath.close();
        c.drawPath(arrowPath, paint);
    }

    private void drawBeam(Canvas c, float cx, float cy, int color, float len) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawArc(cx - 12f, cy - 12f, cx + 12f, cy + 12f, -90f, 180f, true, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f);
        for (int i = 0; i < 3; i++) {
            double ang = Math.toRadians(-50f + i * 50f);
            c.drawLine(cx + (float) Math.cos(ang) * 14f, cy + (float) Math.sin(ang) * 14f,
                    cx + (float) Math.cos(ang) * len, cy + (float) Math.sin(ang) * len, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeWidth(0f);
    }
}
