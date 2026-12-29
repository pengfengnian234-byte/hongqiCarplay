package com.carup.car.ultra;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 多页仪表浮窗（6 页）。
 *
 * 分层：TextureView（手机 111 视频画布，永远垫底）→ 页层（P1-P5 不透明数据页，
 * P6 MapsMedia 透明直通视频）→ 页码指示。
 * 交互：单指拖动 / 双指缩放 / 双击切窗体大小档 / 水平滑动切页。
 * 主题：UltraClusterTheme（ultra_theme.json 可编辑）。
 */
public final class UltraClusterWindow {
    private static final String TAG = "CARUP-ULTRA-BRIDGE";
    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static final int STREAM_CLUSTER = 0x6f;
    private static final float ASPECT = 720f / 1280f;
    private static final float[] SIZE_STEPS = {0.5f, 0.7f, 0.34f};
    private static final int PAGE_COUNT = 5;
    private static final String[] PAGE_MODES =
            {"livi.clusterFull", "livi.navFull", "livi.navMini", "info", "opultra"};
    private static final String[] PAGE_NAMES =
            {"地图+仪表", "仪表+导航", "小导航", "车辆状态", "仪表娱乐"};
    /** 官方 MapsMedia 界面叠加层(地图流垫底+顶部信息条+仪表药丸)。 */
    private static MapsMediaOverlayView mapsMediaPage;
    /** 本地车辆仪表页（UltraDashboardView, 整车图+门态+全部车辆卡）。 */
    private static UltraDashboardView ultraDashPage;
    /** 官方 Ultra 皮肤页（UltraThemeSkinView, 7 形态长按循环, P1 首页）。 */
    private static UltraThemeSkinView skinPage;
    /** 全局门态告警浮层 (任一界面下门/盖未关即显示)。 */
    private static UltraVehicleAlertView vehicleAlertView;
    /** OP-Ultra 形态仪表娱乐页（透明底透出 111 地图流）。 */
    private static OpUltraDashboardView opUltraPage;

    private static View panel;
    private static TextureView textureView;
    private static FrameLayout pageLayer;
    private static final List<View> pages = new ArrayList<>();
    private static TextView pageIndicator;
    private static int currentPage;

    // P1 组件
    private static android.view.View merchantGauge;
    private static android.view.View merchantNavGauge;
    private static UltraGaugeView gaugeView;
    private static UltraGaugeView rpmGaugeView;
    // P2/P3/P4/P5
    private static UltraClusterPages.SignalPageView vehiclePage;
    private static UltraClusterPages.SignalPageView hvacPage;
    private static UltraClusterPages.DigitalPageView digitalPage;
    private static UltraClusterPages.TirePageView tirePage;
    private static UltraClusterPages.MediaPageView mediaPage;

    private static WindowManager.LayoutParams layoutParams;
    /** 桥先于窗口就绪时缓存的数据。 */
    private static Map<String, Object> pendingGeometry;
    private static Map<String, Object> pendingRpmGeometry;
    private static com.carup.car.ultra.UltraVehicleState pendingState;

    /** 实时切换物理仪表布局（4 种模式持久化 + 活跃仪表立即生效）。 */
    public static void applyClusterLayout(Context ctx, String mode) {
        MerchantUi.saveLayout(ctx, mode);
        final int themeIdx = MerchantUi.getSavedThemeIndex(ctx);
        MAIN.post(() -> {
            try {
                UltraMerchantPresentation p = presentation;
                if (p != null) {
                    p.applyLayoutAndTheme(mode, themeIdx);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /** 实时切换物理仪表主题配色（8 套官方色持久化 + 活跃仪表立即生效）。 */
    public static void applyClusterTheme(Context ctx, int idx) {
        MerchantUi.saveThemeIndex(ctx, idx);
        final String layout = MerchantUi.getSavedLayout(ctx);
        MAIN.post(() -> {
            try {
                UltraMerchantPresentation p = presentation;
                if (p != null) {
                    p.applyLayoutAndTheme(layout, idx);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public static int[] presentationSize() {
        UltraMerchantPresentation p = presentation;
        if (p != null) {
            return new int[]{p.getPhysicalWidth(), p.getPhysicalHeight()};
        }
        return new int[]{1920, 720};
    }

    /** 当前宿主 Activity（WL36 自愈等模块用）。 */
    public static Activity currentActivity() {
        return lastActivity == null ? null : lastActivity.get();
    }

    /** 投屏开关：111 流投到仪表区域（当前恒开，设置入口已删除）。 */
    private static volatile boolean projectionEnabled = true;
    private static volatile boolean carSdkPropsDiscovered;

    private UltraClusterWindow() {
    }

    /** attachSurface 钩子调用（主线程）；返回仪表流专用 Surface 或 null（回退原逻辑）。
     * 普通模式也返回"黑洞 surface"（1px 隐藏 TextureView）——跑过 Ultra 后
     *  iPhone 缓存双屏能力，普通会话也推 111 流；原生回退分支（cluster_map_enabled=false）
     *  会把 111 流解码到主屏同一 surface → 仪表视频叠画主屏左栏（电量/小车/铃铛"叠压"
     *  的真身）。黑洞让 111 流在任何模式下都不落主屏。 */
    /**
     * 2026-11-29: 自定义仪表页面（CarPlay 里那 6 页）已按用户要求删除。
     * 保留 1×1 黑洞 surface 消费 111 仪表流——否则 111 会解码到主屏同一
     * surface，叠画在 CarPlay 左栏上。
     */
    private static final boolean CUSTOM_CLUSTER_ENABLED = false;
    /**
     * 2026-11-29: 恢复参照实现形态——物理仪表屏 Presentation（111 地图流垫底 +
     * gx1 clusterFull 仪表层 + 媒体信息）。配合设置页「仪表全屏」V14 使用；
     * 中控屏上那 6 页自定义仪表浮窗仍然保持删除状态。
     */
    private static final boolean MERCHANT_CLUSTER_ENABLED = true;

    public static Surface surface(Activity activity) {
        if (activity == null) {
            return null;
        }
        if (!com.carup.car.hs5.Hs5DevicePolicy.shouldEnableUltraCluster(activity)
                || !com.carup.car.hs5.Hs5DevicePolicy.isClusterEnabled(activity)) {
            return null;
        }
        // attachSurface 可能来自媒体线程：窗口操作一律回主线程；已有可用
        // Presentation Surface 可直接返回（Surface 引用本身线程安全）。
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    prepare(activity);
                }
            });
            Surface ready = presentationSurface;
            return (ready != null && ready.isValid()) ? ready : null;
        }
        lastActivity = new WeakReference<>(activity);
        appContext = activity.getApplicationContext();
        // 注入 Livi 车辆参数（参照实现 gf 构造时 new sx1(ctx)，gf.java:54）。
        VehicleDataHub.setLiviSettings(LiviVehicleSettings.load(appContext));
        if (!CUSTOM_CLUSTER_ENABLED) {
            if (MERCHANT_CLUSTER_ENABLED && projectionEnabled) {
                try {
                    // 参照实现 vt3：Presentation 已建立但 TextureView 尚未就绪时不能返回
                    // null（attachSurface 会退回主屏 surface → 111 叠画中控）。
                    // 未就绪先落黑洞消费 111，presentation 首帧后自行 push 切换。
                    if (ensurePresentation(activity)) {
                        Surface ps = presentationSurface;
                        if (ps != null && ps.isValid()) {
                            return ps;
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "merchant presentation failed: " + t.getClass().getSimpleName());
                }
            }
            // 参照实现 vt3：副屏 Surface 未就绪时不挂 111（不做 1×1 黑洞）。
            // ALT 流没有 Surface 时解码器不会被创建，帧直接丢弃，不会回退主屏。
            Log.i(TAG, "cluster surface not ready; 111 attach skipped (merchant semantics)");
            return null;
        }
        // 投屏开关——关闭时返回 null（恢复原厂仪表显示真实数据）
        if (!projectionEnabled) {
            return null;
        }
        try {
            // 方案 A——STANDARD 与 ULTRA 双模式都挂仪表（自定义仪表
            // +111 视频与模式无关）。Ultra 专属注入(温控/牺牲 display/vspi)仍由
            // UltraClusterGate/UltraInfoInjector 内部的 probeEnabled 门控按模式区分。
            // 物理仪表屏优先（参照实现形态）——枚举到非默认 Display 且尺寸像仪表屏
            if (ensurePresentation(activity)) {
                return presentationSurface;
            }
            if (panel == null || panel.getWindowToken() == null) {
                attach(activity);
            }
            return current;
        } catch (Throwable t) {
            Log.w(TAG, "cluster window surface failed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /** 仅消费 111 流：2×2 透明浮窗放在屏幕外，不建任何页面/仪表屏 Presentation。 */
    private static synchronized void attachBlackHole(final Activity activity) {
        if (panel != null && panel.getWindowToken() != null) {
            return;
        }
        textureView = new TextureView(activity);
        textureView.setOpaque(false);
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                st.setDefaultBufferSize(2, 2);
                final Surface s = new Surface(st);
                current = s;
                stallRepushed = false;
                st.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
                    @Override
                    public void onFrameAvailable(SurfaceTexture t) {
                        lastFrameMs = android.os.SystemClock.uptimeMillis();
                        stallRepushed = false;
                    }
                });
                push(s);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                current = null;
                stallRepushed = false;
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
                frameUpdates++;
                lastFrameMs = android.os.SystemClock.uptimeMillis();
                stallRepushed = false;
            }
        });
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(Color.TRANSPARENT);
        root.addView(textureView, new FrameLayout.LayoutParams(2, 2));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
        lp.token = activity.getWindow().getDecorView().getWindowToken();
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.width = 2;
        lp.height = 2;
        lp.x = -4;
        lp.y = -4;
        activity.getWindowManager().addView(root, lp);
        panel = root;
        Log.i(TAG, "custom cluster UI disabled; black-hole surface attached");
    }

    // ---------------- 物理仪表屏 Presentation（参照实现形态） ----------------
    // volatile: createAirPlayConfig 可能在非主线程读取 hasClusterPresentation()。
    private static volatile UltraMerchantPresentation presentation;
    private static volatile Surface presentationSurface;
    private static int presentationDisplayId = -1;

    /** 参照实现 vt3.U 在显示变化时会重跑；这里监听 DisplayManager，仪表 Display
     *  晚出现/热插拔/分辨率变化时重建 Presentation，避免原车皮肤下仪表区一直空。 */
    private static android.hardware.display.DisplayManager sDm;
    private static android.hardware.display.DisplayManager.DisplayListener sDisplayListener;

    private static void ensureDisplayListener(android.content.Context ctx) {
        if (ctx == null || sDisplayListener != null) {
            return;
        }
        try {
            final android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) {
                return;
            }
            android.hardware.display.DisplayManager.DisplayListener listener =
                    new android.hardware.display.DisplayManager.DisplayListener() {
                        @Override
                        public void onDisplayAdded(int displayId) {
                            retryPrepare("display added " + displayId);
                        }

                        @Override
                        public void onDisplayChanged(int displayId) {
                            retryPrepare("display changed " + displayId);
                        }

                        @Override
                        public void onDisplayRemoved(int displayId) {
                            if (displayId == presentationDisplayId) {
                                Log.i(TAG, "cluster display removed: " + displayId);
                                hide();
                                retryPrepare("display removed " + displayId);
                            }
                        }
                    };
            dm.registerDisplayListener(listener, MAIN);
            sDm = dm;
            sDisplayListener = listener;
            Log.i(TAG, "display listener registered");
        } catch (Throwable t) {
            Log.w(TAG, "display listener register failed: " + t.getClass().getSimpleName());
        }
    }

    private static void retryPrepare(final String reason) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                Activity a = lastActivity == null ? null : lastActivity.get();
                if (a == null) {
                    return;
                }
                Log.i(TAG, "retry cluster presentation: " + reason);
                prepare(a);
            }
        });
    }

    /** 参照实现 CarPlayHostActivity.onCreate → vt3.U 同款：宿主启动即建立仪表 Presentation，
     *  早于 createAirPlayConfig/111 请求，保证仪表屏先就绪（避免首帧丢失/回退主屏）。 */
    public static void prepare(Activity activity) {
        if (activity == null || activity.isFinishing()
                || (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) {
            return;
        }
        try {
            if (!com.carup.car.hs5.Hs5DevicePolicy.shouldEnableUltraCluster(activity)
                    || !com.carup.car.hs5.Hs5DevicePolicy.isClusterEnabled(activity)) {
                return;
            }
            lastActivity = new WeakReference<>(activity);
            appContext = activity.getApplicationContext();
            VehicleDataHub.setLiviSettings(LiviVehicleSettings.load(appContext));
            ensureDisplayListener(activity);
            if (ensurePresentation(activity)) {
                Log.i(TAG, "eager cluster presentation ready");
            }
        } catch (Throwable t) {
            Log.w(TAG, "eager cluster prepare failed: " + t.getClass().getSimpleName());
        }
    }

    /** 111 配置门禁用：是否已在物理仪表副屏建立 Presentation（参照实现 l1 != null 同义）。 */
    public static boolean hasClusterPresentation() {
        return presentation != null;
    }

    /**
     * 非阻塞检测是否存在可用的独立仪表副屏候选，不创建 Presentation 窗口。
     * 用于开屏动画期间提前构造流配置，窗口实体本身仍在开屏结束后由 {@link #prepare(Activity)} 建立。
     */
    public static boolean hasClusterDisplayCandidate(Context ctx) {
        return findClusterDisplay(ctx) != null || presentation != null;
    }

    /**
     * 仪表副屏候选的物理模式尺寸（宽高都取偶数——H.264 宏块要求，1030x509 → 1030x508）。
     * 没有候选返回 null。判定标准与 {@link #hasClusterDisplayCandidate(Context)} 完全同源。
     *
     * 用途：/info 与仪表窗口排版共用的声明尺寸（见 {@link #declaredClusterSize(Context)}）。
     * 这是 v2 为「未刷 V14 的车也想满窗」做的默认，不是商家的默认值：商家 cluster_size_override
     * 默认与留空都是 1920×720（CarPlayHostActivity.java:3655-3660）；ia.java:1987 那句提示说的是
     * 「系统上报的副屏尺寸可能是旧值，填实际像素覆盖它」，不是让人默认上报系统值。
     * 声明 = 物理实际尺寸时手机按真实宽高比出图，仪表窗口排版按同一个尺寸 1:1 铺满；
     * V14 车物理就是 1920x720，行为不变。
     */
    public static int[] candidatePhysicalSize(Context ctx) {
        android.view.Display d = findClusterDisplay(ctx);
        if (d == null && presentation != null) {
            d = presentation.getDisplay();
        }
        if (d == null) {
            return null;
        }
        try {
            android.view.Display.Mode mode = d.getMode();
            if (mode == null || mode.getPhysicalWidth() <= 0 || mode.getPhysicalHeight() <= 0) {
                return null;
            }
            return new int[]{mode.getPhysicalWidth() & ~1, mode.getPhysicalHeight() & ~1};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 有物理仪表副屏时，声明给手机的仪表像素尺寸——/info（CarPlayHostActivity）与仪表窗口排版
     * （UltraMerchantPresentation → MerchantClusterHostLayout）共用的唯一来源：两边必须用同一个值，
     * 否则手机按一个尺寸出图、本地按另一个尺寸裁剪。
     * = {@link #candidatePhysicalSize(Context)}，取不到回落 1920×720。
     *
     * 注意：这不是商家的默认值（商家 cluster_size_override 默认与留空都是 1920×720，
     * CarPlayHostActivity.java:3655-3660）。v2 在未刷 V14 的车上默认声明物理实际尺寸，
     * 是为了不刷 V14 也让手机按真实宽高比出图；要回到商家默认写 cluster_size_override=1920x720。
     */
    public static int[] declaredClusterSize(Context ctx) {
        return declaredClusterSize(ctx, null);
    }

    /**
     * 同上；取不到候选副屏时用 {@code fallback}（仪表窗口自己的 Display）的物理模式尺寸兜底，
     * 仍然取不到才回落 1920×720。
     */
    static int[] declaredClusterSize(Context ctx, android.view.Display fallback) {
        if (ctx != null && com.carup.car.hs5.Hs5DevicePolicy.hasExplicitClusterSizeOverride(ctx)) {
            // 与 CarPlayHostActivity 第一个分支同值：手填了 cluster_size_override 就按它声明、按它排版。
            return com.carup.car.hs5.Hs5DevicePolicy.resolveClusterSize(ctx, true);
        }
        boolean ultraActive = ctx != null && UltraClusterGate.stickyOrSession(ctx);
        int[] ultraCanvas = ultraActive ? UltraInfoInjector.themeClusterCanvasSize(ctx) : null;
        int[] physicalSize = candidatePhysicalSize(ctx);
        if (physicalSize == null && fallback != null) {
            physicalSize = evenDisplaySize(fallback);
        }
        return resolveDeclaredClusterSize(ultraActive, ultraCanvas, physicalSize);
    }

    /**
     * 仪表声明像素尺寸决议：
     * - CarPlay Ultra（uiSync）：必须使用主题包 Cluster_Display 画布尺寸（1920×720），避免 iPhone 按 1920×720
     *   坐标排布却被 1030×508 视频流裁成左上角（车标/道路掉出视野、双表盘地图错位到右下角）；
     * - 普通 CarPlay：无主题包固定画布约束，继续上报物理副屏实际尺寸（未刷 V14 车机 1030×508，1:1 渲染）。
     */
    static int[] resolveDeclaredClusterSize(boolean ultraActive, int[] ultraCanvas, int[] physicalSize) {
        if (ultraActive) {
            if (ultraCanvas != null && ultraCanvas.length == 2 && ultraCanvas[0] > 0 && ultraCanvas[1] > 0) {
                return new int[]{ultraCanvas[0] & ~1, ultraCanvas[1] & ~1};
            }
            return new int[]{1920, 720};
        }
        return physicalSize != null ? physicalSize : new int[]{1920, 720};
    }

    /** Display 的物理模式尺寸，宽高都取偶数（H.264 宏块要求）；读不到返回 null。 */
    private static int[] evenDisplaySize(android.view.Display d) {
        try {
            android.view.Display.Mode mode = d.getMode();
            if (mode == null || mode.getPhysicalWidth() <= 0 || mode.getPhysicalHeight() <= 0) {
                return null;
            }
            return new int[]{mode.getPhysicalWidth() & ~1, mode.getPhysicalHeight() & ~1};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** hasClusterDisplayCandidate / candidatePhysicalSize / ensurePresentation 共用的两轮候选扫描. */
    private static android.view.Display findClusterDisplay(Context ctx) {
        if (ctx == null || !com.carup.car.hs5.Hs5DevicePolicy.isClusterEnabled(ctx)) {
            return null;
        }
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) {
                return null;
            }
            android.view.Display[] all = dm.getDisplays();
            for (int pass = 0; pass < 2; pass++) {
                for (android.view.Display d : all) {
                    if (d == null || d.getDisplayId() == android.view.Display.DEFAULT_DISPLAY) {
                        continue;
                    }
                    android.view.Display.Mode mode = d.getMode();
                    if (mode == null || mode.getPhysicalWidth() <= 0 || mode.getPhysicalHeight() <= 0) {
                        continue;
                    }
                    String dname = d.getName() == null ? "" : d.getName().toLowerCase(java.util.Locale.ROOT);
                    boolean named = dname.contains("cluster") || dname.contains("instrument")
                            || dname.contains("hud");
                    boolean ownContent = (d.getFlags() & 0x8) != 0;
                    if ((pass == 0 && named) || (pass == 1 && ownContent)) {
                        return d;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 枚举仪表屏候选（非默认 Display，宽高比像仪表条/横屏，非 Overlay 虚拟镜像）。
     *  参照实现 vt3.u()（getDisplays 过滤）同思路。找到则建 Presentation 并隐藏中控浮窗。 */
    private static boolean ensurePresentation(Activity activity) {
        if (!com.carup.car.hs5.Hs5DevicePolicy.isClusterEnabled(activity)) {
            return false; // 参照实现 cluster_enabled=false：完全不建仪表窗
        }
        if (presentation != null) {
            // 若副屏已变更（例如平板切换模拟辅助屏分辨率或重建 displayId），重建 Presentation 以匹配最新尺寸
            android.view.Display live = findClusterDisplay(activity);
            android.view.Display cur = presentation.getDisplay();
            boolean sameDisplay = live != null && cur != null
                    && live.getDisplayId() == cur.getDisplayId()
                    && live.getMode() != null && cur.getMode() != null
                    && live.getMode().getPhysicalWidth() == cur.getMode().getPhysicalWidth()
                    && live.getMode().getPhysicalHeight() == cur.getMode().getPhysicalHeight();
            if (sameDisplay && presentation.isShowing()) {
                return true;
            }
            try {
                presentation.dismiss();
            } catch (Throwable ignored) {
            }
            presentation = null;
            presentationDisplayId = -1;
            presentationSurface = null;
        }
        // WindowManager/Presentation 必须在主线程操作；attachSurface 可能在
        // 媒体线程回调，此处兜底转到主线程建窗，本次调用先让黑洞消费 111。
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    prepare(activity);
                }
            });
            return false;
        }
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            activity.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) {
                return false;
            }
            android.view.Display[] all = dm.getDisplays();
            android.view.Display chosen = null;
            // 参照实现 vt3.U 逐条同构：遍历全部 Display，跳过 displayId 0 / mode 为空 /
            // 尺寸非正；第一轮按名称 cluster/instrument/hud（ja0.a）匹配，
            // 第二轮回退 FLAG_PRESENTATION(0x8)，不要求横屏/宽屏。
            for (int pass = 0; pass < 2 && chosen == null; pass++) {
                for (android.view.Display d : all) {
                    if (d == null || d.getDisplayId() == android.view.Display.DEFAULT_DISPLAY) {
                        continue;
                    }
                    android.view.Display.Mode mode = d.getMode();
                    if (mode == null) {
                        continue;
                    }
                    int w = mode.getPhysicalWidth();
                    int h = mode.getPhysicalHeight();
                    if (w <= 0 || h <= 0) {
                        continue;
                    }
                    String dname = d.getName() == null ? "" : d.getName().toLowerCase(java.util.Locale.ROOT);
                    boolean named = dname.contains("cluster") || dname.contains("instrument")
                            || dname.contains("hud");
                    boolean ownContent = (d.getFlags() & 0x8) != 0;
                    if (pass == 0) {
                        Log.i(TAG, "display candidate id=" + d.getDisplayId()
                                + " name=" + d.getName() + " " + w + "x" + h
                                + " flags=0x" + Integer.toHexString(d.getFlags())
                                + " named=" + named + " ownContent=" + ownContent);
                    }
                    if ((pass == 0 && named) || (pass == 1 && ownContent)) {
                        chosen = d;
                        break;
                    }
                }
            }
            if (chosen != null) {
                int w = chosen.getMode().getPhysicalWidth();
                int h = chosen.getMode().getPhysicalHeight();
                presentationDisplayId = chosen.getDisplayId();
                // 先本地建 + show() 成功后才发布到静态字段——否则 show()
                // 抛异常时 presentation 已非空，后续 ensurePresentation 直接
                // 返回 true（hasClusterPresentation 也为 true），111 声明了却
                // 没有可用窗口，且再也不会重试。
                UltraMerchantPresentation created =
                        new UltraMerchantPresentation(activity, chosen, 0);
                try {
                    created.show();
                } catch (IllegalArgumentException windowTypeMismatch) {
                    // Android 14+ 校验 Window Context 类型（Presentation=2037）与 LayoutParams.type 必须一致：
                    // 参照实现 vt3.q() 在 canDrawOverlays 时把 type 改成 2038，在 API 34+ 会让 show() 抛
                    // "Window Context's window type is 2037, while LayoutParams' type is set to 2038"。
                    // 此时退回 Presentation 默认类型 2037 再 show 一次，保证仪表窗口/111 声明不被跳过。
                    Log.w(TAG, "cluster presentation show failed with custom window type; retrying default type",
                            windowTypeMismatch);
                    android.view.Window wnd = created.getWindow();
                    if (wnd != null) {
                        android.view.WindowManager.LayoutParams lp = wnd.getAttributes();
                        if (lp != null) {
                            lp.type = 2037; // TYPE_PRESENTATION（隐藏常量）
                            wnd.setAttributes(lp);
                        }
                    }
                    created.show();
                }
                presentation = created;
                startTopGuard(activity);
                View p = panel;
                if (p != null) {
                    try {
                        activity.getWindowManager().removeView(p);
                    } catch (Throwable ignored) {
                    }
                    panel = null;
                }
                Log.i(TAG, "cluster presentation shown on display " + presentationDisplayId
                        + " " + w + "x" + h + " (" + chosen.getName() + ")");
                return true;
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "presentation probe failed: " + t);
            return false;
        }
    }

    private static volatile android.os.Handler topGuardHandler;
    private static volatile boolean topGuardBusy;
    private static final java.util.regex.Pattern TG_HAS_SURFACE =
            java.util.regex.Pattern.compile("\\bmHasSurface=true\\b");
    private static final java.util.regex.Pattern TG_ON_SCREEN =
            java.util.regex.Pattern.compile("\\bisOnScreen=true\\b");
    private static final java.util.regex.Pattern TG_HIDDEN =
            java.util.regex.Pattern.compile("\\bisVisible=false\\b|\\bmViewVisibility=0x[48]\\b|\\balpha=0(?:\\.0+)?(?:\\s|$)");

    private static final Runnable TOP_GUARD_TICK = new Runnable() {
        @Override
        public void run() {
            final Activity activity = lastActivity.get();
            final UltraMerchantPresentation pres = presentation;
            final Surface surf = presentationSurface;
            final int dispId = presentationDisplayId;
            if (activity == null || activity.isFinishing() || activity.isDestroyed()
                    || pres == null || !pres.isShowing()) {
                return;
            }
            if (topGuardBusy) {
                android.os.Handler h = topGuardHandler;
                if (h != null) h.postDelayed(this, 5000L);
                return;
            }
            topGuardBusy = true;
            final String pkg = activity.getPackageName();
            final java.util.regex.Pattern dispPat =
                    java.util.regex.Pattern.compile("\\bmDisplayId=" + dispId + "\\b");
            Thread t = new Thread(() -> {
                String occluding = null;
                Process proc = null;
                try {
                    proc = new ProcessBuilder("dumpsys", "window", "windows")
                            .redirectErrorStream(true).start();
                    java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                    try (java.io.InputStream in = proc.getInputStream()) {
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            if (baos.size() < 512 * 1024) {
                                baos.write(buf, 0, Math.min(n, 512 * 1024 - baos.size()));
                            }
                        }
                    }
                    proc.waitFor(2L, java.util.concurrent.TimeUnit.SECONDS);
                    String out = new String(baos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                    String[] chunks = out.split("\n  Window #");
                    java.util.List<String> visibleWindows = new java.util.ArrayList<>();
                    for (int i = 1; i < chunks.length; i++) {
                        String chunk = chunks[i];
                        if (!dispPat.matcher(chunk).find()
                                || !TG_HAS_SURFACE.matcher(chunk).find()
                                || !TG_ON_SCREEN.matcher(chunk).find()
                                || TG_HIDDEN.matcher(chunk).find()) {
                            continue;
                        }
                        String title = "";
                        int wStart = chunk.indexOf("Window{");
                        if (wStart >= 0) {
                            int lineEnd = chunk.indexOf('\n', wStart);
                            String wLine = lineEnd >= 0 ? chunk.substring(wStart, lineEnd) : chunk.substring(wStart);
                            int closeBrace = wLine.indexOf('}');
                            title = closeBrace > 7 ? wLine.substring(7, closeBrace) : wLine.substring(7);
                        }
                        visibleWindows.add(title);
                    }
                    int ourIdx = -1;
                    for (int i = 0; i < visibleWindows.size(); i++) {
                        String name = visibleWindows.get(i);
                        if (name.contains(pkg) || name.contains("com.shilapi.xcertplay")) {
                            ourIdx = i;
                            break;
                        }
                    }
                    if (ourIdx > 0) {
                        for (int i = 0; i < ourIdx; i++) {
                            String above = visibleWindows.get(i).trim();
                            if (!above.isEmpty()) {
                                occluding = above;
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (proc != null) {
                        try { proc.destroyForcibly(); } catch (Throwable ignored) {}
                    }
                }
                final String found = occluding;
                MAIN.post(() -> {
                    topGuardBusy = false;
                    if (activity.isFinishing() || activity.isDestroyed()
                            || presentation != pres || presentationSurface != surf || !pres.isShowing()) {
                        return;
                    }
                    if (found != null) {
                        String clipped = found.length() > 48 ? found.substring(0, 48) : found;
                        Log.i(TAG, "top guard：副屏被压住（" + clipped + "）");
                        try {
                            pres.bumpToTop();
                        } catch (Throwable ignored) {
                        }
                    }
                    android.os.Handler h = topGuardHandler;
                    if (h != null) {
                        h.removeCallbacks(TOP_GUARD_TICK);
                        h.postDelayed(TOP_GUARD_TICK, 5000L);
                    }
                });
            }, "cluster-top-guard");
            t.setDaemon(true);
            t.start();
        }
    };

    /** 22hs5play cluster-top-guard: 周期保活物理仪表副屏顶层展示。 */
    private static void startTopGuard(Activity activity) {
        try {
            if (!com.carup.car.panel.Hs5FirmwareCheck.detect(activity).isHs5SosCapable) {
                return;
            }
            if (topGuardHandler == null) {
                topGuardHandler = new android.os.Handler(android.os.Looper.getMainLooper());
            }
            topGuardHandler.removeCallbacks(TOP_GUARD_TICK);
            topGuardHandler.postDelayed(TOP_GUARD_TICK, 5000L);
        } catch (Throwable ignored) {
        }
    }

    /** Presentation Surface destroyed -> clear via Hs5SessionState callback. */
    public static void clearPresentationSurface(Surface s) {
        if (s == null) {
            return;
        }
        if (presentationSurface == s) {
            presentationSurface = null;
            com.carup.car.hs5.Hs5SessionState.setClusterPresentationSurface(null);
            Log.i(TAG, "cluster clearSurface(" + STREAM_CLUSTER + ") dispatched via Hs5SessionState");
        }
    }

    /** Presentation Surface ready -> notify CarPlayHostActivity via Hs5SessionState callback. */
    public static void pushPresentationSurface(Surface s) {
        presentationSurface = s;
        com.carup.car.hs5.Hs5SessionState.setClusterPresentationSurface(s);
        if (s != null) {
            Log.i(TAG, "cluster setSurface(" + STREAM_CLUSTER + ") dispatched via Hs5SessionState");
        }
    }

    private static synchronized void attach(final Activity activity) {
        if (panel != null && panel.getWindowToken() != null) {
            return;
        }
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int w = Math.round(screenW * SIZE_STEPS[sizeIndex]);
        int h = Math.round(w * ASPECT);

        final UltraClusterTheme theme = UltraClusterTheme.load(activity);
        UltraClusterTheme.ensureTemplate(activity);
        UltraThemePageView.extractFromAssets(activity);

        // 回退 SurfaceView→TextureView——SurfaceView 的硬件合成只适用于
        // 全屏 Activity 形态；在 WindowManager 浮窗里会打穿窗口（黑色 hole 盖住
        // gx1 页面，且 setZOrderMediaOverlay 的 Z 序语义对浮窗不生效）。
        // 流畅度由 60fps 解锁（无持久锁）+720p+watchdog 3s+热路径日志清理承担。
        textureView = new TextureView(activity);
        // 首帧前必须透明——TextureView 默认 isOpaque=true 会以不透明
        // 背景（白底）盖住整个浮窗，与 gx1 页面重叠（用户实测首屏重叠、切页 relayout
        // 后才正常）。等首帧到达再切 opaque，视频区域才有正确底。
        textureView.setOpaque(false);
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                final Surface s = new Surface(st);
                current = s;
                stallRepushed = false;
                Log.i(TAG, "cluster window texture available " + width + "x" + height);
                push(s);
                // 首帧时序修复——push 时 111 解码器/sink 可能尚未就绪，
                // 首帧丢失后只能靠用户切页触发 relayout 才出画（实测现象）。
                // 延迟二次 push 让 sink 完成绑定后重新消费 Surface。
                st.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
                    @Override
                    public void onFrameAvailable(SurfaceTexture t) {
                        lastFrameMs = android.os.SystemClock.uptimeMillis();
                        stallRepushed = false;
                    }
                });
                textureView.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (current != null && current.isValid()) {
                            Log.i(TAG, "cluster delayed re-push surface (first-frame guard)");
                            push(s);
                        }
                    }
                }, 300L);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                push(current);
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                current = null;
                stallRepushed = false;
                Log.i(TAG, "cluster window texture destroyed");
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
                frameUpdates++;
                lastFrameMs = android.os.SystemClock.uptimeMillis();
                stallRepushed = false;
                // 首帧到达后才允许不透明（视频覆盖视频区，页面其余部分仍正常）
                if (frameUpdates == 1 && textureView != null) {
                    textureView.setOpaque(true);
                }
            }
        });

        final FrameLayout root = new FrameLayout(activity) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                // 恢复 v302 语义——root 直接管手势（滑动切页/拖动/缩放）。
                // v322 起改成"先派发给孩子"后，pageLayer 内 gx1 参照实现视图消费一切
                // 触摸（历史 bug），handleTouch 永远轮空=切页失效。v302 实证直接
                // 接管是可用的；页面切换本就靠手势而非子按钮。
                handleTouch(activity, ev);
                return true;
            }
        };
        root.setBackgroundColor(Color.BLACK);
        // TextureView 先加底层：手机仪表地图画布（1920x720 超宽条流
        // 起 letterbox——宽满/高按 720:1920 居中，上下留黑，避免 16:9 窗口拉伸压扁）
        FrameLayout.LayoutParams tvLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(w * (720f / 1280f)),
                Gravity.CENTER_VERTICAL);
        root.addView(textureView, tvLp);

        // ---- 页层 ----（gx1 渲染在上层，导航文字可见）
        pageLayer = new FrameLayout(activity);
        pages.clear();

        // 全页参照实现 gx1（每页一种布局模式）
        // P5 媒体页已删：184 日志定性手机不推 NowPlaying 曲目文本
        // （0x5001 只有播放状态/EA 标识/运营商帧；曲目仅渲染在主屏 110 视频流）
        merchantGauge = null;
        merchantNavGauge = null;
        opUltraPage = null;
        for (int i = 0; i < PAGE_COUNT; i++) {
            if ("opultra".equals(PAGE_MODES[i])) {
                // OP-Ultra 仪表娱乐页（本地自绘，不依赖 reference implementation dex）
                OpUltraDashboardView op = new OpUltraDashboardView(activity);
                pages.add(op);
                opUltraPage = op;
                continue;
            }
            if ("appleskin".equals(PAGE_MODES[i])) {
                // 官方 Ultra 皮肤页（UltraThemeSkinView, 矢量 DigiBand 默认,
                // 长按循环 7 形态: DigiBand/WithTicks/CenterGauge×2/DigiRing×2/Modular）
                UltraThemeSkinView skin = new UltraThemeSkinView(activity);
                skinPage = skin;
                pages.add(skin);
                continue;
            }
            if ("appleskin_map".equals(PAGE_MODES[i])) {
                // 官方 MapsMedia 界面（地图流垫底+顶部信息条+仪表药丸）
                MapsMediaOverlayView mm = new MapsMediaOverlayView(activity);
                mapsMediaPage = mm;
                pages.add(mm);
                continue;
            }
            if ("info".equals(PAGE_MODES[i]) || "tire".equals(PAGE_MODES[i])
                    || "media".equals(PAGE_MODES[i])) {
                // v388 备用: 自绘功能页（当前未挂,页面表已回 gx1 五页）
                com.carup.car.ultra.UltraClusterTheme pgTheme = theme;
                View page;
                if ("info".equals(PAGE_MODES[i])) {
                    page = new UltraClusterPages.SignalPageView(activity, pgTheme);
                } else if ("tire".equals(PAGE_MODES[i])) {
                    page = new UltraClusterPages.TirePageView(activity, pgTheme);
                } else {
                    page = new UltraClusterPages.MediaPageView(activity, pgTheme);
                }
                pages.add(page);
                continue;
            }
            android.view.View v = MerchantUi.createGaugeView(activity, PAGE_MODES[i]);
            if (v == null) {
                // 回退：自绘单表
                UltraGaugeView fallback = new UltraGaugeView(activity);
                fallback.applyTheme(theme);
                if (i == 3) {
                    // 回退路径与主路径（本文件 :1413-1420）一样读 LiviVehicleSettings 的量程，
                    // 不再读主题默认 8000 / 6500（UltraClusterTheme 的默认值不动）
                    LiviVehicleSettings liviRpm = VehicleDataHub.livi();
                    fallback.setRpmMode(true, liviRpm.redlineRpm, liviRpm.rpmMax);
                }
                pages.add(fallback);
                gaugeView = gaugeView == null ? fallback : gaugeView;
                Log.w(TAG, "P" + (i + 1) + " merchant view failed, fallback");
            } else {
                pages.add(v);
                if (i == 0) {
                    merchantGauge = v;
                } else if (i == 1) {
                    merchantNavGauge = v;
                }
            }
        }

        // 全部页面常驻布局树（VISIBLE + translationX 移出窗口）——
        // 旧 GONE/VISIBLE 切换每次触发 measure/layout 全树重排（gx1 视图树大，
        // 首帧 layout 数十 ms=切页卡顿真因）。改 translation 后切页只改一个
        // float，零重排；同时 gx1 需 VISIBLE 才跑内部动画（指针平滑）。
        // 初始即移出非首页（首帧叠加窗口期消除；宽度取 layoutParams）
        int initW = Math.round(screenW * SIZE_STEPS[sizeIndex]);
        for (int i = 0; i < pages.size(); i++) {
            View p = pages.get(i);
            p.setVisibility(View.VISIBLE);
            if (i != 0) {
                p.setTranslationX(initW);
            }
            pageLayer.addView(p, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        // gx1 底部圆点分页指示——j0=可选布局列表（gx1 onDraw 消费）
        java.util.List<String> layouts = java.util.Arrays.asList(PAGE_MODES);
        for (View p : pages) {
            try {
                p.getClass().getField("j0").set(p, layouts);
            } catch (Throwable ignored) {
            }
        }
        root.addView(pageLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 全局门态告警浮层 (最顶层, 任一界面下门/盖未关即显示)
        UltraVehicleAlertView alertView = new UltraVehicleAlertView(activity);
        alertView.setVisibility(View.GONE);
        vehicleAlertView = alertView;
        root.addView(alertView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 车辆客户端门态真值 → 浮层（3110 HQVehicleService tx76/103,3092 cabin HAL）
        UltraVehicleAlertView alertRef = alertView;
        UltraVehicleClient.setGlobalDoorListener(alertRef::setDoorState);
        QisiVehicleClient.setGlobalDoorListener(alertRef::setDoorState);

        // 页码指示
        int pad = Math.round(6f * activity.getResources().getDisplayMetrics().density);
        pageIndicator = new TextView(activity);
        pageIndicator.setTextColor(0xAAFFFFFF);
        pageIndicator.setTextSize(10f);
        FrameLayout.LayoutParams indicatorLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        indicatorLp.setMargins(pad, pad, pad, pad);
        root.addView(pageIndicator, indicatorLp);
        // v399 投屏按钮已删——仪表屏无触摸，按钮不可操作。
        // 投屏切换如需要应放在中控屏的 CarUp 设置页。

        layoutParams = new WindowManager.LayoutParams();
        // v334 的 TYPE_APPLICATION_OVERLAY 与 activity token 冲突
        //（BadTokenException，浮窗消失）。改 TYPE_APPLICATION_ATTACHED_DIALOG：
        // 依附宿主 Activity 的对话框窗口——触摸独立分发（不被 Activity 截收，
        // v333 的诊断实证），层级高于宿主窗口，且无需悬浮窗权限。
        layoutParams.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
        // 系统 log "token that is not a window"——activity 的
        // getWindow().getAttributes().token 是 ActivityRecord token（非 window），
        // 子窗口必须用 DecorView 的 ViewRootImpl W token。
        layoutParams.token = activity.getWindow().getDecorView().getWindowToken();
        layoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        layoutParams.width = w;
        layoutParams.height = h;
        // 上移浮窗避开 CarPlay 底部 dock（dock 高约 96dp + 边距）
        layoutParams.x = screenW - w - 24;
        // 平板模拟仪表保持原布局；车机实屏走
        // Presentation 路径不受此影响。
        int dockClearance = Math.round(120 * activity.getResources().getDisplayMetrics().density);
        layoutParams.y = activity.getResources().getDisplayMetrics().heightPixels - h - 48 - dockClearance;
        activity.getWindowManager().addView(root, layoutParams);
        panel = root;
        showPage(0);
        // 应用缓存
        if (pendingGeometry != null) {
            setGaugeGeometry(pendingGeometry, pendingRpmGeometry);
            pendingGeometry = null;
            pendingRpmGeometry = null;
        }
        if (pendingState != null) {
            applyState(pendingState);
        }
        Log.i(TAG, "cluster window attached " + w + "x" + h + " pages=" + PAGE_COUNT);
    }

    /** 内容页 + 主题布局背景（内容透明化让分区卡片透出）。 */
    private static FrameLayout wrapWithTheme(Activity activity, View content, int layoutIndex) {
        FrameLayout wrap = new FrameLayout(activity);
        UltraThemePageView bg = new UltraThemePageView(activity);
        bg.loadLayout(layoutIndex, false);
        wrap.addView(bg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.setBackgroundColor(Color.TRANSPARENT);
        wrap.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return wrap;
    }

    private static void showPage(int index) {
        // 首屏 P1+P5 重叠真因——showPage(0) 在 attach 的 addView 后立即
        // 调用，panel.getWidth()=0（layout 未完成）→ 全部页面 translationX=0 叠在
        // 首屏；切页后二次调用宽度已就绪才恢复（用户实测现象 100% 吻合）。改用
        // layoutParams.width（attach 时已定值 1400，不依赖 layout）。
        int w = layoutParams != null && layoutParams.width > 0
                ? layoutParams.width : 1080;
        // 缩放状态下偏移乘 scaleX（视觉宽度），否则放大后拼页
        float sx = panel != null ? panel.getScaleX() : 1f;
        float off = w * (sx != 0f ? sx : 1f);
        for (int i = 0; i < pages.size(); i++) {
            View p = pages.get(i);
            if (i == index) {
                // 切页平滑动画（200ms 减速曲线）——translation 已零重排，
                // 动画只是补间，开销可忽略；观感对齐原厂滑动。
                p.setVisibility(View.VISIBLE);
                p.animate().translationX(0).setDuration(200)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator())
                        .start();
            } else {
                p.animate().translationX(off).setDuration(200)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator())
                        .start();
            }
        }
        currentPage = index;
        // 新页立即补喂最近数据（feedAll 跳过 GONE 页的补齐）
        if (index < pages.size()) {
            try {
                java.util.Map<String, Object> last = lastFedData;
                if (last != null) {
                    MerchantUi.feed(pages.get(index), last);
                }
            } catch (Throwable ignored) {
            }
        }
        if (pageIndicator != null) {
            pageIndicator.setText((index + 1) + "/" + PAGE_COUNT
                    + " " + PAGE_NAMES[index] + " · 滑动切页");
        }
        // gx1 底部圆点高亮同步：k0=当前布局模式
        if (index < PAGE_MODES.length) {
            try {
                pages.get(index).getClass().getField("k0")
                        .set(pages.get(index), PAGE_MODES[index]);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void flipPage(int delta) {
        int next = (currentPage + delta + PAGE_COUNT) % PAGE_COUNT;
        showPage(next);
        Log.i(TAG, "cluster page -> " + PAGE_NAMES[next]);
    }

    // ---------------- 数据入口 ----------------

    /** 注入仪表几何（速度/转速）。 */
    public static void setGaugeGeometry(final Map<String, Object> speedGeo,
                                        final Map<String, Object> rpmGeo) {
        if (gaugeView == null) {
            pendingGeometry = speedGeo;
            pendingRpmGeometry = rpmGeo;
            return;
        }
        final UltraGaugeView v = gaugeView;
        final UltraGaugeView r = rpmGaugeView;
        try {
            v.post(new Runnable() {
                @Override
                public void run() {
                    if (speedGeo != null) {
                        v.setGeometry(speedGeo);
                    }
                    if (r != null && rpmGeo != null) {
                        r.setGeometry(rpmGeo);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 媒体页刷新（watchdog 3s 调一次，数据源 QisiMediaBridge 0x5001）。 */
    public static void updateMedia() {
        final UltraClusterPages.MediaPageView m = mediaPage;
        if (m == null) {
            return;
        }
        try {
            final String title = com.carup.car.media.QisiMediaBridge.mediaTitle();
            final String artist = com.carup.car.media.QisiMediaBridge.mediaArtist();
            m.post(new Runnable() {
                @Override
                public void run() {
                    m.update(title, artist);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static com.carup.car.ultra.UltraVehicleState lastState;
    private static String lastAppearance;

    /** 全量车辆状态（1s 一次，来自 UltraVehicleClient）。 */
    public static void setVehicleState(final com.carup.car.ultra.UltraVehicleState state) {
        if (state == null) {
            return;
        }
        lastState = state;
        if (gaugeView == null) {
            pendingState = state;
            return;
        }
        try {
            gaugeView.post(new Runnable() {
                @Override
                public void run() {
                    applyState(state);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void applyState(com.carup.car.ultra.UltraVehicleState state) {
        lastState = state;
        if (pages.isEmpty()) {
            return;
        }
        // 日夜切换（参照实现 bg.java:703 同款：直接赋 gx1.g0 后 invalidate）
        // 优先车辆 NIGHT_MODE 信号；无信号跟随系统深色模式（立即可用）
        String appearance = null;
        if (state != null && UltraVehicleState.has(state.nightMode)) {
            appearance = state.nightMode == 1 ? "dark" : "light";
        } else {
            // 手机 CarPlay 深色模式（AirPlaySession.pendingNightMode，手机
            // 经事件下发——比系统深色更准确：用户在手机上切 CarPlay 深色即时生效）
            appearance = carplayNightMode();
            if (appearance == null) {
                try {
                    Activity ctx = currentActivity();
                    if (ctx == null) {
                        return;
                    }
                    int uiMode = ctx.getResources().getConfiguration().uiMode
                            & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
                    appearance = uiMode == android.content.res.Configuration.UI_MODE_NIGHT_YES
                            ? "dark" : "light";
                } catch (Throwable ignored) {
                }
            }
        }
        // 无车辆 NIGHT_MODE 真值时恒 dark（系统 light 会导致 gx1 白底）；
        // 仅车辆明确下发白天信号才允许 light。
        if ((state == null || !UltraVehicleState.has(state.nightMode)) && !"dark".equals(appearance)) {
            appearance = "dark";
        }
        if (appearance != null && !appearance.equals(lastAppearance)) {
            lastAppearance = appearance;
            for (int i = 0; i < pages.size(); i++) {
                try {
                    pages.get(i).getClass().getField("g0").set(pages.get(i), appearance);
                } catch (Throwable ignored) {
                }
            }
        }
        // 统一从 VehicleDataHub 读取（applyState 时 Hub 已有最新快照）
        java.util.Map<String, Object> data = VehicleDataHub.get().c0();
        feedAll(data);
    }

    private static volatile java.util.Map<String, Object> lastFedData;

    private static void feedAll(java.util.Map<String, Object> data) {
        lastFedData = data;
        // 只喂当前可见页——watchdog 每秒喂 5 个 gx1(含 GONE 页)导致
        // 不可见页也在全量 invalidate 重绘，滑动切页时 5 个视图同时重绘掉帧
        // （"画面跟不上切换帧率"）。GONE 页跳过，切页时补喂一次当日数据。
        for (int i = 0; i < pages.size(); i++) {
            View p = pages.get(i);
            if (p.getVisibility() == View.VISIBLE) {
                MerchantUi.feed(p, data);
            }
        }
    }

    /** watchdog 3s tick：全页参照实现表盘持续喂数（真实值优先，否则演示）。 */
    public static void tickMerchant() {
        // CarUp v2 manages BT RFCOMM sockets directly in :shared CarPlayController
        // 2026-11-29: 参照实现形态物理仪表屏 Presentation 喂数 + 媒体信息
        try {
            if (presentation != null) {
                boolean demoNow = isDemoMode(appContext != null ? appContext
                        : (lastActivity == null ? null : lastActivity.get()));
                if (demoNow) {
                    VehicleDataHub.get().submitDemo();
                }
                presentation.tickOverlay(appContext);
            }
        } catch (Throwable ignored) {
        }
        if (pages.isEmpty()) {
            return;
        }
        // 运行时发现 VHAL 全部支持的属性 ID（一次性输出到日志）
        if (!carSdkPropsDiscovered) {
            carSdkPropsDiscovered = true;
            new Thread(() -> {
                if (com.carup.car.ultra.UltraCarSdkClient.ensureInit(
                        appContext != null ? appContext :
                        (lastActivity != null ? lastActivity.get() : null))) {
                    com.carup.car.ultra.UltraCarSdkClient.discoverAllProperties();
                }
            }, "CarUp-PropDiscover").start();
        }
        // DTC 通道（RpcManager 快照式）已删除——快照非实时,
        // 对"出问题立刻知道"无意义;故障感知以 tx 真值告警位+阈值推导为准
        // 故障灯+门态 → 浮层（v401 统一从数据单例读取——含演示/实车同一管道）
        UltraVehicleAlertView alertRef2 = vehicleAlertView;
        VehicleDataHub.Snapshot vs = VehicleDataHub.get().snapshot();
        if (alertRef2 != null && vs != null) {
            alertRef2.setLamps(vs.lamps);
            alertRef2.setDoorState(vs.doorFL, vs.doorFR, vs.doorRL, vs.doorRR,
                    vs.hood, vs.trunk);
        }
        // 统一数据管道——仅车辆数据需要模拟，导航/媒体用真实 CarPlay 数据
        boolean demoNow = isDemoMode(appContext != null ? appContext
                : (lastActivity == null ? null : lastActivity.get()));
        if (demoNow) {
            VehicleDataHub.get().submitDemo(); // 仅车辆数据演示（导航走 0x5201 真链路）
        }
        // 全部渲染统一从 Hub 读取（不再区分真值/演示——Hub 内部已处理）
        java.util.Map<String, Object> data = VehicleDataHub.get().c0();
        feedAll(data);
        updateMedia();
        // OP-Ultra 仪表娱乐页喂数（独立 tick，含媒体/导航/卡片轮换）
        OpUltraDashboardView op = opUltraPage;
        if (op != null) {
            try {
                op.tick(null);
            } catch (Throwable ignored) {
            }
        }
        // 本地车辆仪表页(整车图+门态演示: 15s 周期轮换开门展示)
        UltraVehicleState s = lastState; // gx1 兼容（buildC0Data 需要）
        UltraDashboardView dash = ultraDashPage;
        if (dash != null && dash.getVisibility() == View.VISIBLE) {
            try {
                dash.setState(s, demoNow);
                long phase = (android.os.SystemClock.elapsedRealtime() / 1000L) % 15L;
                boolean fl = phase < 4;
                boolean fr = phase >= 4 && phase < 8;
                boolean rl = phase >= 8 && phase < 12;
                boolean rr = phase >= 12;
                dash.setDoors(fl, fr, rl, rr, false);
            } catch (Throwable ignored) {
            }
        }
        // MapsMedia 界面药丸喂数(速度/挡位)
        MapsMediaOverlayView mm = mapsMediaPage;
        if (mm != null && mm.getVisibility() == View.VISIBLE) {
            try {
                Object spO = data.get("speedKph");
                Object gearO = data.get("gear");
                mm.update(spO instanceof Float ? (Float) spO : 0f,
                        gearO instanceof String ? (String) gearO : "--");
                boolean night = vs != null ? vs.nightMode
                        : (s != null && UltraVehicleState.has(s.nightMode) && s.nightMode == 1);
                mm.setDayNight(night);
            } catch (Throwable ignored) {
            }
        }
        // 官方皮肤页喂数(速度/挡位/油量/电量/水温 + 夜昼 + 导航四件)
        UltraThemeSkinView skin = skinPage;
        if (skin != null && skin.getVisibility() == View.VISIBLE) {
            try {
                Object spO = data.get("speedKph");
                Object gearO = data.get("gear");
                Object fuelO = data.get("fuelPct");
                Object batO = data.get("batteryPct");
                Object coolO = data.get("coolantC");
                skin.update(spO instanceof Float ? (Float) spO : 0f, spO instanceof Float,
                        gearO instanceof String ? (String) gearO : "",
                        fuelO instanceof Float ? (Float) fuelO : Float.NaN,
                        batO instanceof Float ? (Float) batO : Float.NaN,
                        coolO instanceof Float ? (Float) coolO : Float.NaN);
                boolean night2 = vs != null ? vs.nightMode
                        : (s != null && UltraVehicleState.has(s.nightMode) && s.nightMode == 1);
                skin.setDayNight(night2);
                Object roadO = data.get("navRoad");
                Object distO = data.get("navDistance");
                Object etaO = data.get("navTimeLeft");
                Object manO = data.get("navManeuver");
                skin.setNav(manO instanceof String ? (String) manO : "",
                        roadO instanceof String ? (String) roadO : "",
                        distO instanceof String ? (String) distO : "",
                        etaO instanceof String ? (String) etaO : "");
                Object destO = data.get("navDestinationDistance");
                skin.setNavFooter(etaO instanceof String ? (String) etaO : "",
                        destO instanceof String ? (String) destO : "");
                // 转速右盘（gx1 z0 同构；rpm 缺失时保持电量/油量弧）
                Object rpmO = data.get("rpm");
                Object rpmMaxO = data.get("rpmMax");
                Object redO = data.get("redlineRpm");
                skin.setRpm(rpmO instanceof Float ? (Float) rpmO : Float.NaN,
                        rpmMaxO instanceof Float ? (Float) rpmMaxO : Float.NaN,
                        redO instanceof Float ? (Float) redO : Float.NaN);
                // 灯光/信号组（gx1.j() 同款键）
                Object ambO = data.get("ambientC");
                skin.setSignals(
                        "left".equals(data.get("turnSignal"))
                                || Boolean.TRUE.equals(data.get("turnLeft")),
                        "right".equals(data.get("turnSignal"))
                                || Boolean.TRUE.equals(data.get("turnRight")),
                        Boolean.TRUE.equals(data.get("hazards")),
                        Boolean.TRUE.equals(data.get("lights")),
                        Boolean.TRUE.equals(data.get("highBeam")),
                        Boolean.TRUE.equals(data.get("parkingBrake")),
                        ambO instanceof Float ? (Float) ambO : Float.NaN);
            } catch (Throwable ignored) {
            }
        }
    }

    /** UltraVehicleState → 参照实现 gx1 c0 全量键映射。 */
    /** 数据真实性门控：固件 UNKNOWN（平板/调试环境）才允许演示层；
     *  实车（3090/3092/3110）上真值缺失就缺失（gx1 画 "--"/指针隐藏），
     *  绝不拿演示值冒充车辆数据。检测一次缓存（PackageManager 调用不便宜）。 */
    private static volatile Boolean demoModeCache;
    private static boolean demoLogOnce;
    private static long forceDemoCheckMs;
    private static boolean forceDemoFilePresent;

    private static boolean isDemoMode(android.content.Context context) {
        if (!demoLogOnce) {
            demoLogOnce = true;
            Log.i(TAG, "isDemoMode ctx=" + (context == null ? "null" : context.getClass().getName()));
        }
        // force_demo 热开关: 3s 节流检查（每 tick stat 外置存储是 janky 源）,
        // touch/删文件 3s 内生效, 无需重启 App。
        try {
            android.content.Context c = context != null ? context : appContext;
            if (c == null && lastActivity != null) {
                c = lastActivity.get();
            }
            if (c != null) {
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - forceDemoCheckMs >= 3000) {
                    forceDemoCheckMs = now;
                    java.io.File ext = c.getExternalFilesDir(null);
                    forceDemoFilePresent = ext != null
                            && new java.io.File(ext, "force_demo").isFile();
                    if (forceDemoFilePresent && !Boolean.TRUE.equals(demoModeCache)) {
                        Log.i(TAG, "demo mode ON via force_demo file");
                    }
                }
                if (forceDemoFilePresent) {
                    demoModeCache = Boolean.TRUE;
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "demo check failed: " + t);
        }
        Boolean cached = demoModeCache;
        if (cached != null) {
            return cached;
        }
        boolean demo;
        try {
            com.carup.car.panel.Hs5FirmwareCheck.Result fw =
                    com.carup.car.panel.Hs5FirmwareCheck.detect(context);
            demo = fw == null || (!fw.isHs5SosCapable && !fw.isQisi && !fw.hasHqVehicle);
        } catch (Throwable t) {
            demo = false; // 检测失败保守按实车处理（不演示）
        }
        demoModeCache = demo;
        Log.i(TAG, "demo mode " + (demo ? "ON (no vehicle firmware)" : "OFF (real vehicle)"));
        return demo;
    }

    private static java.util.Map<String, Object> buildC0Data(
            com.carup.car.ultra.UltraVehicleState s) {
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        android.content.Context ctx = lastActivity == null ? null : lastActivity.get();
        boolean demo = isDemoMode(ctx);
        long now = android.os.SystemClock.elapsedRealtime();
        // ---- 速度：真值 → 演示扫针（仅调试）；实车缺失不放键（gx1 指针隐藏）----
        boolean speedHas = s != null && UltraVehicleState.has(s.speed)
                && s.speed >= 0 && s.speed <= 400;
        if (speedHas) {
            data.put("speedKph", (float) s.speed);
        } else if (demo) {
            data.put("speedKph", 88f);   // 完整静态演示组(看仪表效果; 扫针版 demoSweep 备用)
        }
        // ---- 转速：3092 HAL 真值 / 演示；实车无源不放 ----
        if (s != null && UltraVehicleState.has(s.rpm)) {
            data.put("rpm", (float) s.rpm);
        } else if (demo) {
            data.put("rpm", 3200f);
        }
        // ---- 转速量程/红区（gx1 右盘 z0=ex1(rpmMax,1000,redline) 同构；读 Livi 设置）----
        float liviRpmMax = (float) VehicleDataHub.livi().rpmMax;
        float liviRedline = (float) VehicleDataHub.livi().redlineRpm;
        if (s != null && UltraVehicleState.has(s.rpm)) {
            data.put("rpmMax", liviRpmMax);
            data.put("redlineRpm", liviRedline);
        } else if (demo) {
            data.put("rpmMax", liviRpmMax);
            data.put("redlineRpm", liviRedline);
        }
        // ---- 油量：clamp 0-100 ----
        if (s != null && UltraVehicleState.has(s.fuel)) {
            data.put("fuelPct", Math.max(0f, Math.min(100f, s.fuel)));
        } else if (demo) {
            data.put("fuelPct", 65f);
        }
        // ---- 电量：车侧 0-100 / 演示 80（皮肤页右盘主弧） ----
        if (s != null && UltraVehicleState.has(s.battery)) {
            data.put("batteryPct", (float) Math.max(0, Math.min(100, s.battery)));
        } else if (demo) {
            data.put("batteryPct", 80f);
        }
        // ---- 续航：km / 演示 480（皮肤页右盘下方文字） ----
        if (s != null && UltraVehicleState.has(s.range) && s.range > 0) {
            data.put("rangeKm", (float) s.range);
        } else if (demo) {
            data.put("rangeKm", 480f);
        }
        // ---- 挡位 ----
        if (s != null && UltraVehicleState.has(s.gear)) {
            String g;
            switch (s.gear) {
                case 0: g = "P"; break;
                case 1: g = "R"; break;
                case 2: g = "N"; break;
                case 3: g = "D"; break;
                default: g = String.valueOf(s.gear); break;
            }
            data.put("gear", g);
        } else if (demo) {
            data.put("gear", "D");
        }
        // ---- 温度：合理范围 -40..150 才采纳 ----
        if (s != null && UltraVehicleState.has(s.oilTempC)
                && s.oilTempC > -40f && s.oilTempC < 150f) {
            data.put("oilC", s.oilTempC);
        } else if (demo) {
            data.put("oilC", 92f);
        }
        if (s != null && UltraVehicleState.has(s.coolantTempC)
                && s.coolantTempC > -40f && s.coolantTempC < 150f) {
            data.put("coolantC", s.coolantTempC);
        } else if (demo) {
            data.put("coolantC", 88f);
        }
        if (s != null && UltraVehicleState.has(s.ambientTempC)
                && s.ambientTempC > -40f && s.ambientTempC < 90f) {
            data.put("ambientC", s.ambientTempC);
        } else if (demo) {
            data.put("ambientC", 23f);
        }
        // ---- 转向灯/灯光/手刹：无真值源（3092 HAL TURN_SIGNAL_STATE 未接）——仅演示 ----
        if (demo) {
            int sigPhase = (int) ((now / 1000L) % 12);
            data.put("turnLeft", sigPhase < 4);
            data.put("turnRight", sigPhase >= 8);
            data.put("hazards", sigPhase >= 4 && sigPhase < 8);
            data.put("turnSignal", sigPhase < 4 ? "left" : (sigPhase >= 8 ? "right" : "none"));
            data.put("lights", true);
            data.put("highBeam", false);
            data.put("parkingBrake", false);
            data.put("doorOpen", false);  // 完整静态演示组: 全关正常态
        } else {
            data.put("turnSignal", "none");
        }
        data.put("nightMode", s != null && UltraVehicleState.has(s.nightMode)
                && s.nightMode == 1);
        // ---- 胎压：真值（3092 HAL）优先 ----
        if (s != null && (UltraVehicleState.has(s.tireFrontLeft)
                || UltraVehicleState.has(s.tireFrontRight))) {
            java.util.Map<String, Object> tires = new java.util.LinkedHashMap<>();
            if (UltraVehicleState.has(s.tireFrontLeft)) {
                tires.put("frontLeft", s.tireFrontLeft);
            }
            if (UltraVehicleState.has(s.tireFrontRight)) {
                tires.put("frontRight", s.tireFrontRight);
            }
            if (UltraVehicleState.has(s.tireRearLeft)) {
                tires.put("rearLeft", s.tireRearLeft);
            }
            if (UltraVehicleState.has(s.tireRearRight)) {
                tires.put("rearRight", s.tireRearRight);
            }
            data.put("tirePressure", tires);
        } else if (demo) {
            java.util.Map<String, Object> tires = new java.util.LinkedHashMap<>();
            tires.put("frontLeft", 245f);
            tires.put("frontRight", 243f);
            tires.put("rearLeft", 241f);
            tires.put("rearRight", 244f);
            data.put("tirePressure", tires);
        }
        // 量程（P2-19：对齐参照实现 gf.f() putAll(nx1.e())，nx1.java:115）
        LiviVehicleSettings lv = VehicleDataHub.livi();
        data.put("maxSpeedKph", lv.maxSpeedKph);
        data.put("speedScaleStep", lv.speedScaleStep);
        data.put("rpmMax", lv.rpmMax);
        data.put("redlineRpm", lv.redlineRpm);
        data.put("speedUnit", lv.speedUnit);
        data.put("temperatureUnit", lv.temperatureUnit);
        data.put("carType", lv.carType);
        // ---- 导航：只有真链路（0x5201/0x5202 手机推送）起无演示 ----
        // 清残留（gx1.c0 是 putAll 累加——nav 键先置空，真值随后覆盖；
        // 缺的字段留空 → gx1.f() 走无内容分支/时钟占位）
        data.put("navRoad", "");
        data.put("navManeuver", "");
        data.put("navIcon", "");
        data.put("navDistance", "");
        data.put("navTimeLeft", "");
        data.put("navDestinationDistance", "");
        data.put("navDestination", "");
        // 导航数据：从 BydHudBridge.route（0x5201/0x5202 已在解析）反射读取
        tryAppendNavData(data);
        return data;
    }

    /** 从 BydHudBridge.route 读取导航状态，映射到 gx1 的 nav* 键。
     *
     * v168 版反射读 BydHudGuidance.maneuverType/instruction——
     * 这两个字段不存在（真实字段 maneuver/gaode/road），NoSuchFieldException
     * 被 catch 吞掉导致 navManeuver 恒空（= P1 navFull 转向大字区域空白）。
     * 现改用 currentApple() → BydAppleManeuver（type/road/distanceMeters/
     * remainingSeconds/remainingMeters 全部为公开字段，已逐字段核对工具输出）。
     * type 为 Apple maneuver 枚举，映射表为初版，实车日志可校准。 */
    private static boolean navDiagLogged;

    private static void tryAppendNavData(java.util.Map<String, Object> data) {
        try {
            // 读 FawNavigationBridge.navState（0x5201/0x5202 解析产物,
            // BydHudRouteState 实例）——旧 BydHudBridge.route 字段不存在恒空
            Object route = com.carup.car.cluster.FawNavigationBridge.navState;
            if (route == null) {
                if (!navDiagLogged) {
                    navDiagLogged = true;
                    Log.i(TAG, "nav source: navState=null (0x5201 未推送/未连手机导航)");
                }
                return;
            }
            Class<?> routeClass = route.getClass();
            if (!routeClass.getField("routeActive").getBoolean(route)) {
                if (!navDiagLogged) {
                    navDiagLogged = true;
                    Log.i(TAG, "nav source: routeActive=false (手机端未开始导航)");
                }
                return;
            }
            // 兜底路名：currentRoad（0x5201 field 3 直接维护）
            Object road = routeClass.getField("currentRoad").get(route);
            if (road instanceof String && !((String) road).isEmpty()) {
                data.put("navRoad", road);
            }
            // 距下一动作距离：distanceMeters（0x5201 field 10）
            int dist = routeClass.getField("distanceMeters").getInt(route);
            if (dist >= 0) {
                data.put("navDistance", dist >= 1000
                        ? String.format(java.util.Locale.US, "%.1f公里", dist / 1000f)
                        : dist + "米");
            }
            // 剩余时间/剩余距离（route 字段；currentApple 里也有同源值）
            try {
                Object rem = routeClass.getField("remainingSeconds").get(route);
                if (rem instanceof Number) {
                    long sec = ((Number) rem).longValue();
                    data.put("navTimeLeft", sec >= 3600
                            ? String.format(java.util.Locale.US, "%d小时%d分", sec / 3600, (sec % 3600) / 60)
                            : String.format(java.util.Locale.US, "%d分钟", sec / 60));
                }
            } catch (Throwable ignored) {
            }
            try {
                Object remM = routeClass.getField("remainingMeters").get(route);
                if (remM instanceof Number) {
                    // P3(navMini) 行2 右对齐 780 可用宽 ~70px：Route 图标 686-710 会压
                    // "xx.x公里"(85px)；用 km 缩到 ~55px 消除重叠（速度单位同为英文 KPH）
                    data.put("navDestinationDistance",
                            String.format(java.util.Locale.US, "%.1fkm",
                                    ((Number) remM).longValue() / 1000f));
                }
            } catch (Throwable ignored) {
            }
            // 转向指令 v395 修正：直读 current()（BydHudGuidance：maneuver/gaode/road
            // ——与 processFrame 同源；BydHudRouteState 没有 maneuvers/activeIndex
            // 字段，历史读取恒 NoSuchFieldException 静默失败=路口/箭头不显示）
            int mType = Integer.MIN_VALUE;
            String mRoad = null;
            try {
                Object guidance = routeClass.getMethod("current").invoke(route);
                if (guidance != null) {
                    Class<?> gc = guidance.getClass();
                    int gm = gc.getField("maneuver").getInt(guidance);
                    Object gRoad = gc.getField("road").get(guidance);
                    if (gRoad instanceof String && !((String) gRoad).isEmpty()) {
                        mRoad = (String) gRoad;
                    }
                    if (gm > 0) {
                        mType = gm;
                    }
                }
            } catch (Throwable ignored) {
            }
            // 兜底：currentApple()（含 drivingSide 处理与 road fallback）
            if (mType == Integer.MIN_VALUE) {
                try {
                    Object maneuver = routeClass.getMethod("currentApple").invoke(route);
                    if (maneuver != null) {
                        Class<?> mc = maneuver.getClass();
                        Object mroad = mc.getField("road").get(maneuver);
                        if (mroad instanceof String && !((String) mroad).isEmpty()) {
                            mRoad = (String) mroad;
                        }
                        mType = mc.getField("type").getInt(maneuver);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (mRoad != null) {
                data.put("navRoad", mRoad);
            }
            if (mType != Integer.MIN_VALUE) {
                String[] m = maneuverText(mType);
                // 有转向数据但映射不出 → 兜底文案（不留空，方向图标用 gx1 默认）
                data.put("navManeuver", m[0] != null ? m[0] : "沿导航行驶");
                if (m[1] != null) {
                    data.put("navIcon", m[1]);
                }
                if (mType != lastManeuverType) {
                    lastManeuverType = mType;
                    Log.i(TAG, "nav maneuver type=" + mType + " -> "
                            + (m[0] != null ? m[0] : "(unmapped→兜底)"));
                }
            }
        } catch (Throwable ignored) {
            // 导航桥不可用时静默跳过（不影响仪表基础数据）
        }
    }

    /** 手机 CarPlay 深色模式（owner.activeAirPlaySession.pendingNightMode 反射）；无会话=null。 */
    private static String carplayNightMode() {
        try {
            Class<?> bg = Class.forName("com.shilapi.xcertplay.CarPlayBackgroundSession");
            Object owner = bg.getField("owner").get(null);
            if (owner == null) {
                return null;
            }
            Object session = owner.getClass().getField("activeAirPlaySession").get(owner);
            if (session == null) {
                return null;
            }
            Object night = session.getClass().getField("pendingNightMode").get(session);
            return Boolean.TRUE.equals(night) ? "dark" : "light";
        } catch (Throwable t) {
            return null;
        }
    }

    private static int lastManeuverType = Integer.MIN_VALUE;

    /** Apple maneuver type → {中文指令, Material 图标名}；未映射返回 {null,null}。
     * 映射依据 BydHudRouteState.current() 的 type 分支语义 + 191 实测（type=11
     * 属 BYD gaode=11 组 {3,5,8,9,11}=保持/直行类），实车日志持续校准。 */
    private static String[] maneuverText(int type) {
        switch (type) {
            case 1: return new String[]{"左转", "TurnLeft"};
            case 2: return new String[]{"右转", "TurnRight"};
            case 3: return new String[]{"稍向左", "TurnSlightLeft"};
            case 4: return new String[]{"稍向右", "TurnSlightRight"};
            case 5: return new String[]{"直行", "Straight"};
            case 6: return new String[]{"直行", "Straight"};
            case 7: return new String[]{"直行", "Straight"};
            case 8: return new String[]{"掉头", "UturnLeft"};
            case 9: return new String[]{"靠左行驶", "MergeLeft"};
            case 10: return new String[]{"靠右行驶", "MergeRight"};
            case 11: return new String[]{"直行", "Straight"};
            case 12: return new String[]{"直行", "Straight"};
            case 13: return new String[]{"左转进入", "TurnLeft"};
            case 14: return new String[]{"右转进入", "TurnRight"};
            case 20: return new String[]{"左转", "TurnLeft"};
            case 21: return new String[]{"右转", "TurnRight"};
            case 22: return new String[]{"左转进入", "TurnLeft"};
            case 23: return new String[]{"右转进入", "TurnRight"};
            case 24: return new String[]{"驶入道路", "AltRoute"};
            case 25: return new String[]{"驶入道路", "AltRoute"};
            case 27: return new String[]{"驶入道路", "AltRoute"};
            case 47: return new String[]{"左侧驶出", "ExitLeft"};
            case 48: return new String[]{"右侧驶出", "ExitRight"};
            default: return new String[]{null, null};
        }
    }

    /** 演示扫值（无车辆数据时让参照实现表盘保持活性）。 */
    private static float demoSweep() {
        float t = (android.os.SystemClock.elapsedRealtime() % 8000f) / 8000f;
        float f = t < 0.5f ? t * 2f : (1f - t) * 2f;
        return 240f * f;
    }

    private static float demoRpm() {
        float t = (android.os.SystemClock.elapsedRealtime() % 8000f) / 8000f;
        float f = t < 0.5f ? t * 2f : (1f - t) * 2f;
        return 5000f * f;
    }

    // ---------------- 看门狗 ----------------

    private static volatile int frameUpdates;
    private static volatile long lastFrameMs;
    private static volatile boolean stallRepushed;

    public static void watchdog() {
        if (!CUSTOM_CLUSTER_ENABLED && presentation == null) {
            return;
        }
        Surface s = current;
        if (s == null || !s.isValid()) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        long last = lastFrameMs;
        // 副屏/静态地图停帧时允许 12s 静默，且每次停顿周期最多重推一次 Surface，
        // 避免每 3s 在主线程无意义重推与刷屏日志；有真实新帧到达时重置 stallRepushed。
        if (last != 0 && !stallRepushed && now - last > 12000L) {
            Log.w(TAG, "cluster frames stalled " + (now - last) + "ms; re-pushing surface once");
            stallRepushed = true;
            lastFrameMs = now;
            push(s);
        }
    }

    // ---------------- 触控：拖动/缩放/双击大小/滑动切页 ----------------

    private static float downX, downY, startX, startY;
    private static long lastDownMs;
    private static float pinchDist;
    private static int pinchW;
    private static long lastTapMs;
    private static int sizeIndex = 1;
    private static volatile Surface current;
    private static TextView infoText;
    private static WeakReference<Activity> lastActivity = new WeakReference<>(null);
    private static volatile android.content.Context appContext;


    private static boolean handleTouch(Activity activity, MotionEvent event) {
        WindowManager.LayoutParams lp = layoutParams;
        if (lp == null) {
            Log.w(TAG, "handleTouch: layoutParams null, drop");
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getRawX();
                downY = event.getRawY();
                startX = lp.x;
                startY = lp.y;
                pinchDist = 0f;
                lastDownMs = event.getEventTime();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (event.getPointerCount() == 2) {
                    pinchDist = spacing(event);
                    pinchW = lp.width;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() >= 2 && pinchDist > 0f) {
                    float scale = spacing(event) / pinchDist;
                    int screenW = activity.getResources().getDisplayMetrics().widthPixels;
                    int w = Math.max(200, Math.min(screenW, Math.round(pinchW * scale)));
                    lp.width = w;
                    lp.height = Math.round(w * ASPECT);
                    updateLayout(activity);
                    // 缩放改窗口宽度后重算页面偏移——translation 还是旧宽度
                    // 的话，出屏页偏移不足会露进可视区=“两个界面拼页”（用户实测）。
                    // 缩放过程用静默定位（动画会每帧闪烁），final 值随 showPage 动画。
                    float sxNow = panel.getScaleX() != 0f ? panel.getScaleX() : 1f;
                    float offNow = lp.width * sxNow;
                    for (int i = 0; i < pages.size(); i++) {
                        if (i != currentPage) {
                            pages.get(i).setTranslationX(offNow);
                        }
                    }
                } else {
                    lp.x = (int) (startX + event.getRawX() - downX);
                    lp.y = (int) (startY + event.getRawY() - downY);
                    updateLayout(activity);
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                pinchDist = 0f;
                return true;
            case MotionEvent.ACTION_UP:
                pinchDist = 0f;
                float dx = event.getRawX() - downX;
                float dy = event.getRawY() - downY;
                long now = event.getEventTime();
                // 切页阈值放宽——旧 110px 对浮窗(约 700px 宽)太苛刻，
                // 快速轻扫常不到阈值。改为 60px 或速度型判定(位移/时长)。
                if (Math.abs(dx) > 60f && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                    // 水平滑动：切页
                    flipPage(dx < 0 ? 1 : -1);
                } else if (now - lastTapMs < 300
                        && Math.abs(dx) < 12 && Math.abs(dy) < 12) {
                    lastTapMs = 0;
                    cycleSize(activity);
                } else if (Math.abs(dx) < 40 && Math.abs(dy) < 40
                        && (now - lastDownMs) < 400) {
                    // 轻点翻页：点右半→下一页，左半→上一页（窗口内相对坐标）
                    lastTapMs = now;
                    float inX = event.getRawX() - lp.x;
                    flipPage(inX > lp.width / 2f ? 1 : -1);
                } else if (Math.abs(dx) < 20 && Math.abs(dy) < 20
                        && (now - lastDownMs) >= 600) {
                    // 长按切配色（自绘矢量仪表,官方 18 态色表 9 配色循环）
                    Log.i(TAG, "longpress detected page=" + currentPage);
                    if (currentPage == 0) {
                        UltraThemeSkinView skin = skinPage;
                        if (skin != null) {
                            skin.cycleStyle(activity);
                        }
                    }
                    lastTapMs = now;
                } else {
                    lastTapMs = now;
                }
                return true;
            default:
                return true;
        }
    }

    private static float spacing(MotionEvent event) {
        float dx = event.getX(0) - event.getX(1);
        float dy = event.getY(0) - event.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private static void cycleSize(Activity activity) {
        sizeIndex = (sizeIndex + 1) % SIZE_STEPS.length;
        WindowManager.LayoutParams lp = layoutParams;
        if (lp == null) {
            return;
        }
        lp.width = Math.round(activity.getResources().getDisplayMetrics().widthPixels
                * SIZE_STEPS[sizeIndex]);
        lp.height = Math.round(lp.width * ASPECT);
        updateLayout(activity);
        Log.i(TAG, "cluster window size -> " + lp.width + "x" + lp.height);
    }

    private static void updateLayout(Activity activity) {
        try {
            activity.getWindowManager().updateViewLayout(panel, layoutParams);
            // 视频条高度随窗口宽度同步（1920x720 letterbox）
            if (textureView != null && layoutParams != null
                    && textureView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams tvLp =
                        (FrameLayout.LayoutParams) textureView.getLayoutParams();
                tvLp.height = Math.round(layoutParams.width * (720f / 1280f));
                textureView.setLayoutParams(tvLp);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Surface ready -> forward via Hs5SessionState callback to CarPlayHostActivity. */
    private static void push(Surface s) {
        if (s != null) {
            com.carup.car.hs5.Hs5SessionState.setClusterPresentationSurface(s);
            Log.i(TAG, "cluster setSurface(" + STREAM_CLUSTER + ") pushed via Hs5SessionState");
        }
    }

    /** 连接关闭时移除（v502: 统一主线程清理 Window/Presentation/全局门态监听与全部页面静态引用）。 */
    public static void hide() {
        final Activity activity = lastActivity.get();
        android.os.Handler tg = topGuardHandler;
        if (tg != null) {
            tg.removeCallbacks(TOP_GUARD_TICK);
        }
        final View p = panel;
        final UltraMerchantPresentation pres = presentation;
        presentation = null;
        final Surface ps = presentationSurface;
        presentationSurface = null;
        // 黑洞留存（跨会话复用；decor 依附于 activity 生命周期）
        panel = null;
        textureView = null;
        pageLayer = null;
        pages.clear();
        pageIndicator = null;
        gaugeView = null;
        rpmGaugeView = null;
        merchantGauge = null;
        merchantNavGauge = null;
        vehiclePage = null;
        hvacPage = null;
        digitalPage = null;
        tirePage = null;
        mediaPage = null;
        mapsMediaPage = null;
        ultraDashPage = null;
        skinPage = null;
        opUltraPage = null;
        vehicleAlertView = null;
        infoText = null;
        pendingGeometry = null;
        pendingRpmGeometry = null;
        pendingState = null;
        lastState = null;
        lastFedData = null;
        try { UltraVehicleClient.setGlobalDoorListener(null); } catch (Throwable ignored) {}
        try { QisiVehicleClient.setGlobalDoorListener(null); } catch (Throwable ignored) {}
        Surface s = current;
        current = null;
        lastFrameMs = 0L;
        stallRepushed = false;
        if (s != null) {
            try { s.release(); } catch (Throwable ignored) {}
        }
        // pres != null 时把释放交给 dismiss→onSurfaceTextureDestroyed 的单一
        // 所有者，避免同一 Surface 二次 release（IllegalStateException）。
        if (ps != null && ps != s && pres == null) {
            try { ps.release(); } catch (Throwable ignored) {}
        }
        Runnable uiCleanup = new Runnable() {
            @Override
            public void run() {
                if (pres != null) {
                    try {
                        pres.dismiss();
                        Log.i(TAG, "cluster presentation dismissed");
                    } catch (Throwable ignored) {}
                }
                if (p != null && activity != null) {
                    try {
                        activity.getWindowManager().removeView(p);
                        Log.i(TAG, "cluster window removed");
                    } catch (Throwable ignored) {}
                }
            }
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            uiCleanup.run();
        } else {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(uiCleanup);
        }
    }
}
