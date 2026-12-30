package com.carup.car.ultra;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.graphics.SurfaceTexture;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.carup.car.hs5.Hs5SessionState;
import com.carup.car.ultra.merchant.MerchantClusterHostLayout;
import com.carup.car.ultra.merchant.MerchantNavOverlayView;
import com.carup.car.ultra.merchant.MerchantNavRoute;
import com.carup.car.ultra.merchant.MerchantNavSettings;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * Pure-source physical cluster Presentation:
 * Bottom SurfaceView renders the 111 AirPlay cluster stream;
 * top overlayContainer hosts OpUltraDashboardView / MapsMediaOverlayView / UltraThemeSkinView
 * driven by MerchantUi saved layout & theme color index.
 */
public final class UltraMerchantPresentation extends Presentation {
    private static final String TAG = "CARUP-ULTRA-BRIDGE";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private View surfaceView;
    private FrameLayout overlayContainer;
    private MerchantClusterDashView opUltraView;
    /** 原厂仪表显示区（wayland_vm -W 1030 -H 509，未刷 V14）：只推地图，不画仪表。 */
    private boolean stockClusterSize;
    /** 源码版参照实现导航卡。 */
    private MerchantNavOverlayView merchantNavCard;
    private MerchantClusterHostLayout merchantClusterHostLayout;
    private MapsMediaOverlayView mapsMediaView;
    private UltraThemeSkinView skinView;
    private TextView linkedLyricView;
    /** 整屏联动歌词（仪表侧）；没注册工厂时为 null，仪表保持原来的两行文本窗。 */
    private View linkedLyricsStageView;
    private String activeLayoutId = MerchantUi.LAYOUT_IDS[0];
    private volatile Surface streamSurface;
    /** 参照实现 vt3.p1：覆盖层当前是否可见（alpha=1）。 */
    private boolean overlayShown = false;
    private final Hs5SessionState.ClusterStreamListener streamListener =
            this::onClusterStreamActiveChanged;

    private static volatile WeakReference<UltraMerchantPresentation> activeRef = new WeakReference<>(null);
    private static volatile String latestLinkedLyric = "";
    private static volatile OnlineLyricsClient.LyricLine latestLinkedLine;
    private static volatile long latestLinkedElapsedMs;
    private static volatile int latestFoliaEffect;
    private static volatile boolean latestFoliaEnabled;
    private static volatile boolean latestLinkedPlaying;

    /**
     * 仪表侧联动歌词的整屏渲染器：参照实现 m64 在主屏沉浸 View 上用 x64.b / n54.c 整屏画词 + 漂浮大词。
     * hs5 不能反向依赖 common，所以这里只留工厂钩子，实现在 common 的 MerchantClusterLyricsStage；
     * 没注册时保持原来的两行文本窗 linkedLyricView 不变。
     */
    public interface LinkedLyricsStage {
        View create(Context context);

        /** 每次状态更新调用一次；[show] 为 false 时渲染器应把自己藏起来。 */
        void update(View view, OnlineLyricsClient.LyricLine line, long positionMs, boolean playing,
                    int foliaEffect, boolean foliaEnabled, boolean show);
    }

    private static volatile LinkedLyricsStage linkedLyricsStage;

    public static void setLinkedLyricsStage(LinkedLyricsStage stage) {
        linkedLyricsStage = stage;
    }

    public static void setLinkedLyricLine(String text) {
        String safe = text == null ? "" : text.trim();
        latestLinkedLine = null;
        if (safe.equals(latestLinkedLyric)) {
            return;
        }
        latestLinkedLyric = safe;
        UltraMerchantPresentation p = activeRef.get();
        if (p != null) {
            p.postLinkedLyricUpdate();
        }
    }

    public static void setLinkedLyricState(
            OnlineLyricsClient.LyricLine line,
            long elapsedMs,
            int effectId,
            boolean foliaEnabled) {
        setLinkedLyricState(line, elapsedMs, effectId, foliaEnabled, false);
    }

    /** 同上，带播放状态：整屏渲染器只在播放时才让词动起来（参照实现 x64.v / n54.v 的在播条件）。 */
    public static void setLinkedLyricState(
            OnlineLyricsClient.LyricLine line,
            long elapsedMs,
            int effectId,
            boolean foliaEnabled,
            boolean playing) {
        latestLinkedLine = line;
        latestLinkedElapsedMs = elapsedMs;
        latestFoliaEffect = effectId;
        latestFoliaEnabled = foliaEnabled;
        latestLinkedPlaying = playing;
        latestLinkedLyric = line != null ? line.text : "";
        UltraMerchantPresentation p = activeRef.get();
        if (p != null) {
            p.postLinkedLyricUpdate();
        }
    }

    public UltraMerchantPresentation(Context context, Display display, int gaugeMode) {
        super(context, display);
    }

    /**
     * 区分平板调试用的模拟/虚拟副屏（需走 TextureView）与实车物理仪表屏（走 SurfaceView + MerchantClusterHostLayout）。
     * HS5 物理仪表屏（DisplayInfo{"Cluster-Display", type=6}）自身带有 FLAG_PRESENTATION，不能用 FLAG_PRESENTATION
     * 误判为虚拟屏，否则会跳过 MerchantClusterHostLayout 导致未刷 V14 的 1030×509 画面缩放/裁切异常。
     */
    static boolean isVirtualOverlayDisplay(Display display) {
        if (display == null) {
            return false;
        }
        String name = null;
        try {
            name = display.getName();
        } catch (Throwable ignored) {
        }
        int type = -1;
        try {
            java.lang.reflect.Method getType = Display.class.getMethod("getType");
            Object v = getType.invoke(display);
            if (v instanceof Integer) {
                type = ((Integer) v).intValue();
            }
        } catch (Throwable ignored) {
        }
        return isVirtualOverlayDisplay(name, type);
    }

    /** 纯判定逻辑（供 JVM 单测）：仅 Overlay/Virtual 调试副屏走 TextureView；物理 Cluster-Display 走 SurfaceView。 */
    static boolean isVirtualOverlayDisplay(String displayName, int displayType) {
        if (displayName != null) {
            String lower = displayName.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("cluster-display")) {
                return false;
            }
            if (lower.contains("overlay") || lower.contains("virtual")) {
                return true;
            }
        }
        // Android Display.TYPE_OVERLAY = 4, Display.TYPE_VIRTUAL = 5
        return displayType == 4 || displayType == 5;
    }

    public int getPhysicalWidth() {
        try {
            Display d = getDisplay();
            Display.Mode m = d != null ? d.getMode() : null;
            if (m != null && m.getPhysicalWidth() > 0) {
                return m.getPhysicalWidth();
            }
        } catch (Throwable ignored) {
        }
        return 1920;
    }

    public int getPhysicalHeight() {
        try {
            Display d = getDisplay();
            Display.Mode m = d != null ? d.getMode() : null;
            if (m != null && m.getPhysicalHeight() > 0) {
                return m.getPhysicalHeight();
            }
        } catch (Throwable ignored) {
        }
        return 720;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Hs5SessionState.setClusterStreamListener(streamListener);
        // 与参照实现 vt3.q() 一致：窗口背景保持不透明黑（真正显示视频的 SurfaceView 在它下层）。
        try {
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        } catch (Throwable ignored) {
        }
        Context ctx = getContext();
        configureClusterWindow(ctx);
        Display selfDisplay = getDisplay();
        if (selfDisplay != null && selfDisplay.getMode() != null) {
            int dw = selfDisplay.getMode().getPhysicalWidth();
            int dh = selfDisplay.getMode().getPhysicalHeight();
            // 与参照实现一致：有副屏就建窗口并显示仪表皮肤，不做 V14 / 连接状态的额外判断
            // （参照实现 vt3.U 只按“第二块屏存在”选屏，CarPlayHostActivity:3651 只按
            //   cluster_enabled && !mirror_main && 副屏!=null 决定是否声明 111）。
            Log.i(TAG, "cluster display " + dw + "x" + dh + " -> 仪表皮肤 + 地图（商家同款）");
        }
        FrameLayout root = new FrameLayout(ctx);
        // 与参照实现 vt3.t() 完全一致：容器不设背景。

        Display clusterDisplay = getDisplay();
        boolean virtualClusterDisplay = isVirtualOverlayDisplay(clusterDisplay);
        if (virtualClusterDisplay) {
            // 仅虚拟/overlay 屏（平板调试用的“叠加视图”、DisplayManager 建的副屏）走 TextureView：
            // 这类屏幕不是全屏 Activity 形态，SurfaceView 的硬件合成会打成黑 hole。
            // 车上（物理仪表屏）必须和参照实现一样走 SurfaceView —— 参照实现在 3110 上稳定显示。
            TextureView texture = new TextureView(ctx);
            if (clusterDisplay != null) {
                Log.i(TAG, "cluster presentation using TextureView display=" + clusterDisplay.getDisplayId()
                        + " name=" + clusterDisplay.getName()
                        + " virtual=" + virtualClusterDisplay
                        + " size=" + clusterDisplay.getMode().getPhysicalWidth() + "x"
                        + clusterDisplay.getMode().getPhysicalHeight());
            }
            // 虚拟/模拟副屏（如平板 1920x720 叠加视图）：底层视频面与容器设为不透明黑，
            // 防止双表盘/暗色区透出下方主屏图标；物理仪表屏走 SurfaceView 不受影响。
            root.setBackgroundColor(Color.BLACK);
            texture.setOpaque(true);
            texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                    // 按声明给手机的视频尺寸设置默认缓冲区，并对 TextureView 应用等比例完整适配矩阵
                    // （fit-center）：绝不裁切导航卡/ETA，也不变形，多余上下空间留黑，与实车物理仪表屏几何一致。
                    applyTextureFitCenter(texture, st, width, height);
                    Surface s = new Surface(st);
                    streamSurface = s;
                    Log.i(TAG, "cluster presentation surface created (texture)");
                    UltraClusterWindow.pushPresentationSurface(s);
                    mainHandler.postDelayed(UltraMerchantPresentation.this::syncOverlayToStream, 500L);
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                    applyTextureFitCenter(texture, st, width, height);
                    Surface s = streamSurface;
                    if (s != null && s.isValid()) {
                        UltraClusterWindow.pushPresentationSurface(s);
                    }
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    Surface s = streamSurface;
                    streamSurface = null;
                    if (s != null) {
                        try {
                            UltraClusterWindow.clearPresentationSurface(s);
                        } catch (Throwable ignored) {
                        }
                        try {
                            s.release();
                        } catch (Throwable ignored) {
                        }
                    }
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {
                }
            });
            surfaceView = texture;
        } else {
            // 车上（物理仪表屏）：与参照实现 vt3.t() 一致 —— SurfaceView，holder 回调里把 Surface 推给 111。
            SurfaceView view = new SurfaceView(ctx);
            view.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override
                public void surfaceCreated(SurfaceHolder holder) {
                    Surface s = holder.getSurface();
                    if (s == null || !s.isValid()) {
                        return;
                    }
                    streamSurface = s;
                    Log.i(TAG, "cluster presentation surface created (surface)");
                    UltraClusterWindow.pushPresentationSurface(s);
                    mainHandler.postDelayed(UltraMerchantPresentation.this::syncOverlayToStream, 500L);
                }

                @Override
                public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                    Surface s = holder.getSurface();
                    if (s != null && s.isValid()) {
                        streamSurface = s;
                        UltraClusterWindow.pushPresentationSurface(s);
                    }
                }

                @Override
                public void surfaceDestroyed(SurfaceHolder holder) {
                    Surface s = streamSurface;
                    streamSurface = null;
                    if (s != null) {
                        try {
                            UltraClusterWindow.clearPresentationSurface(s);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
            surfaceView = view;
        }
        overlayContainer = new FrameLayout(ctx);
        overlayContainer.setBackgroundColor(Color.TRANSPARENT);
        opUltraView = new MerchantClusterDashView(ctx);
        mapsMediaView = new MapsMediaOverlayView(ctx);
        skinView = new UltraThemeSkinView(ctx);
        opUltraView.setVisibility(View.GONE);
        overlayContainer.addView(mapsMediaView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlayContainer.addView(skinView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        linkedLyricView = new TextView(ctx);
        linkedLyricView.setTextColor(0xFFF8FAFC);
        linkedLyricView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        linkedLyricView.setGravity(Gravity.CENTER);
        linkedLyricView.setSingleLine(false);
        linkedLyricView.setMaxLines(2);
        linkedLyricView.setPadding(28, 12, 28, 12);
        GradientDrawable lyricBg = new GradientDrawable();
        lyricBg.setColor(0x990B1220);
        lyricBg.setCornerRadius(24f);
        linkedLyricView.setBackground(lyricBg);
        linkedLyricView.setVisibility(View.GONE);
        FrameLayout.LayoutParams lyricLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lyricLp.bottomMargin = 28;
        overlayContainer.addView(linkedLyricView, lyricLp);

        // 仪表侧：注册了整屏渲染器才创建，盖在 overlayContainer 最上层（导航卡仍在它之上）；没注册时这里什么都不做
        LinkedLyricsStage stageFactory = linkedLyricsStage;
        if (stageFactory != null) {
            try {
                linkedLyricsStageView = stageFactory.create(ctx);
                if (linkedLyricsStageView != null) {
                    linkedLyricsStageView.setVisibility(View.GONE);
                    overlayContainer.addView(linkedLyricsStageView, new FrameLayout.LayoutParams(-1, -1));
                }
            } catch (Throwable t) {
                linkedLyricsStageView = null;
            }
        }

        // 源码版 r64 导航卡。虚拟副屏使用 TextureView 回退；实体 SurfaceView 使用 host layout。
        merchantNavCard = new MerchantNavOverlayView(ctx);
        // 参照实现 w44 构造函数 addView(r64) 不改 visibility：r64 恒 VISIBLE，由 onDraw 的 enabled||demo 门控
        boolean usedMerchantHost = false;
        if (surfaceView instanceof SurfaceView) {
            // 参照实现 vt3.java:2353-2357：w44 拿到的是「声明给手机的仪表尺寸」（cluster_size_override，
            // 默认 1920×720），不是副屏物理尺寸——视频几何要按手机实际送来的画面尺寸算。
            // 改前这里传副屏物理尺寸：声明改成物理尺寸（1030×508）后手机送来整幅画面，却仍被
            // 按 8:3 算出的 1030×386 横带裁掉近一半高度。现在与 /info 共用
            // UltraClusterWindow.declaredClusterSize：声明 = 物理尺寸时视频 1:1 铺满。
            int[] source = UltraClusterWindow.declaredClusterSize(ctx, getDisplay());
            int vw = source[0];
            int vh = source[1];
            merchantClusterHostLayout = new MerchantClusterHostLayout(
                    ctx, (SurfaceView) surfaceView, overlayContainer, merchantNavCard, vw, vh);
            root.addView(merchantClusterHostLayout, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            usedMerchantHost = true;
            Log.i(TAG, "source merchant host attached " + vw + "x" + vh);
        }
        if (!usedMerchantHost) {
            // 虚拟屏（平板调试）：保留 TextureView，导航卡覆盖在视频上方。
            root.addView(surfaceView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(overlayContainer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(merchantNavCard, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        activeRef = new WeakReference<>(this);
        setContentView(root);
        applyLayoutAndTheme(MerchantUi.getSavedLayout(ctx), MerchantUi.getSavedThemeIndex(ctx));
        // 仅跟随 111 流真实推流状态显隐，不再 3 秒后无条件强制显示黑窗盖住原厂仪表导航。
        mainHandler.postDelayed(this::syncOverlayToStream, 3000L);
        Log.i(TAG, "cluster presentation created on display "
                + getDisplay().getDisplayId() + " " + getDisplay().getName());
    }

    public void applyLayoutAndTheme(String layoutId, int themeIdx) {
        if (layoutId != null && !layoutId.isEmpty()) {
            activeLayoutId = layoutId;
        }
        int color = (themeIdx >= 0 && themeIdx < MerchantUi.THEME_PREVIEW_COLORS.length)
                ? MerchantUi.THEME_PREVIEW_COLORS[themeIdx]
                : MerchantUi.THEME_PREVIEW_COLORS[1];
        if (opUltraView != null) {
            opUltraView.setAccent(color);
        }
        if (overlayContainer == null || opUltraView == null || mapsMediaView == null || skinView == null) {
            return;
        }
        if ("livi.clusterOnly".equals(activeLayoutId)) {
            overlayContainer.setVisibility(View.GONE);
            opUltraView.setVisibility(View.GONE);
            mapsMediaView.setVisibility(View.GONE);
            skinView.setVisibility(View.GONE);
        } else if ("livi.navFull".equals(activeLayoutId)) {
            overlayContainer.setVisibility(View.VISIBLE);
            opUltraView.setVisibility(View.GONE);
            mapsMediaView.setVisibility(View.VISIBLE);
            skinView.setVisibility(View.GONE);
        } else if ("livi.navMini".equals(activeLayoutId)) {
            overlayContainer.setVisibility(View.VISIBLE);
            opUltraView.setVisibility(View.GONE);
            mapsMediaView.setVisibility(View.GONE);
            skinView.setVisibility(View.VISIBLE);
        } else {
            // Default: livi.clusterFull -> OP-Ultra transparent HUD over 111 stream
            overlayContainer.setVisibility(View.VISIBLE);
            opUltraView.setVisibility(View.GONE);
            mapsMediaView.setVisibility(View.GONE);
            skinView.setVisibility(View.GONE);
        }
        tickOverlay(getContext());
    }

    public void tickOverlay(Context ctx) {
        // 参照实现 vt3.e0/G 由 111 流开始/停止驱动覆盖层显隐，而不是 Surface 一创建就显示。
        syncOverlayToStream();
        if ("livi.clusterOnly".equals(activeLayoutId)) {
            if (merchantNavCard != null) {
                merchantNavCard.setRoute(null);
                merchantNavCard.setMapVideoActive(false);
            }
            AmbientRhythmController.get().setRouteActive(false);
            return;
        }
        Context c = ctx != null ? ctx : getContext();
        Map<String, Object> data = VehicleDataHub.get().c0();
        VehicleDataHub.Snapshot vs = VehicleDataHub.get().snapshot();
        boolean dark = vs != null ? vs.nightMode : true;

        // 路由、车道与显示状态走强类型源码桥接，不再经过参照dex。
        try {
            com.shilapi.xcertplay.hud.HudLaneGuidance lane =
                    com.carup.car.cluster.FawNavigationBridge.currentLaneGuidance();
            int roundabout = com.carup.car.cluster.FawNavigationBridge.navState != null
                    ? com.carup.car.cluster.FawNavigationBridge.navState.roundaboutExit : 0;
            com.carup.car.ultra.CarPlayDataHub.NavSnapshot nav = CarPlayDataHub.get().nav();
            MerchantNavRoute route = MerchantRouteBridge.buildRoute(nav, lane, roundabout);
            boolean streamActive = Hs5SessionState.isClusterStreamActive();
            MerchantRouteBridge.push(merchantNavCard, route, streamActive);
            // 参照实现 r64.f0 != null 即 hasRoute → r64.v0(t54.b 第二参 z2) 为 false：导航卡活跃时氛围边框不画
            AmbientRhythmController.get().setRouteActive(route != null);
        } catch (Throwable t) {
            Log.w(TAG, "merchant route feed: " + t.getClass().getSimpleName());
        }
        if (opUltraView != null && opUltraView.getVisibility() == View.VISIBLE) {
            // 参照实现 gx1 的数据源：VehicleDataHub.c0() 的键位（speedKph/rpm/gear/oilC/fuelPct/…）
            opUltraView.setData(data);
            opUltraView.setNightMode(dark);
            opUltraView.setLayout(activeLayoutId);
        }
        UltraEntertainmentConfig entCfg = UltraEntertainmentConfig.load(c);
        boolean entActive = entCfg != null && entCfg.enabled;
        if (merchantNavCard != null) {
            MerchantNavSettings navSettings = MerchantNavSettings.from(entCfg);
            merchantNavCard.setSettings(navSettings);
            if (merchantClusterHostLayout != null) merchantClusterHostLayout.setSettings(navSettings);
        }
        if (surfaceView != null) {
            boolean isNavLayout = "livi.navFull".equals(activeLayoutId) || "livi.navMini".equals(activeLayoutId);
            float zoom = (merchantClusterHostLayout == null && entActive && entCfg.navigation && isNavLayout)
                    ? entCfg.navMapZoom : 1.0f;
            if (Math.abs(surfaceView.getScaleX() - zoom) > 0.005f) {
                surfaceView.setScaleX(zoom);
                surfaceView.setScaleY(zoom);
            }
        }
        if (mapsMediaView != null && mapsMediaView.getVisibility() == View.VISIBLE) {
            mapsMediaView.setNavGlassScale(entActive && entCfg.navigation ? entCfg.navGlassScale : 1.0f);
            Object sp = data.get("speedKph");
            Object gear = data.get("gear");
            mapsMediaView.update(sp instanceof Float ? (Float) sp : 0f,
                    gear instanceof String ? (String) gear : "--");
            mapsMediaView.setDayNight(dark);
        }
        if (linkedLyricView != null) {
            String line = latestLinkedLyric;
            OnlineLyricsClient.LyricLine timedLine = latestLinkedLine;
            boolean showLyric = entActive && entCfg.linkedLyrics && !line.isEmpty();
            if (showLyric) {
                CharSequence rendered = buildClusterLyricText(timedLine, line);
                linkedLyricView.setText(rendered);
                if (linkedLyricView.getVisibility() != View.VISIBLE) {
                    linkedLyricView.setVisibility(View.VISIBLE);
                }
                if (overlayContainer != null && overlayContainer.getVisibility() != View.VISIBLE) {
                    overlayContainer.setVisibility(View.VISIBLE);
                }
            } else if (linkedLyricView.getVisibility() != View.GONE) {
                linkedLyricView.setVisibility(View.GONE);
            }
        }
        // 仪表侧：把同一份状态转给整屏渲染器（显示条件与上面的文本窗一致）
        View stageView = linkedLyricsStageView;
        LinkedLyricsStage stage = linkedLyricsStage;
        if (stageView != null && stage != null) {
            try {
                stage.update(stageView, latestLinkedLine, latestLinkedElapsedMs, latestLinkedPlaying, latestFoliaEffect,
                        latestFoliaEnabled, entActive && entCfg.linkedLyrics && !latestLinkedLyric.isEmpty());
            } catch (Throwable t) {
                Log.w(TAG, "cluster lyrics stage: " + t.getClass().getSimpleName());
            }
        }
        if (skinView != null && skinView.getVisibility() == View.VISIBLE) {
            Object sp = data.get("speedKph");
            Object gear = data.get("gear");
            Object fuel = data.get("fuelPct");
            Object bat = data.get("batteryPct");
            Object cool = data.get("coolantC");
            skinView.update(sp instanceof Float ? (Float) sp : 0f, sp instanceof Float,
                    gear instanceof String ? (String) gear : "",
                    fuel instanceof Float ? (Float) fuel : Float.NaN,
                    bat instanceof Float ? (Float) bat : Float.NaN,
                    cool instanceof Float ? (Float) cool : Float.NaN);
            skinView.setDayNight(dark);
            Object road = data.get("navRoad");
            Object dist = data.get("navDistance");
            Object eta = data.get("navTimeLeft");
            Object man = data.get("navManeuver");
            Object dest = data.get("navDestinationDistance");
            skinView.setNav(man instanceof String ? (String) man : "",
                    road instanceof String ? (String) road : "",
                    dist instanceof String ? (String) dist : "",
                    eta instanceof String ? (String) eta : "");
            skinView.setNavFooter(eta instanceof String ? (String) eta : "",
                    dest instanceof String ? (String) dest : "");
        }
    }

    private void configureClusterWindow(Context ctx) {
        // 逐行对齐参照实现 vt3.q(CarPlayHostActivity, Presentation)：
        //   setBackgroundDrawable(黑) → setFormat(TRANSLUCENT) → clearFlags(DIM_BEHIND)
        //   → dimAmount=0、alpha=1 → 仅 !isShowing() 且可悬浮时才把 type 改成 2038
        try {
            Window w = getWindow();
            if (w == null) {
                return;
            }
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
            w.setFormat(android.graphics.PixelFormat.TRANSLUCENT);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            if (lp != null) {
                boolean activeStream = Hs5SessionState.isClusterStreamActive();
                lp.dimAmount = 0f;
                lp.alpha = activeStream ? 1f : 0f;
                overlayShown = activeStream;
                // Android 14 (API 34) 起强制校验 Window Context 类型（Presentation=2037）与
                // LayoutParams.type 一致，改成 2038 会让 show() 抛 IllegalArgumentException
                // （"Window Context's window type is 2037, while LayoutParams' type is set to 2038"），
                // 导致 Presentation 建不出来 → hasClusterPresentation()=false → 不声明 111 → 仪表无地图。
                // 旧系统仍按参照实现 vt3.q() 设 2038；API 34+ 保留 Presentation 默认 2037。
                if (!isShowing() && Build.VERSION.SDK_INT >= 26
                        && Build.VERSION.SDK_INT < 34
                        && Settings.canDrawOverlays(ctx)) {
                    lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
                }
                w.setAttributes(lp);
            }
        } catch (Throwable t) {
            Log.w(TAG, "configureClusterWindow: " + t.getClass().getSimpleName());
        }
    }

    public void revealWindow() {
        setOverlayVisible(true);
    }

    /**
     * 参照实现 vt3.G（隐藏）/ vt3.e0（显示）等价物。隐藏时 decorView 保持 VISIBLE、窗口 alpha=0，
     * 不能用 GONE，否则系统会把 Presentation 当作不可见并回收 Surface；显示时恢复 alpha=1。
     * 已处于目标状态时幂等跳过（参照实现 p1 标志同义）。
     */
    public void setOverlayVisible(boolean visible) {
        if (overlayShown == visible) {
            return;
        }
        try {
            Window w = getWindow();
            if (w == null) {
                return;
            }
            View decor = w.getDecorView();
            if (decor != null) {
                decor.setVisibility(View.VISIBLE);
            }
            WindowManager.LayoutParams lp = w.getAttributes();
            if (lp != null) {
                lp.alpha = visible ? 1f : 0f;
                w.setAttributes(lp);
            }
            overlayShown = visible;
            Log.i(TAG, "cluster overlay " + (visible ? "shown" : "hidden") + " (111 stream state)");
        } catch (Throwable ignored) {
        }
    }

    public void bumpToTop() {
        mainHandler.post(() -> {
            try {
                if (!isShowing()) {
                    return;
                }
                Window w = getWindow();
                if (w != null) {
                    WindowManager.LayoutParams lp = w.getAttributes();
                    if (lp != null) {
                        w.setAttributes(lp);
                    }
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public View gaugePage() {
        return overlayContainer;
    }

    private CharSequence buildClusterLyricText(OnlineLyricsClient.LyricLine line, String fallbackText) {
        if (line == null || !latestFoliaEnabled) {
            return fallbackText;
        }
        java.util.List<OnlineLyricsClient.WordRenderToken> tokens =
                OnlineLyricsClient.tokenizeLine(line, latestLinkedElapsedMs);
        if (tokens.isEmpty()) {
            return fallbackText;
        }
        int highlightColor = (latestFoliaEffect == UltraEntertainmentConfig.FOLIA_CAPPELLA
                || latestFoliaEffect == UltraEntertainmentConfig.FOLIA_CAD)
                ? 0xFFFDE68A : 0xFF7DD3FC;
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        for (OnlineLyricsClient.WordRenderToken tok : tokens) {
            int start = ssb.length();
            ssb.append(tok.text);
            int end = ssb.length();
            if (tok.progress > 0f) {
                ssb.setSpan(new ForegroundColorSpan(highlightColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (tok.progress < 1f && (latestFoliaEffect == UltraEntertainmentConfig.FOLIA_LUMI
                        || latestFoliaEffect == UltraEntertainmentConfig.FOLIA_CAD)) {
                    ssb.setSpan(new RelativeSizeSpan(1.14f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
        return ssb;
    }

    /**
     * 计算 TextureView 等比例完整适配（fit-center）所需的附加缩放因子 {sx, sy}（纯数学，供 JVM 单测）。
     * TextureView 默认会把 srcW×srcH 非等比拉伸到 viewW×viewH，施加 (sx, sy) 后恢复严格等比完整显示；
     * 未刷 V14 双表盘模拟副屏（1030×508）播放 1920×720 Ultra 流时与物理仪表共用
     * {@link MerchantClusterHostLayout#computeFitScale} 左右表圈安全内边距（800×300，居中避开左右圆形表圈）。
     */
    static float[] computeTextureFitCenterScale(int viewW, int viewH, int srcW, int srcH) {
        if (viewW <= 0 || viewH <= 0 || srcW <= 0 || srcH <= 0) {
            return new float[]{1f, 1f};
        }
        float scaleX = (float) viewW / srcW;
        float scaleY = (float) viewH / srcH;
        float fitScale = MerchantClusterHostLayout.computeFitScale(viewW, viewH, srcW, srcH);
        return new float[]{fitScale / scaleX, fitScale / scaleY};
    }

    private void applyTextureFitCenter(TextureView texture, SurfaceTexture st, int viewW, int viewH) {
        if (texture == null || viewW <= 0 || viewH <= 0) {
            return;
        }
        try {
            int[] declared = UltraClusterWindow.declaredClusterSize(getContext(), getDisplay());
            if (declared == null || declared.length != 2 || declared[0] <= 0 || declared[1] <= 0) {
                return;
            }
            if (st != null) {
                st.setDefaultBufferSize(declared[0], declared[1]);
            }
            float[] scale = computeTextureFitCenterScale(viewW, viewH, declared[0], declared[1]);
            Matrix matrix = new Matrix();
            matrix.setScale(scale[0], scale[1], viewW * 0.5f, viewH * 0.5f);
            texture.setTransform(matrix);
        } catch (Throwable ignored) {
        }
    }

    private void refreshVideoGeometry() {
        try {
            int[] declared = UltraClusterWindow.declaredClusterSize(getContext(), getDisplay());
            if (declared == null || declared.length != 2 || declared[0] <= 0 || declared[1] <= 0) {
                return;
            }
            if (merchantClusterHostLayout != null) {
                merchantClusterHostLayout.setSourceSize(declared[0], declared[1]);
            } else if (surfaceView instanceof TextureView) {
                TextureView tv = (TextureView) surfaceView;
                applyTextureFitCenter(tv, tv.getSurfaceTexture(), tv.getWidth(), tv.getHeight());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 覆盖层可见性只跟随 111 流真实推流状态（参照实现 F3.contains(111)）。 */
    private void syncOverlayToStream() {
        boolean active = Hs5SessionState.isClusterStreamActive();
        if (active) {
            refreshVideoGeometry();
        }
        setOverlayVisible(active);
    }

    private void onClusterStreamActiveChanged(boolean active) {
        mainHandler.post(() -> {
            if (active) {
                refreshVideoGeometry();
            }
            setOverlayVisible(active);
        });
    }

    private void postLinkedLyricUpdate() {
        mainHandler.post(() -> tickOverlay(getContext()));
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (activeRef.get() == this) {
            activeRef.clear();
        }
        Hs5SessionState.setClusterStreamListener(null);
        Surface s = streamSurface;
        streamSurface = null;
        if (s != null) {
            try {
                UltraClusterWindow.clearPresentationSurface(s);
            } catch (Throwable ignored) {
            }
        }
    }
}
