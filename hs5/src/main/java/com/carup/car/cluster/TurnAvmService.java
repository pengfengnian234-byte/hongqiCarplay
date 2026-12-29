package com.carup.car.cluster;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import com.carup.car.wireless.GuestSoftApLauncher;

/**
 * 转向灯 360 联动前台服务（参照实现 com.hs5.clustercontrol.TurnAvmService 复刻）。
 * 逻辑全部在 {@link TurnAvmEngine}；本类只负责前台通知与启停。
 *
 * 动作：START（默认）/ STOP。开关持久化在 prefs turn_avm_settings.enabled，
 * 开机自启由 {@link com.carup.car.keepalive.KeepAliveBoot} 读取。
 */
public final class TurnAvmService extends Service {

    private static final String TAG = "CARUP-TURNAVM-SVC";
    public static final String ACTION_STOP = "com.carup.car.action.STOP_TURN_AVM";
    private static final int NOTIF_ID = 6308;
    private static final String CHANNEL = "turn_avm_monitor";

    /** 参照实现 StartupRecoveryService 判定 TurnAvmService 已就绪的同款静态标记。 */
    private static volatile boolean running;

    public static boolean isRunning() {
        return running;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean ensureForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "转向灯 360 联动", NotificationManager.IMPORTANCE_LOW));
        }
        Notification notif = (Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this))
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("红旗车联 · 转向灯 360")
                .setContentText("正在监听转向灯信号")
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
            Log.w(TAG, "startForeground fallback: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            if (Build.VERSION.SDK_INT >= 29 && Build.VERSION.SDK_INT < 34) {
                try {
                    startForeground(NOTIF_ID, notif);
                    fgStarted = true;
                } catch (Throwable ignored) {}
            }
        }
        return fgStarted;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        if (!ensureForegroundNotification() && Build.VERSION.SDK_INT >= 34) {
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!ensureForegroundNotification() && Build.VERSION.SDK_INT >= 34) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent == null && !isEnabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent == null ? "START" : String.valueOf(intent.getAction());
        if (ACTION_STOP.equals(action)) {
            persistEnabled(false);
            TurnAvmEngine.stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null) {
            persistEnabled(true);
        }
        GuestSoftApLauncher.Reporter reporter = line -> Log.i(TAG, line);
        TurnAvmEngine.start(getApplicationContext(), reporter);
        return isEnabled() ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        TurnAvmEngine.stop();
        super.onDestroy();
    }

    private boolean isEnabled() {
        return getSharedPreferences(TurnAvmEngine.PREFS, 0)
                .getBoolean(TurnAvmEngine.KEY_ENABLED, false);
    }

    private void persistEnabled(boolean enabled) {
        SharedPreferences prefs = getSharedPreferences(TurnAvmEngine.PREFS, 0);
        prefs.edit().putBoolean(TurnAvmEngine.KEY_ENABLED, enabled).apply();
    }
}
