package com.carup.car.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.cluster.TurnAvmEngine;
import com.carup.car.cluster.TurnAvmService;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 参照实现 StartupRecoveryService 同款前台服务：开机恢复 360 联动。
 * 未就绪时每 5 秒重试，最长 120 秒；就绪或超时即停止。
 */
public final class ClusterStartupRecoveryService extends Service {

    private static final String TAG = "CARUP-RECOVERY-SVC";
    private static final String CHANNEL = "hs5_startup_recovery";
    private static final int NOTIF_ID = 6310;
    private static final long WINDOW_MS = 120_000L;

    private ScheduledExecutorService executor;
    private volatile boolean stopped;
    private long deadline;
    /** 过程日志（参照实现 E0.a 落盘 startup_recovery_v1/log，v2 只打了 logcat）。 */
    private static final String STAGE = "HS5Startup";
    private final StartupProcessLog processLog = new StartupProcessLog();
    private volatile boolean overWindowLogged;

    /** 过程日志同时打 logcat 与开机恢复日志；同一句连续出现只落盘第一次（见 StartupProcessLog）。 */
    private void record(String detail) {
        Log.i(TAG, detail);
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
                    CHANNEL, "后台连接与自启", NotificationManager.IMPORTANCE_LOW));
        }
        Notification notif = (Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this))
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("HS5 仪表控制")
                .setContentText("正在后台恢复 360 联动")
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
            record("后台恢复启动失败：Android 14 起前台服务类型受限，startForeground 被拒");
            stopped = true;
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!ensureForegroundNotification() && Build.VERSION.SDK_INT >= 34) {
            record("后台恢复启动失败：Android 14 起前台服务类型受限，startForeground 被拒");
            stopped = true;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (executor != null) {
            return stopped ? START_NOT_STICKY : START_STICKY;
        }
        boolean turnEnabled = getSharedPreferences(TurnAvmEngine.PREFS, 0)
                .getBoolean(TurnAvmEngine.KEY_ENABLED, false);
        if (!turnEnabled) {
            record("360 联动已关闭，跳过后台恢复");
            finish();
            return START_NOT_STICKY;
        }
        deadline = SystemClock.elapsedRealtime() + WINDOW_MS;
        // 参照实现 StartupRecoveryService.java:169：「开始后台恢复：持续重试，前期每 5 秒，长时间断线每 30 秒」
        record("开始后台恢复：360 联动，前期每 5 秒，120 秒后每 30 秒");
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "carup-startup-recovery");
            t.setDaemon(true);
            return t;
        });
        executor.schedule(this::attempt, 0L, TimeUnit.MILLISECONDS);
        executor.schedule(this::watchReady, 1000L, TimeUnit.MILLISECONDS);
        return START_STICKY;
    }

    private void watchReady() {
        if (stopped) {
            return;
        }
        if (TurnAvmEngine.isReady()) {
            record("360 联动已就绪");
            if (SystemClock.elapsedRealtime() <= deadline) {
                showReadyToast();
            }
            finish();
            return;
        }
        // 参照实现 StartupRecoveryService.java:127：「360 联动暂未就绪：<原因>」
        record("360 联动暂未就绪：" + TurnAvmEngine.notReadyReason());
        if (!overWindowLogged && SystemClock.elapsedRealtime() > deadline) {
            overWindowLogged = true;
            record("120 秒窗口已过，360 联动仍未就绪，转为每 30 秒重试");
        }
        try {
            executor.schedule(this::watchReady, 1000L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private void attempt() {
        if (stopped) {
            return;
        }
        boolean turnEnabled = getSharedPreferences(TurnAvmEngine.PREFS, 0)
                .getBoolean(TurnAvmEngine.KEY_ENABLED, false);
        if (!turnEnabled) {
            record("恢复中止：360 联动已关闭");
            finish();
            return;
        }
        if (TurnAvmEngine.isReady()) {
            record("360 联动已就绪");
            if (SystemClock.elapsedRealtime() <= deadline) {
                showReadyToast();
            }
            finish();
            return;
        }
        if (!TurnAvmService.isRunning()) {
            try {
                Intent svc = new Intent(this, TurnAvmService.class);
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(svc);
                } else {
                    startService(svc);
                }
                record("已拉起 360 联动服务，等待连接");
            } catch (Throwable t) {
                // 参照实现 StartupRecoveryService.java:76：「后台恢复启动失败：<原因>」
                record("后台恢复启动失败：" + t.getMessage());
            }
        }
        long nextDelayMs = SystemClock.elapsedRealtime() < deadline ? 5000L : 30_000L;
        try {
            executor.schedule(this::attempt, nextDelayMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private void showReadyToast() {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    android.widget.Toast.makeText(
                            getApplicationContext(),
                            "360 转向联动后台恢复已就绪",
                            android.widget.Toast.LENGTH_SHORT
                    ).show();
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void finish() {
        if (stopped) {
            return;
        }
        stopped = true;
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopped = true;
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
