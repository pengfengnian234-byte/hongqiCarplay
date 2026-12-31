package com.carup.car.keepalive;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import com.carup.car.cluster.Hs5VehicleLifecycleGuard;
import com.carup.car.hs5.Hs5DevicePolicy;
import com.carup.car.hs5.Hs5SessionState;
import com.carup.car.wireless.Hs5LocalApCoordinator;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Foreground keep-alive & cold-boot AP/BT watcher for CarUp v2.
 */
public final class CarUpKeepAliveService extends Service {

    private static final String TAG = "CARUP-KEEPALIVE";
    public static final String PREFS = "carup_keepalive";
    public static final String KEY_ENABLED = "enabled";
    public static final String EXTRA_FROM_BOOT = "com.carup.car.extra.FROM_BOOT";
    private static final int NOTIF_ID = 6313;
    private static final String CHANNEL = "carup_keep_alive";
    /** 首次唤醒探测在 onCreate 后 1500 毫秒（参照实现 CarPlayKeepAliveService.java:535）。探测节奏的常量在 KeepAlivePolicy。 */
    private static final long FIRST_PROBE_DELAY_MS = 1_500L;
    private static final long AUTO_TRANSPORT_POLL_MS = KeepAlivePolicy.TRANSPORT_POLL_MS;
    private static final String KEY_AUTO_TRANSPORT = "auto_transport_enabled_v1";
    private static final String KEY_WIRELESS_ENABLED = "wireless_enabled";
    private static final long BALL_TICK_MS = 1_500L;
    private static final long BT_ENABLE_THROTTLE_MS = 30_000L;
    private static final String KEY_BT_AUTO_TOGGLE = "bt_auto_toggle_v1";
    private static final long KEEPALIVE_LOG_MAX_BYTES = 524_288L;
    private static final String KEEPALIVE_LOG_TIME_PATTERN = "MM-dd HH:mm:ss.SSS";

    private WindowManager wm;
    private View pixel;
    private Handler handler;
    private HandlerThread probeThread;
    private Handler probeHandler;
    /** 会被电源轮询线程（来电钩子）与主线程（广播、开机拉起）读写，按 volatile 处理。 */
    private volatile long lastLaunchMs;
    private long lastBtEnableMs;
    private volatile boolean awaitingLaunchConfirm;
    /**
     * 参照实现 CarPlayKeepAliveService.i0 / g0 / k0：g0 = 拉起已确认在前台、唤醒探测停止；l0 = 有线稳态不重开蓝牙（只打一次日志）。
     * 探测线程与主线程（3 秒确认、亮屏 / 来电重置）都会读写，方法内部同步。
     */
    private final KeepAlivePolicy.WakeProbe wakeProbe = new KeepAlivePolicy.WakeProbe();
    /** 灭屏闸门，对应参照实现 r4 的「屏幕灭着」；广播在主线程、轮询在探测线程读。 */
    private final KeepAlivePolicy.ScreenOffGate screenOffGate = new KeepAlivePolicy.ScreenOffGate();
    /** 探测线程 Handler 的最小抽象，重排逻辑经 KeepAlivePolicy 走它（JVM 单测给假实现）。 */
    private final KeepAlivePolicy.Scheduler probeScheduler = new KeepAlivePolicy.Scheduler() {
        @Override
        public void remove(Runnable task) {
            Handler ph = probeHandler;
            if (ph != null) {
                ph.removeCallbacks(task);
            }
        }

        @Override
        public void post(Runnable task) {
            Handler ph = probeHandler;
            if (ph != null) {
                ph.post(task);
            }
        }

        @Override
        public void postDelayed(Runnable task, long delayMs) {
            Handler ph = probeHandler;
            if (ph != null) {
                ph.postDelayed(task, delayMs);
            }
        }
    };
    /** 当前活着的服务实例：电源来电确认时由 Hs5VehicleLifecycleGuard 通知它重跑两个轮询（参照实现 ie1 电源回调）。 */
    private static volatile CarUpKeepAliveService liveInstance;
    private boolean wiredBtOffLogged;
    private BroadcastReceiver btReceiver;
    private BroadcastReceiver usbReceiver;
    /** 代理回调在主线程写、探测线程读。 */
    private volatile BluetoothProfile a2dpProxy;
    private volatile BluetoothProfile headsetProxy;
    private boolean proxyBoundOnce;
    /**
     * 宿主「退出应用」时 {@link #stopForHostShutdown(Context)} 置位，两个轮询跑完手上这一轮后不再重排
     * （removeCallbacks 挡不住探测线程里正在跑的那一轮），随后 stopService → onDestroy 清线程。
     */
    private volatile boolean pollersHalted;
    private volatile boolean pendingBootLaunch;
    private int usbPollCounter = 0;

    public static void start(Context ctx) {
        start(ctx, false);
    }

    public static void start(Context ctx, boolean fromBoot) {
        if (ctx == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, CarUpKeepAliveService.class);
        if (fromBoot) {
            i.putExtra(EXTRA_FROM_BOOT, true);
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable t) {
            Log.w(TAG, "start CarUpKeepAliveService failed: " + t.getClass().getSimpleName());
        }
    }

    private final Runnable ballTick = new Runnable() {
        @Override
        public void run() {
            try {
                if (isAppForeground()) {
                    com.carup.car.panel.CarUpReturnBall.onForeground(CarUpKeepAliveService.this);
                } else {
                    com.carup.car.panel.CarUpReturnBall.onBackground(CarUpKeepAliveService.this);
                }
            } catch (Throwable t) {
                Log.w(TAG, "ball tick failed: " + t.getClass().getSimpleName());
            }
            Handler h = handler;
            if (h != null) {
                h.postDelayed(this, BALL_TICK_MS);
            }
        }
    };

    private final Runnable autoTransportPoll = new Runnable() {
        @Override
        public void run() {
            if (pollersHalted) {
                return;
            }
            int action = KeepAlivePolicy.TRANSPORT_NONE;
            try {
                action = pollAutoTransport();
            } catch (Throwable t) {
                Log.w(TAG, "auto-transport poll failed: " + t.getClass().getSimpleName());
            }
            // 参照实现 t10.java:57：传输需要拉起 / 切换时唤醒探测的「已满足」清掉（g0 = false）。
            if (KeepAlivePolicy.resetsWakeProbe(action)) {
                wakeProbe.reset();
            }
            // 参照实现 t10.java:51-63 —— 只在本轮需要拉起 / 切换（z2 为真）时才 3 秒后再评估，
            // 否则轮询停下，等 USB 插拔、亮屏、来电重新起跑。改前每 3 秒无条件重排：宿主被销毁、无会话、开关开着时
            // 会一直把宿主拉回来；参照实现在唤醒探测已停时要等事件才评估。
            long delay = KeepAlivePolicy.nextTransportPollDelayMs(action);
            Handler ph = probeHandler;
            if (delay > 0L && ph != null) {
                ph.postDelayed(this, delay);
            }
        }
    };

    /** USB 拔出 2500ms 去抖到点：重新起跑传输切换轮询（参照实现 ay.java:82-110 的去抖 → zx.java:48-58 回调）。 */
    private final Runnable usbDetachSettled = () ->
            KeepAlivePolicy.restartTransportPoll(probeScheduler, autoTransportPoll);

    private final Runnable probe = new Runnable() {
        @Override
        public void run() {
            if (pollersHalted) {
                return;
            }
            boolean requested = false;
            try {
                requested = probeOnce();
            } catch (Throwable t) {
                Log.w(TAG, "probe failed: " + t.getClass().getSimpleName());
            }
            // 宿主不是保活服务拉起的（用户自己点开、开机直拉、USB onNewIntent）时，探测体因宿主可见
            // 空跑。参照实现探测体不看可见性：c() 在宿主已在前台时等于空操作，3 秒确认（u6.case22 见 p4）后 g0 = true、探测停。
            // 改前 v2 没有这一步，用户退到桌面后探测还在 2 秒 / 15 秒一次地跑，会把宿主拉回前台。
            boolean hostVisible = Hs5VehicleLifecycleGuard.isHostVisible();
            boolean btConnected = false;
            if (hostVisible && !requested) {
                try {
                    btConnected = hasBondedDeviceConnected();
                } catch (Throwable ignored) {
                }
            }
            long next = wakeProbe.afterRound(requested, hostVisible, btConnected);
            if (next <= 0L) {
                // 参照实现 t10.case1（t10.java:110）：唤醒探测已满足（g0 = 宿主确认在前台）→ "wake probe satisfied; poller stops"，
                // 之后只靠广播与电源事件：亮屏、来电时 restartAfterWakeEvent() 重启（参照实现 v10.java:68-85、电源回调）。
                appendKeepAliveLog("wake probe satisfied; poller stops");
                return;
            }
            if (wakeProbe.takeFastWindowElapsed()) {
                // 参照实现 t10.java:104-106：第 40 次只记一条
                appendKeepAliveLog("fast probe window elapsed after " + wakeProbe.attempts()
                        + " attempts (~80s); switching to slow watch every 15s");
            }
            Handler ph = probeHandler;
            if (ph != null) {
                ph.postDelayed(this, next);
            }
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean ensureForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "后台常驻", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder nb = (Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this))
                .setSmallIcon(android.R.drawable.presence_audio_online)
                .setContentTitle("红旗车联 · 后台守护")
                .setContentText("CarPlay 开机守护与 BT/USB 自动监听中")
                .setOngoing(true);
        PendingIntent contentPi = buildNotificationContentIntent();
        if (contentPi != null) {
            nb.setContentIntent(contentPi);
        }
        Notification notif = nb.build();
        boolean fgStarted = false;
        // 参照实现 CarPlayKeepAliveService.java:373-380：SDK>=34 才带类型，传的 16 就是 CONNECTED_DEVICE（与清单 connectedDevice 一致）；
        // 其余版本走两参 startForeground(id, notification)。
        int fgType = merchantForegroundServiceType(Build.VERSION.SDK_INT);
        try {
            if (fgType == 0) {
                startForeground(NOTIF_ID, notif);
            } else {
                startForeground(NOTIF_ID, notif, fgType);
            }
            fgStarted = true;
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed: " + t.getClass().getSimpleName());
            if (Build.VERSION.SDK_INT >= 29 && Build.VERSION.SDK_INT < 34) {
                try {
                    startForeground(NOTIF_ID, notif);
                    fgStarted = true;
                } catch (Throwable t2) {
                    Log.w(TAG, "startForeground 2-arg fallback failed: " + t2.getClass().getSimpleName());
                }
            }
        }
        return fgStarted;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!ensureForegroundNotification() && Build.VERSION.SDK_INT >= 34) {
            stopSelf();
            return;
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        handler = new Handler(Looper.getMainLooper());
        probeThread = new HandlerThread("CarUp-KeepAliveProbe");
        probeThread.start();
        probeHandler = new Handler(probeThread.getLooper());
        showPixelIfAllowed();
        registerBtListener();
        registerUsbListener();
        bindBluetoothProfiles();
        Hs5VehicleLifecycleGuard.ensurePowerObserver(this);
        // 无论由 BootReceiver、无障碍拉活还是系统 START_STICKY 拉起，只要未熄火且开启自启 AP，均自动预热并 5 项验活 AP
        if (!Hs5VehicleLifecycleGuard.isPowerSuspended()
                && com.carup.car.hs5.Hs5DevicePolicy.isAutoApEnabled(this)) {
            Hs5LocalApCoordinator.autoStartLocalApOnce(this);
        }
        probeHandler.postDelayed(probe, FIRST_PROBE_DELAY_MS);
        probeHandler.postDelayed(autoTransportPoll, AUTO_TRANSPORT_POLL_MS);
        handler.postDelayed(ballTick, FIRST_PROBE_DELAY_MS);
        handler.postDelayed(() -> confirmForegroundAndLog(), 3_000L);
        liveInstance = this;
        appendKeepAliveLog("service started overlay=" + Settings.canDrawOverlays(this));
        Log.i(TAG, "keepalive service started");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Android 12+/14+ 要求每次 startForegroundService() 到达 onStartCommand() 都必须调用一次 startForeground()，
        // 即使服务已存活（未重新走 onCreate）否则 10 秒后会抛 ForegroundServiceDidNotStartInTimeException 闪退。
        if (!ensureForegroundNotification() && Build.VERSION.SDK_INT >= 34) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // 宿主又来启动服务 = 宿主活着：退出应用时置的停轮询标志作废（stopService 与随后的 start 在主线程上先后到达时服务实例不换）。
        pollersHalted = false;
        showPixelIfAllowed();
        if (intent != null && intent.getBooleanExtra(EXTRA_FROM_BOOT, false)) {
            ensureBluetoothEnabledIfWireless("boot");
            Hs5LocalApCoordinator.autoStartLocalApOnce(this);
            // 参照实现 CarPlayKeepAliveService.java:533-534：服务 onCreate 即 g("service start") + c("boot foreground bring-up")，
            // 不等蓝牙开启；若此时仍在等待 TX209/SoftAp 恢复解除电源挂起，登记 pendingBootLaunch 待电源就绪立刻补拉。
            if (!triggerAutoLaunchIfEligible("boot-ready")) {
                pendingBootLaunch = true;
            } else {
                pendingBootLaunch = false;
            }
        } else if (intent == null
                && !Hs5VehicleLifecycleGuard.isPowerSuspended()
                && com.carup.car.hs5.Hs5DevicePolicy.isAutoApEnabled(this)) {
            Hs5LocalApCoordinator.autoStartLocalApOnce(this);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (liveInstance == this) {
            liveInstance = null;
        }
        unregisterBtListener();
        unregisterUsbListener();
        unbindBluetoothProfiles();
        appendKeepAliveLog("service destroyed");
        if (probeHandler != null) {
            probeHandler.removeCallbacksAndMessages(null);
            probeHandler = null;
        }
        if (probeThread != null) {
            try {
                probeThread.quitSafely();
            } catch (Throwable ignored) {
            }
            probeThread = null;
        }
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        removePixel();
        super.onDestroy();
    }

    private void showPixelIfAllowed() {
        if (wm == null || pixel != null || !Settings.canDrawOverlays(this)) {
            return;
        }
        try {
            View v = new View(this);
            // 参照实现 KeepAliveService.onStartCommand（KeepAliveService.java:91-98）：1×1、不透明红、
            // flags 280 = NOT_FOCUSABLE | NOT_TOUCH_MODAL | LAYOUT_IN_SCREEN，TOP|LEFT，TRANSLUCENT。
            // 窗口类型保留 TYPE_APPLICATION_OVERLAY：v2 targetSdk 37，参照实现写的 TYPE_SYSTEM_OVERLAY(2038)
            // 自 Android 8 起对 targetSdk>=26 的应用禁止，照搬会让像素点加不出来。
            v.setBackgroundColor(-65536);
            v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.setTitle("CarUpKeepAlivePixel");
            wm.addView(v, lp);
            pixel = v;
        } catch (Throwable ignored) {
        }
    }

    private void removePixel() {
        if (wm != null && pixel != null) {
            try {
                wm.removeViewImmediate(pixel);
            } catch (Throwable ignored) {
            }
            pixel = null;
        }
    }

    private PendingIntent buildNotificationContentIntent() {
        try {
            Intent target;
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
                target = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            } else {
                target = getPackageManager().getLaunchIntentForPackage(getPackageName());
                if (target == null) return null;
                target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            return PendingIntent.getActivity(this, 101, target, flags);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void confirmForegroundAndLog() {
        boolean fg = false;
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningServiceInfo> list = am.getRunningServices(100);
                if (list != null) {
                    String cls = CarUpKeepAliveService.class.getName();
                    for (ActivityManager.RunningServiceInfo info : list) {
                        if (info.service != null && cls.equals(info.service.getClassName())) {
                            fg = info.foreground;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        appendKeepAliveLog("3s foreground verify fg=" + fg + " appFg=" + isAppForeground() + " pixel=" + (pixel != null));
    }

    /** 参照实现 cs1.c（cs1.java:56-63）：主日志超过 512KB 时先删旧的 .1.log，再把主日志改名为 .1.log。返回本次要追加的文件。 */
    static File rotateKeepAliveLog(File dir, String baseName) {
        File main = new File(dir, baseName + ".log");
        if (main.length() > KEEPALIVE_LOG_MAX_BYTES) {
            File rotated = new File(dir, baseName + ".1.log");
            if (rotated.exists()) {
                //noinspection ResultOfMethodCallIgnored
                rotated.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            main.renameTo(rotated);
        }
        return main;
    }

    /** 参照实现 cs1.java:15,64：SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US) + 两个空格 + 正文。 */
    static String formatKeepAliveLogLine(String msg, long nowMillis) {
        return new SimpleDateFormat(KEEPALIVE_LOG_TIME_PATTERN, Locale.US).format(new Date(nowMillis))
                + "  " + msg + "\n";
    }

    private void appendKeepAliveLog(String msg) {
        try {
            // 路径与文件名保留 v2 的 filesDir/keepalive.log（参照实现是外部私有目录 logs/xcp-keepalive.log），这里只对齐轮转与时间格式。
            File f = rotateKeepAliveLog(getFilesDir(), "keepalive");
            try (FileOutputStream fos = new FileOutputStream(f, true)) {
                fos.write(formatKeepAliveLogLine(msg, System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    private void registerUsbListener() {
        if (usbReceiver != null) {
            return;
        }
        try {
            usbReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                        UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                        if (dev != null && dev.getVendorId() == 0x05AC) {
                            appendKeepAliveLog("USB iPhone attached pid=0x" + Integer.toHexString(dev.getProductId()));
                            // 参照实现：USB 接入只经传输切换轮询（t10.case0）拉起，受 auto_transport_enabled_v1 约束（t10.java:37-44）。
                            // 参照实现没有显式「有线 / 无线」模式：v2 的这两个自有模式保持改前行为，不看这个开关。
                            if (autoTransportAllowsLaunch()) {
                                triggerAutoLaunchIfEligible("usb-iphone-attached");
                            }
                            // USB 状态变化立即重新起跑传输切换轮询（参照实现 zx.java:48-58 → removeCallbacks(q0) + post(q0)）
                            KeepAlivePolicy.restartTransportPoll(probeScheduler, autoTransportPoll);
                        }
                    } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                        UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                        if (dev != null && dev.getVendorId() == 0x05AC) {
                            appendKeepAliveLog("USB iPhone detached; re-evaluating transport in "
                                    + KeepAlivePolicy.USB_DETACH_DEBOUNCE_MS + "ms");
                            // 拔出有 2500ms 去抖（参照实现 ay.java:82-110），到点再重新起跑传输切换轮询。
                            // 改前拔出没有即时入口，只能等下一轮 3 秒轮询，也没有去抖。
                            KeepAlivePolicy.onUsbDetached(probeScheduler, usbDetachSettled);
                        }
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(usbReceiver, filter);
            }
        } catch (Throwable t) {
            usbReceiver = null;
            // 注册失败也写进 keepalive.log（改前只有 Log.w，事后查不到 USB 事件为什么没来）。
            appendKeepAliveLog("USB device receiver registration failed");
            Log.w(TAG, "registerUsbListener failed: " + t.getClass().getSimpleName());
        }
    }

    private void unregisterUsbListener() {
        if (usbReceiver != null) {
            try {
                unregisterReceiver(usbReceiver);
            } catch (Throwable ignored) {
            }
            usbReceiver = null;
        }
    }

    private void registerBtListener() {
        if (btReceiver != null) {
            return;
        }
        try {
            btReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    String action = intent.getAction();
                    if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                        // 参照实现 v10.java:46-55「bt acl connected state=<n> -> launching host」
                        appendKeepAliveLog("bt acl connected state=" + intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                                + " -> launching host");
                        BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                        if (isPhoneDevice(dev)) {
                            triggerAutoLaunchIfEligible("bt-acl-connected");
                        }
                    } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                        // 亮屏先开闸（参照实现 v10.java:74 Z = false）
                        screenOffGate.onScreen(true, false);
                        // 参照实现 v10.java:68-85：亮屏且电源未挂起 → 清节流、清用户停用标志、g0=false，立即重跑传输切换轮询与唤醒探测
                        restartAfterWakeEvent("screen-on");
                    } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        // 参照实现 v10.java:58-67 —— 灭屏瞬间就抑制自动拉起（宿主没在前台即置 r4），
                        // 亮屏才清。改前灭屏宽限期内唤醒探测 / 传输切换轮询命中还会把宿主拉起。
                        boolean closed = screenOffGate.onScreen(false, Hs5VehicleLifecycleGuard.isHostVisible());
                        appendKeepAliveLog(closed ? "screen off; auto-launch gate closed until screen on"
                                : "screen off; auto-launch gate left open (host visible)");
                    } else if (BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                            || BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                            || BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                        int cst = BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                                ? intent.getIntExtra(BluetoothAdapter.EXTRA_CONNECTION_STATE, -1)
                                : intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                        // 参照实现 v10.java:41-44「bt profile <action> state=<n>」
                        appendKeepAliveLog("bt profile " + action + " state=" + cst);
                        if (cst == BluetoothProfile.STATE_CONNECTED) {
                            BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                            if (dev == null || isPhoneDevice(dev)) {
                                triggerAutoLaunchIfEligible("bt-profile-connected");
                            }
                        }
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
            filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
            filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(btReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(btReceiver, filter);
            }
        } catch (Throwable t) {
            // 参照实现 CarPlayKeepAliveService.java:512-518 —— 注册失败时注销并记
            // 「Bluetooth wake receiver registration failed」（改前只有一条 Log.w）。btReceiver 置空，下次 onCreate 再注册。
            btReceiver = null;
            appendKeepAliveLog("Bluetooth wake receiver registration failed");
            Log.w(TAG, "registerBtListener failed: " + t.getClass().getSimpleName());
        }
    }

    private void unregisterBtListener() {
        if (btReceiver != null) {
            try {
                unregisterReceiver(btReceiver);
            } catch (Throwable ignored) {
            }
            btReceiver = null;
        }
    }

    private void bindBluetoothProfiles() {
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                return;
            }
            BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.A2DP) {
                        a2dpProxy = proxy;
                    } else if (profile == BluetoothProfile.HEADSET) {
                        headsetProxy = proxy;
                    }
                    if (!proxyBoundOnce) {
                        // 参照实现 u10.java —— 首次绑定记一条（改前没有日志，看不出代理到底绑上没有）。
                        proxyBoundOnce = true;
                        appendKeepAliveLog("bluetooth profile proxy bound (first of a2dp/hfp)");
                    }
                    // 参照实现 u10.java 每次代理绑定上都 p0.post(r0) 立即跑一次唤醒探测。
                    // 改前只在「已有设备连着」时才直接拉起，蓝牙栈晚于服务就绪时得等下一轮探测（最长 15 秒）。
                    KeepAlivePolicy.runProbeNow(probeScheduler, probe);
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    if (profile == BluetoothProfile.A2DP) {
                        a2dpProxy = null;
                    } else if (profile == BluetoothProfile.HEADSET) {
                        headsetProxy = null;
                    }
                }
            };
            adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP);
            adapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET);
        } catch (Throwable t) {
            Log.w(TAG, "bindBluetoothProfiles failed: " + t.getClass().getSimpleName());
        }
    }

    private void unbindBluetoothProfiles() {
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                if (a2dpProxy != null) {
                    adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dpProxy);
                }
                if (headsetProxy != null) {
                    adapter.closeProfileProxy(BluetoothProfile.HEADSET, headsetProxy);
                }
            }
        } catch (Throwable ignored) {
        }
        a2dpProxy = null;
        headsetProxy = null;
    }

    private boolean isPhoneDevice(BluetoothDevice dev) {
        if (dev == null) {
            return false;
        }
        try {
            String preferred = Hs5DevicePolicy.readPreferredBtMac(this);
            String addr = dev.getAddress();
            if (preferred != null && !preferred.isEmpty()) {
                return preferred.equalsIgnoreCase(addr);
            }
            String name = dev.getName();
            if (name != null && name.toLowerCase().contains("iphone")) {
                return true;
            }
            android.bluetooth.BluetoothClass bc = dev.getBluetoothClass();
            return bc != null && (bc.getDeviceClass() == 0x20c
                    || bc.getMajorDeviceClass() == android.bluetooth.BluetoothClass.Device.Major.PHONE);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 传输切换轮询的一轮（参照实现 t10.case0，t10.java:28-65）。
     *
     * @return 这一轮的动作，见 KeepAlivePolicy.TRANSPORT_*；{@link KeepAlivePolicy#nextTransportPollDelayMs} 非 NONE 才 3 秒后再评估。
     */
    private int pollAutoTransport() {
        // 用户取消 / 退出后、连接进行中：这一轮不评估。这两个标志变回去时没有广播通知保活服务，
        // 所以回「稍后再看」，不然轮询会一直停着。
        if (Hs5SessionState.isConnecting() || Hs5SessionState.isUserStopped()) {
            return KeepAlivePolicy.TRANSPORT_RETRY;
        }
        // 宿主可见时它自己的 onResume 处理接入 / 拔出；任何其它前台页面都不应让服务端探测静默。
        // 灭屏闸门关着（宿主不在前台时灭屏）不评估、不重排，亮屏 / 来电时 restartAfterWakeEvent 重新起跑。
        if (screenOffGate.closed()
                || Hs5VehicleLifecycleGuard.isPowerSuspended()
                || Hs5VehicleLifecycleGuard.isHostVisible()) {
            return KeepAlivePolicy.TRANSPORT_NONE;
        }
        android.content.SharedPreferences sp = getSharedPreferences(Hs5DevicePolicy.PREFS, Context.MODE_PRIVATE);
        boolean autoTransportEnabled = sp.getBoolean(KEY_AUTO_TRANSPORT, true);
        String mode = Hs5DevicePolicy.readTransportMode(this);
        if (!Hs5SessionState.hasSession()) {
            // 参照实现 t10.case0（t10.java:33-46,56-58）：没有会话时，宿主还活着（退到后台）就不拉；宿主已销毁则只看
            // auto_transport_enabled_v1，开关开就拉起，不看 USB 状态。
            // 参照实现没有显式「有线 / 无线」模式：v2 的这两个自有模式保持改前行为（这条分支不拉起，靠蓝牙 / USB 事件）。
            // 要拉起才继续 3 秒一轮（参照实现 z2 为真才 postDelayed）；拉起被 10 秒去重、确认锁挡下也算。
            int action = KeepAlivePolicy.standbyAction(standbyLaunchAllowedInMode(mode), autoTransportEnabled, isHostAlive());
            if (action != KeepAlivePolicy.TRANSPORT_NONE) {
                String reason = Hs5DevicePolicy.detectUsbIphone(this) != null
                        ? "USB attached; automatic wired"
                        : "USB detached; automatic wireless";
                appendKeepAliveLog("auto-transport: " + reason);
                Log.i(TAG, reason);
                triggerAutoLaunchIfEligible(reason);
            }
            return action;
        }
        if (!autoTransportEnabled || !standbyLaunchAllowedInMode(mode)) {
            return KeepAlivePolicy.TRANSPORT_NONE;
        }
        boolean usbAttached = Hs5DevicePolicy.detectUsbIphone(this) != null;
        // 参照实现 t10（字节码 271-276）宿主还活着（含退到后台）就不评估，切换由宿主自己的 USB 回调在后台完成。
        // 宿主已经不在了，才比较传输方式与 USB 状态（:330-334）；不符就把宿主带到前台（:376 → c()，不看有没有会话），
        // 由它自己的 onResume 处理切换。改前这里走 v2 自有的 requestRestart（参照实现没有），宿主已不在时也拉不动。
        int action = KeepAlivePolicy.sessionAction(isHostAlive(), usbAttached, Hs5SessionState.isWiredActive());
        if (action == KeepAlivePolicy.TRANSPORT_SWITCH) {
            // 参照实现 t10（字节码 366-376）：按「USB 上有没有 Apple 设备」挑原因交给 c()，拉不拉、日志都由它判
            bringHostToFrontIfEligible(usbAttached
                    ? "USB attached; automatic wired"
                    : "USB detached; automatic wireless");
        }
        return action;
    }

    /**
     * 唤醒探测的一轮。
     *
     * @return 这一轮有没有发出拉起宿主
     */
    private boolean probeOnce() {
        if (Hs5VehicleLifecycleGuard.isPowerSuspended()
                || Hs5VehicleLifecycleGuard.isHostVisible() || Hs5SessionState.hasSession()
                || Hs5SessionState.isConnecting() || Hs5SessionState.isUserStopped()) {
            return false;
        }
        // 灭屏闸门关着时拉起一律被挡，这一轮不查蓝牙、不写「raising host」。
        if (screenOffGate.closed()) {
            return false;
        }
        usbPollCounter++;
        if (Hs5DevicePolicy.detectUsbIphone(this) != null) {
            // 参照实现：USB 接入只经传输切换轮询（t10.case0）拉起，受 auto_transport_enabled_v1 约束（t10.java:37-44）。
            // 显式「有线 / 无线」模式是 v2 自有的，保持改前行为（不看开关）。
            if (autoTransportAllowsLaunch()) {
                appendKeepAliveLog("USB poll detected iPhone -> auto-launch");
                return triggerAutoLaunchIfEligible("usb-iphone-poll");
            }
            return false;
        }
        ensureBluetoothEnabledIfWireless("probe");
        // 参照实现 t10.java:87-98 —— 先取状态串；手机在线记「phone present (<状态串>); raising host」，
        // 不在线把状态串交给 d()（变了才记「probe: <状态串>」）。改前不在线时没有任何日志，事后看不出探测到了什么。
        String status = btStatusLine();
        if (hasBondedDeviceConnected()) {
            appendKeepAliveLog("phone present (" + status + "); raising host");
            return triggerAutoLaunchIfEligible("probe-bt-online");
        }
        if (wakeProbe.statusChanged(status)) {
            appendKeepAliveLog("probe: " + status);
        }
        return false;
    }

    /** 探测状态串的原始值取自 BluetoothAdapter / 两个 profile 代理，拼装见 {@link KeepAlivePolicy#btStatusLine}。 */
    private String btStatusLine() {
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                return KeepAlivePolicy.btStatusLine(false, 0, 0, 0, 0, 0, 0);
            }
            int bonded = -1;
            try {
                Set<BluetoothDevice> bondedSet = adapter.getBondedDevices();
                bonded = bondedSet == null ? -1 : bondedSet.size();
            } catch (Throwable ignored) {
            }
            return KeepAlivePolicy.btStatusLine(true,
                    adapter.getProfileConnectionState(BluetoothProfile.A2DP),
                    adapter.getProfileConnectionState(BluetoothProfile.HEADSET),
                    btAclConnectedCount(bm, adapter),
                    bonded,
                    proxyConnectedCount(a2dpProxy),
                    proxyConnectedCount(headsetProxy));
        } catch (Throwable t) {
            return "unavailable (" + t.getClass().getSimpleName() + ")";
        }
    }

    /** 参照实现 CarPlayKeepAliveService.a()（:76-115）：GATT 已连设备数，为 0 再看反射 getConnectedDevices；取不到 -1。 */
    private static int btAclConnectedCount(BluetoothManager bm, BluetoothAdapter adapter) {
        int gatt = 0;
        try {
            if (bm != null) {
                for (int profile : new int[]{BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER}) {
                    List<BluetoothDevice> list = bm.getConnectedDevices(profile);
                    gatt = Math.max(gatt, list == null ? 0 : list.size());
                }
            }
        } catch (Throwable ignored) {
            gatt = 0;
        }
        if (gatt > 0) {
            return gatt;
        }
        try {
            Object raw = adapter.getClass().getMethod("getConnectedDevices").invoke(adapter);
            return raw instanceof Set ? ((Set<?>) raw).size() : 0;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 代理没绑上、取值异常都是 -1（参照实现 e()）。 */
    private static int proxyConnectedCount(BluetoothProfile proxy) {
        if (proxy == null) {
            return -1;
        }
        try {
            List<BluetoothDevice> list = proxy.getConnectedDevices();
            return list == null ? 0 : list.size();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private void ensureBluetoothEnabledIfWireless(String reason) {
        if (Hs5VehicleLifecycleGuard.isPowerSuspended()
                || Hs5VehicleLifecycleGuard.isBtHoldActive()) {
            return;
        }
        // 参照实现 CarPlayKeepAliveService.g()（:304-313，字节码 1097-1155）：bt_auto_toggle_v1 开启时，处于「有线稳态」则蓝牙关闭是常态，
        // 不重开。有线稳态的判定见 isWiredSteadyState()。
        android.content.SharedPreferences sp = getSharedPreferences(Hs5DevicePolicy.PREFS, Context.MODE_PRIVATE);
        boolean wiredSteady = isWiredSteadyState(Hs5DevicePolicy.readTransportMode(this),
                sp.getBoolean(KEY_AUTO_TRANSPORT, true), Hs5DevicePolicy.detectUsbIphone(this) != null,
                sp.getBoolean(KEY_WIRELESS_ENABLED, false));
        if (!shouldReenableBluetooth(sp.getBoolean(KEY_BT_AUTO_TOGGLE, true), wiredSteady)) {
            if (!wiredBtOffLogged) {
                wiredBtOffLogged = true;
                Log.i(TAG, "wired mode: bt off is the steady state; not re-enabling (" + reason + ")");
            }
            return;
        }
        wiredBtOffLogged = false;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || adapter.isEnabled()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastBtEnableMs < BT_ENABLE_THROTTLE_MS) {
                return;
            }
            lastBtEnableMs = now;
            Object ret = adapter.getClass().getMethod("enable").invoke(adapter);
            Log.i(TAG, "bluetooth was off; enable requested=" + ret + " (" + reason + ")");
        } catch (Throwable ignored) {
        }
    }

    private boolean hasConnectedBefore() {
        try {
            return getApplicationContext()
                    .getSharedPreferences(Hs5DevicePolicy.PREFS_DIPLAY, Context.MODE_PRIVATE)
                    .getBoolean("carup_has_connected_once", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** @return 是否已发出拉起（参照实现 c() 的 startActivity 未抛异常）。 */
    private boolean triggerAutoLaunchIfEligible(String reason) {
        // 灭屏闸门。参照实现 c()（CarPlayKeepAliveService.java:189-228）开头就看 r4（灭屏瞬间就置位），
        // 记「host launch skipped (原因): power suspend active」。v2 的电源挂起要等灭屏宽限期过去才置位，宽限期内由这里挡。
        if (screenOffGate.closed()) {
            appendKeepAliveLog("host launch skipped (" + reason + "): screen off");
            return false;
        }
        // 参照实现只在 BootReceiver 读 auto_start_on_boot（BootReceiver.java:49）；服务内 c() 的 USB / 蓝牙 / 传输切换拉起不看它。
        boolean autoStartOnBoot = !isBootSourcedLaunch(reason) || getSharedPreferences("xcertplay_airplay", 0)
                .getBoolean("auto_start_on_boot", true);
        // user_disabled 是 v2 自有的「后台常驻」开关（KeepAliveBoot.setKeepAlive），参照实现没有对应，继续约束全部来源。
        boolean userDisabled = getSharedPreferences(PREFS, 0).getBoolean("user_disabled", false);
        long now = System.currentTimeMillis();
        if (!Hs5VehicleLifecycleGuard.shouldRelaunchHost(
                Hs5VehicleLifecycleGuard.isPowerSuspended(),
                autoStartOnBoot,
                userDisabled,
                Hs5VehicleLifecycleGuard.isHostVisible(),
                Hs5SessionState.hasSession(),
                Hs5SessionState.isConnecting(),
                Hs5SessionState.isUserStopped(),
                awaitingLaunchConfirm,
                now - lastLaunchMs
        )) {
            appendKeepAliveLog("host launch skipped (" + reason + "): powerSuspended="
                    + Hs5VehicleLifecycleGuard.isPowerSuspended()
                    + " autoStart=" + autoStartOnBoot
                    + " userDisabled=" + userDisabled
                    + " hostVisible=" + Hs5VehicleLifecycleGuard.isHostVisible()
                    + " hasSession=" + Hs5SessionState.hasSession()
                    + " connecting=" + Hs5SessionState.isConnecting()
                    + " userStopped=" + Hs5SessionState.isUserStopped());
            return false;
        }
        pendingBootLaunch = false;
        lastLaunchMs = now;
        return relaunchHost(reason);
    }

    /**
     * 有会话时把宿主带到前台。
     * 参照实现与无会话共用同一个 c()（CarPlayKeepAliveService.java:189-228），不看有没有会话：灭屏闸门 → 确认锁 → 10 秒去重 → startActivity。
     * 改前这条路径走 v2 自有的 requestRestart，而且会话活跃着就不发——宿主界面已经关掉、会话由后台持有（系统返回键 finish）时
     * 插拔线没有任何人处理。现在宿主被带起来后由它自己的 onResume 处理切换，这里不碰会话。
     *
     * @return 是否已发出拉起
     */
    private boolean bringHostToFrontIfEligible(String reason) {
        long now = System.currentTimeMillis();
        int gate = KeepAlivePolicy.launchGate(screenOffGate.closed(),
                getSharedPreferences(PREFS, 0).getBoolean("user_disabled", false),
                awaitingLaunchConfirm, now - lastLaunchMs);
        if (gate != KeepAlivePolicy.LAUNCH_ALLOWED) {
            appendKeepAliveLog(KeepAlivePolicy.launchBlockedLogLine(gate, reason));
            return false;
        }
        lastLaunchMs = now;
        return relaunchHost(reason);
    }

    private boolean isAppForeground() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) {
            return true;
        }
        List<ActivityManager.RunningAppProcessInfo> processes = am.getRunningAppProcesses();
        if (processes == null) {
            return true;
        }
        String pkg = getPackageName();
        for (ActivityManager.RunningAppProcessInfo info : processes) {
            if (pkg.equals(info.processName)
                    && info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                return true;
            }
        }
        return false;
    }

    private boolean hasBondedDeviceConnected() {
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                return false;
            }
            String preferred = Hs5DevicePolicy.readPreferredBtMac(this);
            boolean hasPreferred = preferred != null && !preferred.isEmpty();
            if (a2dpProxy != null) {
                for (BluetoothDevice dev : a2dpProxy.getConnectedDevices()) {
                    if (dev != null && (!hasPreferred || preferred.equalsIgnoreCase(dev.getAddress()))) {
                        return true;
                    }
                }
            }
            if (headsetProxy != null) {
                for (BluetoothDevice dev : headsetProxy.getConnectedDevices()) {
                    if (dev != null && (!hasPreferred || preferred.equalsIgnoreCase(dev.getAddress()))) {
                        return true;
                    }
                }
            }
            if (!hasPreferred && (adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED
                    || adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED)) {
                return true;
            }
            if (bm != null) {
                for (int profile : new int[]{BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER}) {
                    try {
                        List<BluetoothDevice> list = bm.getConnectedDevices(profile);
                        if (list != null) {
                            for (BluetoothDevice dev : list) {
                                if (dev != null && (!hasPreferred || preferred.equalsIgnoreCase(dev.getAddress()))) {
                                    return true;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                Object raw = adapter.getClass().getMethod("getConnectedDevices").invoke(adapter);
                if (raw instanceof Set) {
                    for (Object item : (Set<?>) raw) {
                        if (item instanceof BluetoothDevice) {
                            BluetoothDevice dev = (BluetoothDevice) item;
                            if (!hasPreferred || preferred.equalsIgnoreCase(dev.getAddress())) {
                                return true;
                            }
                        } else if (!hasPreferred) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice dev : bonded) {
                    if (dev == null) continue;
                    if (hasPreferred && !preferred.equalsIgnoreCase(dev.getAddress())) continue;
                    try {
                        Object conn = dev.getClass().getMethod("isConnected").invoke(dev);
                        if (Boolean.TRUE.equals(conn)) return true;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** @return 是否已发出拉起。 */
    private boolean relaunchHost(String reason) {
        try {
            PackageManager pm = getPackageManager();
            Intent launch = pm.getLaunchIntentForPackage(getPackageName());
            if (launch == null) {
                return false;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            if (reason != null && reason.startsWith("boot")) {
                launch.putExtra("com.shilapi.xcertplay.extra.AUTO_START", true);
            }
            startActivity(launch);
            awaitingLaunchConfirm = true;
            Handler h = handler;
            if (h != null) {
                h.postDelayed(() -> {
                    awaitingLaunchConfirm = false;
                    // 参照实现 u6.case22（u6.java:704-716）：3s 确认时宿主已在前台 → g0 = true、唤醒探测停止；否则探测继续盯着
                    wakeProbe.confirm(shouldStopWakeProbeAfterLaunchConfirm(
                            Hs5VehicleLifecycleGuard.isHostVisible()));
                    appendKeepAliveLog(launchConfirmLogLine(wakeProbe.satisfied(), reason));
                }, 3_000L);
            }
            Log.i(TAG, "host activity launched reason=" + reason);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "relaunch failed (" + reason + "): " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 参照实现 v10.java:74-83 / CarPlayKeepAliveService.java:406-417：亮屏、来电时 g0=false 并立即重跑唤醒探测。 */
    /**
     * 参照实现 v10.java:68-85（亮屏，电源未挂起）与电源回调（s10，字节码 59、来电且屏幕未灭）是同一组恢复动作：
     * 清节流（k20.a.e）、清用户停用标志（CarPlayHostActivity.r4 = false）、g0 = false，
     * 并立即重跑传输切换轮询（q0）与唤醒探测（r0）。由亮屏广播与来电确认（Hs5VehicleLifecycleGuard）两个入口调用。
     * 电源挂起时不做——v2 灭屏即进入挂起，等价于参照实现「屏幕未灭（!Z）才做」的条件。
     */
    private void restartAfterWakeEvent(String reason) {
        // 亮屏先开灭屏闸门（参照实现 v10.java:70 Z = false，先于 s4 判断）。
        if ("screen-on".equals(reason)) {
            screenOffGate.onScreen(true, false);
        }
        // 参照实现 v10.java:73、电源回调（CarPlayKeepAliveService.java:406,459）都是 !s4 才做——
        // 宿主还在就不重排：探测体、传输轮询跑了也只会空转。改前每次亮屏都白白重排一轮并把唤醒探测的「已满足」清掉。
        if (Hs5VehicleLifecycleGuard.isHostVisible()) {
            return;
        }
        if (Hs5VehicleLifecycleGuard.isPowerSuspended()) {
            return;
        }
        // 参照实现 v10.java:75、电源回调的 !Z：屏幕还灭着（来电但没亮屏）不重排，等亮屏。
        if (screenOffGate.closed()) {
            return;
        }
        lastLaunchMs = 0L;
        Hs5SessionState.setUserStopped(false);
        wakeProbe.reset();
        if (pendingBootLaunch) {
            pendingBootLaunch = false;
            triggerAutoLaunchIfEligible("boot-power-ready");
        }
        Handler ph = probeHandler;
        if (ph != null) {
            ph.removeCallbacks(probe);
            ph.removeCallbacks(autoTransportPoll);
            ph.post(probe);
            ph.post(autoTransportPoll);
        }
        appendKeepAliveLog("wake event (" + reason + "): user-stop cleared, pollers restarted");
    }

    /** 电源来电确认（Hs5VehicleLifecycleGuard.onVehiclePowerTxState(ctx, 1)）：没有活着的服务实例就什么都不做。 */
    public static void onVehiclePowerOn() {
        CarUpKeepAliveService service = liveInstance;
        if (service != null) {
            service.restartAfterWakeEvent("vehicle-power-on");
        }
    }

    /**
     * 宿主「退出应用」时调用——停掉两个轮询并停服务。
     * 背景：宿主 shutdown(terminateProcess = true) 只停了 CarPlayVpnService 就 killProcess，本服务是 START_STICKY，
     * 被系统重启后传输切换轮询会在 3 秒内把宿主拉回来。
     * 接线点在 :common 的 CarPlayHostActivity.shutdown(terminateProcess = true)，这里只提供入口、不动公开 API。
     *
     * @param ctx 任意 Context；为 null 时只停轮询、不停服务
     */
    public static void stopForHostShutdown(Context ctx) {
        CarUpKeepAliveService service = liveInstance;
        if (service != null) {
            service.haltPollers();
        }
        if (ctx == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        Context target = app != null ? app : ctx;
        try {
            target.stopService(new Intent(target, CarUpKeepAliveService.class));
            Log.i(TAG, "keepalive service stop requested by host shutdown");
        } catch (Throwable t) {
            Log.w(TAG, "stop CarUpKeepAliveService failed: " + t.getClass().getSimpleName());
        }
    }

    /** 停轮询：先置标志再 removeCallbacks，探测线程里正在跑的那一轮结束后也不会再重排。 */
    private void haltPollers() {
        pollersHalted = true;
        awaitingLaunchConfirm = false;
        Handler ph = probeHandler;
        if (ph != null) {
            ph.removeCallbacks(probe);
            ph.removeCallbacks(autoTransportPoll);
            ph.removeCallbacks(usbDetachSettled);
        }
    }

    private boolean isAutoTransportEnabled() {
        return getSharedPreferences(Hs5DevicePolicy.PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_TRANSPORT, true);
    }

    private boolean autoTransportAllowsLaunch() {
        return autoTransportAllowsLaunch(Hs5DevicePolicy.readTransportMode(this), isAutoTransportEnabled());
    }

    /** 参照实现只有 auto_transport_enabled_v1 一个开关（t10.java:37-44）；v2 自有的显式「有线 / 无线」模式不受它约束。 */
    static boolean autoTransportAllowsLaunch(String transportMode, boolean autoTransportEnabled) {
        // 自动模式 = 参照实现唯一的模式：开关关了就不因 USB 拉起；显式有线 / 无线（v2 自有）不看这个开关。
        return !standbyLaunchAllowedInMode(transportMode) || autoTransportEnabled;
    }

    /** 参照实现 t10.case0 的「无会话自动拉起」只对应 v2 的自动模式。 */
    static boolean standbyLaunchAllowedInMode(String transportMode) {
        return Hs5DevicePolicy.TRANSPORT_AUTO.equalsIgnoreCase(transportMode);
    }

    /** 宿主 Activity 仍在（含退到后台）：CarPlayHostActivity 在 attach 后 setHostCallbacks、onDestroy 置 null。 */
    private static boolean isHostAlive() {
        return Hs5SessionState.getHostCallbacks() != null;
    }

    /** 参照实现 CarPlayKeepAliveService.java:375：SDK>=34 传 16（CONNECTED_DEVICE），其余不传类型。 */
    static int merchantForegroundServiceType(int sdkInt) {
        return sdkInt >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0;
    }

    /** 参照实现 t10.case0（t10.java:37-46）：没有会话时，宿主已销毁且 auto_transport_enabled_v1 为 true 才拉起。 */
    static boolean shouldLaunchStandby(boolean autoTransportEnabled, boolean hostAlive) {
        return autoTransportEnabled && !hostAlive;
    }

    /** 参照实现 CarPlayKeepAliveService.g()（字节码 1097-1155）：bt_auto_toggle_v1 关闭时不做有线判断、直接重开；
     *  开启时只有非有线稳态才重开。 */
    /**
     * 「有线稳态」：此时蓝牙关闭是常态，不重开。
     * 自动模式按参照实现原式（t10.java:37-44 + yx.b()）：自动传输开 ? USB 已接入 iPhone : 无线未启用。
     * v2 自有的显式「有线」模式：iPhone 还插着才算稳态——该模式下应用不主动关蓝牙，但蓝牙若已被关（比如先在别的模式下
     * 连过），拔线后必须重开，不能像改前那样恒为稳态；显式「无线」模式：永不。
     */
    static boolean isWiredSteadyState(String transportMode, boolean autoTransportEnabled,
                                      boolean usbIphoneAttached, boolean wirelessEnabled) {
        if (Hs5DevicePolicy.TRANSPORT_WIRED.equalsIgnoreCase(transportMode)) {
            return usbIphoneAttached;
        }
        if (Hs5DevicePolicy.TRANSPORT_WIRELESS.equalsIgnoreCase(transportMode)) {
            return false;
        }
        return autoTransportEnabled ? usbIphoneAttached : !wirelessEnabled;
    }

    static boolean shouldReenableBluetooth(boolean btAutoToggle, boolean wiredSteadyState) {
        return !btAutoToggle || !wiredSteadyState;
    }

    /** 与 relaunchHost 写 AUTO_START extra 的判据一致（reason 以 "boot" 开头）。 */
    static boolean isBootSourcedLaunch(String reason) {
        return reason != null && reason.startsWith("boot");
    }

    /** 参照实现 u6.java:707-714：确认时宿主在前台（p4）才置 g0。 */
    static boolean shouldStopWakeProbeAfterLaunchConfirm(boolean hostInForeground) {
        return hostInForeground;
    }

    /**
     * 参照实现 u6.java:709-714 两条文案的原文。未确认那条带完整的排查提示
     * （每次都落到这里 = 后台拉起被静默拦截，去查悬浮窗权限：打开 App 后的授权引导面板 / 通知栏入口）。
     */
    static String launchConfirmLogLine(boolean confirmed, String reason) {
        return confirmed
                ? "host confirmed in foreground (" + reason + "); poller stops"
                : "host launch NOT confirmed (" + reason + "); probe keeps watching. If every attempt lands here, "
                        + "the background start is being silently blocked — check the SYSTEM_ALERT_WINDOW grant "
                        + "(打开 App 后的授权引导面板 / 通知栏入口)";
    }
}
