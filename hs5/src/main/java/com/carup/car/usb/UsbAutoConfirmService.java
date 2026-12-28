package com.carup.car.usb;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.List;

/**
 * Opt-in AccessibilityService to auto-confirm SystemUI USB permission dialogs
 * when armed before USB attach/re-open (aligned with 22hs5play UsbAutoConfirmService).
 */
public final class UsbAutoConfirmService extends AccessibilityService {
    private static final String TAG = "CarUpUsbA11y";
    private static final long DEFAULT_ARM_MS = 15_000L;
    private static final List<String> POSITIVE_BUTTON_IDS = Arrays.asList(
            "com.android.systemui:id/button1",
            "android:id/button1"
    );

    private static volatile long armedUntilMs = 0L;

    public static void arm() {
        arm(DEFAULT_ARM_MS);
    }

    public static void arm(long durationMs) {
        if (durationMs <= 0L) {
            armedUntilMs = 0L;
            return;
        }
        armedUntilMs = SystemClock.elapsedRealtime() + durationMs;
    }

    public static void disarm() {
        armedUntilMs = 0L;
    }

    public static boolean isArmed() {
        return SystemClock.elapsedRealtime() < armedUntilMs;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || SystemClock.elapsedRealtime() >= armedUntilMs) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !"com.android.systemui".equals(pkg.toString())) {
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }
        AccessibilityNodeInfo positiveBtn = null;
        for (String viewId : POSITIVE_BUTTON_IDS) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes == null) {
                continue;
            }
            for (AccessibilityNodeInfo node : nodes) {
                if (node != null && node.isClickable() && node.isEnabled()) {
                    positiveBtn = node;
                    break;
                }
            }
            if (positiveBtn != null) {
                break;
            }
        }
        if (positiveBtn == null) {
            Log.i(TAG, "armed USB dialog visible but no positive button found");
            return;
        }
        boolean clicked = false;
        try {
            clicked = positiveBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } catch (Throwable t) {
            Log.w(TAG, "USB confirm click failed: " + t.getMessage());
        }
        if (clicked) {
            armedUntilMs = 0L;
            Log.i(TAG, "USB permission dialog auto-confirmed");
        } else {
            Log.w(TAG, "USB permission confirm click was rejected by the view");
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
            setServiceInfo(info);
        }
        Log.i(TAG, "UsbAutoConfirmService connected; waiting for an armed USB permission dialog");
    }
}
