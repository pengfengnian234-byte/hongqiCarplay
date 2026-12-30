package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.panel.SosFlashChannel;
import com.carup.car.wireless.GuestSoftApLauncher;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 转向灯 360 联动引擎（参照实现 TurnAvmService/N0/T0/C0014h 同机制复刻，去授权）。
 *
 * 参照实现实证链路：
 *  ① SSH root@172.30.100.11 长连接 journalctl -f 监听
 *     BCM_LEFT_TURN_LAMP / BCM_Right_TURN_LAMP（---:1 开 / ---:0 关）
 *  ② HQVehicleService IBinder transact：78=车速 157=AVM 状态 158=打开 360
 *  ③ HVCtrlService Messenger 申请/释放视图焦点（what=9/2）
 *  ④ 安全门 NativeSafetyPolicy.e() 已按 libhs5guard.so nativeEval 工具输出逐条还原：
 *     车速<0 / 车速≥17(低速12) / AVM 状态≥2 / AVM 状态=1 /
 *     未收到 VIEW_FOCUS_LIST / 焦点集合含 16 或 100002 → 拒绝
 *
 * 关闭语义：转向灯回 0 后延时 close_delay_ms（默认 2000ms）释放视图焦点，
 * AVM 画面由原车焦点逻辑自行退出（与参照实现一致，参照实现无主动关闭 tx）。
 */
public final class TurnAvmEngine {

    private static final String TAG = "CARUP-TURNAVM";
    public static final String PREFS = "turn_avm_settings";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_LOW_SPEED = "low_speed_fallback";
    public static final String KEY_CLOSE_DELAY = "close_delay_ms";

    private static final String VEHICLE_PKG = "com.faw.hqzl3.hqvehicleservice";
    private static final String VEHICLE_CLS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    private static final String VEHICLE_TOKEN =
            "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    private static final int TX_SPEED = 78;
    private static final int TX_AVM_STATE = 157;
    private static final int TX_AVM_OPEN = 158;
    /** 转向灯触发 360 车速上限（对齐参照实现 panel_avm: 低于 17 km/h 生效）。 */
    private static final int MAX_SPEED = 17;
    /** 低速备选唤起 360 车速上限（对齐参照实现 panel_avm: 低于 12 km/h 生效）。 */
    private static final int MAX_LOW_SPEED = 12;

    private static final String VIEW_PKG = "faw.system.viewservice";
    private static final String VIEW_CLS = "faw.system.viewservice.HVCtrlService";
    private static final int MSG_FOCUS_ACQUIRE = 9;
    private static final int MSG_FOCUS_RELEASE = 2;

    private static final String JOURNAL_CMD =
            "journalctl -f -n 0 -o cat | grep --line-buffered -E "
                    + "'BCM_LEFT_TURN_LAMP|BCM_Right_TURN_LAMP'";

    private static volatile TurnAvmEngine INSTANCE;

    public static TurnAvmEngine get() {
        return INSTANCE;
    }

    /** 参照实现 TurnAvmService.e() 同款就绪判定：车辆服务 + 视图焦点 + SSH 会话与执行通道全部连接就绪。 */
    public static boolean isReady() {
        TurnAvmEngine e = INSTANCE;
        if (e == null || !e.running.get()) {
            return false;
        }
        Object s = e.sshSession;
        Object ch = e.sshChannel;
        if (s == null || ch == null) {
            return false;
        }
        try {
            Object sConn = s.getClass().getMethod("isConnected").invoke(s);
            Object chConn = ch.getClass().getMethod("isConnected").invoke(ch);
            Object chClosed = ch.getClass().getMethod("isClosed").invoke(ch);
            if (!Boolean.TRUE.equals(sConn) || !Boolean.TRUE.equals(chConn) || Boolean.TRUE.equals(chClosed)) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        IBinder v = e.vehicle;
        return v != null && v.isBinderAlive()
                && e.hvCtrl != null && e.focusListReceived;
    }

    /**
     * 未就绪的原因（开机恢复日志用），判定顺序与 {@link #isReady()} 一致；就绪返回 null。
     */
    public static String notReadyReason() {
        TurnAvmEngine e = INSTANCE;
        if (e == null || !e.running.get()) {
            return "360 联动服务未运行";
        }
        Object s = e.sshSession;
        Object ch = e.sshChannel;
        if (s == null || ch == null) {
            return "转向灯监听（SSH）未连接";
        }
        try {
            boolean sConn = Boolean.TRUE.equals(s.getClass().getMethod("isConnected").invoke(s));
            boolean chConn = Boolean.TRUE.equals(ch.getClass().getMethod("isConnected").invoke(ch));
            boolean chClosed = Boolean.TRUE.equals(ch.getClass().getMethod("isClosed").invoke(ch));
            if (!sConn || !chConn || chClosed) {
                return "转向灯监听（SSH）未连接";
            }
        } catch (Throwable t) {
            return "转向灯监听（SSH）状态未知";
        }
        IBinder v = e.vehicle;
        if (v == null || !v.isBinderAlive()) {
            return "原车车辆服务未连接";
        }
        if (e.hvCtrl == null || !e.focusListReceived) {
            return "原车视图焦点未就绪";
        }
        return null;
    }

    public static synchronized void start(Context ctx, GuestSoftApLauncher.Reporter r) {
        if (INSTANCE != null) {
            r.log("360 联动已在运行");
            return;
        }
        TurnAvmEngine engine = new TurnAvmEngine(ctx.getApplicationContext(), r);
        engine.startInternal();
        INSTANCE = engine;
    }

    public static synchronized void stop() {
        TurnAvmEngine e = INSTANCE;
        if (e != null) {
            e.stopInternal();
            INSTANCE = null;
        }
    }

    // ---- 实例 ----

    private final Context app;
    private final GuestSoftApLauncher.Reporter reporter;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final boolean lowSpeedFallback;
    private final long closeDelayMs;

    private volatile IBinder vehicle;
    private ServiceConnection vehicleConn;
    private volatile Messenger hvCtrl;
    private ServiceConnection hvConn;
    /** 重连是否已排队（参照实现 C0014h.e() 的 g 标志同款）：排着就不重复排，就绪巡检触发时也不会叠绑。 */
    private final java.util.concurrent.atomic.AtomicBoolean vehicleRebindPending =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean hvcRebindPending =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 上一次 5 秒就绪巡检的时刻（参照实现 TurnAvmService.f），0 = 下一轮就查。 */
    private volatile long lastReadinessCheckMs = 0L;
    /** 参照实现 C0014h.e/f：是否已收到 VIEW_FOCUS_LIST，以及焦点集合（16/100002=原车影像已占用）。 */
    private volatile boolean focusListReceived;
    private volatile java.util.Set<Integer> focusSet = java.util.Collections.emptySet();
    private final Handler replyHandler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (msg.what == 10) {
                java.util.ArrayList<Integer> list = msg.getData() == null ? null
                        : msg.getData().getIntegerArrayList("faw.system.view.VIEW_FOCUS_LIST");
                focusSet = list == null
                        ? java.util.Collections.<Integer>emptySet()
                        : java.util.Collections.unmodifiableSet(new java.util.HashSet<>(list));
                focusListReceived = true;
            } else if (msg.what == 3) {
                focusListReceived = false;
                // 参照实现 HandlerC0010f.java:29-32 收到 what=3 即 c(true)，
                // C0014h.java:55-66 的 c(true) 无视 1500ms 节流，360 打开时服务端通知焦点变化要立刻抢回。
                acquireFocus(true);
            } else {
                super.handleMessage(msg);
            }
        }
    };
    private final Messenger replyTo = new Messenger(replyHandler);
    private int serialNum;
    private long lastFocusMs;

    private volatile Object sshSession;
    private volatile Object sshChannel;
    private volatile boolean lowSpeedArmedToastShown;
    private Thread signalThread;
    private Thread fallbackThread;
    private java.util.concurrent.ExecutorService triggerExecutor;
    private final Object turnLock = new Object();
    private volatile boolean leftOn;
    private volatile boolean rightOn;
    private volatile boolean avmOpen;
    private long lastLeftOnMs;
    private long lastRightOnMs;
    private boolean turnSessionActive;
    /**
     * 360 唤起激活态（参照实现 TurnAvmService.h）：转向灯触发唤起时置 true，SSH 断连或会话结束时置 false；
     * 会话内的低速补唤起只在它为 true 时进行（J0.java:110-116）。
     */
    private volatile boolean turnAvmActive;
    private boolean hazardLatched;
    private boolean turnTriggered;
    private Runnable pendingTurnRunnable;
    private volatile long sshDisconnectedSinceMs = SystemClock.elapsedRealtime();
    private volatile long lastTurnOpenAttemptMs;
    private volatile long lastLowSpeedTriggerMs = 0L;
    private boolean audioDucked;
    private Object audioFocusReq;

    private final Runnable speedRecheckRunnable = new Runnable() {
        @Override
        public void run() {
            // 参照实现 J0.java:110-119：转向信号会话内每 200-500ms 补唤起（360 被关/首开失败仍会重开）
            synchronized (turnLock) {
                if (!running.get() || !turnSessionActive || !turnAvmActive || hazardLatched || avmOpen) {
                    return;
                }
            }
            java.util.concurrent.ExecutorService exec = triggerExecutor;
            if (exec != null && !exec.isShutdown()) {
                try {
                    exec.execute(() -> {
                        if (!running.get() || avmOpen) {
                            return;
                        }
                        boolean shouldOpen = false;
                        String label = "转向灯";
                        synchronized (turnLock) {
                            if (turnSessionActive && turnAvmActive && !hazardLatched && !avmOpen) {
                                label = leftOn ? "左转向灯" : (rightOn ? "右转向灯" : "转向灯");
                                shouldOpen = true;
                            }
                        }
                        if (shouldOpen && safetyGate(label + "(降速补检)", false)) {
                            synchronized (turnLock) {
                                if (!turnSessionActive || hazardLatched || avmOpen) {
                                    return;
                                }
                            }
                            openAvm(label + "降速补检唤起", true);
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
            main.postDelayed(this, 200L);
        }
    };

    private final Runnable focusRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running.get()) {
                return;
            }
            if (hvCtrl != null) {
                requestFocusSnapshot();
            }
            checkServiceReadiness();
            main.postDelayed(this, 1500L);
        }
    };
    private final AudioManager.OnAudioFocusChangeListener dummyFocusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int focusChange) {}
            };

    private TurnAvmEngine(Context app, GuestSoftApLauncher.Reporter r) {
        this.app = app;
        this.reporter = r;
        this.lowSpeedFallback = app.getSharedPreferences(PREFS, 0)
                .getBoolean(KEY_LOW_SPEED, false);
        long delay = app.getSharedPreferences(PREFS, 0).getLong(KEY_CLOSE_DELAY, 2000L);
        this.closeDelayMs = delay <= 0 ? 2000L : delay;
    }

    private void log(final String line) {
        Log.i(TAG, line);
        if (reporter != null) {
            reporter.log(line);
        }
    }

    private void startInternal() {
        running.set(true);
        sshDisconnectedSinceMs = SystemClock.elapsedRealtime();
        triggerExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "carup-turn-avm-trigger");
            t.setDaemon(true);
            return t;
        });
        bindVehicle();
        bindHvc();
        main.postDelayed(focusRefreshRunnable, 1500L);
        signalThread = new Thread(this::sshWatchLoop, "carup-turn-signal-reader");
        signalThread.start();
        if (lowSpeedFallback) {
            fallbackThread = new Thread(this::lowSpeedLoop, "carup-turn-lowspeed");
            fallbackThread.start();
        }
        log("360 联动已启动（低速备选=" + lowSpeedFallback + " 关闭延时=" + closeDelayMs + "ms）");
    }

    private void stopInternal() {
        running.set(false);
        boolean wasOpen;
        synchronized (turnLock) {
            if (pendingTurnRunnable != null) {
                main.removeCallbacks(pendingTurnRunnable);
                pendingTurnRunnable = null;
            }
            turnSessionActive = false;
            hazardLatched = false;
            turnTriggered = false;
            wasOpen = avmOpen;
            avmOpen = false;
        }
        if (wasOpen) {
            IncidentArchiveManager.recordEvent(
                    IncidentArchiveManager.CAT_NAVIGATION,
                    "stopInternal closing AVM");
        }
        main.removeCallbacksAndMessages(null);
        releaseFocus();
        safeUnbind(vehicleConn);
        safeUnbind(hvConn);
        closeSshQuietly();
        if (triggerExecutor != null) {
            triggerExecutor.shutdownNow();
            triggerExecutor = null;
        }
        Thread t1 = signalThread;
        Thread t2 = fallbackThread;
        if (t1 != null) t1.interrupt();
        if (t2 != null) t2.interrupt();
        log("360 联动已停止");
    }

    // ---- 系统服务绑定 ----

    private void bindVehicle() {
        vehicleConn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                vehicle = service;
                log("HQVehicleService 已连接");
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                vehicle = null;
                log("HQVehicleService 断开，5s 后自动重连");
                scheduleRebindVehicle();
            }

            @Override
            public void onBindingDied(ComponentName name) {
                vehicle = null;
                log("HQVehicleService BindingDied，5s 后重连");
                scheduleRebindVehicle();
            }

            @Override
            public void onNullBinding(ComponentName name) {
                vehicle = null;
                log("HQVehicleService NullBinding，5s 后重连");
                scheduleRebindVehicle();
            }
        };
        try {
            Intent i = new Intent("com.faw.hqzl3.hqvehicleservice.HQVehicleService")
                    .setComponent(new ComponentName(VEHICLE_PKG, VEHICLE_CLS));
            boolean ok = app.bindService(i, vehicleConn, Context.BIND_AUTO_CREATE);
            if (!ok) {
                log("HQVehicleService bindService 返回 false，5s 后自动重连");
                scheduleRebindVehicle();
            }
        } catch (Throwable t) {
            log("HQVehicleService 绑定失败：" + t.getClass().getSimpleName() + "，5s 后自动重连");
            scheduleRebindVehicle();
        }
    }

    private void scheduleRebindVehicle() {
        if (!running.get()) return;
        if (!vehicleRebindPending.compareAndSet(false, true)) return;
        main.postDelayed(() -> {
            vehicleRebindPending.set(false);
            if (running.get() && (vehicle == null || !vehicle.isBinderAlive())) {
                safeUnbind(vehicleConn);
                bindVehicle();
            }
        }, 5000L);
    }

    private void bindHvc() {
        hvConn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                hvCtrl = new Messenger(service);
                focusListReceived = false;
                focusSet = java.util.Collections.emptySet();
                // 参照实现 C0014h.onServiceConnected：msg=1 注册，随后 c(true) 申请焦点
                try {
                    Bundle b = new Bundle();
                    b.putString("faw.system.view.ACTIVITY_ID", app.getPackageName() + ".TurnAvm");
                    Message m = Message.obtain(null, 1);
                    m.replyTo = replyTo;
                    m.setData(b);
                    hvCtrl.send(m);
                } catch (Throwable t) {
                    // 参照实现 ServiceConnectionC0012g.java:67-86 —— 注册失败就记日志并返回，
                    // 不申请焦点，也不记「已连接」。5 秒就绪巡检发现焦点列表一直没来时会重连。
                    log("视图焦点监听注册失败：" + t.getMessage());
                    return;
                }
                acquireFocus();
                log("HVCtrlService 视图焦点服务已连接");
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                hvCtrl = null;
                focusListReceived = false;
                focusSet = java.util.Collections.emptySet();
                log("HVCtrlService 断开，5s 后重连");
                scheduleRebindHvc();
            }

            @Override
            public void onBindingDied(ComponentName name) {
                hvCtrl = null;
                focusListReceived = false;
                focusSet = java.util.Collections.emptySet();
                log("HVCtrlService BindingDied，5s 后重连");
                scheduleRebindHvc();
            }

            @Override
            public void onNullBinding(ComponentName name) {
                hvCtrl = null;
                focusListReceived = false;
                focusSet = java.util.Collections.emptySet();
                log("HVCtrlService NullBinding，5s 后重连");
                scheduleRebindHvc();
            }
        };
        // 参照实现 J0.java:69-71 + C0014h.java:104-119：bindService 返回 false 也要 5s 重试
        try {
            Intent i = new Intent().setComponent(new ComponentName(VIEW_PKG, VIEW_CLS));
            boolean ok = app.bindService(i, hvConn, Context.BIND_AUTO_CREATE);
            if (!ok) {
                log("HVCtrlService bindService 返回 false，5s 后重连");
                scheduleRebindHvc();
            }
        } catch (Throwable t) {
            log("HVCtrlService 绑定失败：" + t.getClass().getSimpleName() + "，5s 后重连");
            scheduleRebindHvc();
        }
    }

    private void scheduleRebindHvc() {
        if (!running.get()) return;
        if (!hvcRebindPending.compareAndSet(false, true)) return;
        main.postDelayed(() -> {
            hvcRebindPending.set(false);
            if (running.get() && hvCtrl == null) {
                safeUnbind(hvConn);
                bindHvc();
            }
        }, 5000L);
    }

    // ---- 5 秒就绪巡检（参照实现 J0.java:63-72）----

    /** 距上次巡检满 5000ms 才查（参照实现 `elapsedRealtime - f >= 5000`）。 */
    static boolean readinessCheckDue(long sinceLastCheckMs) {
        return sinceLastCheckMs >= 5000L;
    }

    /** 就绪巡检的判定：bit0 = 原车车辆服务未就绪，bit1 = 视图焦点监听未就绪；0 = 都就绪。 */
    static int serviceReadinessGaps(boolean vehicleReady, boolean focusReady) {
        return (vehicleReady ? 0 : 1) | (focusReady ? 0 : 2);
    }

    /**
     * 参照实现 J0.java:63-72（J0 case 2，每轮按 5 秒节流）：原车服务未就绪（`!c.b() && !c.e()`）写启动恢复日志
     * 「原车服务未就绪，5 秒后重连」；视图焦点监听未连接（`C0014h.e == false`）调 `C0014h.e()` 重连（已有绑定在途时直接返回）。
     * v2 原先只有断开 / 绑定失败后排 5 秒重绑，`bindService` 返回 true 却一直不回调时会永远等下去；这里挂在主线程 1500ms 一轮的
     * focusRefreshRunnable 上补这条兜底：未就绪 → 写日志并走已有的 scheduleRebind*（在途即返回，不叠绑）。
     */
    private void checkServiceReadiness() {
        long now = SystemClock.elapsedRealtime();
        if (!readinessCheckDue(now - lastReadinessCheckMs)) return;
        lastReadinessCheckMs = now;
        boolean vehicleReady = vehicle != null && vehicle.isBinderAlive();
        boolean focusReady = hvCtrl != null;
        int gaps = serviceReadinessGaps(vehicleReady, focusReady);
        if ((gaps & 1) != 0) {
            log("原车服务未就绪，5 秒后重连");
            scheduleRebindVehicle();
        }
        if ((gaps & 2) != 0) {
            // 参照实现此处只调 C0014h.e()（重连时它自己记「正在连接原车视图焦点服务…」），没有恢复日志行
            scheduleRebindHvc();
        }
    }

    private void safeUnbind(ServiceConnection conn) {
        if (conn == null) return;
        try {
            app.unbindService(conn);
        } catch (Throwable ignored) {
        }
    }

    // ---- SSH 转向灯监听（固定 5s 重连，参照实现 M0.java:59 同款）----

    private void sshWatchLoop() {
        final long retryDelayMs = 5000L;
        while (running.get()) {
            Object session = null;
            Object channel = null;
            BufferedReader reader = null;
            try {
                session = SosFlashChannel.connect(line -> Log.i(TAG, "[ssh] " + line),
                        SosFlashChannel.TURN_WATCH_ALIVE_COUNT);
                if (session == null) {
                    if (sshDisconnectedSinceMs < 0L) {
                        sshDisconnectedSinceMs = SystemClock.elapsedRealtime();
                    }
                    log("SSH 登录失败，5 秒后重试");
                    sleepQuiet(retryDelayMs);
                    continue;
                }
                sshSession = session;
                channel = jschInvoke(session, "openChannel", "exec");
                sshChannel = channel;
                jschInvoke(channel, "setCommand", JOURNAL_CMD);
                jschInvoke(channel, "setInputStream", (Object) null);
                InputStream in = (InputStream) jschInvoke(channel, "getInputStream");
                jschInvoke(channel, "connect", 5000);
                reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                sshDisconnectedSinceMs = -1L;
                lowSpeedArmedToastShown = false;
                log("转向灯 journalctl 监听已启动");
                String line;
                while (running.get() && (line = reader.readLine()) != null) {
                    handleJournalLine(line);
                }
            } catch (Throwable t) {
                if (sshDisconnectedSinceMs < 0L) {
                    sshDisconnectedSinceMs = SystemClock.elapsedRealtime();
                }
                if (running.get()) {
                    log("监听连接断开（" + t.getClass().getSimpleName() + "），5 秒后重连");
                }
            } finally {
                if (sshDisconnectedSinceMs < 0L) {
                    sshDisconnectedSinceMs = SystemClock.elapsedRealtime();
                }
                sshChannel = null;
                if (channel != null) {
                    try {
                        jschInvoke(channel, "disconnect");
                    } catch (Throwable ignored) {
                    }
                }
                closeSshQuietly();
                try {
                    if (reader != null) reader.close();
                } catch (Throwable ignored) {
                }
                resetTurnSessionOnDisconnect();
            }
            if (running.get()) {
                sleepQuiet(retryDelayMs);
            }
        }
    }

    private void handleJournalLine(String line) {
        final boolean left;
        if (line.contains("BCM_LEFT_TURN_LAMP")) {
            left = true;
        } else if (line.contains("BCM_Right_TURN_LAMP")) {
            left = false;
        } else {
            return;
        }
        final int state;
        if (line.contains("---:1")) {
            state = 1;
        } else if (line.contains("---:0")) {
            state = 0;
        } else {
            return;
        }
        log((left ? "左" : "右") + "转向灯=" + state);
        long now = SystemClock.elapsedRealtime();
        Runnable toCancel = null;
        Runnable toSchedule = null;
        boolean suppressHazard = false;

        synchronized (turnLock) {
            // 每次灯脉冲刷新会话关闭计时（对齐参照实现 N0.java:82-90）
            main.removeCallbacks(closeRunnable);
            main.postDelayed(closeRunnable, closeDelayMs);

            if (left) {
                leftOn = (state == 1);
                if (state == 1) {
                    lastLeftOnMs = now;
                }
            } else {
                rightOn = (state == 1);
                if (state == 1) {
                    lastRightOnMs = now;
                }
            }

            if (state == 1) {
                turnSessionActive = true;
                long otherOnMs = left ? lastRightOnMs : lastLeftOnMs;
                if ((leftOn && rightOn) || (otherOnMs > 0L && (now - otherOnMs) <= 450L)) {
                    if (!hazardLatched) {
                        suppressHazard = true;
                    }
                    hazardLatched = true;
                    if (pendingTurnRunnable != null) {
                        toCancel = pendingTurnRunnable;
                        pendingTurnRunnable = null;
                    }
                    main.removeCallbacks(speedRecheckRunnable);
                } else if (!hazardLatched && !turnTriggered && pendingTurnRunnable == null) {
                    final String label = left ? "左转向灯" : "右转向灯";
                    pendingTurnRunnable = () -> {
                        boolean checkLater = false;
                        synchronized (turnLock) {
                            pendingTurnRunnable = null;
                            if (!running.get() || !turnSessionActive || hazardLatched || turnTriggered) {
                                return;
                            }
                            // 参照实现 RunnableC0028o.java:93-96：通过前置条件、真正发起唤起时才把激活态 h 置 true。
                            turnAvmActive = true;
                            checkLater = true;
                        }
                        if (checkLater) {
                            triggerTurnAvmAsync(label);
                        }
                    };
                    toSchedule = pendingTurnRunnable;
                }
            }
        }

        if (toCancel != null) {
            main.removeCallbacks(toCancel);
        }
        if (suppressHazard) {
            log("检测到双闪信号（450ms 内双侧同亮），已抑制 360 唤起");
        }
        if (toSchedule != null) {
            main.postDelayed(toSchedule, 460L);
            main.removeCallbacks(speedRecheckRunnable);
            main.postDelayed(speedRecheckRunnable, 660L);
        }
    }

    private void triggerTurnAvmAsync(final String label) {
        java.util.concurrent.ExecutorService exec = triggerExecutor;
        if (exec == null || exec.isShutdown()) {
            return;
        }
        try {
            exec.execute(() -> {
                if (!running.get() || avmOpen) {
                    return;
                }
                if (!safetyGate(label, false)) {
                    // 未达到低速条件时保持 turnTriggered=false，交由 200ms 降速补检继续监视
                    return;
                }
                synchronized (turnLock) {
                    if (!running.get() || !turnSessionActive || hazardLatched || turnTriggered || avmOpen) {
                        return;
                    }
                }
                if (openAvm(label + "唤起", true)) {
                    synchronized (turnLock) {
                        turnTriggered = true;
                    }
                    main.removeCallbacks(speedRecheckRunnable);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private final Runnable closeRunnable = this::onCloseDelay;

    private void resetTurnSessionOnDisconnect() {
        main.removeCallbacks(closeRunnable);
        main.removeCallbacks(speedRecheckRunnable);
        synchronized (turnLock) {
            if (pendingTurnRunnable != null) {
                main.removeCallbacks(pendingTurnRunnable);
                pendingTurnRunnable = null;
            }
            leftOn = false;
            rightOn = false;
            turnSessionActive = false;
            hazardLatched = false;
            turnTriggered = false;
            lastLeftOnMs = 0L;
            lastRightOnMs = 0L;
            avmOpen = false;
            // 参照实现 M0.java:54-56、77 —— SSH 断连且断连前有转向会话时把激活态 h 关掉，
            // 否则重连后 200ms 补唤起还会继续。会话正常结束（onCloseDelay）同样关闭。
            turnAvmActive = false;
        }
    }

    private void onCloseDelay() {
        main.removeCallbacks(speedRecheckRunnable);
        synchronized (turnLock) {
            if (pendingTurnRunnable != null) {
                main.removeCallbacks(pendingTurnRunnable);
                pendingTurnRunnable = null;
            }
            leftOn = false;
            rightOn = false;
            turnSessionActive = false;
            hazardLatched = false;
            turnTriggered = false;
            lastLeftOnMs = 0L;
            lastRightOnMs = 0L;
            avmOpen = false;
            turnAvmActive = false;
        }
        // 不调用 releaseFocus() (what=2 会注销 HVCtrlService 监听)；仅结束本轮转向会话
        log("转向会话结束，已重置状态并保持视图焦点监听");
    }

    // ---- 低速备选：SSH 持续失联 >=120s 且车速 <12km/h 生效（对齐参照实现 TurnAvmService + J0） ----

    private void lowSpeedLoop() {
        while (running.get()) {
            // 参照实现 TurnAvmService.g()：100ms 调度；J0 case 2 的低速备选分支按 100ms 节流读车速
            // （J0.java:90-98 的 zB ? 100 : 200），转向会话分支才是 200ms。
            sleepQuiet(100);
            try {
                if (sshSession != null) {
                    continue;
                }
                long discSince = sshDisconnectedSinceMs;
                if (discSince < 0L || (SystemClock.elapsedRealtime() - discSince) < 120_000L) {
                    continue;
                }
                if (!lowSpeedArmedToastShown) {
                    lowSpeedArmedToastShown = true;
                    main.post(() -> {
                        try {
                            android.widget.Toast.makeText(
                                    app, "低速 360 备选方案已启用", android.widget.Toast.LENGTH_SHORT
                            ).show();
                        } catch (Throwable ignored) {}
                    });
                }
                if ((SystemClock.elapsedRealtime() - lastLowSpeedTriggerMs) < 1_000L) {
                    continue;
                }
                Integer speed = readIntTx(TX_SPEED);
                if (speed != null && speed >= 0 && speed < MAX_LOW_SPEED && safetyGate("低速备选", true)) {
                    lastLowSpeedTriggerMs = SystemClock.elapsedRealtime();
                    openAvm("低速 360 备选（仪表失联>=120s, speed=" + speed + "）", false);
                }
            } catch (Throwable t) {
                Log.i(TAG, "low-speed probe failed: " + t.getClass().getSimpleName());
            }
        }
    }

    // ---- 去授权安全门（逐条对齐 nativeEval(3, speed, avmState, focusReady, viewBlocked)）----
    //
    // libhs5guard.so nativeEval 工具输出（i=3 分支）：
    //   speed < 0                    → 1 车速状态无效
    //   speed >= 17(低速 12)          → 2 车速已达上限
    //   speed 正常 && avmState >= 2   → 4 AVM 状态无效
    //   speed 正常 && avmState == 1   → 6 原车或其他入口已打开影像
    //   focusReady == false           → 5 原车视图焦点尚未就绪
    //   focusReady && viewBlocked     → 6 原车或其他入口已打开影像
    //   其余                          → 0 放行
    /** 参照实现 k0.1（字节码 184-223）：唤起 360 前等车辆服务 binder 存活，最多 20×50ms。 */
    static final long VEHICLE_BINDER_WAIT_MS = 1000L;
    static final long VEHICLE_BINDER_POLL_MS = 50L;

    private boolean safetyGate(String reason, boolean lowSpeedMode) {
        IBinder b = vehicle;
        if (b == null || !b.isBinderAlive()) {
            // 参照实现先等 binder 存活最多 1000ms，超时记「操作 360 失败：车辆状态服务连接超时」；
            // v2 改前 binder 刚重连的那一秒里直接放弃这一次唤起。
            long waitEnd = SystemClock.elapsedRealtime() + VEHICLE_BINDER_WAIT_MS;
            while (running.get() && SystemClock.elapsedRealtime() < waitEnd) {
                sleepQuiet(VEHICLE_BINDER_POLL_MS);
                b = vehicle;
                if (b != null && b.isBinderAlive()) {
                    break;
                }
            }
            if (b == null || !b.isBinderAlive()) {
                log(reason + " 跳过：车辆状态服务连接超时");
                return false;
            }
        }
        Integer speed = readIntTx(TX_SPEED);
        if (speed == null || speed < 0) {
            log(reason + " 跳过：车速状态无效");
            return false;
        }
        int limit = lowSpeedMode ? MAX_LOW_SPEED : MAX_SPEED;
        if (speed >= limit) {
            log(reason + " 跳过：车速已达 " + limit + "km/h");
            return false;
        }
        Integer avmState = readIntTx(TX_AVM_STATE);
        if (avmState == null || avmState < 0 || avmState >= 2) {
            log(reason + " 跳过：AVM 状态无效");
            return false;
        }
        if (avmState == 1) {
            log(reason + " 跳过：原车或其他入口已打开影像");
            return false;
        }
        if (!focusListReceived && hvCtrl != null) {
            requestFocusSnapshot();
            long focusWaitEnd = SystemClock.elapsedRealtime() + 500L;
            while (!focusListReceived && running.get() && SystemClock.elapsedRealtime() < focusWaitEnd) {
                sleepQuiet(25);
            }
        }
        if (!focusListReceived || hvCtrl == null) {
            log(reason + " 跳过：原车视图焦点尚未就绪");
            return false;
        }
        java.util.Set<Integer> set = focusSet;
        boolean otherParkAssistActive = set.contains(16) && !HqViewFocusHold.isHeld();
        if (otherParkAssistActive || set.contains(100002)) {
            log(reason + " 跳过：原车或其他入口已打开影像（VIEW_FOCUS_LIST）");
            return false;
        }
        return true;
    }

    /** 参照实现 TurnAvmService.f(str, false)（TurnAvmService.java:113-116）：转向灯唤起两次之间至少 500ms。 */
    static boolean turnOpenThrottled(long nowMs, long lastAttemptMs) {
        return nowMs - lastAttemptMs < 500L;
    }

    private boolean openAvm(String reason, boolean latchTurnOpen) {
        if (latchTurnOpen) {
            long now = SystemClock.elapsedRealtime();
            if (turnOpenThrottled(now, lastTurnOpenAttemptMs)) {
                return false;
            }
            lastTurnOpenAttemptMs = now;
        }
        // 参照实现 RunnableC0021k0.java:123-153 通过前置检查后只发 c(158)，不再申请焦点
        // （v2 改前每次唤起多一次 acquireFocus；焦点在服务连上与 1.5s 周期刷新里维护）。
        Integer ret = readIntTx(TX_AVM_OPEN);
        boolean confirmed = ret != null;
        if (latchTurnOpen && confirmed) {
            avmOpen = true;
        }
        IncidentArchiveManager.recordEvent(
                IncidentArchiveManager.CAT_NAVIGATION,
                "openAvm reason=" + reason + " latch=" + latchTurnOpen + " ret=" + ret);
        log(reason + " → tx158 打开 360，返回=" + ret);
        return confirmed;
    }

    private synchronized void duckAudio() {
        if (audioDucked) {
            return;
        }
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setOnAudioFocusChangeListener(dummyFocusListener)
                        .build();
                audioFocusReq = req;
                am.requestAudioFocus(req);
            } else {
                am.requestAudioFocus(dummyFocusListener, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
            audioDucked = true;
        } catch (Throwable ignored) {}
    }

    private synchronized void restoreAudio() {
        if (!audioDucked) {
            return;
        }
        audioDucked = false;
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26 && audioFocusReq instanceof AudioFocusRequest) {
                am.abandonAudioFocusRequest((AudioFocusRequest) audioFocusReq);
                audioFocusReq = null;
            } else {
                am.abandonAudioFocus(dummyFocusListener);
            }
        } catch (Throwable ignored) {}
    }

    // ---- HQVehicle transact ----

    private Integer readIntTx(int tx) {
        IBinder b = vehicle;
        if (b == null || !b.isBinderAlive()) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(VEHICLE_TOKEN);
            if (!b.transact(tx, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.readInt();
        } catch (Throwable t) {
            Log.i(TAG, "tx" + tx + " failed: " + t.getClass().getSimpleName());
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    // ---- HVCtrl 视图焦点 ----

    private synchronized void requestFocusSnapshot() {
        Messenger m = hvCtrl;
        if (m == null) {
            return;
        }
        try {
            Bundle b = new Bundle();
            b.putInt("faw.system.view.IPC_SERIAL_NUM", ++serialNum);
            b.putString("faw.system.view.ACTIVITY_ID", app.getPackageName() + ".TurnAvm");
            Message msg = Message.obtain(null, MSG_FOCUS_ACQUIRE);
            msg.setData(b);
            msg.replyTo = replyTo;
            m.send(msg);
            lastFocusMs = SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
        }
    }

    /** 1.5s 节流只管 360 已打开时的周期刷新；强制申请（what=3）不受它限制。 */
    static boolean focusThrottled(boolean force, boolean avmOpen, long sinceLastFocusMs) {
        return !force && avmOpen && sinceLastFocusMs < 1500L;
    }

    private synchronized void acquireFocus() {
        acquireFocus(false);
    }

    private synchronized void acquireFocus(boolean force) {
        Messenger m = hvCtrl;
        if (m == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (focusThrottled(force, avmOpen, now - lastFocusMs)) {
            return; // 参照实现 1.5s 节流
        }
        try {
            Bundle b = new Bundle();
            b.putInt("faw.system.view.IPC_SERIAL_NUM", ++serialNum);
            b.putString("faw.system.view.ACTIVITY_ID", app.getPackageName() + ".TurnAvm");
            Message msg = Message.obtain(null, MSG_FOCUS_ACQUIRE);
            msg.setData(b);
            msg.replyTo = replyTo;
            m.send(msg);
            lastFocusMs = now;
        } catch (Throwable t) {
            Log.i(TAG, "focus acquire failed: " + t.getClass().getSimpleName());
        }
    }

    private synchronized void releaseFocus() {
        Messenger m = hvCtrl;
        if (m == null) {
            return;
        }
        try {
            Bundle b = new Bundle();
            b.putString("faw.system.view.ACTIVITY_ID", app.getPackageName() + ".TurnAvm");
            Message msg = Message.obtain(null, MSG_FOCUS_RELEASE);
            msg.setData(b);
            msg.replyTo = replyTo;
            m.send(msg);
        } catch (Throwable t) {
            Log.i(TAG, "focus release failed: " + t.getClass().getSimpleName());
        }
    }

    // ---- jsch 反射（字节码注入库，编译期不可见）----

    private static Object jschInvoke(Object target, String method, Object... args)
            throws Exception {
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(method) || m.getParameterTypes().length != args.length) {
                continue;
            }
            boolean ok = true;
            Class<?>[] pts = m.getParameterTypes();
            for (int i = 0; i < args.length; i++) {
                if (args[i] != null && !wrap(pts[i]).isInstance(args[i])) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return m.invoke(target, args);
            }
        }
        throw new NoSuchMethodException(target.getClass().getSimpleName() + "." + method);
    }

    private static Class<?> wrap(Class<?> c) {
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        return c;
    }

    private void closeSshQuietly() {
        Object s = sshSession;
        sshSession = null;
        if (s != null) {
            try {
                jschInvoke(s, "disconnect");
            } catch (Throwable ignored) {
            }
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
