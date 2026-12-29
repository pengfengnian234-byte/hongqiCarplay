package com.carup.car.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 参照实现 DisplayStartupService 同款前台服务：开机在 120 秒窗口内只读检查并应用
 * 1920×720，显示未就绪时每 5 秒重试；已是目标尺寸/保护锁/完成即停止。
 *
 * 状态机本身在 {@link HdDisplaySwitcher#autoApplyOnBoot}，
 * 本服务只负责“前台存活 + 120 秒窗口 + 定时重试”。
 */
public final class ClusterDisplayStartupService extends Service {

    private static final String TAG = "CARUP-DISPLAY-SVC";
    private static final String CHANNEL = "hs5_display_startup";
    private static final int NOTIF_ID = 6312;
    private static final long WINDOW_MS = 120_000L;

    private ScheduledExecutorService executor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable watchdogTask = this::watchdog;
    private volatile boolean stopped;
    private long deadline;
    /** 过程日志（参照实现 E0.a 落盘，写入点 DisplayStartupService.java:126、141、158、194）。 */
    private static final String STAGE = "HS5Startup";
    private final StartupProcessLog processLog = new StartupProcessLog();

    private void record(String detail) {
        if (detail == null) return;
        Log.i(TAG, "auto-hd: " + detail);
        try {
            for (String line : processLog.note(detail)) {
                StartupRecoveryLogStore.append(getApplicationContext(), STAGE, line);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean ensureForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "自动全屏", NotificationManager.IMPORTANCE_LOW));
        }
        Notification notif = (Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this))
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("HS5 仪表控制")
                .setContentText("正在检查 Android 显示尺寸")
                .setOngoing(true)
                .build();
        boolean fgStarted = false;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
            fgStarted = true;
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed: " + t.getClass().getSimpleName());
            if (Build.VERSION.SDK_INT >= 29 && Build.VERSION.SDK_INT < 34) {
                try {
                    startForeground(NOTIF_ID, notif);
                    fgStarted = true;
                } catch (Throwable ignored) {
                }
            }
        }
        return fgStarted;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!ensureForegroundNotification() && Build.VERSION.SDK_INT >= 34) {
            stopped = true;
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!ensureForegroundNotification() && Build.VERSION.SDK_INT >= 34) {
            stopped = true;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (executor != null) {
            return START_NOT_STICKY;
        }
        deadline = SystemClock.elapsedRealtime() + WINDOW_MS;
        // 参照实现 DisplayStartupService.java:194：「优先检查自动全屏，无需等待仪表连接」
        record("开始开机自动全屏检查，无需等待仪表连接");
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "carup-display-startup");
            t.setDaemon(true);
            return t;
        });
        // 参照实现 onStartCommand：立即开始只读检查，并在主线程挂 120s 看门狗（避免单线程阻塞延迟触发）
        executor.schedule(this::attempt, 0L, TimeUnit.MILLISECONDS);
        mainHandler.removeCallbacks(watchdogTask);
        mainHandler.postDelayed(watchdogTask, WINDOW_MS + 1000L);
        return START_NOT_STICKY;
    }

    private void attempt() {
        if (stopped) {
            return;
        }
        boolean retry;
        // 每次检查只落盘最后一条结论（参照实现 DisplayStartupService.java:143、158）；apply1920 的过程细节只进 logcat，
        // 免得把开机恢复日志的 50 条上限占满。
        final String[] lastMsg = {null};
        try {
            retry = HdDisplaySwitcher.autoApplyOnBoot(this, msg -> {
                lastMsg[0] = msg;
                Log.i(TAG, "auto-hd: " + msg);
            });
        } catch (Throwable t) {
            Log.w(TAG, "auto-hd transient check failed: " + t.getClass().getSimpleName());
            record("自动全屏检查失败：" + t.getClass().getSimpleName());
            retry = SystemClock.elapsedRealtime() < deadline;
        }
        record(lastMsg[0]);
        if (retry && !stopped && SystemClock.elapsedRealtime() < deadline) {
            try {
                executor.schedule(this::attempt, 5000L, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
            }
            return;
        }
        finish();
    }

    private void watchdog() {
        if (!stopped) {
            record("120s 窗口结束，停止自动刷新");
            finish();
        }
    }

    private void finish() {
        if (stopped) {
            return;
        }
        stopped = true;
        // 参照实现 DisplayStartupService（字节码 493-529）：收尾先写启动日志再 stopSelf
        record("开机自动全屏检查结束");
        try {
            Intent done = new Intent(HdDisplaySwitcher.ACTION_DISPLAY_STARTUP_DONE);
            done.setPackage(getPackageName());
            sendBroadcast(done);
        } catch (Throwable ignored) {
        }
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopped = true;
        mainHandler.removeCallbacks(watchdogTask);
        ScheduledExecutorService e = executor;
        executor = null;
        if (e != null) {
            try {
                e.shutdownNow();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }
}
