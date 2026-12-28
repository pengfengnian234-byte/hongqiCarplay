package com.carup.car.panel;

import android.accessibilityservice.AccessibilityService;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/** 无障碍服务仅记录连接与桌面事件，不触发保活或启动恢复。 */
public final class AutoStartAccessibilityService extends AccessibilityService {
    private static final String TAG = "CARUP-A11Y-AUTOSTART";
    private long lastLauncherLogElapsedMs = 0L;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Log.i(TAG, "AutoStartAccessibilityService connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !"com.faw.hqzl3.launcherapp".contentEquals(pkg)) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastLauncherLogElapsedMs < 60_000L) return;
        lastLauncherLogElapsedMs = now;
        Log.i(TAG, "launcher accessibility event observed");
    }

    @Override
    public void onInterrupt() {
    }

}
