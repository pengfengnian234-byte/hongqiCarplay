package com.carup.car;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;

import com.carup.car.cluster.IncidentArchiveManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * Application entry point installing global uncaught crash dump persistence for field diagnostics
 * on head units without ADB (aligns with reference implementation `XcertplayApplication`).
 */
public final class CarUpApplication extends Application {

    private static final String TAG = "CARUP-APP";
    private static final int MAX_CRASH_FILES = 10;
    private boolean firstFrameTracked;
    private int visibleActivityCount;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingReturnBallShow;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        // 参照实现 IntegrityApplication.attachBaseContext（IntegrityApplication.java:18）：进入应用初始化
        com.carup.car.cluster.LaunchTiming.point(this, "进入应用初始化");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                IncidentArchiveManager.recordCrash(CarUpApplication.this, thread, throwable);
            } catch (Throwable ignored) {
            }
            try {
                writeCrashDump(thread, throwable);
            } catch (Throwable ignored) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
        // 参照实现 XcertplayApplication.onCreate（XcertplayApplication，字节码 34-67）：进程一启动就读诊断开关，
        // 开着就恢复诊断任务，不管进程由哪个入口拉起。读偏好和起 logcat 进程都放后台线程，
        // 不占主线程、不挡开屏动画。
        startDiagnosticLoggingIfEnabled();
        // 参照实现 IntegrityApplication.onCreate → D0.d(this)：进程每次启动先复位实验开关（automap / vehicle_read_only），
        // 「本次实验会话有效，退出 App 后停止」从进程启动算起；v2 的退出复位在 CarPlayHostActivity.onDestroy。
        com.carup.car.keepalive.KeepAliveBoot.onProcessStart(this);
        // 进程刚起来时不可能有存活的 CarPlay 会话：
        // 1) 无条件释放上一进程崩溃/强杀可能残留的 "17" 与旧版 "11" 视图焦点；
        // 2) 若上一进程在蓝牙关闭期间意外退出/覆盖更新，自动恢复车机蓝牙；
        // 3) 若上一进程残留 PRIORITY_OFF(0)，后台自愈恢复为 PRIORITY_ON(100)（新会话一旦开始会按代次自动中止恢复）。
        try { com.carup.car.cluster.HqViewFocusHold.releaseOnStartup(this); } catch (Throwable ignored) {}
        try { com.carup.car.cluster.Hs5VehicleLifecycleGuard.restoreBtOnStartupIfNeeded(this); } catch (Throwable ignored) {}
        try { com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(this, "startup-recover", false); } catch (Throwable ignored) {}
        // 参照实现 IntegrityApplication.onCreate 末尾（IntegrityApplication.java:42）：应用初始化完成
        com.carup.car.cluster.LaunchTiming.point(this, "应用初始化完成");
        trackFirstFrame();
        trackAppVisibilityForReturnBall();
        prewarmStartupCaches();
    }

    /**
     * 后台预热冷启动所需的共享偏好 XML、徽标位图与固件探测缓存，避免首次进入主界面时在主线程同步阻塞。
     */
    private void prewarmStartupCaches() {
        final Context app = getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                final String[] prefNames = {
                        com.carup.car.hs5.Hs5DevicePolicy.PREFS,
                        com.carup.car.hs5.Hs5DevicePolicy.PREFS_DIPLAY,
                        "carup_hotspot_cfg",
                        "hs5_ultra_v2",
                        "hqplay_livi_vehicle",
                        "carup_bt_pref"
                };
                for (String name : prefNames) {
                    try {
                        app.getSharedPreferences(name, Context.MODE_PRIVATE).contains("__prewarm__");
                    } catch (Throwable ignored) {
                    }
                }
                com.carup.car.panel.HongqiHomePage.getBadgeBitmap(app);
                com.carup.car.panel.Hs5FirmwareCheck.detect(app);
            } catch (Throwable ignored) {
            }
        }, "CarUp-BootPrewarm");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 参照实现 ViewTreeObserverOnDrawListenerC0034r0：主界面首次 onDraw 打一次「主界面首帧」后注销。
     * v2 主界面 CarPlayHostActivity 不在本模块，改由 Application 的生命周期回调挂到首个启动的 Activity 上。
     */
    private void trackFirstFrame() {
        try {
            registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                @Override
                public void onActivityStarted(Activity activity) {
                    if (firstFrameTracked) {
                        return;
                    }
                    final View decor = activity.getWindow() != null
                            ? activity.getWindow().getDecorView() : null;
                    if (decor == null) {
                        return;
                    }
                    firstFrameTracked = true;
                    final ViewTreeObserver.OnDrawListener[] self = new ViewTreeObserver.OnDrawListener[1];
                    self[0] = new ViewTreeObserver.OnDrawListener() {
                        private boolean fired;

                        @Override
                        public void onDraw() {
                            if (fired) {
                                return;
                            }
                            fired = true;
                            com.carup.car.cluster.LaunchTiming.point(activity, "主界面首帧");
                            decor.post(() -> {
                                try {
                                    ViewTreeObserver vto = decor.getViewTreeObserver();
                                    if (vto.isAlive()) {
                                        vto.removeOnDrawListener(self[0]);
                                    }
                                } catch (Throwable ignored) {
                                }
                            });
                        }
                    };
                    decor.getViewTreeObserver().addOnDrawListener(self[0]);
                }

                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                @Override
                public void onActivityResumed(Activity activity) {
                }

                @Override
                public void onActivityPaused(Activity activity) {
                }

                @Override
                public void onActivityStopped(Activity activity) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 应用级可见性监听：任意界面可见时立即隐藏悬浮按钮；全部界面不可见（切到桌面或其他应用，非旋转重建、非主动退出）
     * 时自动显示可拖动返回悬浮按钮。
     */
    private void trackAppVisibilityForReturnBall() {
        try {
            registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                @Override
                public void onActivityStarted(Activity activity) {
                    if (activity.isChangingConfigurations()) {
                        return;
                    }
                    visibleActivityCount++;
                    if (pendingReturnBallShow != null) {
                        mainHandler.removeCallbacks(pendingReturnBallShow);
                        pendingReturnBallShow = null;
                    }
                    com.carup.car.panel.CarUpReturnBall.onForeground(CarUpApplication.this);
                }

                @Override
                public void onActivityStopped(Activity activity) {
                    if (activity.isChangingConfigurations()) {
                        return;
                    }
                    visibleActivityCount = Math.max(0, visibleActivityCount - 1);
                    if (visibleActivityCount == 0) {
                        com.carup.car.panel.CarUpReturnBall.setAppVisible(false);
                        if (pendingReturnBallShow != null) {
                            mainHandler.removeCallbacks(pendingReturnBallShow);
                        }
                        pendingReturnBallShow = () -> {
                            pendingReturnBallShow = null;
                            if (visibleActivityCount == 0 && !com.carup.car.panel.CarUpReturnBall.isExiting()) {
                                com.carup.car.panel.CarUpReturnBall.onBackground(CarUpApplication.this);
                            }
                        };
                        mainHandler.postDelayed(pendingReturnBallShow, 120L);
                    }
                }

                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                @Override
                public void onActivityResumed(Activity activity) {
                }

                @Override
                public void onActivityPaused(Activity activity) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ---- 诊断日志：进程启动即恢复 ----

    /** 诊断开关所在的偏好文件与键：与 :common 的 AirPlayPersistence 同值（那边是私有常量，模块间不共享）。 */
    static final String DIAGNOSTIC_PREFS = "xcertplay_airplay";
    static final String DIAGNOSTIC_ENABLED_KEY = "diagnostic_logging_enabled";

    private void startDiagnosticLoggingIfEnabled() {
        try {
            final Context app = getApplicationContext();
            Thread worker = new Thread(() -> {
                try {
                    if (diagnosticLoggingEnabled(app)) {
                        com.carup.car.cluster.LogcatCaptureService.start(app);
                    }
                } catch (Throwable ignored) {
                }
            }, "carup-diag-boot");
            worker.setDaemon(true);
            worker.start();
        } catch (Throwable ignored) {
        }
    }

    /** 诊断日志开关是否开着；读不到偏好文件、读的过程出错一律按关处理。 */
    static boolean diagnosticLoggingEnabled(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            return diagnosticLoggingEnabled(ctx.getSharedPreferences(DIAGNOSTIC_PREFS, Context.MODE_PRIVATE));
        } catch (Throwable broken) {
            return false;
        }
    }

    static boolean diagnosticLoggingEnabled(SharedPreferences prefs) {
        if (prefs == null) {
            return false;
        }
        try {
            return prefs.getBoolean(DIAGNOSTIC_ENABLED_KEY, false);
        } catch (Throwable broken) {
            return false;
        }
    }

    // ---- 崩溃落盘 ----

    private void writeCrashDump(Thread thread, Throwable throwable) {
        if (throwable == null) {
            return;
        }
        File dir = getExternalFilesDir("crashes");
        if (dir == null) {
            dir = new File(getFilesDir(), "crashes");
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return;
        }
        Date now = new Date();
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(now);
        File out = new File(dir, "crash-" + ts + ".txt");
        // 参照实现 mo1.G0：time / version、device / android / sdk、thread 三行头部加堆栈
        String text = buildCrashDump(
                now.getTime(), versionLabel(), Build.MANUFACTURER, Build.MODEL,
                Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
                thread != null ? thread.getName() : "unknown", throwable);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        } catch (Throwable ignored) {
        }
        // 参照实现把 logs/xcertplay.log 复制成 crash/crash-latest.log；v2 的日志是 logs/logcat.txt，
        // 跟着带时间戳的崩溃文件配对存一份
        copyLogcatBeside(com.carup.car.cluster.LogcatCaptureService.logFile(this), out);
        trimOldCrashes(dir, MAX_CRASH_FILES);
        Log.e(TAG, "Uncaught exception written to " + out.getAbsolutePath());
    }

    /** 参照实现 mo1.G0：{@code <versionName> (<versionCode>)}，取不到包信息记 {@code unknown}。 */
    private String versionLabel() {
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return (info.versionName == null ? "" : info.versionName) + " (" + info.getLongVersionCode() + ")";
        } catch (Throwable broken) {
            return "unknown";
        }
    }

    /**
     * 崩溃文件正文（参照实现 mo1，字节码 3126-3215，三行头部后接堆栈，行尾一律 {@code \n}）：
     * <pre>
     * time=yyyy-MM-dd HH:mm:ss.SSS version=&lt;versionName (versionCode) 或 unknown&gt;
     * device=&lt;MANUFACTURER&gt; &lt;MODEL&gt; android=&lt;RELEASE&gt; sdk=&lt;SDK_INT&gt;
     * thread=&lt;线程名&gt;
     * </pre>
     */
    static String buildCrashDump(
            long nowMs, String version, String manufacturer, String model, String androidRelease,
            int sdkInt, String threadName, Throwable throwable) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.print("time=" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date(nowMs))
                + " version=" + (version == null ? "unknown" : version) + "\n");
        pw.print("device=" + manufacturer + " " + model + " android=" + androidRelease + " sdk=" + sdkInt + "\n");
        pw.print("thread=" + (threadName == null ? "unknown" : threadName) + "\n");
        if (throwable != null) {
            throwable.printStackTrace(pw);
        }
        pw.flush();
        return sw.toString() + "\n";
    }

    /** 日志文件的配对副本：{@code crash-<时间戳>.txt} 旁边放 {@code crash-<时间戳>.log}；日志不存在或复制失败返回 null。 */
    static File copyLogcatBeside(File log, File dump) {
        File target = siblingLog(dump);
        if (log == null || target == null || !log.isFile()) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(log);
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.getFD().sync();
            return target;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 与崩溃文件配对的日志副本；不是 {@code crash-*.txt} 命名返回 null。 */
    static File siblingLog(File dump) {
        if (dump == null) {
            return null;
        }
        String name = dump.getName();
        if (!name.startsWith("crash-") || !name.endsWith(".txt")) {
            return null;
        }
        return new File(dump.getParentFile(), name.substring(0, name.length() - 4) + ".log");
    }

    /** 只留最近 {@code maxFiles} 份崩溃文件；被清掉的连同配对的日志副本一起删。 */
    static void trimOldCrashes(File dir, int maxFiles) {
        File[] files = dir.listFiles((d, name) -> name.startsWith("crash-") && name.endsWith(".txt"));
        if (files == null || files.length <= maxFiles) {
            return;
        }
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - maxFiles; i++) {
            try {
                files[i].delete();
            } catch (Throwable ignored) {
            }
            File log = siblingLog(files[i]);
            if (log != null) {
                try {
                    log.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
