package com.carup.car.panel;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.carup.car.hs5.Hs5SessionState;

/**
 * 离开应用后显示的全局可拖动返回悬浮按钮：
 * - 只要本应用不可见（切到桌面或其他应用，且未手动退出、开关开启、具备悬浮窗权限），即自动显示；
 * - 回到本应用任意界面时立即隐藏；
 * - 默认停靠在屏幕右侧中部（彻底避开顶部状态栏与底部空调栏）；
 * - 支持全屏自由拖动，松手自动平滑吸附到左侧或右侧边缘；
 * - 停靠后自动半隐藏收进对应侧边（贴边半胶囊），轻点展开完整按钮，再点一键进入红旗车联；也可直接从侧边拖出。
 */
public final class CarUpReturnBall {

    private static final String TAG = "CARUP-RETURN-BALL";
    private static final String PREFS_POS = "oem_return_button";
    private static final String PREFS_SETTINGS = "xcertplay_airplay";
    private static final String KEY_ENABLED = "carup_return_ball";
    private static final String KEY_DOCK_LEFT = "dock_left";
    private static final int FLAGS_LAUNCH = 0x34000000; // NEW_TASK|SINGLE_TOP|CLEAR_TOP
    private static final long AUTO_TUCK_INITIAL_MS = 2200L;
    private static final long AUTO_TUCK_AFTER_EXPAND_MS = 3500L;
    private static final long SNAP_DURATION_MS = 200L;
    private static final float TUCKED_ALPHA = 0.45f;
    private static final float EXPANDED_ALPHA = 1.0f;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile View ball;
    private static volatile View activeStatusDot;
    private static volatile Context appCtx;
    private static volatile boolean suppressed;
    private static volatile boolean appVisible;
    private static volatile boolean exiting;
    private static ValueAnimator snapAnimator;
    private static Runnable autoTuckRunnable;

    private CarUpReturnBall() {
    }

    /** 设置页关闭或打开开关时调用。 */
    public static void resetSuppressed() {
        suppressed = false;
        exiting = false;
    }

    /** 应用主动退出（「退出应用」）时调用，隐藏浮球并抑制退出瞬间误弹出。 */
    public static void onAppExit() {
        exiting = true;
        hide();
    }

    public static boolean isExiting() {
        return exiting;
    }

    /** 任意应用内 Activity 进入可见态时调用。 */
    public static void setAppVisible(boolean visible) {
        appVisible = visible;
        if (visible) {
            exiting = false;
            suppressed = false;
        }
    }

    public static boolean isAppVisible() {
        return appVisible;
    }

    /** 保存值小于 0（含未保存时的 -1）时回退 fallbackPx。保留供基础位置单测使用。 */
    static int[] initialPosition(int savedX, int savedY, int sixteenDpPx) {
        return new int[]{savedX < 0 ? sixteenDpPx : savedX, savedY < 0 ? sixteenDpPx : savedY};
    }

    /** 判断松手后是否吸附到屏幕左侧：按钮水平中心在屏幕左半边即靠左，否则靠右。 */
    static boolean shouldSnapLeft(int x, int ballW, int screenW) {
        if (screenW <= 0) {
            return false;
        }
        int centerX = x + Math.max(0, ballW) / 2;
        return centerX < screenW / 2;
    }

    /** 计算展开态靠左或靠右停靠时的 X 坐标。 */
    static int snapEdgeX(boolean snapLeft, int screenW, int ballW, int edgeInsetPx) {
        int inset = Math.max(0, edgeInsetPx);
        if (snapLeft) {
            return inset;
        }
        if (screenW <= 0 || ballW <= 0) {
            return inset;
        }
        return Math.max(0, screenW - ballW - inset);
    }

    /** 计算贴边半隐藏收起态时的 X 坐标（紧贴左边缘 0 或紧贴右边缘 screenW - tuckedW）。 */
    static int tuckedEdgeX(boolean leftEdge, int screenW, int tuckedW) {
        if (leftEdge) {
            return 0;
        }
        if (screenW <= 0 || tuckedW <= 0) {
            return 0;
        }
        return Math.max(0, screenW - tuckedW);
    }

    /**
     * 计算悬浮按钮的最终安全坐标：
     * - 未保存（savedX < 0 或 savedY < 0）时，默认放在屏幕右侧中部（距右边 edgeMarginPx，垂直居中），
     *   彻底避开车机顶部状态栏与底部栏；
     * - 已有保存值时保留用户拖动位置，但强制夹入顶部/底部安全区域内，防止旧版或系统栏遮挡导致无法拖动。
     */
    static int[] defaultPosition(
            int savedX,
            int savedY,
            int screenW,
            int screenH,
            int ballW,
            int ballH,
            int edgeMarginPx,
            int topSafePx,
            int bottomSafePx) {
        int rawX = savedX;
        int rawY = savedY;
        if (rawX < 0) {
            if (screenW > 0 && ballW > 0) {
                rawX = screenW - ballW - Math.max(0, edgeMarginPx);
            } else {
                rawX = Math.max(0, edgeMarginPx);
            }
        }
        if (rawY < 0) {
            if (screenH > 0 && ballH > 0) {
                rawY = (screenH - ballH) / 2;
            } else {
                rawY = Math.max(0, topSafePx);
            }
        }
        return clampToSafeBounds(rawX, rawY, screenW, screenH, ballW, ballH, topSafePx, bottomSafePx);
    }

    /**
     * 位置安全夹取：水平夹在 [0, screenW - ballW]，垂直夹在 [topSafePx, screenH - ballH - bottomSafePx]。
     * 既防拖出屏幕，也防拖进顶部状态栏或底部系统栏导致车机上无法再次拖动。
     */
    static int[] clampToSafeBounds(
            int x,
            int y,
            int screenW,
            int screenH,
            int ballW,
            int ballH,
            int topSafePx,
            int bottomSafePx) {
        int[] base = clampPosition(x, y, screenW, screenH, ballW, ballH);
        int clampedX = base[0];
        int clampedY = base[1];
        if (screenH > 0 && ballH > 0) {
            int maxY = Math.max(0, screenH - ballH);
            int safeTop = Math.min(Math.max(0, topSafePx), maxY);
            int safeBottom = Math.max(safeTop, maxY - Math.max(0, bottomSafePx));
            clampedY = Math.max(safeTop, Math.min(clampedY, safeBottom));
        }
        return new int[]{clampedX, clampedY};
    }

    /**
     * 拖动判定：位移平方和严格大于 scaledTouchSlop² 才算开始拖动。
     */
    static boolean dragStarted(int dx, int dy, int scaledTouchSlop) {
        return (long) dx * dx + (long) dy * dy > (long) scaledTouchSlop * scaledTouchSlop;
    }

    /**
     * 位置夹在 [0, 屏幕尺寸 − 球尺寸]，屏幕尺寸或球尺寸拿不到（≤ 0）时不夹。
     */
    static int clampToScreen(int value, int screenSize, int ballSize) {
        if (screenSize <= 0 || ballSize <= 0) {
            return value;
        }
        return Math.max(0, Math.min(value, screenSize - ballSize));
    }

    static int[] clampPosition(int x, int y, int screenW, int screenH, int ballW, int ballH) {
        return new int[]{clampToScreen(x, screenW, ballW), clampToScreen(y, screenH, ballH)};
    }

    /** 屏幕真实尺寸 {宽, 高}；拿不到返回 null。 */
    static int[] realScreenSize(WindowManager wm) {
        if (wm == null) {
            return null;
        }
        try {
            android.view.Display d = wm.getDefaultDisplay();
            if (d == null) {
                return null;
            }
            android.graphics.Point p = new android.graphics.Point();
            d.getRealSize(p);
            if (p.x <= 0 || p.y <= 0) {
                return null;
            }
            return new int[]{p.x, p.y};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 计算顶部安全避让高度（系统状态栏高度 + 16dp，且至少 68dp，避免车机自定义顶栏拦截触摸）。 */
    static int topSafeMarginPx(Context app, float density) {
        int statusBarPx = 0;
        try {
            int resId = app.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                statusBarPx = app.getResources().getDimensionPixelSize(resId);
            }
        } catch (Throwable ignored) {
        }
        int minTop = Math.round(68f * density);
        return Math.max(minTop, statusBarPx + Math.round(16f * density));
    }

    public static void onForeground(Context ctx) {
        appVisible = true;
        exiting = false;
        suppressed = false;
        hide();
    }

    public static void onBackground(Context ctx) {
        if (appVisible || exiting) {
            return;
        }
        showIfAllowed(ctx);
    }

    public static void showIfAllowed(Context ctx) {
        show(ctx, false);
    }

    /**
     * 用户主动「返回桌面」后调用：立即显示返回悬浮按钮，无需等待 onStop。
     */
    public static void showAfterExit(Context ctx) {
        exiting = false;
        show(ctx, true);
    }

    private static void cancelAnimationsAndTimers() {
        if (autoTuckRunnable != null) {
            MAIN.removeCallbacks(autoTuckRunnable);
            autoTuckRunnable = null;
        }
        if (snapAnimator != null) {
            try {
                snapAnimator.cancel();
            } catch (Throwable ignored) {
            }
            snapAnimator = null;
        }
    }

    private static void show(final Context ctx, final boolean forceEvenIfVisible) {
        if (ctx == null || suppressed || exiting) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final Context app = ctx.getApplicationContext();
            if (app != null) {
                MAIN.post(() -> show(app, forceEvenIfVisible));
            }
            return;
        }
        if (ball != null || (!forceEvenIfVisible && appVisible)) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        if (app == null) {
            return;
        }
        appCtx = app;
        try {
            if (!app.getSharedPreferences(PREFS_SETTINGS, 0).getBoolean(KEY_ENABLED, true)) {
                return;
            }
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) {
            return;
        }
        try {
            final WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                return;
            }
            final float d = app.getResources().getDisplayMetrics().density;
            final PillViews views = buildFloatingPill(app, d);
            final LinearLayout container = views.root;

            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;

            final SharedPreferences sp = app.getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE);
            final int edgeInset = Math.max(1, Math.round(10f * d));
            final int topSafe = topSafeMarginPx(app, d);
            final int bottomSafe = Math.max(1, Math.round(24f * d));
            final int[] initSize = remeasureSize(container);
            final int[] screen = realScreenSize(wm);

            int savedX = sp.getInt("x", -1);
            int savedY = sp.getInt("y", -1);
            int[] pos = defaultPosition(
                    savedX,
                    savedY,
                    screen != null ? screen[0] : -1,
                    screen != null ? screen[1] : -1,
                    initSize != null ? initSize[0] : -1,
                    initSize != null ? initSize[1] : -1,
                    edgeInset,
                    topSafe,
                    bottomSafe);

            final boolean[] dockLeft = new boolean[]{
                    sp.contains(KEY_DOCK_LEFT)
                            ? sp.getBoolean(KEY_DOCK_LEFT, false)
                            : (screen != null && initSize != null && shouldSnapLeft(pos[0], initSize[0], screen[0]))
            };
            // 确保初始展开态也靠在左/右边缘
            if (screen != null && initSize != null) {
                pos[0] = snapEdgeX(dockLeft[0], screen[0], initSize[0], edgeInset);
            }
            lp.x = pos[0];
            lp.y = pos[1];

            final boolean[] tucked = new boolean[]{false};
            final int touchSlop = ViewConfiguration.get(app).getScaledTouchSlop();

            final Runnable[] scheduleAutoTuck = new Runnable[1];
            final Runnable applyTuckState = () -> {
                if (ball != container) {
                    return;
                }
                int[] scr = realScreenSize(wm);
                applyPillAppearance(views, d, tucked[0], dockLeft[0], true);
                int[] sz = remeasureSize(container);
                if (scr != null && sz != null) {
                    lp.x = tucked[0]
                            ? tuckedEdgeX(dockLeft[0], scr[0], sz[0])
                            : snapEdgeX(dockLeft[0], scr[0], sz[0], edgeInset);
                    int[] clamped = clampToSafeBounds(lp.x, lp.y, scr[0], scr[1], sz[0], sz[1], topSafe, bottomSafe);
                    lp.y = clamped[1];
                }
                try {
                    wm.updateViewLayout(container, lp);
                } catch (Throwable ignored) {
                }
            };

            scheduleAutoTuck[0] = () -> {
                cancelAnimationsAndTimers();
                long delayMs = tucked[0] ? AUTO_TUCK_INITIAL_MS : AUTO_TUCK_AFTER_EXPAND_MS;
                autoTuckRunnable = () -> {
                    autoTuckRunnable = null;
                    if (ball != container || tucked[0]) {
                        return;
                    }
                    tucked[0] = true;
                    applyTuckState.run();
                };
                MAIN.postDelayed(autoTuckRunnable, delayMs);
            };

            container.setOnTouchListener(new View.OnTouchListener() {
                float downX, downY;
                int startX, startY;
                boolean dragged;
                boolean wasTuckedOnDown;

                @Override
                public boolean onTouch(View view, MotionEvent ev) {
                    switch (ev.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            cancelAnimationsAndTimers();
                            downX = ev.getRawX();
                            downY = ev.getRawY();
                            startX = lp.x;
                            startY = lp.y;
                            dragged = false;
                            wasTuckedOnDown = tucked[0];
                            view.animate().scaleX(0.95f).scaleY(0.95f).alpha(EXPANDED_ALPHA).setDuration(70).start();
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            int dx = (int) (ev.getRawX() - downX);
                            int dy = (int) (ev.getRawY() - downY);
                            if (!dragged && dragStarted(dx, dy, touchSlop)) {
                                dragged = true;
                                if (tucked[0]) {
                                    tucked[0] = false;
                                    applyPillAppearance(views, d, false, dockLeft[0], false);
                                    int[] newSz = remeasureSize(container);
                                    int[] scr = realScreenSize(wm);
                                    if (scr != null && newSz != null && !dockLeft[0]) {
                                        // 从右侧贴边拖出时对齐手指位置，不往屏幕外跳
                                        startX = Math.max(0, scr[0] - newSz[0]);
                                    }
                                }
                                view.animate().scaleX(1.04f).scaleY(1.04f).alpha(0.95f).setDuration(80).start();
                            }
                            if (dragged) {
                                int[] size = remeasureSize(view);
                                int[] scr = realScreenSize(wm);
                                int[] next = clampToSafeBounds(
                                        startX + dx,
                                        startY + dy,
                                        scr != null ? scr[0] : -1,
                                        scr != null ? scr[1] : -1,
                                        size != null ? size[0] : -1,
                                        size != null ? size[1] : -1,
                                        topSafe,
                                        bottomSafe);
                                lp.x = next[0];
                                lp.y = next[1];
                                try {
                                    wm.updateViewLayout(view, lp);
                                } catch (Throwable ignored) {
                                }
                            }
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(90).start();
                            if (dragged) {
                                int[] size = remeasureSize(view);
                                int[] scr = realScreenSize(wm);
                                boolean snapLeft = scr != null && size != null
                                        && shouldSnapLeft(lp.x, size[0], scr[0]);
                                dockLeft[0] = snapLeft;
                                int targetX = (scr != null && size != null)
                                        ? snapEdgeX(snapLeft, scr[0], size[0], edgeInset)
                                        : lp.x;
                                animateSnapToEdge(wm, container, lp, targetX, () -> {
                                    sp.edit()
                                            .putInt("x", lp.x)
                                            .putInt("y", lp.y)
                                            .putBoolean(KEY_DOCK_LEFT, dockLeft[0])
                                            .apply();
                                    // 松手吸附到边缘后，稍停顿即自动半隐藏收进边缘
                                    cancelAnimationsAndTimers();
                                    autoTuckRunnable = () -> {
                                        autoTuckRunnable = null;
                                        if (ball != container || tucked[0]) {
                                            return;
                                        }
                                        tucked[0] = true;
                                        applyTuckState.run();
                                    };
                                    MAIN.postDelayed(autoTuckRunnable, AUTO_TUCK_INITIAL_MS);
                                });
                            } else if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                                if (wasTuckedOnDown) {
                                    // 贴边收起态轻点：展开完整悬浮按钮（3.5 秒未操作再自动收回）
                                    tucked[0] = false;
                                    applyTuckState.run();
                                    scheduleAutoTuck[0].run();
                                } else {
                                    // 展开态轻点：立即隐藏并进入红旗车联
                                    hide();
                                    openCarUp(app);
                                }
                            }
                            return true;
                        default:
                            return false;
                    }
                }
            });

            applyPillAppearance(views, d, false, dockLeft[0], false);
            wm.addView(container, lp);
            ball = container;
            Log.i(TAG, "return ball attached at (" + lp.x + "," + lp.y + ") dockLeft=" + dockLeft[0]);

            // 刚出现时完整显示 2.2 秒便于误切后一键点回，之后自动收进贴靠侧边
            cancelAnimationsAndTimers();
            autoTuckRunnable = () -> {
                autoTuckRunnable = null;
                if (ball != container || tucked[0]) {
                    return;
                }
                tucked[0] = true;
                applyTuckState.run();
            };
            MAIN.postDelayed(autoTuckRunnable, AUTO_TUCK_INITIAL_MS);
        } catch (Throwable t) {
            Log.w(TAG, "show failed: " + t.getClass().getSimpleName());
        }
    }

    private static void animateSnapToEdge(
            final WindowManager wm,
            final View view,
            final WindowManager.LayoutParams lp,
            final int targetX,
            final Runnable onComplete) {
        cancelAnimationsAndTimers();
        final int fromX = lp.x;
        if (fromX == targetX) {
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }
        ValueAnimator anim = ValueAnimator.ofInt(fromX, targetX);
        anim.setDuration(SNAP_DURATION_MS);
        anim.setInterpolator(new DecelerateInterpolator(2.0f));
        anim.addUpdateListener(a -> {
            if (ball != view) {
                a.cancel();
                return;
            }
            lp.x = (Integer) a.getAnimatedValue();
            try {
                wm.updateViewLayout(view, lp);
            } catch (Throwable ignored) {
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (snapAnimator == animation) {
                    snapAnimator = null;
                }
                if (!cancelled && ball == view && onComplete != null) {
                    onComplete.run();
                }
            }
        });
        snapAnimator = anim;
        anim.start();
    }

    /** CarPlay 会话连接态变化时刷新悬浮球上的在线状态微点。 */
    public static void refreshSessionIndicator() {
        final View dot = activeStatusDot;
        if (dot == null) {
            return;
        }
        final int vis = Hs5SessionState.isSessionActive() ? View.VISIBLE : View.GONE;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dot.setVisibility(vis);
        } else {
            MAIN.post(() -> {
                View cur = activeStatusDot;
                if (cur != null) {
                    cur.setVisibility(Hs5SessionState.isSessionActive() ? View.VISIBLE : View.GONE);
                }
            });
        }
    }

    private static final class PillViews {
        final LinearLayout root;
        final View grip;
        final View badge;
        final View liveDot;
        final TextView label;
        final GradientDrawable bg;

        PillViews(LinearLayout root, View grip, View badge, View liveDot, TextView label, GradientDrawable bg) {
            this.root = root;
            this.grip = grip;
            this.badge = badge;
            this.liveDot = liveDot;
            this.label = label;
            this.bg = bg;
        }
    }

    /** 切换完整胶囊态 vs 贴边半隐藏收起态的外观；收起态平滑降低不透明度避免干扰画面。 */
    private static void applyPillAppearance(PillViews v, float d, boolean tucked, boolean dockLeft, boolean animateAlpha) {
        if (v.liveDot != null) {
            v.liveDot.setVisibility(Hs5SessionState.isSessionActive() ? View.VISIBLE : View.GONE);
        }
        float fullR = 99f * d;
        float tabR = 24f * d;
        LinearLayout.LayoutParams iconLp = (LinearLayout.LayoutParams) v.badge.getLayoutParams();
        if (tucked) {
            v.grip.setVisibility(View.GONE);
            v.label.setVisibility(View.GONE);
            iconLp.rightMargin = 0;
            v.badge.setLayoutParams(iconLp);
            if (dockLeft) {
                // 靠左收起：左边平齐屏幕边缘，右边圆弧探出
                v.root.setPadding(Math.round(6f * d), Math.round(11f * d), Math.round(11f * d), Math.round(11f * d));
                v.bg.setCornerRadii(new float[]{0f, 0f, tabR, tabR, tabR, tabR, 0f, 0f});
            } else {
                // 靠右收起：右边平齐屏幕边缘，左边圆弧探出
                v.root.setPadding(Math.round(11f * d), Math.round(11f * d), Math.round(6f * d), Math.round(11f * d));
                v.bg.setCornerRadii(new float[]{tabR, tabR, 0f, 0f, 0f, 0f, tabR, tabR});
            }
            v.bg.setColor(0xA6161920);
            v.bg.setStroke(Math.max(1, Math.round(1f * d)), 0x33FFFFFF);
            if (animateAlpha) {
                v.root.animate().alpha(TUCKED_ALPHA).setDuration(240).start();
            } else {
                v.root.setAlpha(TUCKED_ALPHA);
            }
        } else {
            v.grip.setVisibility(View.VISIBLE);
            v.label.setVisibility(View.VISIBLE);
            iconLp.rightMargin = Math.round(8f * d);
            v.badge.setLayoutParams(iconLp);
            v.root.setPadding(Math.round(12f * d), Math.round(10f * d), Math.round(16f * d), Math.round(10f * d));
            v.bg.setCornerRadius(fullR);
            v.bg.setColor(0xEB161920);
            v.bg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x4DFFFFFF);
            if (animateAlpha) {
                v.root.animate().alpha(EXPANDED_ALPHA).setDuration(140).start();
            } else {
                v.root.setAlpha(EXPANDED_ALPHA);
            }
        }
    }

    /** 现代座舱悬浮胶囊：左侧微弱拖动点阵 + 红旗徽标 + 「红旗车联」文案。 */
    private static PillViews buildFloatingPill(Context app, float d) {
        LinearLayout pill = new LinearLayout(app);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEB161920);
        bg.setCornerRadius(99f * d);
        bg.setStroke(Math.max(1, Math.round(1.2f * d)), 0x4DFFFFFF);
        pill.setBackground(bg);
        if (Build.VERSION.SDK_INT >= 21) {
            pill.setElevation(8f * d);
        }

        View grip = new GripDotsView(app, d);
        LinearLayout.LayoutParams gripLp = new LinearLayout.LayoutParams(
                Math.round(10f * d), Math.round(16f * d));
        gripLp.rightMargin = Math.round(8f * d);
        pill.addView(grip, gripLp);

        Bitmap badgeBmp = null;
        try {
            badgeBmp = HongqiHomePage.getBadgeBitmap(app);
        } catch (Throwable ignored) {
        }
        int iconPx = Math.round(28f * d);
        FrameLayout badgeContainer = new FrameLayout(app);
        badgeContainer.setClipChildren(false);
        badgeContainer.setClipToPadding(false);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconPx, iconPx);
        iconLp.rightMargin = Math.round(8f * d);
        View badgeView;
        if (badgeBmp != null) {
            ImageView iv = new ImageView(app);
            iv.setImageBitmap(badgeBmp);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            badgeView = iv;
        } else {
            View dot = new View(app);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(0xFFE5394E);
            dot.setBackground(dotBg);
            badgeView = dot;
        }
        badgeContainer.addView(badgeView, new FrameLayout.LayoutParams(iconPx, iconPx));

        // 后台 CarPlay 在线状态微点（仅会话活跃时显示，贴边收起态亦一眼可辨）
        View liveDot = new View(app);
        GradientDrawable liveBg = new GradientDrawable();
        liveBg.setShape(GradientDrawable.OVAL);
        liveBg.setColor(0xFF22C55E);
        liveBg.setStroke(Math.max(1, Math.round(1.5f * d)), 0xFF161920);
        liveDot.setBackground(liveBg);
        int dotPx = Math.round(9f * d);
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dotPx, dotPx, Gravity.BOTTOM | Gravity.END);
        liveDot.setVisibility(Hs5SessionState.isSessionActive() ? View.VISIBLE : View.GONE);
        badgeContainer.addView(liveDot, dotLp);
        activeStatusDot = liveDot;

        pill.addView(badgeContainer, iconLp);

        TextView label = new TextView(app);
        label.setText("红旗车联");
        label.setTextColor(0xFFF3F5F8);
        label.setTextSize(13.5f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setSingleLine(true);
        pill.addView(label);
        return new PillViews(pill, grip, badgeContainer, liveDot, label, bg);
    }

    /** 2×3 微点阵拖动把手，直观提示悬浮按钮可拖动。 */
    private static final class GripDotsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius;

        GripDotsView(Context ctx, float density) {
            super(ctx);
            paint.setColor(0x66FFFFFF);
            radius = Math.max(1.2f, 1.35f * density);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float[] xs = {w * 0.28f, w * 0.72f};
            float[] ys = {h * 0.20f, h * 0.50f, h * 0.80f};
            for (float x : xs) {
                for (float y : ys) {
                    canvas.drawCircle(x, y, radius, paint);
                }
            }
        }
    }

    /** 强制按当前子视图可见性重新测量尺寸，避免收起/展开瞬间用到旧布局宽度。 */
    private static int[] remeasureSize(View v) {
        if (v == null) {
            return null;
        }
        try {
            v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int w = v.getMeasuredWidth();
            int h = v.getMeasuredHeight();
            if (w > 0 && h > 0) {
                return new int[]{w, h};
            }
        } catch (Throwable ignored) {
        }
        int w = v.getWidth();
        int h = v.getHeight();
        return (w > 0 && h > 0) ? new int[]{w, h} : null;
    }

    public static void hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(CarUpReturnBall::hide);
            return;
        }
        cancelAnimationsAndTimers();
        View v = ball;
        ball = null;
        activeStatusDot = null;
        Context ctx = appCtx;
        if (v == null || ctx == null) {
            return;
        }
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                wm.removeView(v);
            }
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "return ball removed");
    }

    /** 返回红旗车联统一宿主 Activity。 */
    private static void openCarUp(Context app) {
        String component = "com.shilapi.xcertplay.CarPlayHostActivity";
        try {
            Intent i = new Intent();
            i.setClassName(app, component);
            i.addFlags(FLAGS_LAUNCH);
            app.startActivity(i);
            Log.i(TAG, "return ball clicked -> " + component);
        } catch (Throwable t) {
            Log.w(TAG, "open failed: " + t.getClass().getSimpleName());
        }
    }
}
