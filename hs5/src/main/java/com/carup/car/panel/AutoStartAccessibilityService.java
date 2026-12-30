package com.carup.car.panel;

import android.accessibilityservice.AccessibilityService;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

import com.carup.car.cluster.Hs5VehicleLifecycleGuard;
import com.carup.car.hs5.Hs5DevicePolicy;
import com.carup.car.keepalive.KeepAliveBoot;
import com.carup.car.wireless.ApInfoBridge;
import com.carup.car.wireless.Hs5LocalApCoordinator;

/**
 * 借鉴红旗车机开机自运行兜底机制：
 * 冷启动 BOOT_COMPLETED 延迟/漏发、STR 隔夜休眠唤醒或进程被杀后，由系统 AccessibilityManagerService
 * 自动重绑并拉起进程；在开启「开机自启」且未熄火挂起时，自动确保保活守护服务与 5GHz 自建 AP 就绪。
 * 不抢占前台界面、不修改系统分区。
 */
public final class AutoStartAccessibilityService extends AccessibilityService {
    private static final String TAG = "CARUP-A11Y-AUTOSTART";
    private long lastLauncherRecoveryElapsedMs = 0L;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Log.i(TAG, "AutoStartAccessibilityService connected");
        ensureKeepAliveAndAp("service-connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !"com.faw.hqzl3.launcherapp".contentEquals(pkg)) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastLauncherRecoveryElapsedMs < 60_000L) return;
        lastLauncherRecoveryElapsedMs = now;
        Log.i(TAG, "launcher accessibility event observed");
        ensureKeepAliveAndAp("launcher-wake");
    }

    private void ensureKeepAliveAndAp(String reason) {
        try {
            if (!KeepAliveBoot.isAutoStartAllowed(this)) {
                return;
            }
            if (Hs5VehicleLifecycleGuard.isPowerSuspended()) {
                return;
            }
            KeepAliveBoot.ensureGuardRunning(this);
            if (Hs5DevicePolicy.isAutoApEnabled(this) && !ApInfoBridge.isLocalApUp()) {
                Log.i(TAG, "ensureKeepAliveAndAp(" + reason + "): triggering AP bring-up");
                Hs5LocalApCoordinator.autoStartLocalApOnce(this);
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensureKeepAliveAndAp(" + reason + ") failed: " + t.getClass().getSimpleName());
        }
    }

    @Override
    public void onInterrupt() {
    }
}
