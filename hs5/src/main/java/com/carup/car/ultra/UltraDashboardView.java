package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * 本地仪表绘制：纯 Canvas，不依赖 Apple 主题资产、不加载任何参照库。
 *
 * 设计目标是把 3110 可读的车辆信号以仪表形态呈现；数值均为原始值，
 * 页面必须同时显示数据来源与“未校准”提示，避免被误认为 Apple CarPlay Ultra。
 */
public final class UltraDashboardView extends View {
    private static final int MAX_SPEED = 240;
    private static final float DIAL_START = 150f;
    private static final float DIAL_SWEEP = 240f;

    private static final int ACCENT = Color.rgb(79, 195, 247);
    private static final int ACCENT_DIM = Color.rgb(28, 62, 78);
    private static final int TEXT_PRIMARY = Color.rgb(236, 240, 244);
    private static final int TEXT_DIM = Color.rgb(138, 151, 163);
    private static final int CARD_BG = Color.rgb(20, 27, 35);
    private static final int WARN = Color.rgb(255, 183, 77);
    private static final int OK = Color.rgb(102, 217, 168);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path needle = new Path();

    private UltraVehicleState state;
    private boolean simulated = true;
    private boolean speedInitialized;
    private float displayedSpeed;
    private int page;
    private boolean doorFL, doorFR, doorRL, doorRR, hoodOpen;

    public int getPage() {
        return page;
    }

    public void togglePage() {
        page = (page + 1) % 3;
        invalidate();
    }

    public void setPage(int newPage) {
        page = Math.max(0, Math.min(2, newPage));
        invalidate();
    }

    /** 门/盖开态 (整车俯视图红色高亮): 实车信号接入前由演示层驱动。 */
    public void setDoors(boolean fl, boolean fr, boolean rl, boolean rr, boolean hood) {
        doorFL = fl;
        doorFR = fr;
        doorRL = rl;
        doorRR = rr;
        hoodOpen = hood;
        invalidate();
    }

    public UltraDashboardView(Context context) {
        super(context);
        setBackgroundColor(Color.rgb(10, 14, 19));
    }

    public void setState(UltraVehicleState newState, boolean isSimulated) {
        state = newState;
        simulated = isSimulated;
        if (!speedInitialized && newState != null && UltraVehicleState.has(newState.speed)) {
            displayedSpeed = newState.speed;
            speedInitialized = true;
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        UltraVehicleState snapshot = state;
        if (snapshot == null) {
            snapshot = UltraVehicleState.unavailable("init");
        }
        float targetSpeed = UltraVehicleState.has(snapshot.speed) ? snapshot.speed : 0f;
        displayedSpeed += (targetSpeed - displayedSpeed) * 0.35f;
        if (Math.abs(targetSpeed - displayedSpeed) < 0.5f) {
            displayedSpeed = targetSpeed;
        }

        drawHeader(canvas, width, density, snapshot);
        if (page == 1) {
            drawVehiclePage(canvas, width, height, density, snapshot);
        } else if (page == 2) {
            drawVehicleTopViewPage(canvas, width, height, density, snapshot);
        } else {
            drawDial(canvas, width, height, density);
            drawCards(canvas, width, height, density, snapshot);
        }
        drawFooter(canvas, width, height, density, snapshot);
    }

    /** 整车俯视图页 (官方 vehicleLayout 语义: 车身+四门/hood/尾箱开态红高亮+状态文字)。 */
    private void drawVehicleTopViewPage(Canvas canvas, int width, int height, float density,
                                        UltraVehicleState snapshot) {
        // 车身 (居中, 官方 topDown 比例 346:856 压入画布)
        float bodyW = Math.min(width * 0.36f, height * 0.42f);
        float bodyH = bodyW * 856f / 346f;
        if (bodyH > height * 0.62f) {
            bodyH = height * 0.62f;
            bodyW = bodyH * 346f / 856f;
        }
        float left = width * 0.5f - bodyW / 2f;
        float top = height * 0.16f;
        int alert = Color.rgb(255, 82, 82);
        int bodyLine = Color.rgb(120, 132, 146);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f * density);
        paint.setColor(bodyLine);
        float rr = 30f * density;
        rect.set(left, top, left + bodyW, top + bodyH);
        canvas.drawRoundRect(rect, rr, rr, paint);
        // 座舱线 (上下两条横线划分 hood/座舱/trunk)
        float segY1 = top + bodyH * 0.24f, segY2 = top + bodyH * 0.76f;
        canvas.drawLine(left + bodyW * 0.10f, segY1, left + bodyW * 0.90f, segY1, paint);
        canvas.drawLine(left + bodyW * 0.10f, segY2, left + bodyW * 0.90f, segY2, paint);

        // 四门 (开=红色粗门缝+外移门体示意)
        paint.setStrokeWidth(5f * density);
        float doorTopL = top + bodyH * 0.26f, doorBotL = top + bodyH * 0.74f;
        float midX = left + bodyW * 0.5f;
        float gapX = 6f * density;
        // 左前/左后门缝在车身左缘
        paint.setColor(doorFL ? alert : bodyLine);
        canvas.drawLine(left, doorTopL, left, (doorTopL + doorBotL) / 2f, paint);
        paint.setColor(doorRL ? alert : bodyLine);
        canvas.drawLine(left, (doorTopL + doorBotL) / 2f, left, doorBotL, paint);
        paint.setColor(doorFR ? alert : bodyLine);
        canvas.drawLine(left + bodyW, doorTopL, left + bodyW, (doorTopL + doorBotL) / 2f, paint);
        paint.setColor(doorRR ? alert : bodyLine);
        canvas.drawLine(left + bodyW, (doorTopL + doorBotL) / 2f, left + bodyW, doorBotL, paint);
        // 引擎盖线 (车身上缘) 与尾箱线 (车身下缘)
        paint.setColor(hoodOpen ? alert : bodyLine);
        canvas.drawLine(left + bodyW * 0.2f, top, left + bodyW * 0.8f, top, paint);
        paint.setColor(doorRR || doorRL ? bodyLine : bodyLine);

        // 开门侧文字标注
        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setTextSize(12f * density);
        textPaint.setTextAlign(Paint.Align.CENTER);
        boolean anyOpen = doorFL || doorFR || doorRL || doorRR || hoodOpen;
        textPaint.setColor(anyOpen ? alert : bodyLine);
        if (doorFL) {
            canvas.drawText("左前门未关", left + bodyW * 0.5f, top + bodyH + 30f * density, textPaint);
        } else if (doorFR) {
            canvas.drawText("右前门未关", left + bodyW * 0.5f, top + bodyH + 30f * density, textPaint);
        } else if (doorRL) {
            canvas.drawText("左后门未关", left + bodyW * 0.5f, top + bodyH + 30f * density, textPaint);
        } else if (doorRR) {
            canvas.drawText("右后门未关", left + bodyW * 0.5f, top + bodyH + 30f * density, textPaint);
        } else if (hoodOpen) {
            canvas.drawText("引擎盖未关", left + bodyW * 0.5f, top + bodyH + 30f * density, textPaint);
        }

        // 底部状态行: 续航/挡位/胎压
        textPaint.setTextSize(13f * density);
        textPaint.setColor(Color.rgb(236, 240, 244));
        String rangeTxt = UltraVehicleState.has(snapshot.range)
                ? UltraVehicleState.format(snapshot.range) + "km" : "—";
        String tireTxt = UltraVehicleState.has(snapshot.tireFrontLeft)
                ? UltraVehicleState.format(snapshot.tireFrontLeft, 1) : "—";
        String gearTxt = UltraVehicleState.format(snapshot.gear);
        canvas.drawText("续航 " + rangeTxt + " · 挡位 " + gearTxt + " · 胎压 " + tireTxt,
                width * 0.5f, top + bodyH + 58f * density, textPaint);
    }

    private void drawHeader(Canvas canvas, int width, float density, UltraVehicleState snapshot) {
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(16f * density);
        textPaint.setColor(TEXT_PRIMARY);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("CarUp Ultra · 本地仪表", 28f * density, 42f * density, textPaint);

        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setTextSize(11f * density);
        textPaint.setColor(TEXT_DIM);
        canvas.drawText("本地渲染，不是 Apple CarPlay Ultra 会话", 28f * density,
                62f * density, textPaint);

        String badge = simulated ? "模拟数据" : "实时车辆数据";
        int badgeColor = simulated ? WARN : OK;
        textPaint.setTextSize(12f * density);
        float textWidth = textPaint.measureText(badge);
        float padH = 14f * density;
        float badgeW = textWidth + padH * 2f;
        float badgeH = 28f * density;
        float badgeX = width - 28f * density - badgeW;
        float badgeY = 24f * density;

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(46, Color.red(badgeColor), Color.green(badgeColor),
                Color.blue(badgeColor)));
        rect.set(badgeX, badgeY, badgeX + badgeW, badgeY + badgeH);
        canvas.drawRoundRect(rect, badgeH / 2f, badgeH / 2f, paint);

        textPaint.setColor(badgeColor);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(badge, badgeX + padH, badgeY + badgeH * 0.66f, textPaint);
    }

    private void drawDial(Canvas canvas, int width, int height, float density) {
        float cx = width * 0.27f;
        float cy = height * 0.58f;
        float radius = Math.min(height * 0.34f, width * 0.21f);
        float fraction = Math.max(0f, Math.min(1f, displayedSpeed / MAX_SPEED));

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(12f * density);
        paint.setColor(ACCENT_DIM);
        rect.set(cx - radius, cy - radius, cx + radius, cy + radius);
        canvas.drawArc(rect, DIAL_START, DIAL_SWEEP, false, paint);

        paint.setColor(ACCENT);
        canvas.drawArc(rect, DIAL_START, DIAL_SWEEP * fraction, false, paint);

        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setTextSize(10f * density);
        textPaint.setTextAlign(Paint.Align.CENTER);
        for (int speed = 0; speed <= MAX_SPEED; speed += 20) {
            double angle = Math.toRadians(DIAL_START + DIAL_SWEEP * speed / MAX_SPEED);
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            boolean major = speed % 40 == 0;
            float inner = radius - (major ? 26f : 18f) * density;
            float outer = radius - 8f * density;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStrokeWidth((major ? 2f : 1f) * density);
            paint.setColor(major ? TEXT_DIM : Color.rgb(70, 82, 94));
            canvas.drawLine(cx + cos * inner, cy + sin * inner,
                    cx + cos * outer, cy + sin * outer, paint);
            if (major) {
                textPaint.setColor(TEXT_DIM);
                float labelX = cx + cos * (radius - 40f * density);
                float labelY = cy + sin * (radius - 40f * density) + 3.5f * density;
                canvas.drawText(String.valueOf(speed), labelX, labelY, textPaint);
            }
        }

        double angle = Math.toRadians(DIAL_START + DIAL_SWEEP * fraction);
        float nx = (float) Math.cos(angle);
        float ny = (float) Math.sin(angle);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(255, 110, 90));
        needle.reset();
        needle.moveTo(cx + nx * (radius - 34f * density), cy + ny * (radius - 34f * density));
        needle.lineTo(cx - ny * 5f * density, cy + nx * 5f * density);
        needle.lineTo(cx + ny * 5f * density, cy - nx * 5f * density);
        needle.close();
        canvas.drawPath(needle, paint);

        paint.setColor(Color.rgb(210, 220, 228));
        canvas.drawCircle(cx, cy, 9f * density, paint);
        paint.setColor(Color.rgb(10, 14, 19));
        canvas.drawCircle(cx, cy, 4f * density, paint);

        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(58f * density);
        textPaint.setColor(TEXT_PRIMARY);
        textPaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(String.valueOf(Math.round(displayedSpeed)), cx,
                cy + radius * 0.58f, textPaint);
        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setTextSize(13f * density);
        textPaint.setColor(TEXT_DIM);
        canvas.drawText("km/h", cx, cy + radius * 0.58f + 22f * density, textPaint);
    }

    private void drawCards(Canvas canvas, int width, int height, float density,
                           UltraVehicleState snapshot) {
        float left = width * 0.52f;
        float right = width - 28f * density;
        float top = 92f * density;
        float bottom = height - 60f * density;
        float gap = 12f * density;
        float cellW = (right - left - gap) / 2f;
        float cellH = (bottom - top - gap * 2f) / 3f;
        if (cellW <= 0 || cellH <= 0) {
            return;
        }

        drawCard(canvas, density, left, top, left + cellW, top + cellH,
                "剩余油量（原始值）", UltraVehicleState.format(snapshot.fuel));
        drawCard(canvas, density, left + cellW + gap, top, right, top + cellH,
                "续航（原始值）", UltraVehicleState.format(snapshot.range));
        drawCard(canvas, density, left, top + cellH + gap,
                left + cellW, top + cellH * 2f + gap,
                "总里程（原始值）", UltraVehicleState.format(snapshot.mileage));
        drawCard(canvas, density, left + cellW + gap, top + cellH + gap,
                right, top + cellH * 2f + gap,
                "平均油耗（原始值）", UltraVehicleState.format(snapshot.avgFuel));

        float acTop = top + cellH * 2f + gap * 2f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(CARD_BG);
        rect.set(left, acTop, right, bottom);
        canvas.drawRoundRect(rect, 12f * density, 12f * density, paint);

        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setTextSize(11f * density);
        textPaint.setColor(TEXT_DIM);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("空调（原始状态）", left + 18f * density, acTop + 26f * density,
                textPaint);

        String acText;
        if (!UltraVehicleState.has(snapshot.acOn)) {
            acText = "不可用";
        } else if (snapshot.acOn == 0) {
            acText = "关闭";
        } else {
            StringBuilder builder = new StringBuilder("开启");
            if (UltraVehicleState.has(snapshot.acTemp)) {
                builder.append(" · ").append(UltraVehicleState.format(snapshot.acTemp, 1))
                        .append("°C");
            }
            if (UltraVehicleState.has(snapshot.acVolume)) {
                builder.append(" · 风量 ").append(snapshot.acVolume);
            }
            if (snapshot.acAuto == 1) {
                builder.append(" · AUTO");
            }
            if (snapshot.acDefog == 1) {
                builder.append(" · 除霜");
            }
            acText = builder.toString();
        }
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(22f * density);
        textPaint.setColor(TEXT_PRIMARY);
        canvas.drawText(acText, left + 18f * density,
                acTop + (bottom - acTop) * 0.64f, textPaint);

        if (UltraVehicleState.has(snapshot.ignition)) {
            textPaint.setTypeface(Typeface.DEFAULT);
            textPaint.setTextSize(11f * density);
            textPaint.setColor(TEXT_DIM);
            canvas.drawText("点火信号 " + snapshot.ignition, left + 18f * density,
                    acTop + (bottom - acTop) * 0.84f, textPaint);
        }
    }

    private void drawCard(Canvas canvas, float density, float left, float top,
                          float right, float bottom, String label, String value) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(CARD_BG);
        rect.set(left, top, right, bottom);
        canvas.drawRoundRect(rect, 12f * density, 12f * density, paint);

        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setTextSize(11f * density);
        textPaint.setColor(TEXT_DIM);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(label, left + 18f * density, top + 24f * density, textPaint);

        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(30f * density);
        textPaint.setColor(TEXT_PRIMARY);
        canvas.drawText(value, left + 18f * density, top + (bottom - top) * 0.64f, textPaint);
    }

    private void drawVehiclePage(Canvas canvas, int width, int height, float density,
                                 UltraVehicleState snapshot) {
        float left = 28f * density;
        float right = width - 28f * density;
        float top = 92f * density;
        float bottom = height - 60f * density;
        float gap = 12f * density;
        float rowH = (bottom - top - gap * 2f) / 3f;
        float halfW = (right - left - gap) / 2f;

        drawCard(canvas, density, left, top, left + halfW, top + rowH,
                "左前胎压（原始值）", UltraVehicleState.format(snapshot.tireFrontLeft, 1));
        drawCard(canvas, density, left + halfW + gap, top, right, top + rowH,
                "右前胎压（原始值）", UltraVehicleState.format(snapshot.tireFrontRight, 1));
        drawCard(canvas, density, left, top + rowH + gap,
                left + halfW, top + rowH * 2f + gap,
                "左后胎压（原始值）", UltraVehicleState.format(snapshot.tireRearLeft, 1));
        drawCard(canvas, density, left + halfW + gap, top + rowH + gap,
                right, top + rowH * 2f + gap,
                "右后胎压（原始值）", UltraVehicleState.format(snapshot.tireRearRight, 1));

        float thirdW = (right - left - gap * 3f) / 4f;
        float y0 = top + rowH * 2f + gap * 2f;
        drawCard(canvas, density, left, y0, left + thirdW, bottom,
                "挡位（原始值）", UltraVehicleState.format(snapshot.gear));
        drawCard(canvas, density, left + thirdW + gap, y0,
                left + thirdW * 2f + gap, bottom,
                "电量（原始值）", UltraVehicleState.format(snapshot.battery));
        drawCard(canvas, density, left + thirdW * 2f + gap * 2f, y0,
                left + thirdW * 3f + gap * 2f, bottom,
                "电耗（原始值）", UltraVehicleState.format(snapshot.electric));
        drawCard(canvas, density, left + thirdW * 3f + gap * 3f, y0, right, bottom,
                "车内 PM2.5", UltraVehicleState.format(snapshot.pm25));
    }

    private void drawFooter(Canvas canvas, int width, int height, float density,
                            UltraVehicleState snapshot) {
        textPaint.setTypeface(Typeface.DEFAULT);
        textPaint.setTextSize(10.5f * density);
        textPaint.setColor(TEXT_DIM);
        textPaint.setTextAlign(Paint.Align.LEFT);
        String source = snapshot.live
                ? "数据源：HQVehicleService（3110）· 只读"
                : "数据源：本地模拟（未连接车辆服务）";
        canvas.drawText(source, 28f * density, height - 36f * density, textPaint);

        textPaint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("视图 " + (page + 1) + "/3 · 点按切换", width - 28f * density,
                height - 36f * density, textPaint);

        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("原始单位未校准 · 不作为安全依据", 28f * density,
                height - 20f * density, textPaint);
    }
}
