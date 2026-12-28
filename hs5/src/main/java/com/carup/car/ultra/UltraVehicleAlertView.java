package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/**
 * 全局车辆状态告警浮层 (官方 vehicleLayout/exteriorStyle 语义):
 * 任一车门/引擎盖/尾箱未关时, 在当前界面最上层显示整车俯视图+开门部位红高亮;
 * 全部关好后自动隐藏。不管当前在哪个界面都生效。
 *
 * 真值源: UltraVehicleState 暂无车门字段 (3110 HAL 车门信号未接),
 * demo 模式下 24s 周期轮换演示各部位开态; 真值接入后 setDoorState 直接驱动。
 */
public final class UltraVehicleAlertView extends View {
    private static final int ALERT = Color.rgb(255, 82, 82);
    private static final int BODY = Color.rgb(120, 132, 146);
    private static final int BG = Color.argb(216, 12, 16, 20);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final android.graphics.Path lidPath = new android.graphics.Path();
    private final android.graphics.PorterDuffColorFilter redIconFilter =
            new android.graphics.PorterDuffColorFilter(ALERT, android.graphics.PorterDuff.Mode.SRC_IN);
    private final android.graphics.PorterDuffColorFilter yellowIconFilter =
            new android.graphics.PorterDuffColorFilter(Color.rgb(255, 193, 7), android.graphics.PorterDuff.Mode.SRC_IN);
    private boolean animScheduled;
    private final Runnable animTick = new Runnable() {
        @Override
        public void run() {
            animScheduled = false;
            if (!isAttachedToWindow() || getWindowVisibility() != View.VISIBLE) {
                return;
            }
            boolean anyAnimating = false;
            long now = SystemClock.uptimeMillis();
            for (int i = 0; i < 6; i++) {
                float current = doorAnimAngle[i];
                float target = doorTargetAngle[i];
                if (current != target) {
                    float t = Math.min(1f, (now - doorAnimStart[i]) / (float) DOOR_ANIM_MS);
                    float eased = 1f - (float) Math.pow(1f - t, 3f);
                    doorAnimAngle[i] = current + (target - current) * eased;
                    if (Math.abs(doorAnimAngle[i] - target) < 0.5f) {
                        doorAnimAngle[i] = target;
                    } else {
                        anyAnimating = true;
                    }
                }
            }
            invalidate();
            if (anyAnimating) {
                animScheduled = true;
                postOnAnimation(this);
            }
        }
    };

    private boolean doorFL, doorFR, doorRL, doorRR, hoodOpen, trunkOpen;
    private boolean visible;
    /** 告警文字列表（来自 alarms 真值,非空即随浮层显示）。 */
    private final java.util.List<String> alarmTexts = new java.util.ArrayList<>();
    /** 故障灯列表（红色高危/黄色普通分开渲染）。 */
    private final java.util.List<LampInfo> lampList = new java.util.ArrayList<>();

    // ---- 平滑门动画（复刻固件 FromToAnimation——0°→35° 渐进旋转）----
    /** 每个门的当前动画角度（0=关，35=全开）。 */
    private final float[] doorAnimAngle = new float[6]; // FL/FR/RL/RR/hood/trunk
    /** 每个门的目标角度。 */
    private final float[] doorTargetAngle = new float[6];
    /** 动画起始时间。 */
    private final long[] doorAnimStart = new long[6];
    /** 动画持续时间 ms（300ms，固件仪表标准）。 */
    private static final long DOOR_ANIM_MS = 300;
    /** 最大开启角度。 */
    private static final float DOOR_MAX_ANGLE = 35f;

    /** 故障灯显示信息。 */
    public static final class LampInfo {
        public final String name;
        public final boolean isRed;
        public final Bitmap icon; // 原厂 PNG 图标（可能为 null——加载失败回退纯文字）
        LampInfo(String name, boolean isRed, Bitmap icon) {
            this.name = name;
            this.isRed = isRed;
            this.icon = icon;
        }
    }

    /** 故障灯 → 原厂图标映射（fault_{lampKey}.png 统一命名）。
     *  ★=用户确认 ○=形状推断 ?=位置推断（需实车校准）。 */
    private static final String[] LAMP_ICON_FILES = {
            "fault_MIL.png",             // 0 MIL ★tex_589
            "fault_SVS.png",             // 1 SVS ?tex_592
            "fault_OIL_PRESS.png",       // 2 OIL_PRESS ○tex_590
            "fault_ENG_TEMP_HIGH.png",   // 3 ENG_TEMP_HIGH ★tex_591
            "fault_ABS.png",             // 4 ABS ○tex_578(圆形)
            "fault_ESC.png",             // 5 ESC ○tex_598(圆形)
            "fault_BRAKE_SYS.png",       // 6 BRAKE_SYS ○tex_596(圆形)
            "fault_EPB_FAULT.png",       // 7 EPB_FAULT ○tex_597(圆形)
            "fault_TPMS.png",            // 8 TPMS ○tex_599(圆形)
            "fault_BAT_CHARGE.png",      // 9 BAT_CHARGE ★tex_586
            "fault_SRS_AIRBAG.png",      // 10 SRS_AIRBAG ?tex_585
            "fault_FCW.png",             // 11 FCW ?tex_593
            null,                        // 12 LDW（待确认）
            "fault_BSD.png",             // 13 BSD ?tex_577
            null,                        // 14 DMS_FAULT（待确认）
            "fault_SEAT_BELT_DRIVER.png",// 15 SEAT_BELT_DRIVER ?tex_595
            "fault_SEAT_BELT_DRIVER.png",// 16 SEAT_BELT_PASS（共用）
            null,                        // 17 DOOR_OPEN（车形图）
            null,                        // 18 HOOD_OPEN（车形图）
            null,                        // 19 TRUNK_OPEN（车形图）
            null,                        // 20 TCU_FAULT（待确认）
            "fault_LOW_FUEL.png",        // 21 LOW_FUEL ?tex_600
            null,                        // 22 WASH_FLUID（待确认）
            "fault_LAMP_FAULT.png",      // 23 LAMP_FAULT ?tex_601
    };

    /** 图标缓存。 */
    private final android.util.SparseArray<Bitmap> iconCache = new android.util.SparseArray<>();

    /** 加载原厂故障灯图标（优先从车机 kzb 直读，回退 assets 提取件）。 */
    private Bitmap loadLampIcon(int lampIndex) {
        Bitmap cached = iconCache.get(lampIndex);
        if (cached != null) return cached;
        if (lampIndex >= LAMP_ICON_FILES.length) return null;
        String fileName = LAMP_ICON_FILES[lampIndex];
        if (fileName == null) return null;

        Bitmap raw = null;
        int size = Math.round(28f * getResources().getDisplayMetrics().density);

        // 优先从车机 kzb 直读（与仪表同源）
        try {
            KzbResourceReader kzb = KzbResourceReader.get();
            if (!kzb.isLoaded()) {
                kzb.load(); // 车机文件系统
                if (!kzb.isLoaded()) {
                    kzb.loadFromAssets(getContext()); // assets 兜底
                }
            }
            if (kzb.isLoaded()) {
                // 用 assets 提取件名作为索引（已确认的映射）
                // kzb 直读暂用同一个 index（后续校准）
                raw = kzb.getBitmap(lampIndex);
            }
        } catch (Throwable ignored) {
        }

        // 回退：从 assets/fault/ 读取已提取的 PNG
        if (raw == null) {
            try (java.io.InputStream in = getContext().getAssets()
                    .open("ultra-skin/fault/" + fileName)) {
                raw = BitmapFactory.decodeStream(in, null, null);
            } catch (Throwable t) {
                return null;
            }
        }

        if (raw == null) return null;
        Bitmap scaled = Bitmap.createScaledBitmap(raw, size, size, true);
        if (raw != scaled) raw.recycle();
        iconCache.put(lampIndex, scaled);
        return scaled;
    }

    /** 设置告警真值文字（UltraVehicleState.alarms→文案；调用方过滤 NA）。 */
    public void setAlarms(java.util.List<String> texts) {
        alarmTexts.clear();
        if (texts != null) {
            alarmTexts.addAll(texts);
        }
        updateVisibility();
        invalidate();
    }

    /** 设置故障灯状态（从 UltraVehicleState.lamps 直接传入）。
     * 改用 KzbIconLoader 原厂做法加载图标。 */
    public void setLamps(Boolean[] lamps) {
        lampList.clear();
        if (lamps != null) {
            for (int i = 0; i < lamps.length && i < UltraVehicleState.LAMP_KEYS.length; i++) {
                if (Boolean.TRUE.equals(lamps[i])) {
                    boolean isRed = i < UltraVehicleState.LAMP_RED.length
                            && UltraVehicleState.LAMP_RED[i];
                    String lampKey = UltraVehicleState.LAMP_KEYS[i];
                    Bitmap icon = KzbIconLoader.get()
                            .loadIcon(getContext(), lampKey);
                    lampList.add(new LampInfo(UltraVehicleState.LAMP_NAMES[i], isRed, icon));
                }
            }
        }
        updateVisibility();
        invalidate();
    }

    /** 显示条件：门/盖未关 或 有告警 或 有故障灯亮。 */
    private void updateVisibility() {
        boolean any = doorFL || doorFR || doorRL || doorRR || hoodOpen || trunkOpen
                || !alarmTexts.isEmpty() || !lampList.isEmpty();
        if (any != visible) {
            visible = any;
            setVisibility(any ? VISIBLE : GONE);
        }
    }

    /** 绘制开启的车门：从铰链点出发、旋转指定角度的粗线（两端圆头）。 */
    private void drawOpenDoor(Canvas canvas, float hingeX, float hingeY,
                              float length, float angleDeg, float density) {
        canvas.save();
        canvas.rotate(angleDeg, hingeX, hingeY);
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(hingeX, hingeY, hingeX, hingeY + length, paint);
        canvas.restore();
    }

    /** 绘制开启的引擎盖/尾箱盖：弧形上掀/下翻。 */
    private void drawOpenLid(Canvas canvas, float cx, float cy,
                             float width, boolean upward, float density) {
        canvas.save();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        // 弧形路径：复用字段 lidPath 避免每帧分配
        lidPath.reset();
        float halfW = width / 2f;
        float lift = width * 0.35f; // 弧形抬升高度
        if (upward) {
            // 引擎盖向上掀（弧顶朝上）
            lidPath.moveTo(cx - halfW, cy);
            lidPath.quadTo(cx, cy - lift, cx + halfW, cy);
        } else {
            // 尾箱向下翻（弧顶朝下）
            lidPath.moveTo(cx - halfW, cy);
            lidPath.quadTo(cx, cy + lift, cx + halfW, cy);
        }
        canvas.drawPath(lidPath, paint);
        canvas.restore();
    }

    public UltraVehicleAlertView(Context context) {
        super(context);
    }

    /** 设置门/盖状态: 任一 true 即显示浮层, 全 false 隐藏。
     * 触发平滑旋转动画（0°→35°，300ms，ease-out——复刻固件 FromToAnimation）。 */
    public void setDoorState(boolean fl, boolean fr, boolean rl, boolean rr,
                             boolean hood, boolean trunk) {
        doorFL = fl;
        doorFR = fr;
        doorRL = rl;
        doorRR = rr;
        hoodOpen = hood;
        trunkOpen = trunk;
        // 设置动画目标角度并启动动画
        boolean[] opens = {fl, fr, rl, rr, hood, trunk};
        for (int i = 0; i < 6; i++) {
            float target = opens[i] ? DOOR_MAX_ANGLE : 0f;
            if (doorTargetAngle[i] != target) {
                doorTargetAngle[i] = target;
                doorAnimStart[i] = SystemClock.uptimeMillis();
            }
        }
        updateVisibility();
        startAnimLoop();
        invalidate();
    }

    /** 动画循环（单实例 postOnAnimation 驱动，到位或 detach 自动停——零后台开销）。 */
    private void startAnimLoop() {
        if (!animScheduled && isAttachedToWindow() && getWindowVisibility() == View.VISIBLE) {
            animScheduled = true;
            postOnAnimation(animTick);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(animTick);
        animScheduled = false;
        super.onDetachedFromWindow();
    }

    /** demo 轮换: 24s 周期依次演示 左前/右前/左后/右后/尾箱/引擎盖 开态。 */
    public void demoRotate() {
        long t = (SystemClock.elapsedRealtime() / 1000L) % 24L;
        setDoorState(t < 4, t >= 4 && t < 8, t >= 8 && t < 12,
                t >= 12 && t < 16, t >= 16 && t < 20, t >= 20);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!visible) {
            return;
        }
        int w = getWidth(), h = getHeight();
        canvas.drawColor(BG);

        float density = getResources().getDisplayMetrics().density;
        float bodyW = Math.min(w * 0.30f, 260f * density);
        float bodyH = bodyW * 856f / 346f;
        if (bodyH > h * 0.52f) {
            bodyH = h * 0.52f;
            bodyW = bodyH * 346f / 856f;
        }
        float left = w * 0.5f - bodyW / 2f;
        float top = h * 0.30f - bodyH / 2f;
        if (top < h * 0.06f) {
            top = h * 0.06f;
        }

        // 车身轮廓
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f * density);
        paint.setColor(BODY);
        float rr = 24f * density;
        rect.set(left, top, left + bodyW, top + bodyH);
        canvas.drawRoundRect(rect, rr, rr, paint);
        // 座舱分隔线
        float seg1 = top + bodyH * 0.26f, seg2 = top + bodyH * 0.72f;
        canvas.drawLine(left + bodyW * 0.10f, seg1, left + bodyW * 0.90f, seg1, paint);
        canvas.drawLine(left + bodyW * 0.10f, seg2, left + bodyW * 0.90f, seg2, paint);

        // 四门：平滑旋转动画（doorAnimAngle 0°=关→35°=全开，300ms ease-out）
        float doorLen1 = seg2 - seg1;       // 前门长度
        float doorLen2 = top + bodyH - seg2; // 后门长度
        paint.setStrokeWidth(5f * density);

        // 左前门（铰链上方，向外=负角度）
        float aFL = doorAnimAngle[0];
        paint.setColor(aFL > 1f ? ALERT : BODY);
        if (aFL > 0.5f) {
            drawOpenDoor(canvas, left, seg1, doorLen1, -aFL, density);
        } else {
            canvas.drawLine(left, seg1, left, seg2, paint);
        }
        // 右前门
        float aFR = doorAnimAngle[1];
        paint.setColor(aFR > 1f ? ALERT : BODY);
        if (aFR > 0.5f) {
            drawOpenDoor(canvas, left + bodyW, seg1, doorLen1, aFR, density);
        } else {
            canvas.drawLine(left + bodyW, seg1, left + bodyW, seg2, paint);
        }
        // 左后门（铰链下方）
        float aRL = doorAnimAngle[2];
        paint.setColor(aRL > 1f ? ALERT : BODY);
        if (aRL > 0.5f) {
            drawOpenDoor(canvas, left, top + bodyH, doorLen2, aRL + 180f, density);
        } else {
            canvas.drawLine(left, seg2, left, top + bodyH, paint);
        }
        // 右后门
        float aRR = doorAnimAngle[3];
        paint.setColor(aRR > 1f ? ALERT : BODY);
        if (aRR > 0.5f) {
            drawOpenDoor(canvas, left + bodyW, top + bodyH, doorLen2, -aRR + 180f, density);
        } else {
            canvas.drawLine(left + bodyW, seg2, left + bodyW, top + bodyH, paint);
        }

        // 引擎盖/尾箱：弧形张开动画
        paint.setStrokeWidth(5f * density);
        float aHood = doorAnimAngle[4];
        paint.setColor(aHood > 1f ? ALERT : BODY);
        if (aHood > 0.5f) {
            drawOpenLid(canvas, left + bodyW * 0.5f, seg1 - 14f * density,
                    bodyW * 0.7f * (aHood / DOOR_MAX_ANGLE), true, density);
        } else {
            canvas.drawLine(left + bodyW * 0.15f, seg1 - 14f * density,
                    left + bodyW * 0.85f, seg1 - 14f * density, paint);
        }
        float aTrunk = doorAnimAngle[5];
        paint.setColor(aTrunk > 1f ? ALERT : BODY);
        if (aTrunk > 0.5f) {
            drawOpenLid(canvas, left + bodyW * 0.5f, seg2 + 14f * density,
                    bodyW * 0.7f * (aTrunk / DOOR_MAX_ANGLE), false, density);
        } else {
            canvas.drawLine(left + bodyW * 0.15f, seg2 + 14f * density,
                    left + bodyW * 0.85f, seg2 + 14f * density, paint);
        }

        // 未关部位文字
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(16f * density);
        textPaint.setColor(ALERT);
        String msg = firstOpenMessage();
        if (msg != null) {
            canvas.drawText(msg, w * 0.5f, top - 12f * density, textPaint);
        }
        // 故障灯渲染（原厂 PNG 图标 + 红/黄着色 + 名称）
        if (!lampList.isEmpty()) {
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            float ly = top + bodyH + 30f * density;
            float iconSize = 22f * density;
            float iconGap = 6f * density;
            // 先画红色（高危）
            boolean hasRed = false;
            for (LampInfo li : lampList) {
                if (li.isRed) {
                    hasRed = true;
                    textPaint.setColor(ALERT);
                    textPaint.setTextSize(15f * density);
                    // 画原厂图标（白色模板→着色为红色）
                    if (li.icon != null && !li.icon.isRecycled()) {
                        paint.setColorFilter(redIconFilter);
                        canvas.drawBitmap(li.icon, w * 0.12f, ly - iconSize, paint);
                        paint.setColorFilter(null);
                        canvas.drawText(li.name,
                                w * 0.12f + iconSize + iconGap, ly, textPaint);
                    } else {
                        canvas.drawText("! " + li.name, w * 0.12f, ly, textPaint);
                    }
                    ly += Math.max(iconSize, 22f * density);
                }
            }
            // 再画黄色（普通）
            if (hasRed) ly += 6f * density;
            int yellowColor = Color.rgb(255, 193, 7);
            for (LampInfo li : lampList) {
                if (!li.isRed) {
                    textPaint.setColor(yellowColor);
                    textPaint.setTextSize(14f * density);
                    // 画原厂图标（白色模板→着色为黄色）
                    if (li.icon != null && !li.icon.isRecycled()) {
                        paint.setColorFilter(yellowIconFilter);
                        canvas.drawBitmap(li.icon, w * 0.12f, ly - iconSize, paint);
                        paint.setColorFilter(null);
                        canvas.drawText(li.name,
                                w * 0.12f + iconSize + iconGap, ly, textPaint);
                    } else {
                        canvas.drawText("! " + li.name, w * 0.12f, ly, textPaint);
                    }
                    ly += Math.max(iconSize, 20f * density);
                }
            }
        }
        // 告警真值列表（安全带/刹车/胎压/FCW 等——仅当没有故障灯时显示，避免重复）
        if (!alarmTexts.isEmpty() && lampList.isEmpty()) {
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setTypeface(Typeface.DEFAULT);
            textPaint.setTextSize(14f * density);
            float ly = top + bodyH + 30f * density;
            for (String a : alarmTexts) {
                canvas.drawText("⚠ " + a, w * 0.18f, ly, textPaint);
                ly += 20f * density;
            }
        }
    }

    private String firstOpenMessage() {
        if (doorFL) return "左前门未关";
        if (doorFR) return "右前门未关";
        if (doorRL) return "左后门未关";
        if (doorRR) return "右后门未关";
        if (hoodOpen) return "引擎盖未关";
        if (trunkOpen) return "尾箱未关";
        return null;
    }
}
