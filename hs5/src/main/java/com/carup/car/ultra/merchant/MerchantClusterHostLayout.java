package com.carup.car.ultra.merchant;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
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

        // 等比例居中裁切（center-crop）铺满整块物理仪表区域：
        // - 视频源 1920×720 投到未刷 V14 的 1030×509 仪表区时，按 max(1030/1920, 509/720) 等比放大到 1357×509
        //   并居中（leftMargin=-163, topMargin=0），既完全不变形、又无上下黑边，左右多余边缘自然裁掉；
        // - V14 全屏（1920×720）或普通 CarPlay（1030×508）宽高比一致，1:1 原样铺满不裁切。
        float zoom = settings.enabled ? settings.clampedMapZoom() : 1.0f;
        int[] rect = computeCenterCropLayout(width, height, physicalWidth, physicalHeight, zoom);
        ViewGroup.LayoutParams raw = video.getLayoutParams();
        FrameLayout.LayoutParams lp;
        if (raw instanceof FrameLayout.LayoutParams) {
            lp = (FrameLayout.LayoutParams) raw;
        } else {
            lp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
            video.setLayoutParams(lp);
        }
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

    /** 居中裁切（center-crop）等比缩放比例：max(viewWidth/srcWidth, viewHeight/srcHeight)。 */
    public static float computeFillScale(int viewWidth, int viewHeight, int srcWidth, int srcHeight) {
        if (viewWidth <= 0 || viewHeight <= 0 || srcWidth <= 0 || srcHeight <= 0) {
            return 0f;
        }
        return Math.max((float) viewWidth / srcWidth, (float) viewHeight / srcHeight);
    }

    /** 计算等比放大并居中裁切后的视频尺寸与偏移：{videoWidth, videoHeight, leftMargin, topMargin}。 */
    public static int[] computeCenterCropLayout(
            int viewWidth, int viewHeight, int srcWidth, int srcHeight, float zoom) {
        float safeZoom = Float.isFinite(zoom) && zoom > 0f ? zoom : 1.0f;
        float scale = computeFillScale(viewWidth, viewHeight, srcWidth, srcHeight) * safeZoom;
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
