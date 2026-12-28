package com.carup.car.ultra.merchant;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import com.carup.car.ultra.AmbientRhythmController;
import com.shilapi.xcertplay.hud.HudLane;
import com.shilapi.xcertplay.hud.HudLaneGuidance;
import com.shilapi.xcertplay.hud.HudTrafficLight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** 参照实现 r64 的 Phase A 导航卡主体；媒体与氛围渲染留给 Phase B。 */
public final class MerchantNavOverlayView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final MerchantTextPainter text = new MerchantTextPainter();
    private final MerchantNavIcons icons;
    /** 参照实现 r64.p0 = l8()：INSTRUMENT(12..1908)/MAIN(12..3828) r18 路径 + PathMeasure + Paint(1) STROKE ROUND。 */
    private final MerchantAmbientFrameSource.EdgePaths edgePaths = new MerchantAmbientFrameSource.EdgePaths();
    /** 参照实现 r64.a() 中 getSegment 用的临时 Path（v4 = l8.c）。 */
    private final Path ambientSegment = edgePaths.c;
    /** 参照实现 r64.C0（demo）：true 时 a() 用 cos 合成演示帧。 */
    private boolean demo;
    private MerchantNavRoute route;
    private MerchantNavSettings settings = MerchantNavSettings.defaults();
    private Bitmap navigationBackdrop;
    private boolean mapVideoActive;
    private int mapGeneration;
    private long routeChangedAt;

    public MerchantNavOverlayView(Context context) {
        super(context);
        icons = new MerchantNavIcons(context);
        setWillNotDraw(false);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        // 参照实现 r64 构造函数不设 GONE；恒 VISIBLE，由 onDraw 的 enabled||demo 门控
    }

    public void setRoute(MerchantNavRoute value) {
        MerchantNavRoute normalized = value != null && value.active ? value : null;
        if (java.util.Objects.equals(route, normalized)) return;
        if (route == null || normalized == null || route.maneuverClass != normalized.maneuverClass
                || !java.util.Objects.equals(route.nextRoadName, normalized.nextRoadName)) {
            routeChangedAt = SystemClock.elapsedRealtime();
        }
        if ((route == null) != (normalized == null)) {
            mapGeneration++;
            navigationBackdrop = null;
        }
        route = normalized;
        if (normalized == null) navigationBackdrop = null;
        // 参照实现 r64.setRoute 不改 visibility（r64 恒 VISIBLE，由 onDraw 的 enabled||demo 门控）
        invalidate();
    }

    public MerchantNavRoute getRoute() { return route; }
    public MerchantNavSettings getSettings() { return settings; }
    public int getMapGeneration() { return mapGeneration; }
    public boolean isParkedMediaActive() { return false; }
    public boolean isMapVideoActive() { return mapVideoActive; }
    public boolean hasLaneOrLight(long nowMillis) {
        return route != null && ((route.lanes != null && !route.lanes.lanes.isEmpty())
                || (route.trafficLight != null && route.trafficLight.isFresh(nowMillis)));
    }

    public void setSettings(MerchantNavSettings value) {
        MerchantNavSettings next = value == null ? MerchantNavSettings.defaults() : value;
        if (settings.equals(next)) return;
        settings = next;
        // 参照实现 r64.setSettings 不改 visibility
        requestLayout();
        invalidate();
    }

    public void setMapVideoActive(boolean active) {
        if (mapVideoActive == active) return;
        mapVideoActive = active;
        mapGeneration++;
        setNavigationBackdrop(null);
        invalidate();
    }

    public void setNavigationBackdrop(Bitmap bitmap) {
        if (navigationBackdrop == bitmap) return;
        navigationBackdrop = bitmap;
        postInvalidateOnAnimation();
    }

    public void setDemo(boolean value) {
        demo = value;
        invalidate();
    }

    /**
     * 参照实现 r64.b(now)（r64.java:114-156 / r64，字节码 710-766）：氛围绘制总闸。
     *  v0(getAmbientMusicActive，由 AmbientRhythmController.ambientMusicActive() 提供)
     *  && settings.v(ambientEdge) && settings.j(linkedLyrics) && (demo || s44.d.b.a(l44.a(epoch), now) != null)
     *  v2 的 s44 = {@link AmbientRhythmController}，l44.a(epoch) = analysisEpoch。
     */
    public boolean ambientGate(long nowMillis) {
        AmbientRhythmController s44 = AmbientRhythmController.get();
        // 参照实现 r64.b:118-125：v0 && c0.v(ambientEdge) && c0.j(linkedLyrics) && (C0 || p44.b.a(epoch, now) != null)
        boolean v0 = s44.ambientMusicActive();
        return MerchantAmbientFrameSource.ambientGate(v0, settings.ambientEdge, settings.linkedLyrics,
                demo, s44.getFrames().b, s44.getAnalysisEpoch(), nowMillis);
    }

    /**
     * 参照实现 r64.a(Canvas, long, w54)：r64（字节码 301-708）逐段还原。
     *  1) b(now) 为 false → return false
     *  2) demo → cos 合成帧；否则 s44.c.b() → p44.b.a(l44.a(epoch), now) 取 m44，null → return false
     *  3) linkedAmbientActive && w54==MAIN → translate(-1920,0)，用 l8.b/e（双屏路径）；否则 l8.a/d
     *  4) 基线：color=frame.color、stroke 3、alpha=(int)(clamp(strength)*36+44)
     *  5) 六段流光：progress=(clamp(now-at,0,800)*travelPerMs+travel)%1，head=len*progress，span=len*0.09，
     *     end_i=head-i*span/6，start_i=end_i-span/6-3；stroke i==0?5:4；alpha=(int)((clamp*0.52+0.48)*(190-i*27))
     *  6) restoreToCount；return true
     */
    public boolean drawAmbient(Canvas canvas, long nowMillis) {
        return drawAmbient(canvas, nowMillis, false);
    }

    /** @param mainSide 参照实现 w54==Y(MAIN)：true 时镜像到右侧副屏路径。Phase A 单仪表屏恒 false。 */
    public boolean drawAmbient(Canvas canvas, long nowMillis, boolean mainSide) {
        if (!ambientGate(nowMillis)) return false;
        MerchantAmbientFrame frame;
        if (demo) {
            // 参照实现 r64.a demo 分支（字节码 :cond_12..:goto_74）：
            //  strength v5 = (1 - cos((now%1000)*2π/1000)) / 2；travel v13 = (now%4000)/4000；
            //  new m44(color=0xFF35C4D5, level=5, strength, cycleMs=1000, elapsed=now, at=now, beatStep=null,
            //          travel, travelPerMs=2.5E-4, nativeColorIn=0, mask=0x1FC80)
            //  mask 1024 → 仅 k(nativeColor) 经 me1 最近色匹配；a(color) 保持 0xFF35C4D5；mask 2048 → rhythmEffectId=0；m/n/o/p=null
            double phase = ((double) (nowMillis % 1000L)) * 6.283185307179586d / 1000.0d;
            float strength = (float) ((1.0d - Math.cos(phase)) / 2.0d);
            float travel = ((float) (nowMillis % 4000L)) / 4000.0f;
            frame = new MerchantAmbientFrame(0xFF35C4D5, 5, strength, 1000L, nowMillis, nowMillis, 0L,
                    0L, travel, 2.5E-4f, MerchantAmbientFrameSource.nativeColorOf(0xFF35C4D5), 0L,
                    null, null, null, null);
        } else {
            AmbientRhythmController s44 = AmbientRhythmController.get();
            frame = s44.getFrames().b.fresh(s44.getAnalysisEpoch(), nowMillis);
            if (frame == null) return false;
        }
        // 参照实现 r64.a:438：getLinkedAmbientActive$common() = v0 && j && (e || w) && i（仅决定 MAIN 侧镜像分支）
        boolean linked = MerchantAmbientFrameSource.linkedAmbientActive(
                AmbientRhythmController.get().ambientMusicActive(), settings);
        Paint edgePaint = edgePaths.f;
        edgePaint.setColor(frame.color);
        edgePaint.setStrokeWidth(3.0f);
        edgePaint.setAlpha(MerchantAmbientFrameSource.baseAlpha(frame.strength));
        int save = canvas.save();
        canvas.clipRect(0f, 0f, 1920f, 720f);
        if (linked && mainSide) canvas.translate(-1920f, 0f);
        PathMeasure measure = linked ? edgePaths.e : edgePaths.d;
        Path base = linked ? edgePaths.b : edgePaths.a;
        canvas.drawPath(base, edgePaint);

        float length = measure.getLength();
        if (length <= 0f) {
            canvas.restoreToCount(save);
            return true;
        }
        float progress = MerchantAmbientFrameSource.progress(frame, nowMillis);
        float head = length * progress;
        float span = length * 0.09f;
        float segLen = span / 6.0f;
        for (int i = 0; i < 6; i++) {
            float end = head - ((float) i) * segLen;
            float start = end - segLen - 3.0f;
            ambientSegment.rewind();
            // 参照实现：rem 两次归一到 [0, length)
            float s0 = MerchantAmbientFrameSource.normalize(start, length);
            float e0 = MerchantAmbientFrameSource.normalize(end, length);
            if (s0 <= e0) {
                measure.getSegment(s0, e0, ambientSegment, true);
            } else {
                measure.getSegment(s0, length, ambientSegment, true);
                measure.getSegment(0f, e0, ambientSegment, true);
            }
            edgePaint.setStrokeWidth(i == 0 ? 5.0f : 4.0f);
            edgePaint.setAlpha(MerchantAmbientFrameSource.segmentAlpha(frame.strength, i));
            canvas.drawPath(ambientSegment, edgePaint);
        }
        canvas.restoreToCount(save);
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        // 参照实现 r64.onDraw（r64.java:572-573）：c0.a(enabled) || C0(demo) 才绘制
        if (!settings.enabled && !demo) return;
        long now = SystemClock.elapsedRealtime();
        // 参照实现：N0 = 50 默认；路线块内文字溢出 → 33；无 route/氛围 → 250
        boolean hasRoute = settings.navigation && route != null && route.active;
        MerchantNavRoute current = hasRoute ? route : null;
        boolean hasLane = current != null && current.lanes != null && !current.lanes.lanes.isEmpty();
        boolean hasLight = current != null && current.trafficLight != null && current.trafficLight.isFresh(now);
        boolean zC = hasLane || hasLight;
        boolean textOverflow = false;
        boolean ambientActive = false;
        float scale = Math.min(getWidth() / 1920f, getHeight() / 720f);
        if (scale > 0f) {
            int save = canvas.save();
            canvas.translate((getWidth() - 1920f * scale) * 0.5f, (getHeight() - 720f * scale) * 0.5f);
            canvas.scale(scale, scale);
            if (current != null) {
                MerchantNavGeometry geometry = new MerchantNavGeometry(settings, zC);
                RectF card = geometry.cardRect;
                // 参照实现 r64.java:784-788：clipRect(rectF2) → translate(left, top) → scale(fC, fC)
                float fC = settings.clampedScale();
                int cardSave = canvas.save();
                canvas.clipRect(card);
                canvas.translate(card.left, card.top);
                canvas.scale(fC, fC);
                float fWidth = card.width() / fC;
                float fHeight = card.height() / fC;
                Bitmap bitmap = mapVideoActive && navigationBackdrop != null
                        && !navigationBackdrop.isRecycled() ? navigationBackdrop : null;
                RectF cardLocal = new RectF(0f, 0f, fWidth, fHeight);
                if (zC) {
                    textOverflow = drawMainCard(canvas, current, cardLocal, bitmap, hasLane, hasLight,
                            hasLight ? current.trafficLight : null, hasLane ? current.lanes : null, now);
                } else {
                    textOverflow = drawCompactCard(canvas, current, cardLocal, bitmap, fC, now);
                }
                canvas.restoreToCount(cardSave);
            }
            // 参照实现 r64.java:1217：a(canvas, j, w54) 在卡片 clip 之外
            ambientActive = drawAmbient(canvas, now);
            canvas.restoreToCount(save);
        }
        // 参照实现 r64.java:1219-1237：z6/z5（沉浸/folia，Phase B 恒 false）→ 路线块内：溢出→33，否则 250；氛围活跃→50
        long nextDelay = MerchantNavCardLayout.nextRefreshDelay(ambientActive, current != null, textOverflow);
        if (isAttachedToWindow() && isShown() && getWindowVisibility() == 0) {
            postInvalidateDelayed(nextDelay);
        }
    }

    /**
     * 参照实现 r64.java:784-1110 主卡（zC=true）：圆角 20、alpha 190、渐变 0xED26384E→0xE6111927、边框 0x48FFFFFF stroke 1。
     * 所有坐标为卡片局部坐标（已 scale(fC)）。返回参照实现 wo.Y（本帧是否有非 fit 文本溢出）。
     */
    private boolean drawMainCard(Canvas canvas, MerchantNavRoute route, RectF card, Bitmap bitmap,
                                 boolean hasLane, boolean hasLight, HudTrafficLight light,
                                 HudLaneGuidance lanes, long now) {
        RectF rect = new RectF(0f, 0f, card.width(), card.height());
        int clipSave = canvas.save();
        Path clipPath = new Path();
        clipPath.addRoundRect(rect, 20f, 20f, Path.Direction.CW);
        canvas.clipPath(clipPath);
        if (bitmap != null) {
            paint.setAlpha(190);
            canvas.drawBitmap(bitmap, null, rect, paint);
            paint.setAlpha(255);
        }
        paint.setShader(new LinearGradient(0f, 0f, 0f, card.height(),
                new int[]{0xED26384E, 0xE6111927}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, paint);
        paint.setShader(null);
        canvas.restoreToCount(clipSave);
        paint.setColor(0x48FFFFFF);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.0f);
        canvas.drawRoundRect(rect, 20f, 20f, paint);
        paint.setStyle(Paint.Style.FILL);

        // 参照实现 r64.java:813-817：translate(0,20); scale(1.3); wo.s(canvas, ze1)
        int iconSave = canvas.save();
        canvas.translate(0f, 20f);
        canvas.scale(1.3f, 1.3f);
        icons.drawManeuver(canvas, route);
        canvas.restoreToCount(iconSave);

        String distance = MerchantNavIcons.formatDistance(route.distanceMeters);
        String road = route.displayRoadName();
        Integer remainingMeters = route.routeRemainingMeters;
        Long remainingSeconds = route.routeRemainingSeconds;
        long routeTime = now - routeChangedAt;
        float f11 = 0.25f * card.width();
        float f12 = (card.width() - 22.0f) - f11;
        // 参照实现 r64.java:829-835：fW = wo.w(距离…); if (fW < 150) fW = 150
        float fW = text.drawMerchantLine(canvas, distance, 94f, 16f,
                MerchantAmbientFrameSource.clamp(f12 - 112f, 80f, 230f), 48f, Color.WHITE,
                0L, true, true, Paint.Align.LEFT);
        HudLaneGuidance ye1 = (lanes == null || lanes.lanes.isEmpty()) ? null : lanes;
        HudTrafficLight ef1 = (light == null || !light.isFresh(now)) ? null : light;
        fW = MerchantNavCardLayout.clampDistanceWidth(fW);
        float[] layout = MerchantNavCardLayout.mainCard(card.width(), fW);
        float f13 = layout[2];
        float f14 = layout[3];
        boolean z11 = layout[4] == 1f;
        boolean z12 = MerchantNavCardLayout.tightLight(ef1 != null, f12);
        if (ye1 != null) {
            drawLanes(canvas, ye1.lanes, card.width(), f13, f14, z11, z12);
        }
        // 参照实现 r64.java:1004-1009：str9!=null ? str9 : (str8==null ? (str7==null?"":str7) : str8)
        text.drawMerchantLine(canvas, road, 94f, 82f, MerchantNavCardLayout.mainRoadWidth(f12, ef1 != null, z12),
                32f, Color.WHITE, routeTime, false, false, Paint.Align.LEFT);
        if (remainingMeters != null) {
            text.drawMerchantLine(canvas, "剩余 " + MerchantNavIcons.formatDistance(remainingMeters),
                    f12, 22f, f11, 30f, Color.WHITE, routeTime, false, false, Paint.Align.LEFT);
        }
        if (remainingSeconds != null) {
            text.drawMerchantLine(canvas, MerchantNavIcons.formatTime(remainingSeconds),
                    f12, 80f, f11, 28f, 0xFFE4EAF1, routeTime, false, false, Paint.Align.LEFT);
        }
        if (ef1 != null) {
            drawTrafficLight(canvas, ef1, card.width(), f12, z12, now);
            // 参照实现 r64.java:1072-1086：车道描述（非 z11/z12，非空）
            String desc = ye1 == null ? null : ye1.description;
            if (MerchantNavCardLayout.showLaneDescription(desc, z11, z12)) {
                text.drawMerchantLine(canvas, desc, 94f, 124f, card.width() - 116f, 18f,
                        0xFFBDCDE0, routeTime, false, false, Paint.Align.LEFT);
            }
        }
        return text.consumeOverflow();
    }

    /**
     * 参照实现 r64.java:1110-1213 紧凑卡（zC=false）：圆角 22、alpha 170、渐变 0x8825272B→0xAC090B0F、
     * 边框 0x30FFFFFF stroke 1.2 内缩 0.6；fC>1 与 fC<=1 两套布局。坐标为卡片局部坐标。
     */
    private boolean drawCompactCard(Canvas canvas, MerchantNavRoute route, RectF card, Bitmap bitmap,
                                    float fC, long now) {
        RectF rect = new RectF(0f, 0f, card.width(), card.height());
        int clipSave = canvas.save();
        Path clipPath = new Path();
        clipPath.addRoundRect(rect, 22f, 22f, Path.Direction.CW);
        canvas.clipPath(clipPath);
        if (bitmap != null) {
            paint.setAlpha(170);
            canvas.drawBitmap(bitmap, null, rect, paint);
            paint.setAlpha(255);
        }
        paint.setShader(new LinearGradient(0f, 0f, 0f, card.height(),
                new int[]{0x8825272B, 0xAC090B0F}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, paint);
        paint.setShader(null);
        canvas.restoreToCount(clipSave);
        paint.setColor(0x30FFFFFF);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.2f);
        canvas.drawRoundRect(new RectF(0.6f, 0.6f, card.width() - 0.6f, card.height() - 0.6f),
                22f, 22f, paint);
        paint.setStyle(Paint.Style.FILL);

        String distance = MerchantNavIcons.formatDistance(route.distanceMeters);
        String road = route.displayRoadName();
        Integer remainingMeters = route.routeRemainingMeters;
        Long remainingSeconds = route.routeRemainingSeconds;
        long routeTime = now - routeChangedAt;
        float fWidth = card.width();
        if (fC > 1.0f) {
            // 参照实现 r64.java:1144-1173
            int iconSave = canvas.save();
            canvas.translate(0f, -10f);
            icons.drawManeuver(canvas, route);
            float fW2 = text.drawMerchantLine(canvas, distance, 76f, 20f, 126f, 36f, Color.WHITE,
                    0L, true, true, Paint.Align.LEFT);
            canvas.restoreToCount(iconSave);
            if (fW2 < 82f) fW2 = 82f;
            float f34 = MerchantNavCardLayout.compactRoadX(fW2);
            float f35 = fWidth - 18f;
            text.drawMerchantLine(canvas, road, f34, 24f, f35 - f34, 28f, 0xFFF0F2F5,
                    routeTime, false, false, Paint.Align.LEFT);
            paint.setColor(0x20FFFFFF);
            canvas.drawRect(18f, 56f, f35, 57f, paint);
            java.util.List<String> parts = new java.util.ArrayList<>();
            if (remainingMeters != null) parts.add("剩余 " + MerchantNavIcons.formatDistance(remainingMeters));
            if (remainingSeconds != null) parts.add(MerchantNavIcons.formatTime(remainingSeconds));
            text.drawMerchantLine(canvas, MerchantNavCardLayout.joinRemaining(parts), 18f, 64f,
                    fWidth - 36f, 21f, 0xFFE4E7EC, routeTime, false, false, Paint.Align.LEFT);
        } else {
            // 参照实现 r64.java:1176-1208
            icons.drawManeuver(canvas, route);
            text.drawMerchantLine(canvas, distance, 76f, 19f, 136f, 36f, Color.WHITE,
                    routeTime, true, true, Paint.Align.LEFT);
            paint.setColor(0x30FFFFFF);
            canvas.drawRect(230f, 20f, 231f, 56f, paint);
            boolean z13 = remainingMeters != null || remainingSeconds != null;
            float[] right = MerchantNavCardLayout.compactRightColumn(fWidth, z13);
            float fMin6 = right[0];
            float f37 = right[2];
            float f38 = right[3];
            text.drawMerchantLine(canvas, road, 250f, 24f, f38, 28f, 0xFFF0F2F5,
                    routeTime, false, false, Paint.Align.LEFT);
            if (remainingMeters != null) {
                text.drawMerchantLine(canvas, "剩余 " + MerchantNavIcons.formatDistance(remainingMeters),
                        f37, 13f, fMin6, 21f, Color.WHITE, 0L, false, false, Paint.Align.LEFT);
            }
            if (remainingSeconds != null) {
                text.drawMerchantLine(canvas, MerchantNavIcons.formatTime(remainingSeconds),
                        f37, 43f, fMin6, 20f, 0xFFBDC1C8, 0L, false, false, Paint.Align.LEFT);
            }
        }
        return text.consumeOverflow();
    }

    /**
     * 参照实现 r64.java:847-1002 车道引导（卡片局部坐标）：
     *  rectF8 = z11 ? (22,114,fWidth-(z12?140:22),148) : (f13,15,f14,65)；width<40 不画；
     *  listP0 = 前 8 条；fMin4=min(50,w/size)；centerX=center-((n-1)*fMin4/2)；clipRect；
     *  fMin5=min(1,min(fMin4/50,h/50))；stroke 3.6；空 lane 0xFF8796A6 横线 ±5；
     *  每条：H0(angles, g32.S(highlighted)) → 过滤 [-180,180] → W0 去重 → O0 按高亮排序（未高亮在前）；
     *  translate(x, fMin5*20+centerY); scale(fMin5)；路径 分支 ±16/quad/cubic；PathMeasure 箭头 8/6。
     */
    private void drawLanes(Canvas canvas, List<HudLane> lanes, float fWidth, float f13, float f14,
                           boolean z11, boolean z12) {
        float[] laneRect = MerchantNavCardLayout.laneArea(fWidth, f13, f14, z11, z12);
        RectF area = new RectF(laneRect[0], laneRect[1], laneRect[2], laneRect[3]);
        if (area.width() < 40f) return;
        List<HudLane> list = lanes.size() > 8 ? new ArrayList<>(lanes.subList(0, 8)) : lanes;
        float fMin4 = MerchantNavCardLayout.laneCell(area.width(), list.size());
        float centerX = area.centerX() - (((list.size() - 1) * fMin4) / 2f);
        int areaSave = canvas.save();
        canvas.clipRect(area);
        float fMin5 = MerchantNavCardLayout.laneScale(fMin4, area.height());
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setStrokeWidth(3.6f);
        for (int i = 0; i < list.size(); i++) {
            HudLane lane = list.get(i);
            float x = (i * fMin4) + centerX;
            // 参照实现 qa0.H0(angles, g32.S(highlighted))：highlighted==null → mz0.X 空集
            ArrayList<Integer> merged = new ArrayList<>(lane.angles);
            if (lane.highlightedAngle != null) merged.add(lane.highlightedAngle);
            ArrayList<Integer> filtered = new ArrayList<>();
            for (Integer a : merged) {
                if (a != null && a >= -180 && a < 181) filtered.add(a);
            }
            LinkedHashSet<Integer> dedup = new LinkedHashSet<>(filtered);
            List<Integer> angles = new ArrayList<>(dedup);
            angles.sort((a, b) -> Boolean.compare(lane.isHighlighted(a), lane.isHighlighted(b)));
            if (angles.isEmpty()) {
                stroke.setColor(0xFF8796A6);
                canvas.drawLine(x - 5f, area.centerY(), x + 5f, area.centerY(), stroke);
                continue;
            }
            for (int angle : angles) {
                stroke.setColor(lane.isHighlighted(angle) ? 0xFF8FD9FF : 0xFF8796A6);
                int iG = MerchantAmbientFrameSource.clamp(angle, -180, 180);
                int iAbs = Math.abs(iG) / 45;
                float f16 = iG < 0 ? -1f : 1f;
                Path path = new Path();
                path.moveTo(0f, 0f);
                path.lineTo(0f, -18f);
                if (Math.abs(iG) < 23) {
                    path.lineTo(0f, -39f);
                } else if (iAbs < 2) {
                    path.lineTo(f16 * 16f, -36f);
                } else if (iAbs < 3) {
                    path.quadTo(0f, -29f, 12f * f16, -29f);
                    path.lineTo(f16 * 20f, -29f);
                } else {
                    float f19 = f16 * 19f;
                    path.cubicTo(0f, -45f, f19, -45f, f19, -20f);
                }
                int save = canvas.save();
                canvas.translate(x, (fMin5 * 20f) + area.centerY());
                canvas.scale(fMin5, fMin5);
                canvas.drawPath(path, stroke);
                float[] pos = new float[2];
                float[] tan = new float[2];
                PathMeasure measure = new PathMeasure(path, false);
                measure.getPosTan(measure.getLength(), pos, tan);
                float hypot = (float) Math.hypot(tan[0], tan[1]);
                if (hypot < 0.001f) hypot = 0.001f;
                float tx = tan[0] / hypot;
                float ty = tan[1] / hypot;
                float f24 = tx * 8f;
                float f25 = ty * 6f;
                float f26 = ty * 8f;
                float f27 = 6f * tx;
                canvas.drawLine(pos[0], pos[1], (pos[0] - f24) - f25, (pos[1] - f26) + f27, stroke);
                canvas.drawLine(pos[0], pos[1], (pos[0] - f24) + f25, (pos[1] - f26) - f27, stroke);
                canvas.restoreToCount(save);
            }
        }
        canvas.restoreToCount(areaSave);
    }

    /**
     * 参照实现 r64.java:1029-1071 红绿灯（卡片局部坐标）：
     *  f31 = z12 ? fWidth-110 : f12-110；f32 = z12 ? 126 : 96；灯箱 (f31+1, f32±21, 27+f31) r7 色 0xFF0C121A；
     *  三灯 (f31+14, f32-14+i*14) r5.5，当前 0xFFFF5757/0xFFFFD258/0xFF56E996，非当前 0xFF354353；
     *  倒计时 (f31+36, f32-17, w65, size34, color=当前灯色, time=0L)。
     */
    private void drawTrafficLight(Canvas canvas, HudTrafficLight light, float fWidth, float f12,
                                  boolean z12, long now) {
        int active = light.color == HudTrafficLight.Color.RED ? 0xFFFF5757
                : light.color == HudTrafficLight.Color.YELLOW ? 0xFFFFD258 : 0xFF56E996;
        float[] anchor = MerchantNavCardLayout.trafficLightAnchor(fWidth, f12, z12);
        float f31 = anchor[0];
        float f32 = anchor[1];
        paint.setColor(0xFF0C121A);
        canvas.drawRoundRect(f31 + 1f, f32 - 21f, 27f + f31, f32 + 21f, 7f, 7f, paint);
        HudTrafficLight.Color[] colors = {HudTrafficLight.Color.RED, HudTrafficLight.Color.YELLOW,
                HudTrafficLight.Color.GREEN};
        for (int i = 0; i < 3; i++) {
            paint.setColor(colors[i] == light.color ? active : 0xFF354353);
            canvas.drawCircle(f31 + 14f, (f32 - 14f) + (i * 14), 5.5f, paint);
        }
        Integer seconds = light.remainingSeconds;
        int leftSeconds = MerchantNavCardLayout.trafficLightCountdown(seconds, light.observedAtMillis, now,
                light.isFresh(now));
        if (leftSeconds >= 0) {
            // 参照实现 r64.java:1070：time=0L
            text.drawMerchantLine(canvas, String.valueOf(leftSeconds), f31 + 36f, f32 - 17f,
                    65f, 34f, active, 0L, false, false, Paint.Align.LEFT);
        }
    }
}
