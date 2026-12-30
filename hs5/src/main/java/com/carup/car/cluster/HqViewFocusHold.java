package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * CarPlay 会话期间占住原车「PARK_ASSIST ("17" / viewType=16)」视图焦点，让方向盘语音键只唤醒 Siri、
 * 不唤醒原车语音助手，同时不触发原车 Neu_ViewController 的硬件按键屏蔽。
 *
 * 依据（本车 3090/3110 固件反编译，不是推测）：
 * <ul>
 *   <li>原厂 HQSystemService 的 HardKeyManager.handleHardKeyOrder：231 键按下时
 *       {@code context.sendBroadcast(VOICE_KEY_DOWN_ACTION)} —— 普通广播，接收方无法截断。</li>
 *   <li>原车语音助手 com.qinggan.ivoka 与 QGSpeechService 的 WakeUpDisCheck.viewDisWakeup()：
 *       {@code CarAppFocusManager.getAllActiveViews()} 里只要含
 *       {"9","11","15","16","17","18","19"} 之一即禁止唤醒（"power IGNOFF and view off, ingore"）。</li>
 *   <li><b>避坑（2026-12-29 实车复现 + Neu_ViewController cdex 反编译证实）</b>：
 *       此前使用 "11"（VIEW_FOCUS_TYPE_ACTIVE → ViewControlManager viewType=14 → AppActivation），
 *       而 {@code AppActivation.OnKeyEvent} 在 {@code HardKeyManagerServer.DispatchKey} 分发给
 *       HVCtrlService 客户端之前会硬拦截 {@code 5 / 110 / 231 / 87 / 88}，直接导致方向盘切歌键
 *       (87/88) 与电话键(5)被车机系统吃掉、完全收不到事件；同理 "9"(AppSOTA=19)、"15"(AppECall=17)
 *       也全部拦截 87/88。</li>
 *   <li>只有 {@code "17"}（{@code VIEW_FOCUS_TYPE_ACTIVITY_PARK_ASSIST} → {@code viewType=16 / 0x10}，
 *       {@code ViewFactory.GetView(16)} 走默认 priority=100、位于独立栈）：
 *       既在两处 {@code WakeUpDisCheck.mDisWakeupViews} 中有效屏蔽原车语音助手，又不在
 *       {@code Neu_ViewController.ActiveApps} 拦截列表中，对 87/88/5/231 等全部硬件按键零屏蔽。</li>
 *   <li>IVehicleRemoteClienter（本车 HQVehicleService，与 UltraVehicleClient 同一 binder）：
 *       事务 15 = requestViewFocus(String)，16 = abandonViewFocus(String)，17 = getAllActiveViews()。</li>
 * </ul>
 *
 * 全部反射/裸 binder 事务兜底，失败只打日志，不影响 CarPlay 主流程。
 */
public final class HqViewFocusHold {

    private static final String TAG = "CARUP-VIEW-FOCUS";

    static final String SERVICE_PACKAGE = "com.faw.hqzl3.hqvehicleservice";
    static final String SERVICE_CLASS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    static final String DESCRIPTOR = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    static final int TX_REQUEST_VIEW_FOCUS = 15;
    static final int TX_ABANDON_VIEW_FOCUS = 16;
    static final int TX_GET_ALL_ACTIVE_VIEWS = 17;
    /** HQCarConstants.VIEW_FOCUS_TYPE_ACTIVITY_PARK_ASSIST（viewType=16，不拦截 87/88/5/231，同时屏蔽 ivoka 唤醒）。 */
    static final String VIEW_FOCUS_TYPE_HOLD = "17";
    /** 旧版 v2.727-v2.729 使用的 VIEW_FOCUS_TYPE_ACTIVE（viewType=14，AppActivation 会拦截 87/88/5）；升级时主动释放防残留。 */
    static final String LEGACY_VIEW_FOCUS_TYPE_ACTIVE = "11";

    private static final long BIND_LATCH_MS = 3000L;
    /** 幂等门控：避免 110 流停 / releaseSessionState / onDestroy 连续触发重复 Binder 线程。 */
    private static final java.util.concurrent.atomic.AtomicBoolean HELD =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private HqViewFocusHold() {
    }

    /** 开关（hs5_ultra_v2/oem_voice_key_guard，默认开）：关掉即回到商家原样——原车助手和 Siri 一起唤醒。 */
    static boolean isEnabled(Context ctx) {
        if (ctx == null) {
            return true;
        }
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences("hs5_ultra_v2", Context.MODE_PRIVATE)
                    .getBoolean("oem_voice_key_guard", true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** CarPlay 主屏流就绪：请求 PARK_ASSIST("17") 视图焦点（幂等、异步，失败只打日志）。 */
    public static void acquire(final Context ctx) {
        if (ctx != null && !isEnabled(ctx)) {
            Log.i(TAG, "oem_voice_key_guard is off; OEM assistant will also wake on the voice key");
            return;
        }
        if (!HELD.compareAndSet(false, true)) {
            return;
        }
        apply(ctx, true);
    }

    /** CarPlay 主屏流中断 / 会话结束 / 退出：归还视图焦点（幂等、异步，失败只打日志）。 */
    public static void release(final Context ctx) {
        if (!HELD.compareAndSet(true, false)) {
            return;
        }
        apply(ctx, false);
    }

    /** 进程冷启动清理：无条件释放上一进程崩溃/强杀可能残留的 "17" 与旧版 "11" 视图焦点。 */
    public static void releaseOnStartup(final Context ctx) {
        HELD.set(false);
        apply(ctx, false);
    }

    /**
     * 前台恢复自愈：若途中挂倒挡 / 原车泊车辅助退出主动释放了 "17"，或 HQVehicleService 重启，
     * 先回读 getAllActiveViews()；仅当 "17" 已不在列表时才补申请，避免无谓焦点抖动。
     */
    public static void ensureHeld(final Context ctx) {
        if (ctx != null && !isEnabled(ctx)) {
            return;
        }
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        if (app == null) {
            return;
        }
        Thread t = new Thread(() -> ensureHeldSync(app), "xcertplay-view-focus-ensure");
        t.setDaemon(true);
        t.start();
    }

    /** 当前 CarPlay 主屏会话是否正由本模块持有 PARK_ASSIST("17"/viewType=16) 视图焦点。 */
    public static boolean isHeld() {
        return HELD.get();
    }

    static boolean isHeldForTest() {
        return HELD.get();
    }

    static void resetForTest() {
        HELD.set(false);
    }

    static boolean activeViewsContainHold(List<String> views) {
        if (views == null) {
            return false;
        }
        for (String v : views) {
            if (v == null) {
                continue;
            }
            if (VIEW_FOCUS_TYPE_HOLD.equals(v) || v.contains("ACTIVITY_PARK_ASSIST")) {
                return true;
            }
        }
        return false;
    }

    static void apply(final Context ctx, final boolean request) {
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        if (app == null) {
            return;
        }
        Thread t = new Thread(() -> transact(app, request), "xcertplay-view-focus");
        t.setDaemon(true);
        t.start();
    }

    /** 绑定 → 事务 → 回读当前焦点列表 → 解绑。@return 事务是否被服务端接受。 */
    static boolean transact(Context app, boolean request) {
        final CountDownLatch latch = new CountDownLatch(1);
        final IBinder[] box = new IBinder[1];
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                box[0] = service;
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                latch.countDown();
            }
        };
        boolean bound = false;
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(SERVICE_PACKAGE, SERVICE_CLASS));
            bound = app.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            if (!bound) {
                Log.i(TAG, "HQVehicleService bind returned false; OEM voice-key guard inactive");
                return false;
            }
            if (!latch.await(BIND_LATCH_MS, TimeUnit.MILLISECONDS) || box[0] == null) {
                Log.i(TAG, "HQVehicleService bind timed out; OEM voice-key guard inactive");
                return false;
            }
            IBinder binder = box[0];
            // 无论申请还是释放，顺带清理旧版 v2.727-v2.729 可能残留的 "11"(ACTIVE/AppActivation)，
            // 避免覆盖升级后不重启车机时 87/88 切歌键仍被 AppActivation 拦截。
            transactViewFocus(binder, false, LEGACY_VIEW_FOCUS_TYPE_ACTIVE);
            int result = transactViewFocus(binder, request, VIEW_FOCUS_TYPE_HOLD);
            if (result == Integer.MIN_VALUE) {
                Log.w(TAG, "transact not delivered (request=" + request + ")");
                return false;
            }
            Log.i(TAG, (request ? "requestViewFocus" : "abandonViewFocus")
                    + "(" + VIEW_FOCUS_TYPE_HOLD + ") result=" + result
                    + " activeViews=" + readActiveViews(binder));
            return true;
        } catch (Throwable failure) {
            Log.w(TAG, "view focus transact failed (request=" + request + "): "
                    + failure.getClass().getSimpleName());
            return false;
        } finally {
            if (bound) {
                try {
                    app.unbindService(connection);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int transactViewFocus(IBinder binder, boolean request, String viewFocusType) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(viewFocusType);
            boolean delivered = binder.transact(
                    request ? TX_REQUEST_VIEW_FOCUS : TX_ABANDON_VIEW_FOCUS, data, reply, 0);
            if (!delivered) {
                return Integer.MIN_VALUE;
            }
            reply.readException();
            return reply.readInt();
        } catch (Throwable ignored) {
            return Integer.MIN_VALUE;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean ensureHeldSync(Context app) {
        final CountDownLatch latch = new CountDownLatch(1);
        final IBinder[] box = new IBinder[1];
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                box[0] = service;
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                latch.countDown();
            }
        };
        boolean bound = false;
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(SERVICE_PACKAGE, SERVICE_CLASS));
            bound = app.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            if (!bound || !latch.await(BIND_LATCH_MS, TimeUnit.MILLISECONDS) || box[0] == null) {
                return false;
            }
            IBinder binder = box[0];
            List<String> current = readActiveViewsRaw(binder);
            if (activeViewsContainHold(current)) {
                HELD.set(true);
                return true;
            }
            transactViewFocus(binder, false, LEGACY_VIEW_FOCUS_TYPE_ACTIVE);
            int result = transactViewFocus(binder, true, VIEW_FOCUS_TYPE_HOLD);
            if (result == Integer.MIN_VALUE) {
                return false;
            }
            HELD.set(true);
            Log.i(TAG, "ensureHeld re-acquired(" + VIEW_FOCUS_TYPE_HOLD + ") result=" + result
                    + " activeViews=" + readActiveViews(binder));
            return true;
        } catch (Throwable failure) {
            Log.w(TAG, "ensureHeld failed: " + failure.getClass().getSimpleName());
            return false;
        } finally {
            if (bound) {
                try {
                    app.unbindService(connection);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static List<String> readActiveViewsRaw(IBinder binder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!binder.transact(TX_GET_ALL_ACTIVE_VIEWS, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return reply.createStringArrayList();
        } catch (Throwable failure) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    static String readActiveViews(IBinder binder) {
        List<String> views = readActiveViewsRaw(binder);
        if (views == null) {
            return "?";
        }
        List<String> compact = new ArrayList<>();
        for (String view : views) {
            if (view != null) {
                // 只保留类型尾名（VIEW_FOCUS_TYPE_xxx -> xxx），日志短一些
                int slash = view.lastIndexOf('_');
                compact.add(slash >= 0 && slash + 1 < view.length() ? view.substring(slash + 1) : view);
            }
        }
        return compact.toString();
    }
}
