package com.carup.car.ultra.merchant;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * w44 逐项移植的容器：视频裁剪 FrameLayout、既有叠加层与导航卡。
 * physicalWidth / physicalHeight = 视频源尺寸，即声明给手机的仪表像素尺寸（参照实现 vt3.java:2353-2357
 * 传给 w44 的是 cluster_size_override 那个 dq2，默认 1920×720）；/info 与这里必须用同一个值。
 */
public final class MerchantClusterHostLayout extends ViewGroup {
    private final SurfaceView video;
    private final View contentOverlay;
    private final MerchantNavOverlayView navigation;
    private int physicalWidth;
    private int physicalHeight;
    private final FrameLayout videoFrame;
    private MerchantNavSettings settings = MerchantNavSettings.defaults();
    private MerchantGlassPreview glassPreview;

    public MerchantClusterHostLayout(Context context, SurfaceView video, View contentOverlay,
                                     MerchantNavOverlayView navigation, int physicalWidth, int physicalHeight) {
        super(context);
        this.video = video;
        this.contentOverlay = contentOverlay;
        this.navigation = navigation;
        this.physicalWidth = Math.max(1, physicalWidth);
        this.physicalHeight = Math.max(1, physicalHeight);
        videoFrame = new FrameLayout(context);
        videoFrame.setClipChildren(true);
        videoFrame.setClipToPadding(true);
        ViewGroup.LayoutParams current = video.getLayoutParams();
        if (current instanceof FrameLayout.LayoutParams) {
            videoFrame.addView(video, current);
        } else {
            videoFrame.addView(video, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        setWillNotDraw(false);
        addView(videoFrame, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (contentOverlay != null) {
            addView(contentOverlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        addView(navigation, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public MerchantNavOverlayView getNavigationOverlay() { return navigation; }
    public MerchantNavSettings getSettings() { return settings; }
    public SurfaceView getVideo() { return video; }

    /** 运行期同步视频源尺寸（例如首次连接协商完 CarPlay Ultra 后从 1030×508 更新为 1920×720）。 */
    public void setSourceSize(int width, int height) {
        int nextW = Math.max(1, width);
        int nextH = Math.max(1, height);
        if (physicalWidth == nextW && physicalHeight == nextH) {
            return;
        }
        physicalWidth = nextW;
        physicalHeight = nextH;
        requestLayout();
        invalidate();
    }

    public void setSettings(MerchantNavSettings value) {
        MerchantNavSettings next = value == null ? MerchantNavSettings.defaults() : value;
        if (settings.equals(next)) return;
        settings = next;
        navigation.setSettings(next);
        requestLayout();
        invalidate();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        setMeasuredDimension(width, height);
        navigation.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        if (contentOverlay != null) {
            contentOverlay.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }

        // 等比例完整适配（fit-center）：按 min(usableWidth/srcW, height/srcH) 居中完整显示整幅画面，
        // 绝不裁切左上角导航卡/左下角到达时间/道路边缘，也不拉伸变形；
        // - 未刷 V14 双表盘（1030×509）播放 1920×720 Ultra 流时，左右各避让 115px 圆形表圈遮挡区，
        //   居中显示 800×300（left=115, top=105），左上角转向卡与左下角到达时间完整露出零遮挡；
        // - V14 全屏（1920×720）或普通 CarPlay（1030×508）无表圈内缩，1:1 铺满无黑边。
        float zoom = settings.enabled ? settings.clampedMapZoom() : 1.0f;
        int[] rect = computeFitCenterLayout(width, height, physicalWidth, physicalHeight, zoom);
        ViewGroup.LayoutParams raw = video.getLayoutParams();
        FrameLayout.LayoutParams lp;
        if (raw instanceof FrameLayout.LayoutParams) {
            lp = (FrameLayout.LayoutParams) raw;
        } else {
            lp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
            video.setLayoutParams(lp);
        }
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.width = rect[0];
        lp.height = rect[1];
        lp.leftMargin = rect[2];
        lp.topMargin = rect[3];
        videoFrame.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        videoFrame.layout(0, 0, width, height);
        if (contentOverlay != null) contentOverlay.layout(0, 0, width, height);
        navigation.layout(0, 0, width, height);
    }

    /**
     * 未刷 V14 原厂双表盘仪表（1030×509）左右圆形表圈向内遮挡约 115px（≈11.17%），
     * 而 CarPlay Ultra MapsMedia 主题内置左侧安全区仅 100/1920（在 1030 宽下仅 54px），
     * 导致左上角转向卡与左下角到达时间左侧被左表圈挡住。
     */
    private static final float STOCK_DUAL_GAUGE_HORIZONTAL_INSET_RATIO = 115f / 1030f;

    /**
     * 计算未刷 V14 双表盘副屏播放 1920×720 Ultra 流所需的单侧水平表圈避让内边距（px）；
     * 已刷 V14（>=1600px）与普通 CarPlay（非 1920 源）返回 0，保持 1:1 铺满。
     */
    public static int computeHorizontalBezelInset(int viewWidth, int srcWidth) {
        if (viewWidth <= 0 || srcWidth < 1920 || viewWidth >= 1600) {
            return 0;
        }
        int inset = Math.round(viewWidth * STOCK_DUAL_GAUGE_HORIZONTAL_INSET_RATIO);
        return Math.min(inset, Math.max(0, (viewWidth - 2) / 2));
    }

    /** 完整等比适配（fit-center）缩放比例：min(usableWidth/srcWidth, viewHeight/srcHeight)，不裁切不变形。 */
    public static float computeFitScale(int viewWidth, int viewHeight, int srcWidth, int srcHeight) {
        if (viewWidth <= 0 || viewHeight <= 0 || srcWidth <= 0 || srcHeight <= 0) {
            return 0f;
        }
        int hInset = computeHorizontalBezelInset(viewWidth, srcWidth);
        int usableW = Math.max(1, viewWidth - 2 * hInset);
        return Math.min((float) usableW / srcWidth, (float) viewHeight / srcHeight);
    }

    /** 计算等比完整适配并居中后的视频尺寸与偏移：{videoWidth, videoHeight, leftMargin, topMargin}。 */
    public static int[] computeFitCenterLayout(
            int viewWidth, int viewHeight, int srcWidth, int srcHeight, float zoom) {
        float safeZoom = Float.isFinite(zoom) && zoom > 0f ? zoom : 1.0f;
        float scale = computeFitScale(viewWidth, viewHeight, srcWidth, srcHeight) * safeZoom;
        int videoW = Math.max(1, Math.round(srcWidth * scale));
        int videoH = Math.max(1, Math.round(srcHeight * scale));
        int left = Math.round((viewWidth - videoW) * 0.5f);
        int top = Math.round((viewHeight - videoH) * 0.5f);
        return new int[]{videoW, videoH, left, top};
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(0xFF000000);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (glassPreview == null) glassPreview = new MerchantGlassPreview(video, navigation);
    }

    @Override protected void onDetachedFromWindow() {
        MerchantGlassPreview preview = glassPreview;
        glassPreview = null;
        if (preview != null) preview.close();
        super.onDetachedFromWindow();
    }
}
