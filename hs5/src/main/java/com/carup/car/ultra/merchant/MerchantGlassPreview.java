package com.carup.car.ultra.merchant;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;

/** 参照实现 o64/t9 的 PixelCopy 预览：主线程 guard、192×72 采样、160×16 裁图和异步校验。 */
public final class MerchantGlassPreview implements AutoCloseable {
    private static final long RETRY_MS = 650L;
    private final SurfaceView surface;
    private final MerchantNavOverlayView target;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread worker = new HandlerThread("hs5-ultra-glass");
    private final Handler callbackHandler;
    private volatile boolean closed;
    private volatile Bitmap pendingSource;
    private volatile boolean requestInFlight;
    private Bitmap backdrop;

    private final Runnable capture = this::captureOnce;

    public MerchantGlassPreview(SurfaceView surface, MerchantNavOverlayView target) {
        this.surface = surface;
        this.target = target;
        worker.start();
        callbackHandler = new Handler(worker.getLooper());
        main.post(capture);
    }

    private void captureOnce() {
        if (closed) return;
        MerchantNavSettings settings = target.getSettings();
        Surface holderSurface = surface.getHolder().getSurface();
        if (!captureGuard(settings.enabled, settings.navigation, target.getRoute() != null,
                target.isParkedMediaActive(), target.isMapVideoActive(),
                target.getVisibility() == View.VISIBLE, target.getWindowVisibility() == View.VISIBLE,
                holderSurface != null && holderSurface.isValid(),
                surface.getWidth() == 0 || surface.getHeight() == 0,
                target.getWidth() == 0 || target.getHeight() == 0)) {
            clearBackdrop();
            scheduleNext();
            return;
        }

        int generation = target.getMapGeneration();
        long now = android.os.SystemClock.elapsedRealtime();
        boolean hasLaneOrLight = target.hasLaneOrLight(now);
        MerchantNavGeometry geometry = new MerchantNavGeometry(settings, hasLaneOrLight);
        RectF frame = geometry.videoRect;
        float fit = Math.min(target.getWidth() / 1920f, target.getHeight() / 720f);
        Object rawParent = surface.getParent();
        if (!(rawParent instanceof View)) {
            clearBackdrop();
            scheduleNext();
            return;
        }
        View parent = (View) rawParent;
        Rect surfaceFrame = surface.getHolder().getSurfaceFrame();
        float xOffset = ((target.getWidth() - 1920f * fit) * 0.5f) - parent.getLeft() - surface.getLeft();
        float yOffset = ((target.getHeight() - 720f * fit) * 0.5f) - parent.getTop() - surface.getTop();
        float sx = surfaceFrame.width() / (float) Math.max(1, surface.getWidth());
        float sy = surfaceFrame.height() / (float) Math.max(1, surface.getHeight());
        int[] sr = sourceRect((frame.left * fit + xOffset) * sx, (frame.top * fit + yOffset) * sy,
                (frame.right * fit + xOffset) * sx, (frame.bottom * fit + yOffset) * sy,
                surfaceFrame.left, surfaceFrame.top, surfaceFrame.right, surfaceFrame.bottom);
        if (sr[0] == 0) {
            clearBackdrop();
            scheduleNext();
            return;
        }
        Rect source = new Rect(sr[1], sr[2], sr[3], sr[4]);

        Bitmap sample = Bitmap.createBitmap(192, 72, Bitmap.Config.ARGB_8888);
        pendingSource = sample;
        requestInFlight = true;
        try {
            PixelCopy.request(holderSurface, source, sample, result -> {
                if (pendingSource == sample) pendingSource = null;
                requestInFlight = false;
                if (closed) {
                    recycle(sample);
                    worker.quitSafely();
                    return;
                }
                Bitmap cropped = result == PixelCopy.SUCCESS && shouldCrop(true, settings, target.getRoute() != null)
                        ? cropAndBlur(sample, settings, hasLaneOrLight) : null;
                recycle(sample);
                main.post(() -> {
                    if (closed) {
                        recycle(cropped);
                        return;
                    }
                    if (acceptBackdrop(settings, target.getSettings(), generation, target.getMapGeneration(),
                            target.isParkedMediaActive(), target.isMapVideoActive())) {
                        replaceBackdrop(cropped);
                    } else {
                        recycle(cropped);
                    }
                    scheduleNext();
                });
            }, callbackHandler);
        } catch (IllegalArgumentException ignored) {
            if (pendingSource == sample) pendingSource = null;
            requestInFlight = false;
            recycle(sample);
            clearBackdrop();
            if (closed) worker.quitSafely();
            else scheduleNext();
        }
    }

    private Bitmap cropAndBlur(Bitmap sample, MerchantNavSettings settings, boolean hasLaneOrLight) {
        Rect crop = new Rect();
        int[] c = cropRect(settings, hasLaneOrLight);
        crop.set(c[0], c[1], c[2], c[3]);
        Bitmap result = Bitmap.createBitmap(160, 16, Bitmap.Config.ARGB_8888);
        new Canvas(result).drawBitmap(sample, crop, new RectF(0f, 0f, 160f, 16f),
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        blurRgb(result, 3);
        return result;
    }

    /** 参照实现 t9.java:47-53 guard：任一条件不满足则清图重试。 */
    public static boolean captureGuard(boolean settingsEnabled, boolean settingsNavigation, boolean hasRoute,
                                       boolean parkedMediaActive, boolean mapVideoActive, boolean targetVisible,
                                       boolean windowVisible, boolean surfaceValid, boolean surfaceEmpty,
                                       boolean targetEmpty) {
        return settingsEnabled && settingsNavigation && hasRoute && !parkedMediaActive && mapVideoActive
                && targetVisible && windowVisible && surfaceValid && !surfaceEmpty && !targetEmpty;
    }

    /** 参照实现 t9.java:55-70：source = round((frame*fit + offset) * sx)；需 intersect(surfaceFrame) 非空。 */
    public static int[] sourceRect(float left, float top, float right, float bottom,
                                  int frameLeft, int frameTop, int frameRight, int frameBottom) {
        int l = Math.round(left), t = Math.round(top), r = Math.round(right), b = Math.round(bottom);
        int il = Math.max(l, frameLeft), it = Math.max(t, frameTop);
        int ir = Math.min(r, frameRight), ib = Math.min(b, frameBottom);
        boolean ok = il < ir && it < ib;
        return new int[]{ok ? 1 : 0, ok ? il : 0, ok ? it : 0, ok ? ir : 0, ok ? ib : 0};
    }

    /** 参照实现 t9.java:78-82 + l22.G：crop = round(safeRect / 10)。 */
    public static int[] cropRect(MerchantNavSettings settings, boolean hasLaneOrLight) {
        float[] card = MerchantNavGeometry.safeRectCoordinates(settings, hasLaneOrLight);
        return new int[]{Math.round(card[0] / 10f), Math.round(card[1] / 10f),
                Math.round(card[2] / 10f), Math.round(card[3] / 10f)};
    }

    /** 参照实现 t9.java:78-82：仅 copySuccess && settings.b && route!=null 时才创建 160×16。 */
    public static boolean shouldCrop(boolean copySuccess, MerchantNavSettings settings, boolean hasRoute) {
        return copySuccess && settings.navigation && hasRoute;
    }

    /** 参照实现 wz：异步校验 settings/generation/非驻车媒体/地图活跃。 */
    public static boolean acceptBackdrop(MerchantNavSettings atCapture, MerchantNavSettings now,
                                         int generationAtCapture, int generationNow,
                                         boolean parkedMediaActive, boolean mapVideoActive) {
        return atCapture.equals(now) && generationAtCapture == generationNow
                && !parkedMediaActive && mapVideoActive;
    }

    /** zp2.b 的两轮水平/垂直 RGB 均值模糊（纯 int[] 版，供单测与 blurRgb 共用）。 */
    public static int[] blurRgbPixels(int[] pixels, int width, int height, int radius) {
        int[] cur = pixels.clone();
        for (int pass = 0; pass < 2; pass++) {
            for (int axis = 0; axis < 2; axis++) {
                int[] next = new int[cur.length];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int red = 0, green = 0, blue = 0;
                        for (int d = -radius; d <= radius; d++) {
                            int px = axis == 0 ? Math.max(0, Math.min(width - 1, x + d)) : x;
                            int py = axis == 0 ? y : Math.max(0, Math.min(height - 1, y + d));
                            int color = cur[py * width + px];
                            red += (color >> 16) & 0xFF;
                            green += (color >> 8) & 0xFF;
                            blue += color & 0xFF;
                        }
                        int n = radius * 2 + 1;
                        // 参照实现 zp2.b：输出 alpha=255，RGB 均值（位运算）
                        next[y * width + x] = 0xFF000000 | ((red / n) << 16) | ((green / n) << 8) | (blue / n);
                    }
                }
                cur = next;
            }
        }
        return cur;
    }

    /** zp2.b 的两轮水平/垂直 RGB 均值模糊子集。 */
    private static void blurRgb(Bitmap bitmap, int radius) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        bitmap.setPixels(blurRgbPixels(pixels, width, height, radius), 0, width, 0, 0, width, height);
    }

    private void clearBackdrop() { replaceBackdrop(null); }

    private void replaceBackdrop(Bitmap next) {
        Bitmap old = backdrop;
        backdrop = next;
        target.setNavigationBackdrop(next);
        if (old != null && old != next) recycle(old);
    }

    private void scheduleNext() {
        if (!closed) main.postDelayed(capture, RETRY_MS);
    }

    private static void recycle(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(capture);
        target.setNavigationBackdrop(null);
        recycle(backdrop);
        backdrop = null;
        if (!requestInFlight) worker.quitSafely();
    }
}
