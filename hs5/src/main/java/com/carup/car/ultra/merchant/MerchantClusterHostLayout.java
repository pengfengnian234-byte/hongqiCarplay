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
    private final int physicalWidth;
    private final int physicalHeight;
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

        // 参照实现 w44.onMeasure（w44.java:109-111）：画布按 fit 等比缩放。这里的画布 = 视频源尺寸
        // （声明给手机的仪表像素尺寸）：声明 1920×720 时与 w44 写死的 1920/720 完全相同；
        // v2 在未刷 V14 的车上声明物理实际尺寸，此时画布 = 副屏，视频 1:1 铺满，
        // 不再被按 8:3 算出的横带裁掉上下。
        float fit = fitScale(width, height);
        int frameWidth = settings.enabled ? Math.round(physicalWidth * fit) : width;
        int frameHeight = settings.enabled ? Math.round(physicalHeight * fit) : height;
        ViewGroup.LayoutParams raw = video.getLayoutParams();
        FrameLayout.LayoutParams lp;
        if (raw instanceof FrameLayout.LayoutParams) {
            lp = (FrameLayout.LayoutParams) raw;
        } else {
            lp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
            video.setLayoutParams(lp);
        }
        if (settings.enabled) {
            // 参照实现 lx1.D：地图区 = 视频源按 mapZoom 放大后居中（zoom = 1 即整幅画面）。
            float zoom = settings.clampedMapZoom();
            lp.width = Math.max(1, Math.round(physicalWidth * zoom * fit));
            lp.height = Math.max(1, Math.round(physicalHeight * zoom * fit));
            lp.leftMargin = Math.round((physicalWidth * fit - lp.width) * 0.5f);
            lp.topMargin = Math.round((physicalHeight * fit - lp.height) * 0.5f);
        } else {
            lp.width = width;
            lp.height = height;
            lp.leftMargin = 0;
            lp.topMargin = 0;
        }
        videoFrame.measure(MeasureSpec.makeMeasureSpec(frameWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(frameHeight, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        float fit = fitScale(width, height);
        int x = settings.enabled ? Math.round((width - physicalWidth * fit) * 0.5f) : 0;
        int y = settings.enabled ? Math.round((height - physicalHeight * fit) * 0.5f) : 0;
        videoFrame.layout(x, y, x + videoFrame.getMeasuredWidth(), y + videoFrame.getMeasuredHeight());
        if (contentOverlay != null) contentOverlay.layout(0, 0, width, height);
        navigation.layout(0, 0, width, height);
    }

    /** 画布（视频源尺寸）等比缩放到本容器的比例——参照实现 w44 的 min(getWidth()/1920, getHeight()/720)。 */
    private float fitScale(int width, int height) {
        float w = Math.max(1, physicalWidth);
        float h = Math.max(1, physicalHeight);
        return Math.max(0f, Math.min(width / w, height / h));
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
