package com.carup.car.cluster;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * CarPlay 仪表画面自动切地图（参照实现 CarPlayAutoMapService 复刻，去授权）。
 *
 * 机制（参照实现实证）：
 *  每 1.5s 轮询 dumpsys window windows，检测 CarUp 的副屏窗口
 *  （mDisplayId=1 + 全屏 + 可见 + Surface，连续 2 轮）= CarPlay 仪表画面出现：
 *    ① transact(18,[3]) setNavigationStatusToCluster——原车车辆服务（仪表地图显示）
 *    ② SSH root@SOS → gdbus emit cluster-hmi D-Bus setNaviShow——主题切地图态
 *  消失 → 18/[4] + setNaviHide（仪表回标准布局）。
 * 全屏 kzb 主题为双态布局（标准/地图），车速重复问题由主题自身布局解决。
 */
public final class AutoNaviLinkService extends Service {

    private static final String TAG = "CARUP-AUTONAVI";
    public static final String PREFS = "carplay_auto_map";
    public static final String KEY_ENABLED = "enabled";

    private static final String SVC_PKG = "com.faw.hqzl3.hqvehicleservice";
    private static final String SVC_CLS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    private static final String VEHICLE_DESC = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    private static final int TX_NAVI_STATUS = 18;


    private HandlerThread thread;
    private Handler handler;
    private java.util.concurrent.ExecutorService dbusExecutor;
    private volatile IBinder vehicleBinder;
    private boolean vehicleBound = false;
    private volatile Object reusableSshSession;
    private final Object sshLock = new Object();
    private final android.content.ServiceConnection vehicleConn = new android.content.ServiceConnection() {
        @Override
        public void onServiceConnected(android.content.ComponentName name, IBinder service) {
            vehicleBinder = service;
            Log.i(TAG, "HQVehicleService 已连接");
        }

        @Override
        public void onServiceDisconnected(android.content.ComponentName name) {
            vehicleBinder = null;
            Log.i(TAG, "HQVehicleService 已断开，调度重连");
            scheduleVehicleRebind();
        }

        @Override
        public void onBindingDied(android.content.ComponentName name) {
            vehicleBinder = null;
            vehicleBound = false;
            Log.i(TAG, "HQVehicleService BindingDied，调度重连");
            scheduleVehicleRebind();
        }

        @Override
        public void onNullBinding(android.content.ComponentName name) {
            vehicleBinder = null;
            vehicleBound = false;
            Log.i(TAG, "HQVehicleService NullBinding");
        }
    };
    private final Runnable poll = this::pollOnce;
    private boolean lastShown = false;
    private boolean pendingRetry = false;
    private boolean desiredShown = false;
    private int shownCount = 0;
    private int hiddenCount = 0;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    private boolean ensureForegroundNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(
                        "carplay_auto_map", "CarPlay 导航联动仪表",
                        NotificationManager.IMPORTANCE_LOW));
            }
            Notification notif = (android.os.Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "carplay_auto_map")
                    : new Notification.Builder(this))
                    .setSmallIcon(android.R.drawable.ic_menu_mapmode)
                    .setContentTitle("CarPlay 导航联动仪表")
                    .setContentText("正在监听 CarPlay 仪表画面")
                    .setOngoing(true)
                    .build();
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(6307, notif,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(6307, notif);
            }
            return true;
        } catch (Throwable t) {
            // 前台服务起不来时主动退出，避免系统 5s 后
            // RemoteServiceException(startForegroundService 未 startForeground) 杀进程。
            Log.w(TAG, "startForeground skipped: " + t);
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!ensureForegroundNotification()) {
            stopSelf();
            return;
        }
        thread = new HandlerThread("carup-auto-navi");
        thread.start();
        handler = new Handler(thread.getLooper());
        dbusExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "CarUp-NaviDbus");
            t.setDaemon(true);
            return t;
        });
        ensureVehicleBound();
    }

    private void ensureVehicleBound() {
        if (vehicleBound || vehicleBinder != null) {
            return;
        }
        try {
            Intent i = new Intent();
            i.setComponent(new android.content.ComponentName(SVC_PKG, SVC_CLS));
            vehicleBound = bindService(i, vehicleConn, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) {
            Log.w(TAG, "bind HQVehicleService 失败: " + t.getMessage());
        }
    }

    private void scheduleVehicleRebind() {
        Handler h = handler;
        if (h == null) return;
        h.postDelayed(() -> {
            if (vehicleBinder == null || !vehicleBinder.isBinderAlive()) {
                if (vehicleBound) {
                    try { unbindService(vehicleConn); } catch (Throwable ignored) {}
                    vehicleBound = false;
                }
                ensureVehicleBound();
            }
        }, 3000L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!ensureForegroundNotification()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent == null ? "START" : String.valueOf(intent.getAction());
        if ("STOP".equals(action)) {
            if (lastShown) {
                desiredShown = false;
                lastShown = false;
                Handler h = handler;
                if (h != null) {
                    h.post(() -> {
                        try {
                            transactNaviStatus(4);
                        } catch (Throwable ignored) {
                        }
                        try {
                            emitNaviWithSessionRetry(false);
                        } catch (Throwable ignored) {
                        }
                        stopSelf();
                    });
                    return START_NOT_STICKY;
                }
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean enabled = getSharedPreferences(PREFS, 0).getBoolean(KEY_ENABLED, false);
        if (!enabled) {
            stopSelf();
            return START_NOT_STICKY;
        }
        handler.removeCallbacks(poll);
        handler.post(poll);
        Log.i(TAG, "监听已启动");
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (handler != null) {
            handler.removeCallbacks(poll);
        }
        if (thread != null) {
            thread.quitSafely();
        }
        if (dbusExecutor != null) {
            dbusExecutor.shutdownNow();
        }
        closeReusableSsh();
        if (vehicleBound) {
            try {
                unbindService(vehicleConn);
            } catch (Throwable ignored) {}
            vehicleBound = false;
        }
        vehicleBinder = null;
        super.onDestroy();
    }

    private void closeReusableSsh() {
        synchronized (sshLock) {
            Object s = reusableSshSession;
            reusableSshSession = null;
            if (s != null) {
                try {
                    s.getClass().getMethod("disconnect").invoke(s);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private boolean emitNaviWithSessionRetry(boolean show) {
        String signal = show ? "setNaviShow" : "setNaviHide";
        String cmd = "timeout -k 1 4 gdbus emit --address 'unix:abstract=clusterHmiDbusServer' "
                + "--object-path '/com/neusoft/cluster/hmi/dbus' "
                + "--signal 'com.neusoft.cluster.hmi." + signal + "'";
        synchronized (sshLock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    Object s = reusableSshSession;
                    if (!com.carup.car.panel.SosFlashChannel.isSessionAlive(s)) {
                        closeReusableSsh();
                        s = com.carup.car.panel.SosFlashChannel.connect(line -> Log.i(TAG, line));
                        reusableSshSession = s;
                    }
                    if (s == null) {
                        continue;
                    }
                    StringBuilder sb = new StringBuilder();
                    // 参照实现 P.b → P.d()（P.java:66-72）：通道 connect 5000、等待上限 8000ms、轮询 40ms
                    int rc = com.carup.car.wireless.GuestSoftApLauncher.exec2(s, cmd, sb, line -> Log.i(TAG, line),
                            com.carup.car.wireless.GuestSoftApLauncher.GDBUS_TIMEOUT_MS,
                            com.carup.car.wireless.GuestSoftApLauncher.GDBUS_POLL_INTERVAL_MS);
                    if (rc == 0) {
                        Log.i(TAG, "✓ " + signal + " 已发送（reused SSH）");
                        return true;
                    }
                    Log.w(TAG, "gdbus exit=" + rc + "，重建 SSH 重试");
                    closeReusableSsh();
                } catch (Throwable t) {
                    Log.w(TAG, "gdbus attempt=" + attempt + " failed: " + t.getClass().getSimpleName());
                    closeReusableSsh();
                }
            }
        }
        return false;
    }

    public static void setEnabled(Context ctx, boolean on) {
        ctx.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_ENABLED, on).apply();
        Intent i = new Intent(ctx, AutoNaviLinkService.class);
        if (on) {
            i.setAction("START");
            try {
                ctx.startForegroundService(i);
            } catch (Throwable t) {
                try {
                    ctx.startService(i);
                } catch (Throwable ignored) {
                }
            }
        } else {
            i.setAction("STOP");
            try {
                ctx.startService(i);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 手动一键进入/退出仪表地图（对齐参照实现 MainActivity 手动切换按钮）。 */
    public static void triggerManualNaviMap(
            final Context ctx,
            final boolean show,
            final java.util.function.Consumer<String> log) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> {
            IBinder binder = null;
            try {
                Intent intent = new Intent();
                intent.setComponent(new android.content.ComponentName(SVC_PKG, SVC_CLS));
                // 参照实现 ea4.a()（ea4.java:29-63）：bindService 后 await(5s)；超时返回 null。
                // 参照实现 ea4.b()（ea4.java:65-95）：失败 → 清 binder、重绑、重试 1 次；再失败抛出。
                for (int attempt = 0; attempt < 2 && binder == null; attempt++) {
                    final IBinder[] attemptHolder = new IBinder[1];
                    final java.util.concurrent.CountDownLatch attemptLatch = new java.util.concurrent.CountDownLatch(1);
                    android.content.ServiceConnection attemptConn = new android.content.ServiceConnection() {
                        @Override
                        public void onServiceConnected(android.content.ComponentName name, IBinder service) {
                            attemptHolder[0] = service;
                            attemptLatch.countDown();
                        }

                        @Override
                        public void onServiceDisconnected(android.content.ComponentName name) {
                        }
                    };
                    boolean attemptBound = false;
                    try {
                        attemptBound = app.bindService(intent, attemptConn, Context.BIND_AUTO_CREATE);
                        if (attemptBound && attemptLatch.await(5000L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            binder = attemptHolder[0];
                        }
                    } finally {
                        if (attemptBound) {
                            try {
                                app.unbindService(attemptConn);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                if (binder == null) {
                    // 参照实现 ea4.a()（Q0.java:26-35）超时或 binder 为空抛「HQVehicleService 连接超时」
                    throw new IllegalStateException("HQVehicleService 连接超时");
                }
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(VEHICLE_DESC);
                    data.writeInt(show ? 3 : 4);
                    // 参照实现 O0.java:74-76：transact 返回 false 抛「原车车辆服务未接受导航状态事务」
                    if (!binder.transact(TX_NAVI_STATUS, data, reply, 0)) {
                        throw new IllegalStateException("原车车辆服务未接受导航状态事务");
                    }
                    reply.readException();
                    int result = reply.readInt();
                    if (log != null) {
                        log.accept(manualSubmittedLine(show, result));
                    }
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            } catch (Throwable e) {
                // 参照实现 RunnableC0021k0.java:86-91 —— 车辆服务这一步失败（没绑上、
                // transact 被拒、读回复出错）就整体报「手动测试信号发送失败：…」并结束线程，不再发 D-Bus。
                // v2 改前三种情况都继续执行 emitNavi，日志里是两条互相矛盾的结果。
                if (log != null) {
                    log.accept(manualFailureLine(e));
                }
                return;
            }
            try {
                com.carup.car.panel.SosFlashChannel.emitNavi(show, line -> {
                    if (log != null) log.accept(line);
                });
            } catch (Throwable e) {
                if (log != null) {
                    log.accept(manualFailureLine(e));
                }
            }
        }, "CarUp-ManualNaviMap");
        t.setDaemon(true);
        t.start();
    }

    /** 参照实现 RunnableC0021k0.java:59 的成功文案（界面与日志同一句）。 */
    static String manualSubmittedLine(boolean show, int result) {
        return "原车导航状态 " + (show ? 3 : 4) + " 已提交（返回 " + result + "）；请观察仪表是否"
                + (show ? "切入" : "退出") + "地图";
    }

    /** 参照实现 F0.b（F0.java:24-32）：异常转一句原因，消息为空（或只有空白）时用类名。 */
    static String failureReason(Throwable t) {
        String m = t.getMessage();
        return (m == null || m.trim().isEmpty()) ? t.getClass().getSimpleName() : m;
    }

    /** 参照实现 RunnableC0021k0.java:87 的失败文案。 */
    static String manualFailureLine(Throwable t) {
        return "手动测试信号发送失败：" + failureReason(t);
    }

    /** 参照实现 yz.java:42-51 的结果日志行（status 3 = 显示，4 = 隐藏）。 */
    static String naviResultLogLine(int status, int result) {
        return "通过 HQVehicleService " + (status == 3 ? "显示" : "隐藏") + "仪表地图 result=" + result;
    }

    // ---------------- 轮询与判定 ----------------

    private void pollOnce() {
        try {
            // 参照实现 CarPlayAutoMapService 原逻辑：dumpsys window windows 判定副屏窗口。
            boolean shown = detectClusterWindow();
            if (shown) {
                shownCount++;
                hiddenCount = 0;
            } else {
                hiddenCount++;
                shownCount = 0;
            }
            if (shownCount >= 2 && (!lastShown || (pendingRetry && desiredShown))) {
                applyNavi(true);
            } else if (hiddenCount >= 2 && (lastShown || (pendingRetry && !desiredShown))) {
                applyNavi(false);
            }
        } catch (Throwable t) {
            Log.w(TAG, "poll: " + t);
        }
        if (handler != null) {
            handler.postDelayed(poll, 1500);
        }
    }

    /** 参照实现同款 5 项判定：CarUp 自身窗口在 mDisplayId=1、Overlay、可见、有 Surface 且全屏。 */
    private boolean detectClusterWindow() {
        String out = shell("dumpsys window windows");
        if (out == null || out.isEmpty()) {
            return false;
        }
        String pkg = getPackageName().replace(".", "\\.");
        boolean inWindow = false;
        boolean display1 = false;
        boolean overlayOrDialog = false;
        boolean visible = false;
        boolean hasSurface = false;
        boolean big = false;
        for (String raw : out.split("\r?\n")) {
            String line = raw.trim();
            if (line.startsWith("Window #") && line.contains("Window{")) {
                boolean mine = line.matches(".*Window\\{[^}]+ u0 " + pkg + "([/\\s}].*)");
                if (!mine) {
                    inWindow = false;
                    continue;
                }
                inWindow = true;
                display1 = false;
                overlayOrDialog = false;
                visible = false;
                hasSurface = false;
                big = false;
            } else if (inWindow) {
                if (line.contains("mDisplayId=1")) {
                    display1 = true;
                }
                if (line.contains("ty=APPLICATION_OVERLAY")
                        || line.contains("ty=PRIVATE_PRESENTATION")
                        || line.contains("ty=PRESENTATION")
                        || line.contains("ty=APPLICATION_PANEL")) {
                    overlayOrDialog = true;
                }
                if (line.contains("isVisible=true")
                        || line.contains("mShown=true")
                        || line.contains("mViewVisibility=0x0")) {
                    visible = true;
                }
                if (line.contains("mHasSurface=true")
                        || line.contains("isReadyForDisplay()=true")
                        || line.contains("Surface: shown=true")) {
                    hasSurface = true;
                }
                if (line.contains("(fillxfill)")) {
                    big = true;
                }
                if (line.matches(".*Requested w=(1[0-9]{3}|[2-9][0-9]{3,}) h=([5-9][0-9]{2}|[1-9][0-9]{3,}).*")) {
                    big = true;
                }
                if (display1 && overlayOrDialog && visible && hasSurface && big) {
                    return true;
                }
            }
        }
        return false;
    }

    private String shell(String cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) {
                    sb.append(l).append('\n');
                }
            }
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            return "";
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    // ---------------- 双路信号 ----------------

    private void applyNavi(boolean show) {
        desiredShown = show;
        Log.i(TAG, (show ? "切入" : "退出") + "仪表地图");
        // ① 原车车辆服务（参照实现 O0.b(3/4) 同款；失败置 pendingRetry 下拍自动补发）
        try {
            transactNaviStatus(show ? 3 : 4);
            lastShown = show;
            pendingRetry = false;
            IncidentArchiveManager.recordEvent(
                    IncidentArchiveManager.CAT_NAVIGATION,
                    "cluster navi show=" + show);
        } catch (Throwable t) {
            pendingRetry = true;
            Log.w(TAG, "transact(18) 失败，下拍重试: " + t);
        }
        // ② SSH gdbus 直发 cluster-hmi（复用会话 + 失败重连重试 + 失败标记 pendingRetry）
        java.util.concurrent.ExecutorService exec = dbusExecutor;
        if (exec != null && !exec.isShutdown()) {
            try {
                exec.execute(() -> {
                    boolean ok = emitNaviWithSessionRetry(show);
                    if (!ok) {
                        pendingRetry = true;
                        Log.w(TAG, "gdbus 两轮发送均失败，标记 pendingRetry 等待下拍重发");
                    }
                });
            } catch (Throwable t) {
                pendingRetry = true;
                Log.w(TAG, "gdbus 提交失败: " + t);
            }
        }
    }

    private void transactNaviStatus(int status) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            IBinder binder = vehicleBinder;
            if (binder == null || !binder.isBinderAlive()) {
                ensureVehicleBound();
                binder = vehicleBinder;
            }
            if (binder == null) {
                throw new IllegalStateException("hqvehicleservice binder 尚未就绪");
            }
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(VEHICLE_DESC);
                data.writeInt(status);
                if (!binder.transact(TX_NAVI_STATUS, data, reply, 0)) {
                    throw new android.os.RemoteException("transact(18) returned false");
                }
                reply.readException();
                // 参照实现 ea4.java:77 读 reply.readInt()，gl.java:46-53 把返回码写进日志
                int result = reply.readInt();
                Log.i(TAG, naviResultLogLine(status, result));
                return;
            } catch (Exception e) {
                // 参照实现 ea4.java:81-98 的 b() 对任何 Exception 都清 binder、重绑后再试一次；
                // v2 改前只接 RemoteException，readException() 抛出的其它异常直接丢出去、少一次重试。
                vehicleBinder = null;
                if (vehicleBound) {
                    try { unbindService(vehicleConn); } catch (Throwable ignored) {}
                    vehicleBound = false;
                }
                ensureVehicleBound();
                if (attempt == 1) {
                    throw e;
                }
            } finally {
                reply.recycle();
                data.recycle();
            }
        }
    }
}
