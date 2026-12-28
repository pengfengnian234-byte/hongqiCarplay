package com.carup.car.wireless;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbRequest;
import android.util.Log;

import java.nio.ByteBuffer;

/**
 * v522 (3.2.2) 对齐参照实现 22hs5play yh1.java:182-212：
 * 当 Android USB 主机控制器在 UsbRequest.queue() 偶发返回 false 时，
 * 关闭坏掉的旧 UsbRequest 并原位重建新 UsbRequest 重试（最多 2 轮），避免 iAP2/USBMUX 直接断链。
 */
public final class UsbMuxRetryHelper {
    private static final String TAG = "CARUP-USBMUX";

    private UsbMuxRetryHelper() {
    }

    /**
     * 唤醒可选的 SystemUI USB 授权自动确认无障碍窗口（45 秒，参照实现 rp1.f() wn2.a；仅 iPhone 权限请求调用）。
     */
    public static void armUsbAutoConfirm() {
        try {
            com.carup.car.usb.UsbAutoConfirmService.arm(45_000L);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 尝试重建并入队读取请求；成功返回新 UsbRequest（调用方需更新 pendingRead），均失败返回 null。
     */
    public static UsbRequest rebuildAndQueue(
            UsbDeviceConnection conn,
            UsbEndpoint inEndpoint,
            UsbRequest oldReq,
            ByteBuffer buf) {
        if (conn == null || inEndpoint == null || buf == null) {
            return null;
        }
        reapStuckReadAsync(oldReq, 50L);
        for (int attempt = 1; attempt <= 2; attempt++) {
            UsbRequest fresh = null;
            try {
                fresh = new UsbRequest();
                if (!fresh.initialize(conn, inEndpoint)) {
                    closeQuietly(fresh);
                    continue;
                }
                buf.clear();
                if (fresh.queue(buf)) {
                    Log.w(TAG, "USBMUX read request rebuilt, USB/iAP2 link kept open (attempt=" + attempt + ")");
                    return fresh;
                }
                closeQuietly(fresh);
            } catch (Throwable t) {
                Log.w(TAG, "USBMUX rebuild attempt=" + attempt + " failed: " + t.getClass().getSimpleName());
                closeQuietly(fresh);
            }
        }
        return null;
    }

    /** 独立 usbmux-read-reaper 守护线程异步取消并关闭卡死 UsbRequest（对齐 reference implementation yh1.java）。 */
    public static void reapStuckReadAsync(final UsbRequest req, final long delayMs) {
        if (req == null) {
            return;
        }
        Thread reaper = new Thread(() -> {
            try {
                if (delayMs > 0L) {
                    try {
                        req.cancel();
                    } catch (Throwable ignored) {
                    }
                    Thread.sleep(delayMs);
                }
            } catch (InterruptedException ignored) {
            }
            closeQuietly(req);
        }, "usbmux-read-reaper");
        reaper.setDaemon(true);
        reaper.start();
    }

    private static void closeQuietly(UsbRequest req) {
        if (req == null) {
            return;
        }
        try {
            req.cancel();
        } catch (Throwable ignored) {
        }
        try {
            req.close();
        } catch (Throwable ignored) {
        }
    }
}
