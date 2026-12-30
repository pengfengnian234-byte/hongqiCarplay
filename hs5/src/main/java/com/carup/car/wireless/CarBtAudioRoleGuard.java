package com.carup.car.wireless;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.hs5.Hs5DevicePolicy;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 商家「无线切换时断开对端手机的 A2DP/HFP」这一步在本车蓝牙栈上的落地。
 *
 * 商家出处（{@code AudioProfileSuppressor.suppressWirelessHandoff} 已逐行照搬）：
 * {@code ny.run()} case 1（CFR cfr_src\ny.java:388-419）——隧道 iAP2 就绪后对 RFCOMM 对端
 * {@code hz.x(adapter, device, 2, BluetoothA2dp.class)} + {@code hz.x(adapter, device, 1, BluetoothHeadset.class)}，
 * 即把手机的 A2DP / HEADSET 两个 profile 断开，不让手机的蓝牙音频在 CarPlay 会话期间存在。
 *
 * 本车不适用之处（实车日志 2026-12-26 14:14:49.58）：本车蓝牙栈是 A2DP <b>sink</b> + HFP <b>client</b>
 * 角色（profile 11 / 16），没有 profile 2 / 1 的代理，商家那两行每次打印
 * {@code nFore do not support profile:2 / :1} → {@code no connected A2DP/HFP device}，等于空转。
 * 同一会话里原厂蓝牙栈在 14:14:47.73 自行连手机的 A2DP、14:14:49.36 连上，正好落在手机决定
 * 「音频走不走 CarPlay」的那一秒（商家代码实跑 conn3.log：会话开始 514ms 认领音频资源）。
 *
 * 本类按商家原意补到本车角色，动作与商家完全相同（对对端手机请求 profile disconnect）：
 * <ul>
 *   <li>{@link #releaseNow}：商家原时序——无线切换时清一遍对端手机在 sink / client 两个角色上的连接；</li>
 *   <li>{@link #begin}：本车特有——原厂蓝牙栈会在会话建立前就自行连手机 A2DP，等到无线切换那一刻已晚于
 *       手机的音频决策。所以从 RFCOMM 对端已知起看守这两个角色的广播，对端手机一进入
 *       CONNECTING / CONNECTED 就立刻请求断开，直到 {@link #end}。</li>
 * </ul>
 * 只处理 CarPlay 对端手机（RFCOMM 对端 MAC），对端未知时不动任何设备（与商家 ny：U0 == null 即跳过一致）。
 * 全部反射兜底：拿不到代理或调用失败只打日志，不影响连接主流程。
 */
public final class CarBtAudioRoleGuard {

    private static final String TAG = "CARUP-BT-CAR-ROLE";

    /** 本车蓝牙栈实际使用的两条广播（与 Android 标准 a2dp/headset 动作名不同）。 */
    static final String ACTION_A2DP_SINK =
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED";
    static final String ACTION_HEADSET_CLIENT =
            "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";

    static final int PROFILE_A2DP_SINK = 11;
    static final int PROFILE_HEADSET_CLIENT = 16;
    static final int PRIORITY_OFF = 0;
    static final int PRIORITY_ON = 100;
    private static final String CLASS_A2DP_SINK = "android.bluetooth.BluetoothA2dpSink";
    private static final String CLASS_HEADSET_CLIENT = "android.bluetooth.BluetoothHeadsetClient";
    private static final String PREFS_NAME = "xcertplay_airplay";
    static final String KEY_SUPPRESSED_MACS = "bt_priority_suppressed_macs_v1";

    /** 商家 hz.t / hz.x 读、断 profile 各等 3 秒（hz.java:2085、2169），这里同值。 */
    private static final long PROXY_LATCH_MS = 3000L;
    private static final long RESTORE_BLOCKING_TIMEOUT_MS = 2500L;
    private static final long RESTORE_BT_WAIT_MAX_MS = 4000L;
    private static final long RESTORE_BT_WAIT_STEP_MS = 250L;
    /** 抑制代数：每次新 CarPlay 连接开始抑制时递增，避免旧会话的异步恢复线程把新会话的 PRIORITY_OFF 覆盖掉。 */
    private static final java.util.concurrent.atomic.AtomicLong SUPPRESS_GEN =
            new java.util.concurrent.atomic.AtomicLong(0L);

    /** 轮询用单线程定时器（守护线程）。 */
    private static final ScheduledThreadPoolExecutor POLLER = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "xcertplay-bt-car-role-poll");
        t.setDaemon(true);
        return t;
    });

    /** 轮询节流：定时器固定 300ms 一拍；前 20 秒（会话建立窗口）每拍都查，之后每 4 拍（≈1.2 秒）查一次。 */
    private static final long POLL_TICK_MS = 300L;
    private static final long POLL_FAST_WINDOW_MS = 20000L;
    private static final int POLL_SLOW_EVERY = 4;

    private static final Object LOCK = new Object();
    private static BroadcastReceiver receiver;
    private static String peer = "";
    private static ScheduledFuture<?> poller;
    private static volatile long fastWindowStartMs;
    private static int sweeps;
    private static volatile boolean a2dpSinkEverBound;
    private static volatile boolean hfpClientEverBound;
    private static volatile int a2dpSinkTimeouts;
    private static volatile int hfpClientTimeouts;
    private static final int MAX_UNBOUND_TIMEOUTS = 2;

    private CarBtAudioRoleGuard() {
    }

    /**
     * 开始看守（幂等；重复调用只更新对端）。调用方须已通过商家的 bt 开关门控。
     * 立刻异步清一遍对端手机现有的 sink / client 连接。
     */
    public static void begin(final Context ctx, String peerMac) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String normalized = normalize(peerMac);
        SUPPRESS_GEN.incrementAndGet();
        synchronized (LOCK) {
            peer = normalized;
            fastWindowStartMs = SystemClock.elapsedRealtime();
            if (receiver == null) {
                BroadcastReceiver rx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        onProfileState(app, intent);
                    }
                };
                IntentFilter filter = new IntentFilter();
                filter.addAction(ACTION_A2DP_SINK);
                filter.addAction(ACTION_HEADSET_CLIENT);
                try {
                    if (Build.VERSION.SDK_INT >= 33) {
                        app.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
                    } else {
                        app.registerReceiver(rx, filter);
                    }
                    receiver = rx;
                    Log.i(TAG, "car-role BT audio guard armed peer=" + peer);
                } catch (Throwable failure) {
                    Log.w(TAG, "car-role BT audio guard register failed: "
                            + failure.getClass().getSimpleName());
                }
            } else {
                Log.i(TAG, "car-role BT audio guard updated peer=" + peer);
            }
            // 广播只是快路径：车机不把这两条广播发给本应用时，靠轮询兜底（同一动作，晚 ≤300ms）。
            if (poller == null) {
                final int[] round = new int[1];
                try {
                    poller = POLLER.scheduleWithFixedDelay(() -> {
                        String want;
                        int n;
                        long windowStart;
                        synchronized (LOCK) {
                            want = peer;
                            round[0]++;
                            n = round[0];
                            sweeps = n;
                            windowStart = fastWindowStartMs;
                        }
                        if (want.isEmpty()) {
                            return;
                        }
                        boolean fast = SystemClock.elapsedRealtime() - windowStart < POLL_FAST_WINDOW_MS;
                        if (fast || n % POLL_SLOW_EVERY == 0) {
                            sweep(app, want, "poll");
                        }
                    }, POLL_TICK_MS, POLL_TICK_MS, TimeUnit.MILLISECONDS);
                } catch (Throwable failure) {
                    poller = null;
                    Log.w(TAG, "car-role BT audio guard poller failed: "
                            + failure.getClass().getSimpleName());
                }
            }
        }
        releaseNow(app, normalized, "rfcomm-connected");
    }

    /** 结束看守（无线链路关闭 / 会话结束时调用；幂等）。 */
    public static void end(Context ctx) {
        BroadcastReceiver rx;
        ScheduledFuture<?> p;
        synchronized (LOCK) {
            rx = receiver;
            receiver = null;
            peer = "";
            p = poller;
            poller = null;
        }
        if (p != null) {
            p.cancel(false);
        }
        if (rx == null || ctx == null) {
            return;
        }
        try {
            ctx.getApplicationContext().unregisterReceiver(rx);
            Log.i(TAG, "car-role BT audio guard released after " + sweeps + " sweeps");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 连接前即把对端 iPhone 在本车蓝牙栈的 HFP-client(16) / A2DP-sink(11) 优先级设为 PRIORITY_OFF(0)，
     * 并断开已有连接。已通过红旗 HS5 原厂 Bluetooth.apk smali 核验：
     * HeadsetClientService / A2dpSinkService 的 setPriority 仅需 BLUETOOTH_ADMIN，
     * 且 connect() 与 StateMachine.okToConnect() 均校验 getPriority()==0 直接拒连。
     * 这样即使用户“打着电话上车连接 CarPlay”，HFP 也不会在握手瞬间连上并弹出 com.faw.btphone。
     */
    public static void suppressPeerPriority(Context ctx, final String peerMac, final String reason) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String want = normalize(peerMac);
        if (want.isEmpty() || !Hs5DevicePolicy.isBtAutoToggleEnabled(app)) {
            return;
        }
        SUPPRESS_GEN.incrementAndGet();
        recordSuppressedMac(app, want);
        Thread t = new Thread(() -> sweep(app, want, reason, true), "xcertplay-bt-priority-suppress");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 在断开 CarPlay、车辆熄火、退出应用或进程冷启自愈时，将此前置为 PRIORITY_OFF(0) 的手机
     * 恢复为 PRIORITY_ON(100)，还原原车蓝牙电话与音乐功能。
     * 若此时蓝牙刚由关转开尚未达到 STATE_ON，最多等待 4s；期间若新 CarPlay 会话发起抑制，
     * 按 {@link #SUPPRESS_GEN} 代次立刻中止，绝不覆盖新会话的 PRIORITY_OFF。
     */
    public static void restorePriorities(Context ctx, final String reason, boolean blocking) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final Set<String> macs = peekSuppressedMacs(app);
        if (macs.isEmpty()) {
            return;
        }
        final long capturedGen = SUPPRESS_GEN.get();
        Runnable task = () -> {
            if (isRestoreStale(capturedGen, SUPPRESS_GEN.get())) {
                return;
            }
            if (restorePriorityList(app, macs, reason, capturedGen)
                    && !isRestoreStale(capturedGen, SUPPRESS_GEN.get())) {
                clearSuppressedMacs(app);
            }
        };
        if (!blocking) {
            Thread t = new Thread(task, "xcertplay-bt-priority-restore");
            t.setDaemon(true);
            t.start();
            return;
        }
        Thread t = new Thread(task, "xcertplay-bt-priority-restore");
        t.setDaemon(true);
        t.start();
        try {
            t.join(RESTORE_BLOCKING_TIMEOUT_MS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 商家 ny case 1 那一步的本车版本：对对端手机在 A2DP sink / HFP client 两个角色上
     * （含正在连接）请求 disconnect。异步执行，不阻塞调用线程。
     *
     * @param peerMac RFCOMM 对端手机蓝牙地址；为空则不动任何设备
     */
    public static void releaseNow(Context ctx, final String peerMac, final String reason) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String want = normalize(peerMac);
        if (want.isEmpty()) {
            Log.i(TAG, "car-role release skipped (" + reason + "): peer mac unavailable");
            return;
        }
        final boolean suppressPriority = Hs5DevicePolicy.isBtAutoToggleEnabled(app);
        if (suppressPriority) {
            SUPPRESS_GEN.incrementAndGet();
            recordSuppressedMac(app, want);
        }
        // 异步执行：一次扫描最多两个代理各等 3 秒，不能卡住无线建链线程（begin 在它上面被调用）。
        Thread t = new Thread(() -> sweep(app, want, reason, suppressPriority), "xcertplay-bt-car-role-sweep");
        t.setDaemon(true);
        t.start();
    }

    private static void sweep(Context app, String want, String reason) {
        sweep(app, want, reason, Hs5DevicePolicy.isBtAutoToggleEnabled(app));
    }

    private static void sweep(Context app, String want, String reason, boolean suppressPriority) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            return;
        }
        boolean enabled;
        try {
            enabled = adapter.isEnabled();
        } catch (Throwable failure) {
            enabled = true;
        }
        if (!enabled) {
            return; // 蓝牙已关：没有蓝牙音频可清，轮询时不刷日志
        }
        for (int profile : new int[]{PROFILE_A2DP_SINK, PROFILE_HEADSET_CLIENT}) {
            sweepRole(adapter, app, profile, want, reason, suppressPriority);
        }
    }

    private static boolean isProfileMarkedUnsupported(int profile) {
        if (profile == PROFILE_A2DP_SINK) {
            return !a2dpSinkEverBound && a2dpSinkTimeouts >= MAX_UNBOUND_TIMEOUTS;
        }
        if (profile == PROFILE_HEADSET_CLIENT) {
            return !hfpClientEverBound && hfpClientTimeouts >= MAX_UNBOUND_TIMEOUTS;
        }
        return false;
    }

    private static void noteProfileBound(int profile) {
        if (profile == PROFILE_A2DP_SINK) {
            a2dpSinkEverBound = true;
            a2dpSinkTimeouts = 0;
        } else if (profile == PROFILE_HEADSET_CLIENT) {
            hfpClientEverBound = true;
            hfpClientTimeouts = 0;
        }
    }

    private static void noteProfileTimeout(int profile) {
        if (profile == PROFILE_A2DP_SINK && !a2dpSinkEverBound) {
            a2dpSinkTimeouts++;
        } else if (profile == PROFILE_HEADSET_CLIENT && !hfpClientEverBound) {
            hfpClientTimeouts++;
        }
    }

    /** 读出对端手机在该角色上「正在连接 / 已连接」的设备并逐个请求断开；同时按需置 PRIORITY_OFF 防回连。 */
    private static void sweepRole(BluetoothAdapter adapter, Context app, int profile,
                                  String want, String reason, boolean suppressPriority) {
        Class<?> proxyClass = proxyClass(profile);
        if (proxyClass == null || isProfileMarkedUnsupported(profile)) {
            return; // 本机蓝牙栈没有这个角色（例如手机/平板）
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final Object[] box = new Object[1];
        boolean ok;
        try {
            ok = adapter.getProfileProxy(app, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int p, BluetoothProfile service) {
                    box[0] = service;
                    latch.countDown();
                }

                @Override
                public void onServiceDisconnected(int p) {
                    latch.countDown();
                }
            }, profile);
        } catch (Throwable failure) {
            Log.w(TAG, label(profile) + " proxy unavailable (" + reason + "): "
                    + failure.getClass().getSimpleName());
            return;
        }
        if (!ok) {
            if (!"poll".equals(reason)) {
                Log.i(TAG, label(profile) + " proxy not supported (" + reason + ")");
            }
            return;
        }
        BluetoothProfile service = null;
        try {
            if (!latch.await(PROXY_LATCH_MS, TimeUnit.MILLISECONDS) || box[0] == null) {
                noteProfileTimeout(profile);
                if (!"poll".equals(reason)) {
                    Log.i(TAG, label(profile) + " proxy timed out (" + reason + ")");
                }
                return;
            }
            noteProfileBound(profile);
            service = (BluetoothProfile) box[0];
            if (!proxyClass.isInstance(service)) {
                return;
            }
            Set<BluetoothDevice> targets = new LinkedHashSet<>();
            try {
                Method matching = proxyClass.getMethod("getDevicesMatchingConnectionStates", int[].class);
                collect(matching.invoke(service, (Object) new int[]{
                        BluetoothProfile.STATE_CONNECTING, BluetoothProfile.STATE_CONNECTED}), targets);
            } catch (Throwable noMatchingApi) {
                try {
                    collect(proxyClass.getMethod("getConnectedDevices").invoke(service), targets);
                } catch (Throwable noConnectedApi) {
                    Log.w(TAG, label(profile) + " cannot read devices (" + reason + "): "
                            + noConnectedApi.getClass().getSimpleName());
                }
            }
            if (suppressPriority) {
                BluetoothDevice remote = remoteDeviceOrNull(adapter, want);
                if (remote != null) {
                    applyPriorityIfNeeded(proxyClass, service, remote, PRIORITY_OFF, profile, reason);
                }
            }
            boolean engaged = false;
            for (BluetoothDevice device : targets) {
                if (!want.equalsIgnoreCase(safeAddress(device))) {
                    continue;
                }
                engaged = true;
                if (suppressPriority) {
                    applyPriorityIfNeeded(proxyClass, service, device, PRIORITY_OFF, profile, reason);
                }
                disconnectWith(proxyClass, service, device, profile, reason);
            }
            if (!engaged && !"poll".equals(reason)) {
                Log.i(TAG, label(profile) + ": peer not connected/connecting (" + reason + ")");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable failure) {
            Log.w(TAG, label(profile) + " release failed (" + reason + "): "
                    + failure.getClass().getSimpleName());
        } finally {
            if (service != null) {
                try {
                    adapter.closeProfileProxy(profile, service);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void onProfileState(Context app, Intent intent) {
        try {
            if (intent == null) {
                return;
            }
            final int profile = profileForAction(intent.getAction());
            if (profile <= 0) {
                return;
            }
            int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
            if (state != BluetoothProfile.STATE_CONNECTING
                    && state != BluetoothProfile.STATE_CONNECTED) {
                return;
            }
            final BluetoothDevice device =
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null) {
                return;
            }
            String want;
            synchronized (LOCK) {
                want = peer;
            }
            final String address = safeAddress(device);
            // 只管 CarPlay 对端手机；对端未知时不动任何设备。
            if (want.isEmpty() || !want.equalsIgnoreCase(address)) {
                return;
            }
            Log.i(TAG, label(profile) + " " + stateName(state) + " " + address
                    + " during CarPlay -> disconnect");
            Thread t = new Thread(() -> disconnectOnProxy(app, profile, device, "engaged"),
                    "xcertplay-bt-car-role");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    private static void disconnectOnProxy(Context app, final int profile,
                                          final BluetoothDevice device, final String reason) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        final Class<?> proxyClass = proxyClass(profile);
        if (adapter == null || proxyClass == null) {
            return;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            boolean ok = adapter.getProfileProxy(app, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int p, BluetoothProfile service) {
                    try {
                        if (proxyClass.isInstance(service)) {
                            if (Hs5DevicePolicy.isBtAutoToggleEnabled(app)) {
                                recordSuppressedMac(app, safeAddress(device));
                                applyPriorityIfNeeded(proxyClass, service, device, PRIORITY_OFF, profile, reason);
                            }
                            disconnectWith(proxyClass, service, device, profile, reason);
                        }
                    } finally {
                        try {
                            BluetoothAdapter.getDefaultAdapter().closeProfileProxy(p, service);
                        } catch (Throwable ignored) {
                        }
                        latch.countDown();
                    }
                }

                @Override
                public void onServiceDisconnected(int p) {
                    latch.countDown();
                }
            }, profile);
            if (!ok) {
                Log.i(TAG, label(profile) + " proxy not supported (" + reason + ")");
                return;
            }
            if (!latch.await(PROXY_LATCH_MS, TimeUnit.MILLISECONDS)) {
                Log.i(TAG, label(profile) + " disconnect timed out (" + reason + ")");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable failure) {
            Log.w(TAG, label(profile) + " disconnect failed (" + reason + "): "
                    + failure.getClass().getSimpleName());
        }
    }

    private static void disconnectWith(Class<?> proxyClass, Object service, BluetoothDevice device,
                                       int profile, String reason) {
        String address = safeAddress(device);
        if (profile == PROFILE_HEADSET_CLIENT) {
            try {
                Method disconnectAudio = proxyClass.getMethod("disconnectAudio", BluetoothDevice.class);
                disconnectAudio.setAccessible(true);
                disconnectAudio.invoke(service, device);
            } catch (Throwable ignored) {
            }
        }
        try {
            Method disconnect = proxyClass.getMethod("disconnect", BluetoothDevice.class);
            disconnect.setAccessible(true);
            Object accepted = disconnect.invoke(service, device);
            Log.i(TAG, label(profile) + " disconnect requested for " + address
                    + " (" + reason + ") accepted=" + accepted);
        } catch (Throwable failure) {
            Throwable root = failure.getCause() == null ? failure : failure.getCause();
            Log.w(TAG, label(profile) + " disconnect failed for " + address
                    + " (" + reason + "): " + root);
        }
    }

    private static void applyPriorityIfNeeded(Class<?> proxyClass, Object service, BluetoothDevice device,
                                              int targetPriority, int profile, String reason) {
        if (device == null) {
            return;
        }
        String address = safeAddress(device);
        try {
            Method getPriority = proxyClass.getMethod("getPriority", BluetoothDevice.class);
            getPriority.setAccessible(true);
            Object cur = getPriority.invoke(service, device);
            if (cur instanceof Integer && ((Integer) cur) == targetPriority) {
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Method setPriority = proxyClass.getMethod("setPriority", BluetoothDevice.class, int.class);
            setPriority.setAccessible(true);
            Object accepted = setPriority.invoke(service, device, targetPriority);
            Log.i(TAG, label(profile) + " setPriority(" + targetPriority + ") for " + address
                    + " (" + reason + ") accepted=" + accepted);
        } catch (Throwable failure) {
            Throwable root = failure.getCause() == null ? failure : failure.getCause();
            if (!"poll".equals(reason)) {
                Log.w(TAG, label(profile) + " setPriority(" + targetPriority + ") failed for " + address
                        + " (" + reason + "): " + root);
            }
        }
    }

    private static boolean restorePriorityList(Context app, Set<String> macs, String reason, long capturedGen) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            return false;
        }
        long deadline = SystemClock.elapsedRealtime() + RESTORE_BT_WAIT_MAX_MS;
        while (true) {
            if (isRestoreStale(capturedGen, SUPPRESS_GEN.get())) {
                return false;
            }
            boolean enabled = false;
            try {
                enabled = adapter.isEnabled();
            } catch (Throwable ignored) {
            }
            if (enabled) {
                break;
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                Log.i(TAG, "restorePriorities deferred (" + reason + "): Bluetooth still off");
                return false;
            }
            try {
                Thread.sleep(RESTORE_BT_WAIT_STEP_MS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        int supportedProfiles = 0;
        int restoredProfiles = 0;
        for (int profile : new int[]{PROFILE_A2DP_SINK, PROFILE_HEADSET_CLIENT}) {
            if (isRestoreStale(capturedGen, SUPPRESS_GEN.get())) {
                return false;
            }
            Class<?> proxyClass = proxyClass(profile);
            if (proxyClass == null || isProfileMarkedUnsupported(profile)) {
                continue;
            }
            supportedProfiles++;
            final CountDownLatch latch = new CountDownLatch(1);
            final Object[] box = new Object[1];
            try {
                boolean ok = adapter.getProfileProxy(app, new BluetoothProfile.ServiceListener() {
                    @Override
                    public void onServiceConnected(int p, BluetoothProfile service) {
                        box[0] = service;
                        latch.countDown();
                    }

                    @Override
                    public void onServiceDisconnected(int p) {
                        latch.countDown();
                    }
                }, profile);
                if (!ok) {
                    continue;
                }
                if (!latch.await(RESTORE_BLOCKING_TIMEOUT_MS, TimeUnit.MILLISECONDS) || box[0] == null) {
                    continue;
                }
                BluetoothProfile service = (BluetoothProfile) box[0];
                try {
                    if (proxyClass.isInstance(service) && !isRestoreStale(capturedGen, SUPPRESS_GEN.get())) {
                        for (String mac : macs) {
                            if (isRestoreStale(capturedGen, SUPPRESS_GEN.get())) {
                                return false;
                            }
                            BluetoothDevice remote = remoteDeviceOrNull(adapter, mac);
                            if (remote != null) {
                                applyPriorityIfNeeded(proxyClass, service, remote, PRIORITY_ON, profile, reason);
                            }
                        }
                        restoredProfiles++;
                    }
                } finally {
                    try {
                        adapter.closeProfileProxy(profile, service);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return allProfilesRestored(supportedProfiles, restoredProfiles);
            } catch (Throwable failure) {
                Log.w(TAG, label(profile) + " restorePriorities failed (" + reason + "): "
                        + failure.getClass().getSimpleName());
            }
        }
        return allProfilesRestored(supportedProfiles, restoredProfiles);
    }

    /** 只有全部受支持的 Car 角色 Profile（A2DP_SINK + HEADSET_CLIENT）均恢复完成才允许清空待恢复清单。 */
    static boolean allProfilesRestored(int supportedProfiles, int restoredProfiles) {
        return supportedProfiles > 0 && restoredProfiles >= supportedProfiles;
    }

    public static boolean isRestoreStale(long capturedGen, long currentGen) {
        return capturedGen != currentGen;
    }

    static boolean shouldSuppressPriority(boolean btAutoToggleEnabled, String mac) {
        return btAutoToggleEnabled && !normalize(mac).isEmpty();
    }

    private static void recordSuppressedMac(Context app, String mac) {
        String normalized = normalize(mac).toUpperCase(Locale.ROOT);
        if (normalized.isEmpty() || app == null) {
            return;
        }
        try {
            SharedPreferences sp = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            Set<String> cur = sp.getStringSet(KEY_SUPPRESSED_MACS, null);
            if (cur != null && cur.contains(normalized)) {
                return;
            }
            Set<String> next = new HashSet<>();
            if (cur != null) {
                next.addAll(cur);
            }
            next.add(normalized);
            sp.edit().putStringSet(KEY_SUPPRESSED_MACS, next).apply();
        } catch (Throwable ignored) {
        }
    }

    private static Set<String> peekSuppressedMacs(Context app) {
        if (app == null) {
            return Collections.emptySet();
        }
        try {
            SharedPreferences sp = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            Set<String> cur = sp.getStringSet(KEY_SUPPRESSED_MACS, null);
            if (cur == null || cur.isEmpty()) {
                return Collections.emptySet();
            }
            return new LinkedHashSet<>(cur);
        } catch (Throwable ignored) {
            return Collections.emptySet();
        }
    }

    private static void clearSuppressedMacs(Context app) {
        if (app == null) {
            return;
        }
        try {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_SUPPRESSED_MACS)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static BluetoothDevice remoteDeviceOrNull(BluetoothAdapter adapter, String mac) {
        String normalized = normalize(mac).toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        try {
            return adapter.getRemoteDevice(normalized);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void collect(Object found, Set<BluetoothDevice> out) {
        if (found instanceof List) {
            for (Object d : (List<?>) found) {
                if (d instanceof BluetoothDevice) {
                    out.add((BluetoothDevice) d);
                }
            }
        }
    }

    static int profileForAction(String action) {
        if (ACTION_A2DP_SINK.equals(action)) {
            return PROFILE_A2DP_SINK;
        }
        if (ACTION_HEADSET_CLIENT.equals(action)) {
            return PROFILE_HEADSET_CLIENT;
        }
        return -1;
    }

    private static Class<?> proxyClass(int profile) {
        try {
            return Class.forName(profile == PROFILE_A2DP_SINK ? CLASS_A2DP_SINK : CLASS_HEADSET_CLIENT);
        } catch (Throwable notPresent) {
            return null;
        }
    }

    static String stateName(int state) {
        if (state == BluetoothProfile.STATE_CONNECTING) return "CONNECTING";
        if (state == BluetoothProfile.STATE_CONNECTED) return "CONNECTED";
        return "state=" + state;
    }

    private static String label(int profile) {
        return profile == PROFILE_A2DP_SINK ? "A2DP-sink" : "HFP-client";
    }

    private static String normalize(String mac) {
        return mac == null ? "" : mac.trim();
    }

    private static String safeAddress(BluetoothDevice device) {
        try {
            String address = device.getAddress();
            return address == null ? "" : address;
        } catch (Throwable failure) {
            return "";
        }
    }
}
