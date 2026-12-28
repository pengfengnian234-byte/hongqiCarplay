package com.carup.car.panel;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 红旗智联「赤旗破晓 · 光瀑迎宾」开屏动画（60fps 逐帧重制版）：
 * 1) 曜石座舱底色 + 赤红/香槟金中心光晕 + 电影暗角；
 * 2) 赤旗双飘带自中心展开（路径逐段显现，红晕 + 金色光芯）；
 * 3) 48 道星际穿梭光轨 + 透视光网；
 * 4) 红旗标志性「直瀑式格栅」7 对迎宾光柱由内向外点亮；
 * 5) 三层精密仪表环（36 刻度（12 大 / 24 细）批量绘制、赤红分段弧 + 彗星光头、钛金反向弧）；
 * 6) 「旗贯山河」赤金剑光劈落 + 宽银幕水平镜头光斑 + 冲击波；
 * 7) 28 颗彗星火花 + 16 颗上浮星尘 + 展翼贯穿灯带；
 * 8) 徽标弹性锁入 + 「红 旗 智 联」标题 / 副标题依次浮出 + 双波次斜向金属流光扫过。
 *
 * 流畅度优化：
 * - Choreographer vsync 直接驱动（避免 ValueAnimator 默认帧间隔量化造成的抖动）；
 * - 所有渐变/画笔/路径/刻度线模板/几何参数按控件尺寸缓存，onDraw 零对象分配；
 * - 刻度线与网格线使用 drawLines 批量绘制，减少每帧绘制调用次数；
 * - 动画与淡出期间主线程不做连接启动、保活服务等重活，宿主用 runAfterSplash 把它们挂到开屏结束后：
 *   压在动画里画面会定格、恢复后跳帧（平板实测首帧后定格 0.32s 与 0.25s，徽标入场段只画出 7 帧），
 *   压在淡出里淡出会停住再跳到首页（淡出同样要主线程逐帧提交）；
 * - 首页（Compose）的首次组合不挡动画首帧：开屏期间 content 整块 GONE，窗口首帧只画 overlay；
 *   首页挪到动画时间轴走完、overlay 停在末帧时再组合，等首页第一趟量排版结束才开始淡出。
 *   以前 content 只是 INVISIBLE，首帧要先等首页首次组合画完，动画才出得来。代价是末帧多停约 0.2~0.3s，
 *   连接开始时刻基本不变。平板对照（2026-12-24 各 3 轮）：onCreate 结束到首帧 1.02s → 0.73s（校验编译后 0.84s → 0.51s）。
 */
public final class HongqiSplashOverlay {

    private static final long TIMELINE_MS = 2950L;
    private static final long FADE_START_MS = 2820L;
    // 首页不是被本遮罩藏起来的时候：淡出前 250ms 恢复首页内容，让遮罩淡出时首页已就绪
    private static final float RESTORE_HOME_AT_MS = FADE_START_MS - 250f;
    // 首页恢复可见后等它第一趟量排版的兜底上限：到点还没等到也淡出，保证开屏一定会结束
    private static final long CONTENT_READY_CAP_MS = 3000L;
    private static final long FADE_OUT_MS = 380L;
    private static final long DIRECT_HOLD_MS = 420L;

    private static volatile boolean sShownOnce = false;
    private static volatile boolean sShowing = false;
    private static java.lang.ref.WeakReference<View> sActiveOverlayRef;
    private static Runnable sOnFinishedAction;
    /** 开屏结束后要执行的多个延迟初始化（onCreate 提速：把非首帧必需的工作挪到这里）。 */
    private static final java.util.ArrayList<Runnable> sOnFinishedActions = new java.util.ArrayList<>();
    private static Runnable sDirectEnterAction;
    private static final float[] SIN_LUT = new float[257];
    static {
        for (int i = 0; i < 257; i++) {
            SIN_LUT[i] = (float) Math.sin(Math.PI * i / 256f);
        }
    }

    public static boolean isShowing() {
        return sShowing;
    }

    /** 注册开屏动画结束时直接进入 CarPlay 的回调（仍在遮罩掩护下完成切换，避免闪过首页）。 */
    public static void setDirectEnterAction(Runnable action) {
        if (action == null) {
            return;
        }
        if (!sShowing) {
            action.run();
            return;
        }
        sDirectEnterAction = action;
    }

    /** 注册开屏动画结束、正式进入首页后立刻执行的回调（用于“进首页再自动连接上次设备”）。 */
    public static void runAfterSplash(Runnable action) {
        if (action == null) {
            return;
        }
        if (!sShowing) {
            action.run();
            return;
        }
        sOnFinishedActions.add(action);
    }

    /** overlay 挂在 decorView 上；若 setContentView 在 overlay 之后才执行，content 会盖在 overlay 上面，这里把 overlay 提到最前。 */
    public static void bringToFront() {
        try {
            final View overlay = sActiveOverlayRef == null ? null : sActiveOverlayRef.get();
            if (overlay != null && overlay.getParent() instanceof ViewGroup && overlay.isAttachedToWindow()) {
                ((ViewGroup) overlay.getParent()).bringChildToFront(overlay);
            }
        } catch (Throwable ignored) {}
    }

    private static void runFinishedActions(View anchor) {
        final java.util.ArrayList<Runnable> actions;
        synchronized (sOnFinishedActions) {
            actions = new java.util.ArrayList<>(sOnFinishedActions);
            sOnFinishedActions.clear();
        }
        for (Runnable a : actions) {
            postFinishedAction(anchor, a);
        }
    }

    private static void postFinishedAction(View anchor, Runnable action) {
        if (action == null) {
            return;
        }
        try {
            if (anchor != null) {
                anchor.post(action);
            } else {
                action.run();
            }
        } catch (Throwable ignored) {}
    }

    private HongqiSplashOverlay() {}

    public static void showIfNeeded(final Activity activity) {
        if (sShownOnce || activity == null || activity.isFinishing()) {
            return;
        }
        sShownOnce = true;
        sShowing = true;
        sDirectEnterAction = null;
        sOnFinishedAction = null;
        synchronized (sOnFinishedActions) { sOnFinishedActions.clear(); }
        View hiddenContentForRecovery = null;
        int hiddenContentPrevVisibility = View.VISIBLE;
        try {
            View hostView = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (!(hostView instanceof ViewGroup)) {
                hostView = activity.findViewById(android.R.id.content);
            }
            if (!(hostView instanceof ViewGroup)) {
                sShowing = false;
                return;
            }
            final ViewGroup root = (ViewGroup) hostView;
            final FrameLayout overlay = new FrameLayout(activity);
            sActiveOverlayRef = new java.lang.ref.WeakReference<View>(overlay);
            overlay.setClickable(true);
            overlay.setFocusable(true);
            // 与窗口背景渐变首帧同色，消除「窗口渐变 → overlay 纯色 → SplashBackdropView 渐变」的三层色差闪动
            overlay.setBackgroundColor(0xFF03050B);
            if (Build.VERSION.SDK_INT >= 21) {
                overlay.setElevation(1000f);
            }

            final HyperCockpitFxView fxView = new HyperCockpitFxView(activity);
            // 静态底色 + 暗角独立成硬件层缓存纹理，动态层只画光效，避免每帧重绘全屏渐变
            final SplashBackdropView backdropView = new SplashBackdropView(activity);
            overlay.addView(backdropView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay.addView(fxView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout stage = new LinearLayout(activity);
            stage.setOrientation(LinearLayout.VERTICAL);
            stage.setGravity(Gravity.CENTER_HORIZONTAL);

            final ImageView badgeView = new ImageView(activity);
            badgeView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            Bitmap badgeBmp = HongqiHomePage.peekBadgeBitmap();
            if (badgeBmp != null) {
                badgeView.setImageBitmap(badgeBmp);
            }
            int badgeSz = dp(activity, 104f);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(badgeSz, badgeSz);
            blp.bottomMargin = dp(activity, 34f);
            badgeView.setAlpha(0f);
            badgeView.setScaleX(0.56f);
            badgeView.setScaleY(0.56f);
            stage.addView(badgeView, blp);

            TextView title = new TextView(activity);
            title.setText("红 旗 智 联");
            title.setTextColor(0xFFFFFFFF);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            if (Build.VERSION.SDK_INT >= 21) {
                title.setLetterSpacing(0.30f);
            }
            title.setShadowLayer(dp(activity, 14f), 0f, 0f, 0x99E83456);
            title.setGravity(Gravity.CENTER);
            title.setAlpha(0f);
            title.setTranslationY(dp(activity, 18f));
            title.setScaleX(0.94f);
            title.setScaleY(0.94f);
            stage.addView(title);

            final TextView sub = new TextView(activity);
            Hs5FirmwareCheck.Result splashFw = Hs5FirmwareCheck.peekCached();
            sub.setText(splashFw != null && splashFw.isHs5SosCapable
                    ? "HONGQI  HS5  ·  FLAGSHIP COCKPIT"
                    : "HONGQI  ·  WIRELESS  CARPLAY");
            if (badgeBmp == null || splashFw == null) {
                final Context appCtx = activity.getApplicationContext();
                final boolean needBadge = badgeBmp == null;
                final boolean needFw = splashFw == null;
                Thread assetLoader = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final Bitmap loadedBadge = needBadge ? HongqiHomePage.getBadgeBitmap(appCtx) : null;
                        final Hs5FirmwareCheck.Result loadedFw = needFw ? Hs5FirmwareCheck.detect(appCtx) : null;
                        overlay.post(new Runnable() {
                            @Override
                            public void run() {
                                if (loadedBadge != null && !loadedBadge.isRecycled()) {
                                    badgeView.setImageBitmap(loadedBadge);
                                }
                                if (loadedFw != null && loadedFw.isHs5SosCapable) {
                                    sub.setText("HONGQI  HS5  ·  FLAGSHIP COCKPIT");
                                }
                            }
                        });
                    }
                }, "CarUp-SplashAssets");
                assetLoader.setDaemon(true);
                assetLoader.start();
            }
            sub.setTextColor(0xFFC9B58F);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            if (Build.VERSION.SDK_INT >= 18) {
                sub.setLetterSpacing(0.26f);
            }
            sub.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = dp(activity, 10f);
            sub.setAlpha(0f);
            sub.setTranslationY(dp(activity, 10f));
            stage.addView(sub, subLp);

            FrameLayout.LayoutParams stageLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            overlay.addView(stage, stageLp);

            // 顶层金属流光：真正扫过徽标与标题文字上方
            final SplashSheenView sheenView = new SplashSheenView(activity);
            overlay.addView(sheenView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            root.addView(overlay, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            final TimelineDriver driver = new TimelineDriver(activity, fxView, sheenView, badgeView, title, sub);

            // 开屏期间首页内容（Compose）整块 GONE：窗口首帧只剩 overlay，不用等首页首次组合画完才出动画。
            // 首页挪到动画时间轴走完、overlay 停在末帧时再恢复可见并组合，等它第一趟量排版结束才淡出。
            final View homeContent = activity.findViewById(android.R.id.content);
            final int prevContentVisibility = homeContent != null ? homeContent.getVisibility() : View.VISIBLE;
            final boolean homeDeferred = homeContent != null && prevContentVisibility == View.VISIBLE;
            final boolean[] contentRestored = {false};
            // 首页第一趟量排版是否走完（Compose 首次组合就在第一趟 measure 里）：没走完不淡出，免得露出窗口底色
            final boolean[] contentReady = {!homeDeferred};
            final boolean[] contentCheckPosted = {false};
            final boolean[] fadeRequested = {false};
            final Runnable[] startFadeRef = new Runnable[1];
            final Runnable onContentReady = new Runnable() {
                @Override
                public void run() {
                    if (contentReady[0]) {
                        return;
                    }
                    contentReady[0] = true;
                    if (fadeRequested[0]) {
                        fadeRequested[0] = false;
                        startFadeRef[0].run();
                    }
                }
            };
            final Runnable restoreContent = new Runnable() {
                @Override
                public void run() {
                    if (contentRestored[0]) {
                        return;
                    }
                    contentRestored[0] = true;
                    if (!homeDeferred) {
                        return;
                    }
                    try {
                        homeContent.setVisibility(View.VISIBLE);
                    } catch (Throwable ignored) {}
                    if (!contentCheckPosted[0] && overlay.isAttachedToWindow()) {
                        contentCheckPosted[0] = true;
                        postContentReadyCheck(homeContent, overlay, onContentReady);
                    }
                }
            };
            final Runnable startFade = new Runnable() {
                @Override
                public void run() {
                    if (overlay.getParent() == null) {
                        return;
                    }
                    final Runnable direct = sDirectEnterAction;
                    sDirectEnterAction = null;
                    if (direct != null && !activity.isFinishing()) {
                        try {
                            direct.run();
                        } catch (Throwable ignored) {}
                        overlay.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                finishOverlay(overlay, driver, root, restoreContent);
                            }
                        }, DIRECT_HOLD_MS);
                        return;
                    }
                    try {
                        overlay.animate()
                                .alpha(0f)
                                .scaleX(1.07f)
                                .scaleY(1.07f)
                                .setDuration(FADE_OUT_MS)
                                .setInterpolator(new DecelerateInterpolator(1.6f))
                                .withEndAction(new Runnable() {
                                    @Override
                                    public void run() {
                                        finishOverlay(overlay, driver, root, restoreContent);
                                    }
                                })
                                .start();
                    } catch (Throwable ignored) {
                        finishOverlay(overlay, driver, root, restoreContent);
                    }
                }
            };
            startFadeRef[0] = startFade;
            final Runnable fadeStartAction = new Runnable() {
                @Override
                public void run() {
                    if (overlay.getParent() == null) {
                        return;
                    }
                    if (!contentReady[0]) {
                        // 首页第一趟量排版还没走完：等 onContentReady 回调再淡出
                        fadeRequested[0] = true;
                        return;
                    }
                    startFade.run();
                }
            };
            if (homeDeferred) {
                homeContent.setVisibility(View.GONE);
                hiddenContentForRecovery = homeContent;
                hiddenContentPrevVisibility = prevContentVisibility;
            }

            // 时间轴从 overlay 真正挂到窗口后起算，避免 onCreate 到首帧之间的冷启动耗时吃掉动画时长
            driver.setCallbacks(restoreContent, fadeStartAction);
            driver.setRestoreAtTimelineEnd(homeDeferred);
            final boolean[] driverStarted = {false};
            overlay.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    if (!driverStarted[0]) {
                        driverStarted[0] = true;
                        driver.start();
                    }
                }
                @Override
                public void onViewDetachedFromWindow(View v) {
                    sShowing = false;
                    sDirectEnterAction = null;
                    sOnFinishedAction = null;
                    sOnFinishedActions.clear();
                    driver.stop();
                    restoreContent.run();
                    v.removeOnAttachStateChangeListener(this);
                }
            });
            if (overlay.isAttachedToWindow() && !driverStarted[0]) {
                driverStarted[0] = true;
                driver.start();
            }
        } catch (Throwable ignored) {
            sShowing = false;
            if (hiddenContentForRecovery != null && hiddenContentPrevVisibility == View.VISIBLE) {
                try {
                    hiddenContentForRecovery.setVisibility(View.VISIBLE);
                } catch (Throwable ignored2) {}
            }
        }
    }

    /**
     * 首页恢复可见后等它的第一趟量排版（Compose 首次组合在这一趟 measure 里），等到就回调；到兜底上限也回调，
     * 保证开屏一定会淡出。onReady 必须自己防重入（predraw 与超时可能各到一次）。
     */
    private static void postContentReadyCheck(final View homeContent, View anchor, final Runnable onReady) {
        try {
            final ViewTreeObserver vto = homeContent.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        if (vto.isAlive()) {
                            vto.removeOnPreDrawListener(this);
                        }
                        onReady.run();
                        return true;
                    }
                });
            } else {
                onReady.run();
            }
        } catch (Throwable ignored) {
            onReady.run();
        }
        try {
            anchor.postDelayed(onReady, CONTENT_READY_CAP_MS);
        } catch (Throwable ignored) {}
    }

    private static void finishOverlay(FrameLayout overlay, TimelineDriver driver, ViewGroup root,
                                      Runnable restoreContent) {
        final Runnable finished = sOnFinishedAction;
        sOnFinishedAction = null;
        sShowing = false;
        try {
            restoreContent.run();
        } catch (Throwable ignored) {}
        try {
            driver.stop();
        } catch (Throwable ignored) {}
        // 先派发延迟初始化，再 removeView：detach 监听会清空 sOnFinishedActions，顺序反了就一个都跑不到。
        runFinishedActions(root);
        postFinishedAction(root, finished);
        try {
            if (overlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) overlay.getParent()).removeView(overlay);
            }
        } catch (Throwable ignored) {}
    }

    /** 静态曜石底色 + 暗角：硬件层缓存，只绘制一次。 */
    private static final class SplashBackdropView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private LinearGradient bgShader;
        private RadialGradient vignetteShader;
        private int geoW = -1;
        private int geoH = -1;

        SplashBackdropView(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            setLayerType(LAYER_TYPE_HARDWARE, null);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (geoW != w || geoH != h) {
                geoW = w;
                geoH = h;
                bgShader = new LinearGradient(
                        0f, 0f, 0f, h,
                        new int[]{0xFF03050B, 0xFF0C1120, 0xFF07070F},
                        new float[]{0f, 0.48f, 1f},
                        Shader.TileMode.CLAMP);
                float cx = w * 0.5f;
                float cy = h * 0.42f;
                float maxR = (float) Math.hypot(w * 0.55f, h * 0.55f);
                vignetteShader = new RadialGradient(
                        cx, cy, maxR,
                        new int[]{0x00000000, 0x00000000, 0x9A000000},
                        new float[]{0f, 0.58f, 1f},
                        Shader.TileMode.CLAMP);
            }
            paint.setAlpha(255);
            paint.setShader(bgShader);
            canvas.drawRect(0f, 0f, w, h, paint);
            paint.setShader(vignetteShader);
            canvas.drawRect(0f, 0f, w, h, paint);
            paint.setShader(null);
        }
    }

    /** vsync 逐帧驱动 + 舞台视图入场。 */
    private static final class TimelineDriver implements Choreographer.FrameCallback {
        private final HyperCockpitFxView fxView;
        private final SplashSheenView sheenView;
        private final ImageView badgeView;
        private final TextView titleView;
        private final TextView subView;
        private final float density;
        private final Choreographer choreographer;
        private boolean running = false;
        private long startNanos = 0L;
        private boolean stageSettled = false;
        private boolean restoreFired = false;
        private boolean fadeFired = false;
        private boolean restoreAtTimelineEnd = false;
        private Runnable onRestore;
        private Runnable onFadeStart;

        TimelineDriver(Context ctx, HyperCockpitFxView fxView, SplashSheenView sheenView,
                       ImageView badgeView, TextView titleView, TextView subView) {
            this.fxView = fxView;
            this.sheenView = sheenView;
            this.badgeView = badgeView;
            this.titleView = titleView;
            this.subView = subView;
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.choreographer = Choreographer.getInstance();
        }

        void setCallbacks(Runnable onRestore, Runnable onFadeStart) {
            this.onRestore = onRestore;
            this.onFadeStart = onFadeStart;
        }

        /** 首页的首次组合挪到了时间轴之后：末帧画完再恢复首页可见，不在淡出前 250ms 恢复（那一恢复首页就要占主线程）。 */
        void setRestoreAtTimelineEnd(boolean value) {
            restoreAtTimelineEnd = value;
        }

        void start() {
            if (running) {
                return;
            }
            running = true;
            startNanos = 0L;
            stageSettled = false;
            restoreFired = false;
            fadeFired = false;
            try {
                choreographer.postFrameCallback(this);
            } catch (Throwable ignored) {
                running = false;
            }
        }

        void stop() {
            if (!running) {
                return;
            }
            running = false;
            try {
                choreographer.removeFrameCallback(this);
            } catch (Throwable ignored) {}
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) {
                return;
            }
            if (startNanos == 0L) {
                startNanos = frameTimeNanos;
            }
            float elapsedMs = (frameTimeNanos - startNanos) / 1_000_000f;
            if (!restoreFired && !restoreAtTimelineEnd && elapsedMs >= RESTORE_HOME_AT_MS) {
                restoreFired = true;
                if (onRestore != null) {
                    try {
                        onRestore.run();
                    } catch (Throwable ignored) {}
                }
            }
            if (!fadeFired && elapsedMs >= FADE_START_MS) {
                fadeFired = true;
                if (onFadeStart != null) {
                    try {
                        onFadeStart.run();
                    } catch (Throwable ignored) {}
                }
            }
            float p = elapsedMs / TIMELINE_MS;
            if (p > 1f) {
                p = 1f;
            }
            fxView.setProgress(p);
            sheenView.setProgress(p);
            if (!stageSettled) {
                updateStage(p);
            }
            if (p < 1f) {
                choreographer.postFrameCallback(this);
            } else {
                running = false;
                // 末帧已提交给这一帧：这时才恢复首页可见，首页首次组合占主线程期间屏幕停在动画末帧
                if (restoreAtTimelineEnd && !restoreFired) {
                    restoreFired = true;
                    if (onRestore != null) {
                        try {
                            onRestore.run();
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }

        private void updateStage(float p) {
            if (p >= 0.54f) {
                stageSettled = true;
                badgeView.setAlpha(1f);
                badgeView.setScaleX(1f);
                badgeView.setScaleY(1f);
                titleView.setAlpha(1f);
                titleView.setTranslationY(0f);
                titleView.setScaleX(1f);
                titleView.setScaleY(1f);
                subView.setAlpha(1f);
                subView.setTranslationY(0f);
                return;
            }
            // 徽标弹性锁入
            float bt = clamp((p - 0.11f) / 0.22f);
            badgeView.setAlpha(clamp(bt * 2.4f));
            float bs = 0.56f + 0.44f * overshoot(bt, 1.45f);
            badgeView.setScaleX(bs);
            badgeView.setScaleY(bs);
            // 标题浮出
            float tt = easeOut(clamp((p - 0.22f) / 0.20f));
            titleView.setAlpha(clamp(tt * 1.15f));
            titleView.setTranslationY((1f - tt) * 18f * density);
            float ts = 0.94f + 0.06f * tt;
            titleView.setScaleX(ts);
            titleView.setScaleY(ts);
            // 副标题浮出
            float st = easeOut(clamp((p - 0.31f) / 0.18f));
            subView.setAlpha(st);
            subView.setTranslationY((1f - st) * 10f * density);
        }
    }

    /** 顶层金属斜向流光，扫过徽标与标题。 */
    private static final class SplashSheenView extends View {
        private static final float SWEEP1_START = 0.47f;
        private static final float SWEEP1_DUR = 0.22f;
        private static final float SWEEP2_START = 0.76f;
        private static final float SWEEP2_DUR = 0.17f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private float progress = 0f;
        private boolean wasActive = false;
        private int geoW = -1;
        private int geoH = -1;
        private float cx;
        private float cy;
        private float minDim;
        private float bandW;
        private LinearGradient bandShader;

        SplashSheenView(Context ctx) {
            super(ctx);
            this.density = ctx.getResources().getDisplayMetrics().density;
            setWillNotDraw(false);
        }

        void setProgress(float p) {
            boolean active = (p >= SWEEP1_START && p < SWEEP1_START + SWEEP1_DUR)
                    || (p >= SWEEP2_START && p < SWEEP2_START + SWEEP2_DUR);
            if (active || wasActive) {
                wasActive = active;
                this.progress = p;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (progress <= 0f) {
                return;
            }
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (geoW != w || geoH != h) {
                geoW = w;
                geoH = h;
                cx = w * 0.5f;
                cy = h * 0.42f;
                minDim = Math.min(w, h);
                bandW = Math.max(26f * density, minDim * 0.11f);
                bandShader = new LinearGradient(
                        -bandW, 0f, bandW, 0f,
                        new int[]{0x00FFFFFF, 0x99FFF0D8, 0x55FFD27A, 0x00FFFFFF},
                        new float[]{0f, 0.42f, 0.60f, 1f},
                        Shader.TileMode.CLAMP);
                paint.setShader(bandShader);
            }
            drawSweep(canvas, progress, SWEEP1_START, SWEEP1_DUR);
            drawSweep(canvas, progress, SWEEP2_START, SWEEP2_DUR);
        }

        private void drawSweep(Canvas canvas, float p, float start, float dur) {
            float t = (p - start) / dur;
            if (t <= 0f || t >= 1f) {
                return;
            }
            float eased = easeOut(t);
            float sx = cx - minDim * 0.55f + minDim * 1.10f * eased;
            float alpha = (float) Math.sin(t * Math.PI);
            if (alpha <= 0.01f) {
                return;
            }
            paint.setAlpha((int) (alpha * 200f));
            canvas.save();
            canvas.translate(sx, cy);
            canvas.rotate(-20f);
            float halfH = minDim * 0.27f;
            canvas.drawRect(-bandW, -halfH, bandW, halfH, paint);
            canvas.restore();
            paint.setAlpha(255);
        }
    }

    /** 60fps 赤旗破晓光效舞台。 */
    private static final class HyperCockpitFxView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);          // 填充（底色/光晕/格栅/光斑/星尘）
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);      // 线条/光轨/网格/飘带/火花
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);      // 仪表环/冲击波
        private final Paint spritePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF spriteDst = new RectF();
        private final Bitmap redAuraSprite;
        private final Bitmap goldAuraSprite;
        private final RectF arcRect = new RectF();
        private final Path ribbonPath = new Path();
        private final Path ribbonSegment = new Path();
        private final float density;
        private float progress = 0f;

        private int geoW = -1;
        private int geoH = -1;
        private float cx;
        private float cy;
        private float minDim;
        private float maxR;

        private LinearGradient grilleShader;
        private LinearGradient horizonShader;
        private LinearGradient flareShader;
        private LinearGradient bladeShader;
        private LinearGradient bladeCoreShader;
        private LinearGradient wingShader;
        private LinearGradient ribbonShader;

        private PathMeasure ribbonMeasure;
        private float ribbonLength;
        private float[] majorTicks = new float[0];
        private float[] minorTicks = new float[0];
        private float[] gridVertLines = new float[0];
        private final float[] gridHorizBuf = new float[6 * 4];

        private static final int WARP_COUNT = 48;
        private static final float[] WARP_COS = new float[WARP_COUNT];
        private static final float[] WARP_SIN = new float[WARP_COUNT];
        private static final float[] WARP_PHASE = new float[WARP_COUNT];
        private static final float[] WARP_SPEED = new float[WARP_COUNT];
        private static final int[] WARP_TYPE = new int[WARP_COUNT];

        private static final int SPARK_COUNT = 36;
        private static final float[] SPARK_COS = new float[SPARK_COUNT];
        private static final float[] SPARK_SIN = new float[SPARK_COUNT];
        private static final float[] SPARK_DIST = new float[SPARK_COUNT];
        private static final float[] SPARK_WIDTH = new float[SPARK_COUNT];
        private static final int[] SPARK_TYPE = new int[SPARK_COUNT];

        private static final int EMBER_COUNT = 16;
        private static final float[] EMBER_X = new float[EMBER_COUNT];
        private static final float[] EMBER_Y = new float[EMBER_COUNT];
        private static final float[] EMBER_SPEED = new float[EMBER_COUNT];
        private static final float[] EMBER_SIZE = new float[EMBER_COUNT];
        private static final float[] EMBER_PHASE = new float[EMBER_COUNT];

        static {
            for (int i = 0; i < WARP_COUNT; i++) {
                double angle = (Math.PI * 2.0 * i) / WARP_COUNT + (i % 5) * 0.03;
                WARP_COS[i] = (float) Math.cos(angle);
                WARP_SIN[i] = (float) Math.sin(angle);
                WARP_PHASE[i] = (i * 0.137f) % 1f;
                WARP_SPEED[i] = 0.85f + (i % 4) * 0.30f;
                WARP_TYPE[i] = i % 3;
            }
            for (int i = 0; i < SPARK_COUNT; i++) {
                double angle = (Math.PI * 2.0 * i) / SPARK_COUNT + ((i % 3) - 1) * 0.06;
                SPARK_COS[i] = (float) Math.cos(angle);
                SPARK_SIN[i] = (float) Math.sin(angle);
                SPARK_DIST[i] = 0.18f + (i % 6) * 0.055f;
                SPARK_WIDTH[i] = 1.6f + (i % 3) * 0.65f;
                SPARK_TYPE[i] = i % 2;
            }
            for (int i = 0; i < EMBER_COUNT; i++) {
                EMBER_X[i] = ((i * 37) % 100 - 50) / 50f;
                EMBER_Y[i] = ((i * 53) % 100) / 100f;
                EMBER_SPEED[i] = 0.35f + (i % 4) * 0.12f;
                EMBER_SIZE[i] = 1.1f + (i % 3) * 0.55f;
                EMBER_PHASE[i] = (i * 0.61f) % 1f;
            }
        }

        HyperCockpitFxView(Context ctx) {
            super(ctx);
            this.density = ctx.getResources().getDisplayMetrics().density;
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeCap(Paint.Cap.ROUND);
            // 光晕用一次性预渲染的径向贴图替代每帧 Skia 径向渐变着色器，显著降低 GPU 填充耗时
            this.redAuraSprite = makeRadialSprite(
                    new int[]{0xCCEA3054, 0x55C82A48, 0x00000000},
                    new float[]{0f, 0.42f, 1f});
            this.goldAuraSprite = makeRadialSprite(
                    new int[]{0x88FFE0AC, 0x22FFD27A, 0x00000000},
                    new float[]{0f, 0.46f, 1f});
        }

        private static Bitmap makeRadialSprite(int[] colors, float[] stops) {
            int sz = 192;
            Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new RadialGradient(sz * 0.5f, sz * 0.5f, sz * 0.5f,
                    colors, stops, Shader.TileMode.CLAMP));
            c.drawCircle(sz * 0.5f, sz * 0.5f, sz * 0.5f, p);
            return bmp;
        }

        void setProgress(float p) {
            this.progress = p;
            invalidate();
        }

        private void ensureGeometry(int w, int h) {
            geoW = w;
            geoH = h;
            cx = w * 0.5f;
            cy = h * 0.42f;
            minDim = Math.min(w, h);
            maxR = (float) Math.hypot(w * 0.55f, h * 0.55f);

            grilleShader = new LinearGradient(
                    0f, -1f, 0f, 1f,
                    new int[]{0x00C82A48, 0xFFE83456, 0xFFFFEDC4, 0xFFE83456, 0x00C82A48},
                    new float[]{0f, 0.22f, 0.5f, 0.78f, 1f},
                    Shader.TileMode.CLAMP);
            horizonShader = new LinearGradient(
                    -1f, 0f, 1f, 0f,
                    new int[]{0x00C82A48, 0x99E83456, 0xCCFFE0AC, 0xF2FFF6E0, 0xCCFFE0AC, 0x99E83456, 0x00C82A48},
                    new float[]{0f, 0.26f, 0.42f, 0.5f, 0.58f, 0.74f, 1f},
                    Shader.TileMode.CLAMP);
            flareShader = new LinearGradient(
                    -1f, 0f, 1f, 0f,
                    new int[]{0x00C82A48, 0x88EE385C, 0xF2FFF5E0, 0x88EE385C, 0x00C82A48},
                    new float[]{0f, 0.30f, 0.50f, 0.70f, 1f},
                    Shader.TileMode.CLAMP);
            bladeShader = new LinearGradient(
                    -1f, 0f, 1f, 0f,
                    new int[]{0x00C82A48, 0xE6F53A5E, 0x00C82A48},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP);
            bladeCoreShader = new LinearGradient(
                    -1f, 0f, 1f, 0f,
                    new int[]{0x00FFFFFF, 0xFFFFF4D6, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP);
            wingShader = new LinearGradient(
                    -1f, 0f, 1f, 0f,
                    new int[]{0x00C82A48, 0xAAE83456, 0xFFFFF0C8, 0xAAE83456, 0x00C82A48},
                    new float[]{0f, 0.22f, 0.5f, 0.78f, 1f},
                    Shader.TileMode.CLAMP);
            ribbonShader = new LinearGradient(
                    -minDim * 0.62f, -minDim * 0.18f, minDim * 0.62f, minDim * 0.12f,
                    new int[]{0x00C82A48, 0x99E83456, 0xFFFFD27A, 0xE6FFF0C8, 0xFFFFD27A, 0x99E83456, 0x00C82A48},
                    new float[]{0f, 0.22f, 0.42f, 0.5f, 0.58f, 0.78f, 1f},
                    Shader.TileMode.CLAMP);

            // 右侧赤旗飘带；左侧通过 canvas.scale(-1, 1) 镜像复用
            ribbonPath.reset();
            ribbonPath.moveTo(-minDim * 0.02f, minDim * 0.05f);
            ribbonPath.cubicTo(
                    minDim * 0.10f, -minDim * 0.13f,
                    minDim * 0.25f, minDim * 0.13f,
                    minDim * 0.49f, -minDim * 0.10f);
            ribbonMeasure = new PathMeasure(ribbonPath, false);
            ribbonLength = ribbonMeasure.getLength();

            // 36 刻度线模板（与 v603 一致：每 3 格一大刻度，基准半径 minDim * 0.285）
            float tickBaseR = minDim * 0.285f;
            float majorLen = 8f * density;
            float minorLen = 4f * density;
            majorTicks = new float[12 * 4];
            minorTicks = new float[24 * 4];
            int mi = 0;
            int ni = 0;
            for (int t = 0; t < 36; t++) {
                double ang = (Math.PI * 2.0 * t) / 36.0;
                float c = (float) Math.cos(ang);
                float s = (float) Math.sin(ang);
                if (t % 3 == 0) {
                    float len = majorLen;
                    majorTicks[mi++] = c * (tickBaseR - len);
                    majorTicks[mi++] = s * (tickBaseR - len);
                    majorTicks[mi++] = c * tickBaseR;
                    majorTicks[mi++] = s * tickBaseR;
                } else {
                    float len = minorLen;
                    minorTicks[ni++] = c * (tickBaseR - len);
                    minorTicks[ni++] = s * (tickBaseR - len);
                    minorTicks[ni++] = c * tickBaseR;
                    minorTicks[ni++] = s * tickBaseR;
                }
            }

            // 透视光网竖线模板
            float horizonY = h * 0.72f;
            gridVertLines = new float[15 * 4];
            int gi = 0;
            for (int i = -7; i <= 7; i++) {
                gridVertLines[gi++] = cx + i * w * 0.048f;
                gridVertLines[gi++] = horizonY;
                gridVertLines[gi++] = cx + i * w * 0.17f;
                gridVertLines[gi++] = h;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (geoW != w || geoH != h) {
                ensureGeometry(w, h);
            }
            float p = progress;

            drawDawnWash(canvas, p);
            drawWarp(canvas, p);
            drawGrid(canvas, p);
            drawRibbons(canvas, p);
            drawAura(canvas, p);
            drawHorizon(canvas, p);
            drawGrille(canvas, p);
            drawRings(canvas, p);
            drawWing(canvas, p);
            drawBlade(canvas, p);
            drawFlare(canvas, p);
            drawShockwaves(canvas, p);
            drawSparks(canvas, p);
            drawEmbers(canvas, p);
        }

        private void drawDawnWash(Canvas canvas, float p) {
            float wash = clamp(p / 0.26f) * (1f - clamp((p - 0.72f) / 0.24f));
            if (wash <= 0.01f) {
                return;
            }
            float drift = (float) Math.sin(p * Math.PI * 2.4f) * minDim * 0.02f;
            float r = minDim * 0.58f;
            spritePaint.setAlpha((int) (48f * wash));
            spriteDst.set(cx + drift - r, cy - r, cx + drift + r, cy + r);
            canvas.drawBitmap(redAuraSprite, null, spriteDst, spritePaint);
            spritePaint.setAlpha(255);
        }

        private void drawWarp(Canvas canvas, float p) {
            float vis = clamp(p / 0.16f) * (1f - clamp((p - 0.78f) / 0.22f));
            if (vis <= 0.01f) {
                return;
            }
            float time = p * 1.45f;
            linePaint.setShader(null);
            for (int i = 0; i < WARP_COUNT; i++) {
                float t = (WARP_PHASE[i] + time * WARP_SPEED[i]) % 1f;
                float rHead = maxR * (0.06f + 0.94f * t * t);
                float tailLen = (18f + 95f * t * t) * density;
                float rTail = Math.max(0f, rHead - tailLen);
                int baseAlpha = WARP_TYPE[i] == 0 ? 170 : 120;
                int alpha = (int) (vis * sinPi(t) * baseAlpha);
                if (alpha <= 0) {
                    continue;
                }
                linePaint.setStrokeWidth((1.0f + 1.4f * t) * density);
                if (WARP_TYPE[i] == 0) {
                    linePaint.setColor(Color.argb(alpha, 240, 62, 96));
                } else if (WARP_TYPE[i] == 1) {
                    linePaint.setColor(Color.argb(alpha, 255, 214, 132));
                } else {
                    linePaint.setColor(Color.argb(alpha, 195, 212, 242));
                }
                canvas.drawLine(
                        cx + WARP_COS[i] * rTail, cy + WARP_SIN[i] * rTail,
                        cx + WARP_COS[i] * rHead, cy + WARP_SIN[i] * rHead,
                        linePaint);
            }
        }

        private void drawGrid(Canvas canvas, float p) {
            float fade = clamp((p - 0.05f) / 0.20f) * 0.30f * (1f - clamp((p - 0.82f) / 0.14f));
            if (fade <= 0.005f) {
                return;
            }
            linePaint.setStrokeWidth(Math.max(1f, 0.95f * density));
            linePaint.setColor(Color.argb((int) (fade * 220f), 218, 48, 80));
            canvas.drawLines(gridVertLines, 0, gridVertLines.length, linePaint);

            float horizonY = geoH * 0.72f;
            float flow = (p * 4.5f) % 1f;
            for (int r = 0; r < 6; r++) {
                float frac = (r + flow) / 6f;
                float y = horizonY + (geoH - horizonY) * frac * frac;
                int o = r * 4;
                gridHorizBuf[o] = 0f;
                gridHorizBuf[o + 1] = y;
                gridHorizBuf[o + 2] = geoW;
                gridHorizBuf[o + 3] = y;
            }
            linePaint.setColor(Color.argb((int) (fade * 168f), 245, 92, 122));
            canvas.drawLines(gridHorizBuf, 0, gridHorizBuf.length, linePaint);
        }

        private void drawRibbonPair(Canvas canvas) {
            canvas.drawPath(ribbonSegment, linePaint);
            canvas.save();
            canvas.scale(-1f, 1f);
            canvas.drawPath(ribbonSegment, linePaint);
            canvas.restore();
        }

        private void drawRibbons(Canvas canvas, float p) {
            float in = easeOut(clamp((p - 0.01f) / 0.34f));
            float fade = 1f - clamp((p - 0.72f) / 0.24f);
            if (in <= 0.01f || fade <= 0.01f) {
                return;
            }
            ribbonSegment.reset();
            ribbonMeasure.getSegment(0f, ribbonLength * in, ribbonSegment, true);
            float drift = (float) Math.sin(p * Math.PI * 3.2f) * minDim * 0.006f;

            linePaint.setShader(ribbonShader);
            canvas.save();
            canvas.translate(cx, cy + drift);
            linePaint.setStrokeWidth(minDim * 0.040f);
            linePaint.setAlpha((int) (34f * fade));
            drawRibbonPair(canvas);
            linePaint.setStrokeWidth(minDim * 0.0125f);
            linePaint.setAlpha((int) (150f * fade));
            drawRibbonPair(canvas);
            linePaint.setStrokeWidth(minDim * 0.0038f);
            linePaint.setAlpha((int) (220f * fade));
            drawRibbonPair(canvas);
            canvas.restore();
            linePaint.setShader(null);
            linePaint.setAlpha(255);
        }

        private void drawAura(Canvas canvas, float p) {
            float auraIn = easeOut(clamp((p - 0.04f) / 0.30f));
            if (auraIn <= 0.01f) {
                return;
            }
            float breath = 1f + 0.06f * (float) Math.sin(p * Math.PI * 6f);
            float r = minDim * (0.36f + 0.13f * auraIn) * breath;
            spritePaint.setAlpha((int) (clamp(auraIn) * 220f));
            spriteDst.set(cx - r, cy - r, cx + r, cy + r);
            canvas.drawBitmap(redAuraSprite, null, spriteDst, spritePaint);

            float rg = r * 0.48f;
            spritePaint.setAlpha((int) (clamp(auraIn) * 185f));
            spriteDst.set(cx - rg, cy - rg, cx + rg, cy + rg);
            canvas.drawBitmap(goldAuraSprite, null, spriteDst, spritePaint);
            spritePaint.setAlpha(255);
            paint.setShader(null);
        }

        private void drawHorizon(Canvas canvas, float p) {
            float t = easeOut(clamp(p / 0.36f));
            float fade = 1f - clamp((p - 0.62f) / 0.28f);
            if (t <= 0.01f || fade <= 0.01f) {
                return;
            }
            float halfW = maxR * 0.92f * t;
            paint.setShader(horizonShader);
            canvas.save();
            canvas.translate(cx, cy);
            canvas.scale(halfW, 1f);
            paint.setAlpha((int) (fade * 52f));
            canvas.drawRect(-1f, -9f * density, 1f, 9f * density, paint);
            paint.setAlpha((int) (fade * 205f));
            canvas.drawRect(-1f, -1.5f * density, 1f, 1.5f * density, paint);
            canvas.restore();
            paint.setAlpha(255);
            paint.setShader(null);
        }

        private void drawGrille(Canvas canvas, float p) {
            float base = clamp((p - 0.10f) / 0.28f) * (1f - clamp((p - 0.84f) / 0.12f));
            if (base <= 0.01f) {
                return;
            }
            float spacing = minDim * 0.033f;
            float startX = minDim * 0.155f;
            paint.setShader(grilleShader);
            for (int i = 0; i < 7; i++) {
                float delay = 0.10f + i * 0.032f;
                float colT = easeOut(clamp((p - delay) / 0.22f));
                if (colT <= 0.01f) {
                    continue;
                }
                float hMax = minDim * (0.235f - i * 0.026f);
                float pulse = 0.78f + 0.22f * (float) Math.sin(p * 16f - i * 0.55f);
                float barH = hMax * colT * pulse;
                float barHalfW = Math.max(0.7f * density, minDim * (0.0048f - i * 0.0003f));
                int alpha = Math.max(0, Math.min(255, (int) (base * pulse * (150 - i * 14))));
                paint.setAlpha(alpha);
                for (int dir = -1; dir <= 1; dir += 2) {
                    float x = cx + dir * (startX + i * spacing);
                    canvas.save();
                    canvas.translate(x, cy);
                    canvas.scale(barHalfW, Math.max(1f, barH));
                    canvas.drawRect(-1f, -1f, 1f, 1f, paint);
                    canvas.restore();
                }
            }
            paint.setAlpha(255);
            paint.setShader(null);
        }

        private void drawRings(Canvas canvas, float p) {
            float orbitIn = easeOut(clamp((p - 0.08f) / 0.38f));
            if (orbitIn <= 0.01f) {
                return;
            }
            // 外圈 36 刻度（v603 参数批量绘制）
            float expand = 1.25f - 0.25f * orbitIn;
            canvas.save();
            canvas.translate(cx, cy);
            canvas.rotate(p * 75f);
            canvas.scale(expand, expand);
            linePaint.setShader(null);
            linePaint.setStrokeWidth(1.3f * density / expand);
            linePaint.setColor(Color.argb((int) (145f * orbitIn), 255, 214, 138));
            canvas.drawLines(majorTicks, 0, majorTicks.length, linePaint);
            linePaint.setStrokeWidth(1.0f * density / expand);
            linePaint.setColor(Color.argb((int) (70f * orbitIn), 232, 62, 94));
            canvas.drawLines(minorTicks, 0, minorTicks.length, linePaint);
            canvas.restore();

            // 外圈赤红分段弧 + 彗星光头
            float outerR = minDim * 0.235f * (1.28f - 0.28f * orbitIn);
            float innerR = minDim * 0.165f * (1.22f - 0.22f * orbitIn);
            float rotOuter = p * 210f;
            ringPaint.setStrokeWidth(2.6f * density);
            ringPaint.setColor(Color.argb((int) (195f * orbitIn), 238, 54, 88));
            arcRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR);
            canvas.drawArc(arcRect, rotOuter, 76f, false, ringPaint);
            canvas.drawArc(arcRect, rotOuter + 120f, 54f, false, ringPaint);
            canvas.drawArc(arcRect, rotOuter + 240f, 70f, false, ringPaint);

            ringPaint.setStrokeWidth(1.0f * density);
            ringPaint.setColor(Color.argb((int) (54f * orbitIn), 255, 214, 138));
            canvas.drawCircle(cx, cy, outerR, ringPaint);

            double headRad = Math.toRadians(rotOuter + 76f);
            float headX = cx + (float) Math.cos(headRad) * outerR;
            float headY = cy + (float) Math.sin(headRad) * outerR;
            paint.setShader(null);
            paint.setAlpha(255);
            paint.setColor(Color.argb((int) (68f * orbitIn), 255, 176, 138));
            canvas.drawCircle(headX, headY, 8.5f * density, paint);
            paint.setColor(Color.argb((int) (250f * orbitIn), 255, 238, 198));
            canvas.drawCircle(headX, headY, 3.2f * density, paint);

            // 内圈钛金反向弧 + 双光点
            float rotInner = -p * 175f;
            ringPaint.setStrokeWidth(1.7f * density);
            ringPaint.setColor(Color.argb((int) (175f * orbitIn), 255, 214, 130));
            arcRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR);
            canvas.drawArc(arcRect, rotInner, 92f, false, ringPaint);
            canvas.drawArc(arcRect, rotInner + 180f, 92f, false, ringPaint);

            double beadRad = Math.toRadians(rotInner + 92f);
            paint.setColor(Color.argb((int) (215f * orbitIn), 255, 226, 160));
            canvas.drawCircle(cx + (float) Math.cos(beadRad) * innerR, cy + (float) Math.sin(beadRad) * innerR, 2.4f * density, paint);
            double beadRad2 = Math.toRadians(rotInner + 272f);
            canvas.drawCircle(cx + (float) Math.cos(beadRad2) * innerR, cy + (float) Math.sin(beadRad2) * innerR, 2.4f * density, paint);
        }

        private void drawWing(Canvas canvas, float p) {
            float t = easeOut(clamp((p - 0.18f) / 0.32f));
            if (t <= 0.01f) {
                return;
            }
            float wingY = cy + 65f * density;
            float halfW = minDim * 0.40f * t;
            float lineH = 2.2f * density;
            paint.setShader(wingShader);
            canvas.save();
            canvas.translate(cx, wingY);
            canvas.scale(halfW, 1f);
            paint.setAlpha(70);
            canvas.drawRect(-1f, -10f * density, 1f, 10f * density, paint);
            paint.setAlpha(225);
            canvas.drawRect(-1f, -lineH, 1f, lineH, paint);
            canvas.restore();
            paint.setShader(null);

            float tipA = (0.55f + 0.45f * (float) Math.sin(p * 12f)) * 235f;
            paint.setColor(Color.argb(clampInt((int) tipA), 255, 238, 198));
            canvas.drawCircle(cx - halfW * 0.90f, wingY, 3.4f * density, paint);
            canvas.drawCircle(cx + halfW * 0.90f, wingY, 3.4f * density, paint);
            paint.setAlpha(255);
        }

        private void drawBlade(Canvas canvas, float p) {
            if (p >= 0.40f) {
                return;
            }
            float dropT = easeOut(clamp(p / 0.18f));
            float fade = 1f - clamp((p - 0.16f) / 0.22f);
            if (fade <= 0.01f) {
                return;
            }
            float botY = Math.max(1f, cy * dropT);
            float widthFactor = 0.5f + 0.5f * fade;
            paint.setShader(bladeShader);
            paint.setAlpha((int) (225f * fade));
            canvas.save();
            canvas.translate(cx, 0f);
            canvas.scale(22f * density * widthFactor, 1f);
            canvas.drawRect(-1f, 0f, 1f, botY, paint);
            canvas.restore();

            paint.setShader(bladeCoreShader);
            paint.setAlpha((int) (255f * fade));
            canvas.save();
            canvas.translate(cx, 0f);
            canvas.scale(2.475f * density * widthFactor, 1f);
            canvas.drawRect(-1f, 0f, 1f, botY, paint);
            canvas.restore();
            paint.setAlpha(255);
            paint.setShader(null);
        }

        private void drawFlare(Canvas canvas, float p) {
            float t = clamp((p - 0.12f) / 0.38f);
            if (t <= 0f || t >= 1f) {
                return;
            }
            float intensity = sinPi(t);
            float halfW = geoW * (0.28f + 0.32f * easeOut(t));
            float flareH = (12f + 16f * intensity) * density;
            paint.setShader(flareShader);
            paint.setAlpha(clampInt((int) (245f * intensity)));
            canvas.save();
            canvas.translate(cx, cy);
            canvas.scale(halfW, Math.max(1f, flareH));
            canvas.drawOval(-1f, -1f, 1f, 1f, paint);
            canvas.restore();

            float vLen = minDim * 0.16f * intensity;
            paint.setShader(null);
            paint.setColor(Color.argb(clampInt((int) (150f * intensity)), 255, 240, 214));
            canvas.drawRect(cx - 0.8f * density, cy - vLen, cx + 0.8f * density, cy + vLen, paint);
            paint.setAlpha(255);
        }

        private void drawShockwaves(Canvas canvas, float p) {
            drawShockwave(canvas, p, 0.12f, 0.46f, 3.2f * density, 240, 56, 90);
            drawShockwave(canvas, p, 0.18f, 0.50f, 2.0f * density, 255, 218, 128);
            drawShockwave(canvas, p, 0.25f, 0.54f, 1.4f * density, 255, 132, 158);
        }

        private void drawShockwave(Canvas canvas, float p, float start, float dur,
                                   float strokeW, int r, int g, int b) {
            float t = (p - start) / dur;
            if (t <= 0f || t >= 1f) {
                return;
            }
            float eased = easeOut(t);
            float radius = minDim * (0.04f + 0.38f * eased);
            int alpha = (int) ((1f - eased) * 205f);
            ringPaint.setStrokeWidth(strokeW * (1f - eased * 0.6f));
            ringPaint.setColor(Color.argb(alpha, r, g, b));
            canvas.drawCircle(cx, cy, radius, ringPaint);
        }

        private void drawSparks(Canvas canvas, float p) {
            float t = clamp((p - 0.13f) / 0.62f);
            if (t <= 0f || t >= 1f) {
                return;
            }
            float eased = easeOut(t);
            float prev = easeOut(Math.max(0f, t - 0.08f));
            float fade = 1f - t * t;
            int baseAlpha = clampInt((int) (fade * 235f));
            linePaint.setShader(null);
            for (int i = 0; i < SPARK_COUNT; i++) {
                float dHead = minDim * SPARK_DIST[i] * eased;
                float dTail = minDim * SPARK_DIST[i] * prev;
                linePaint.setStrokeWidth(SPARK_WIDTH[i] * density * (1f - t * 0.35f));
                if (SPARK_TYPE[i] == 0) {
                    linePaint.setColor(Color.argb(baseAlpha, 250, 86, 118));
                } else {
                    linePaint.setColor(Color.argb(baseAlpha, 255, 226, 148));
                }
                canvas.drawLine(
                        cx + SPARK_COS[i] * dTail, cy + SPARK_SIN[i] * dTail,
                        cx + SPARK_COS[i] * dHead, cy + SPARK_SIN[i] * dHead,
                        linePaint);
            }
        }

        private void drawEmbers(Canvas canvas, float p) {
            float in = clamp((p - 0.38f) / 0.20f);
            float out = 1f - clamp((p - 0.86f) / 0.12f);
            if (in <= 0.01f || out <= 0.01f) {
                return;
            }
            paint.setShader(null);
            for (int i = 0; i < EMBER_COUNT; i++) {
                float life = (p * EMBER_SPEED[i] + EMBER_PHASE[i]) % 1f;
                float sway = (float) Math.sin(p * 6.5f + i * 1.3f) * minDim * 0.018f;
                float x = cx + EMBER_X[i] * minDim * 0.55f + sway;
                float y = cy + minDim * 0.12f - life * minDim * 0.58f;
                float a = sinPi(life) * in * out * 150f;
                int alpha = clampInt((int) a);
                if (alpha <= 0) {
                    continue;
                }
                paint.setColor(Color.argb(alpha, 255, 214, 138));
                canvas.drawCircle(x, y, EMBER_SIZE[i] * density, paint);
            }
            paint.setAlpha(255);
        }
    }

    private static float clamp(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static int clampInt(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static float easeOut(float t) {
        float inv = 1f - t;
        return 1f - inv * inv * inv;
    }

    private static float overshoot(float t, float tension) {
        float x = t - 1f;
        return x * x * ((tension + 1f) * x + tension) + 1f;
    }

    private static float sinPi(float t) {
        int idx = (int) (clamp(t) * 256f);
        return SIN_LUT[idx];
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
