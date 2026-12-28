package com.carup.car.cluster;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.carup.car.ultra.MerchantUi;
import com.carup.car.ultra.UltraClusterWindow;
import com.carup.car.ultra.UltraMerchantPresentation;

/**
 * 红旗 HS5 方向盘实体键循环切换 4 种仪表布局控制器：
 * - 绑定一汽原车按键服务 faw.system.viewservice/.HVCtrlService（what=16 注册 / what=17 注销 / what=18 接收 HARD_KEY_EVENT）；
 * - 支持在「仪表与智驾工具」中学习任意方向盘实体键（兼容原车 HVCtrlService 与标准 Android KeyEvent）；
 * - 按下已绑定按键后（350ms 防抖），循环切换 4 种仪表布局并实时热刷新仪表：
 *   livi.clusterFull（地图+双表盘）→ livi.clusterOnly（纯全屏地图）→ livi.navFull（双表盘+导航卡）→ livi.navMini（精简导航卡）。
 */
public final class FawClusterKeyController {

    private static final String TAG = "CARUP-WHEEL-LAYOUT";
    private static final String PREFS = "hqplay_ultra";
    private static final String KEY_ENABLED = "wheel_layout_enabled";
    private static final String KEY_CODE = "wheel_layout_keycode";
    private static final String SVC_PKG = "faw.system.viewservice";
    private static final String SVC_CLS = "faw.system.viewservice.HVCtrlService";
    private static final String ACTION_VOICE_KEY_DOWN = "VOICE_KEY_DOWN_ACTION";
    private static final String ACTION_NWD_KEY_VALUE = "com.nwd.action.ACTION_KEY_VALUE";

    private static final String[] LAYOUT_CYCLE = {
            "livi.clusterFull",
            "livi.clusterOnly",
            "livi.navFull",
            "livi.navMini"
    };

    private static final String[] LAYOUT_LABELS = {
            "地图 + 双表盘",
            "纯全屏地图",
            "双表盘 + 导航卡",
            "双表盘 + 精简卡"
    };

    public interface LearnCallback {
        void onLearned(int keyCode, String keyName);
        void onStatus(String msg);
    }

    private static Context appCtx;
    private static Messenger serviceMessenger;
    private static Messenger replyMessenger;
    private static boolean bound = false;
    private static volatile boolean serviceConnected = false;
    private static volatile boolean carPlayActive = false;
    private static long lastStepMs = 0L;
    private static volatile long lastTrackKeyMs = 0L;
    private static volatile int lastTrackKeyCode = -1;
    private static volatile long lastVoiceKeyMs = 0L;
    private static volatile long lastSiriTriggerMs = 0L;
    static final long SIRI_TRIGGER_DEBOUNCE_MS = 600L;
    /** 按键跨来源去重（参照实现 x10.a / x10.g），规则与数据都在 KeyDedup。 */
    private static final KeyDedup KEY_DEDUP = new KeyDedup();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static BroadcastReceiver voiceReceiver = null;
    private static volatile LearnCallback activeLearnCb = null;

    private static final ServiceConnection CONN = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            // （参照实现 gz.java:37：`if (x10Var.d0 || !x10Var.c0) return;`）桥已关闭 / 已解绑，或当前没有一方要用按键桥，
            // 就不注册。延迟到达的连接回调（解绑、关掉转发之后才到）不得再把原车按键截留下来。
            if (!shouldRegisterOnServiceConnected(isBound(), bridgeWanted())) {
                Log.i(TAG, "HVCtrlService connected but key bridge is not active; registration skipped");
                return;
            }
            serviceMessenger = new Messenger(service);
            try {
                sendCtrl(16);
                serviceConnected = true;
                Log.i(TAG, "HVCtrlService connected & registered");
                LearnCallback cb = activeLearnCb;
                if (cb != null) {
                    cb.onStatus("已连接红旗原车按键服务，请按下方向盘上的目标按键…");
                }
            } catch (Throwable t) {
                Log.w(TAG, "register hard key failed: " + t);
                // 参照实现 ServiceConnectionC0020k.java:22-33 —— c0022l.a(16) 抛异常时
                // b.a("按键监听注册失败：" + e.getMessage()) 写进用户日志区。v2 改前只打 logcat，
                // 学习对话框停在「请按下方向盘上的目标实体键…」没有任何反馈。
                notifyLearnStatus(activeLearnCb, "按键监听注册失败：" + t.getMessage());
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            serviceMessenger = null;
            serviceConnected = false;
            Log.i(TAG, "HVCtrlService disconnected");
        }
    };

    private FawClusterKeyController() {}

    /** [bound] 与 start() / stop() 的写入同一个类锁，回调线程读到的是解绑后的值。 */
    private static boolean isBound() {
        synchronized (FawClusterKeyController.class) {
            return bound;
        }
    }

    /**
     * 当前是否有一方要用按键桥：CarPlay 前台转发中 / 按键学习会话中 / 转发开关开着（预绑定，等下一次 CarPlay 会话直接可用）。
     * start() 的四个调用方（setEnabled / startIfEnabled / startForCarPlay / startLearning）都落在其中；
     * 三者都不成立时 setEnabled / clearBinding / stopForCarPlay / cancelLearning 会调 stop() 解绑。
     */
    private static boolean bridgeWanted() {
        return carPlayActive || activeLearnCb != null || (appCtx != null && isEnabled(appCtx));
    }

    /**
     * 参照实现 x10：d0 = 桥已 close()；c0 = 桥已启用（CarPlayHostActivity.java:3225-3228 在注册广播并 bindService 之前置 true，
     * close() 里置 false，x10.java:210-211）。连接回调 gz.java:37 在两者任一成立时直接返回，不向原车服务注册。
     * v2 的对应：[bound] 为 false = 已解绑；[wanted] 为 false = 见 [bridgeWanted] 的三种情况都不成立。
     */
    static boolean shouldRegisterOnServiceConnected(boolean bound, boolean wanted) {
        return bound && wanted;
    }

    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_ENABLED, false);
    }

    public static int getBoundKeyCode(Context ctx) {
        if (ctx == null) return -1;
        return ctx.getSharedPreferences(PREFS, 0).getInt(KEY_CODE, -1);
    }

    public static String getBoundSummary(Context ctx) {
        int code = getBoundKeyCode(ctx);
        if (code <= 0) {
            return "未绑定按键";
        }
        String name = KeyEvent.keyCodeToString(code).replace("KEYCODE_", "");
        return (isEnabled(ctx) ? "已开启 · " : "已暂停 · ") + name + " (" + code + ")";
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_ENABLED, enabled).apply();
        if (enabled) {
            start(ctx);
        } else if (activeLearnCb == null && !carPlayActive) {
            stop();
        }
    }

    public static void clearBinding(Context ctx) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS, 0).edit()
                .remove(KEY_CODE)
                .putBoolean(KEY_ENABLED, false)
                .apply();
        if (activeLearnCb == null && !carPlayActive) {
            stop();
        }
    }

    public static void startIfEnabled(Context ctx) {
        if (ctx != null && isEnabled(ctx) && getBoundKeyCode(ctx) > 0) {
            start(ctx);
        }
    }

    /** 3110 车机 CarPlay 连接期间常驻绑定 HVCtrlService，确保切歌 / Siri / 通话方控生效。 */
    public static synchronized void startForCarPlay(Context ctx) {
        carPlayActive = true;
        start(ctx);
        registerVoiceReceiver(ctx);
        // 商家在语音键广播（普通广播，无法截断）之外不做别的，原车语音助手会和 Siri 一起被唤醒。
        // 这里补上原车自己的机制：会话期间占住 ACTIVE 视图焦点，语音助手据此忽略语音键
        // （见 HqViewFocusHold 的固件依据，商家 qinggan WakeUpDisCheck 的 ignore 规则）。
        // 失败只打日志；hs5_ultra_v2/oem_voice_key_guard 可关。
        try { HqViewFocusHold.acquire(ctx); } catch (Throwable ignored) {}
    }

    public static synchronized void stopForCarPlay() {
        carPlayActive = false;
        lastSiriTriggerMs = 0L;
        unregisterVoiceReceiver();
        try { if (appCtx != null) HqViewFocusHold.release(appCtx); } catch (Throwable ignored) {}
        if (activeLearnCb == null && (appCtx == null || !isEnabled(appCtx))) {
            stop();
        }
    }

    private static synchronized void registerVoiceReceiver(Context ctx) {
        if (voiceReceiver != null) return;
        Context c = appCtx != null ? appCtx : (ctx != null ? ctx.getApplicationContext() : null);
        if (c == null) return;
        appCtx = c;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!carPlayActive || intent == null) return;
                String action = intent.getAction();
                if (ACTION_VOICE_KEY_DOWN.equals(action)) {
                    // 参照实现 n8.java case3：构造 KeyEvent(uptime, uptime, ACTION_UP=1, 231, 0)
                    // 交 x10.a(ev, action) → 共享去重环 + SIRI 分支
                    long t = SystemClock.uptimeMillis();
                    handleKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, 231, 0));
                    return;
                }
                if (Intent.ACTION_MEDIA_BUTTON.equals(action) || ACTION_NWD_KEY_VALUE.equals(action)) {
                    KeyEvent ev = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if (ev == null && intent.getExtras() != null) {
                        Integer keyCode = readIntExtraAny(intent.getExtras(),
                                "keyCode", "key_code", "code", "key", "keyValue", "value");
                        if (keyCode != null) {
                            // 参照实现 n8.java case3：默认 action=1(UP)；读取 downTime/eventTime/repeatCount/flags
                            Integer act = readIntExtraAny(intent.getExtras(), "action", "keyAction", "key_action");
                            int evAct = (act != null && (act == KeyEvent.ACTION_DOWN || act == KeyEvent.ACTION_UP))
                                    ? act : KeyEvent.ACTION_UP;
                            Long downTime = readLongExtraAny(intent.getExtras(), "downTime", "down_time");
                            Long eventTime = readLongExtraAny(intent.getExtras(), "eventTime", "event_time");
                            Integer repeat = readIntExtraAny(intent.getExtras(), "repeatCount", "repeat_count", "repeat");
                            Integer flags = readIntExtraAny(intent.getExtras(), "flags");
                            ev = new KeyEvent(
                                    downTime != null ? downTime : 0L,
                                    eventTime != null ? eventTime : 0L,
                                    evAct, keyCode,
                                    repeat != null ? repeat : 0,
                                    0, -1, 0,
                                    flags != null ? flags : 0);
                        }
                    }
                    if (ev != null) {
                        // 参照实现 x10.a：广播来源的 87/88 一律消费（只有 HVCtrlService 能送切歌键）
                        if (shouldSuppressBroadcastKey(ev)) {
                            return;
                        }
                        handleKeyEvent(ev);
                    }
                }
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ACTION_VOICE_KEY_DOWN);
            filter.addAction(ACTION_NWD_KEY_VALUE);
            filter.addAction(Intent.ACTION_MEDIA_BUTTON);
            if (Build.VERSION.SDK_INT >= 33) {
                c.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                c.registerReceiver(receiver, filter);
            }
            voiceReceiver = receiver;
        } catch (Throwable t) {
            Log.w(TAG, "register VOICE_KEY_DOWN_ACTION/ACTION_KEY_VALUE failed: " + t.getMessage());
        }
    }

    private static Long readLongExtraAny(Bundle extras, String... names) {
        if (extras == null) return null;
        for (String name : names) {
            if (!extras.containsKey(name)) continue;
            Object v = extras.get(name);
            if (v instanceof Number) {
                long l = ((Number) v).longValue();
                if (l >= 0L) return l;
            } else if (v instanceof String) {
                try {
                    long l = Long.parseLong(((String) v).trim());
                    if (l >= 0L) return l;
                } catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    private static Integer readIntExtraAny(Bundle extras, String... names) {
        if (extras == null) return null;
        for (String name : names) {
            if (!extras.containsKey(name)) continue;
            Object v = extras.get(name);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try {
                    return Integer.valueOf(((String) v).trim());
                } catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    private static synchronized void unregisterVoiceReceiver() {
        BroadcastReceiver receiver = voiceReceiver;
        voiceReceiver = null;
        if (receiver != null && appCtx != null) {
            try {
                appCtx.unregisterReceiver(receiver);
            } catch (Throwable ignored) {}
        }
    }

    /** 供 MediaSession onSkipToNext / onSkipToPrevious 等无 KeyEvent 回调做防重。 */
    public static boolean shouldSuppressSecondaryTrackKey(int code) {
        if (!carPlayActive) {
            return false;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            long now = SystemClock.uptimeMillis();
            if (serviceConnected || (lastTrackKeyCode == code && (now - lastTrackKeyMs) >= 0L && (now - lastTrackKeyMs) < 250L)) {
                Log.i(TAG, "suppress secondary HS5 track callback code=" + code);
                return true;
            }
        }
        return false;
    }

    /**
     * 参照实现 x10.a(keyEvent, source) 第 1 条规则：MEDIA_NEXT/MEDIA_PREVIOUS（87/88）
     * 只接受 HVCtrlService 来源；Activity / 窗口 / 广播（source != "HVCtrlService"）
     * 的副本一律消费掉（bridge-track-secondary-consumed），与 serviceConnected 无关。
     * 本方法只被 Activity.dispatchKeyEvent 调用，来源固定为 "Activity"。
     */
    public static boolean shouldSuppressSecondaryKey(KeyEvent ev) {
        if (ev == null || isSystemReservedKey(ev.getKeyCode())) return false;
        int code = ev.getKeyCode();
        if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            // 参照实现 x10.a：不检查 carPlayActive / serviceConnected，非 HVCtrlService 来源的 87/88 一律吞掉
            Log.i(TAG, "bridge-track-secondary-consumed source=Activity code=" + code + " action=" + ev.getAction());
            return true;
        }
        if (!carPlayActive) return false;
        long now = SystemClock.uptimeMillis();
        if (code == 231 || code == 219) {
            if (now - lastVoiceKeyMs >= 0L && now - lastVoiceKeyMs < 300L) {
                return true;
            }
        }
        return false;
    }

    /** 参照实现 x10.a 广播来源（source = intent.getAction()，永远不是 "HVCtrlService"）：87/88 直接消费。 */
    public static boolean shouldSuppressBroadcastKey(KeyEvent ev) {
        if (ev == null) return false;
        int code = ev.getKeyCode();
        if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            Log.i(TAG, "bridge-track-secondary-consumed source=broadcast code=" + code + " action=" + ev.getAction());
            return true;
        }
        return false;
    }

    public static synchronized void start(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        if (bound) return;
        try {
            if (replyMessenger == null) {
                replyMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
                    @Override
                    public void handleMessage(Message msg) {
                        if (msg.what == 18 && msg.getData() != null) {
                            msg.getData().setClassLoader(KeyEvent.class.getClassLoader());
                            KeyEvent ev = msg.getData().getParcelable("faw.car.manager.HARD_KEY_EVENT");
                            if (ev != null) {
                                handleKeyEvent(ev);
                            } else {
                                // 参照实现 HandlerC0010f.java:47-49：what=18 但取不到事件时的提示
                                notifyLearnStatus(activeLearnCb, LEARN_EMPTY_EVENT);
                            }
                        }
                    }
                });
            }
            Intent intent = new Intent().setComponent(new ComponentName(SVC_PKG, SVC_CLS));
            bound = appCtx.bindService(intent, CONN, Context.BIND_AUTO_CREATE);
            if (!bound) {
                Log.i(TAG, "HVCtrlService not present on this device (non-HS5 or tablet)");
                LearnCallback cb = activeLearnCb;
                if (cb != null) {
                    cb.onStatus("当前设备无原车按键服务，可直接按实体键/音量键测试学习…");
                }
            }
        } catch (Throwable t) {
            bound = false;
            Log.w(TAG, "bind HVCtrlService failed: " + t.getMessage());
        }
    }

    public static synchronized void stop() {
        if (!bound) return;
        try {
            if (serviceMessenger != null) {
                sendCtrl(17);
            }
        } catch (Throwable ignored) {}
        try {
            if (appCtx != null) {
                appCtx.unbindService(CONN);
            }
        } catch (Throwable ignored) {}
        bound = false;
        serviceConnected = false;
        serviceMessenger = null;
        if (!carPlayActive) {
            unregisterVoiceReceiver();
        }
    }

    public static void startLearning(Context ctx, LearnCallback cb) {
        appCtx = ctx.getApplicationContext();
        activeLearnCb = cb;
        start(ctx);
    }

    public static void cancelLearning() {
        activeLearnCb = null;
        if (!carPlayActive && appCtx != null && !isEnabled(appCtx)) {
            stop();
        }
    }

    /** 供 ClusterToolsActivity.dispatchKeyEvent 转发按键，便于在平板或通用车机上学习实体键。 */
    public static boolean onLocalKeyEvent(KeyEvent ev) {
        if (ev == null || activeLearnCb == null) return false;
        int code = ev.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_POWER) {
            return false;
        }
        return handleKeyEvent(ev);
    }

    /**
     * 保留的旧入口（:common 的 dispatchKeyEvent 在用，签名不能动）。
     *
     * <p>语义对齐参照实现 x10.a：返回 true = 重复事件且首次那份已被处理（应当吞掉）；
     * 返回 false = 首次见到，或重复但首次那份没被处理（交给调用方继续）。
     * 这条入口的调用方不回报分发结果，首次的 handled 暂按 true 记（与改前「判重即吞」一致，不会更差）。
     */
    public static boolean recordKeyDedup(int code, int action, long downTime, long eventTime, long nowMs) {
        return Boolean.TRUE.equals(KEY_DEDUP.accept(code, action, downTime, eventTime, nowMs));
    }

    public static void clearDedupForTest() {
        KEY_DEDUP.clear();
    }

    public static boolean handleKeyEvent(KeyEvent ev) {
        int action = ev.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return false;
        }
        int code = ev.getKeyCode();
        if (code <= 0) return false;
        boolean down = (action == KeyEvent.ACTION_DOWN);
        int repeat = ev.getRepeatCount();

        LearnCallback cb = activeLearnCb;
        if (cb != null) {
            // 参照实现 HandlerC0010f.java:43-55 —— 每收到一次按键事件先回显一行流水
            // 「实体键 keyCode=N (KEYCODE_X) action=按下/抬起/N repeat=R」。参照实现只记录、不改绑定；
            // 方向盘切布局是 v2 自有扩展，首个 ACTION_DOWN 仍按 v2 语义绑定（是否改成纯记录模式未定）。
            notifyLearnStatus(cb, keyRecordLine(code, KeyEvent.keyCodeToString(code), action, repeat));
            if (!down || repeat > 0) return false;
            activeLearnCb = null;
            if (appCtx != null) {
                appCtx.getSharedPreferences(PREFS, 0).edit()
                        .putInt(KEY_CODE, code)
                        .putBoolean(KEY_ENABLED, true)
                        .apply();
            }
            String name = KeyEvent.keyCodeToString(code).replace("KEYCODE_", "");
            cb.onLearned(code, name);
            return true;
        }

        if (appCtx != null && isEnabled(appCtx) && code == getBoundKeyCode(appCtx)) {
            if (!down || repeat > 0) return true;
            long now = SystemClock.elapsedRealtime();
            if (now - lastStepMs < 350L) {
                return true;
            }
            lastStepMs = now;
            cycleNextLayout(appCtx);
            return true;
        }

        if (carPlayActive && !isSystemReservedKey(code) && hasCarPlaySession()) {
            long now = SystemClock.uptimeMillis();
            // 参照实现 x10.a：三个来源共用一张去重表，判重后回放首次的 handled，
            // 不再固定吞掉；首次那份没被处理时，第二份按「未处理」交还给调用方。
            Boolean duplicateHandled = repeat == 0
                    ? KEY_DEDUP.accept(code, action, ev.getDownTime(), ev.getEventTime(), now)
                    : null;
            if (duplicateHandled != null) {
                Log.i(TAG, keyDecisionLine("bridge-duplicate", code, action, repeat,
                        ev.getDownTime(), ev.getEventTime(), now));
                return duplicateHandled;
            }
            boolean handled = dispatchCarPlaySessionKey(ev, code, action, down, repeat, now);
            if (repeat == 0) {
                KEY_DEDUP.noteHandled(code, action, ev.getDownTime(), ev.getEventTime(), now, handled);
            }
            // 参照实现 x10.h：每次判定写一行「按键 decision=… code=… action=… repeat=… down=… event=… received=…」
            Log.i(TAG, keyDecisionLine(handled ? "bridge-handled" : "bridge-unhandled", code, action, repeat,
                    ev.getDownTime(), ev.getEventTime(), now));
            return handled;
        }
        return false;
    }

    /** 参照实现 HandlerC0010f.java:49 的按键流水行（keyName 传 KeyEvent.keyCodeToString(code)）。 */
    static String keyRecordLine(int code, String keyName, int action, int repeat) {
        return "实体键 keyCode=" + code + " (" + keyName + ") action="
                + (action == 0 ? "按下" : action == 1 ? "抬起" : String.valueOf(action))
                + " repeat=" + repeat;
    }

    static final String LEARN_EMPTY_EVENT = "收到按键回调，但事件内容为空";

    /** 参照实现 x10.h（x10.java:103-118）的判定日志行。 */
    static String keyDecisionLine(String decision, int code, int action, int repeat,
                                  long downTime, long eventTime, long receivedMs) {
        return "按键 decision=" + decision + " code=" + code + " action=" + action + " repeat=" + repeat
                + " down=" + downTime + " event=" + eventTime + " received=" + receivedMs;
    }

    /** 学习界面的状态回调：回调自身抛异常不能影响按键处理。 */
    private static void notifyLearnStatus(LearnCallback cb, String msg) {
        if (cb == null) return;
        try {
            cb.onStatus(msg);
        } catch (Throwable ignored) {
        }
    }

    private static boolean dispatchCarPlaySessionKey(KeyEvent ev, int code, int action,
                                                      boolean down, int repeat, long now) {
        if (repeat > 0 && !isPhoneKey(code) && !"SIRI".equals(carPlayActionFor(code))) {
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            lastTrackKeyCode = code;
            lastTrackKeyMs = now;
        }
        if (code == 231 || code == 219) {
            if (down && repeat == 0) {
                if (now - lastVoiceKeyMs >= 0L && now - lastVoiceKeyMs < 300L) {
                    return true;
                }
                lastVoiceKeyMs = now;
            } else if (repeat > 0) {
                // Long-press Siri repeat passes through as hold without duplicate press
                return true;
            }
        }
        if (isPhoneKey(code)) {
            if (down) {
                return true;
            }
            boolean longPress = (ev.getDownTime() > 0L
                    && (ev.getEventTime() - ev.getDownTime()) >= 600L)
                    || ev.isLongPress();
            final String resolved = resolvePhoneAction(code, longPress);
            if (resolved != null && performAction(resolved, code, false)) {
                Log.i(TAG, "3110 phone key code=" + code + " long=" + longPress + " -> " + resolved);
                return true;
            }
        }
        String cpAction = carPlayActionFor(code);
        if (cpAction != null) {
            boolean longPress = ev.isLongPress();
            if ("SIRI".equals(cpAction)) {
                // 231/219 只在 ACTION_UP(action==1) 触发 requestSiri(2)+(3)；
                // 车机同时派发 VOICE_KEY_DOWN_ACTION 广播与 HVCtrlService ACTION_UP（相隔约 150ms、时间戳不同），
                // 这里加 600ms 触发防抖，避免单次按键触发两次 Siri 把刚拉起的 Siri 立刻取消。
                if (down) {
                    return true;
                }
                if (shouldDebounceSiriTrigger(lastSiriTriggerMs, now)) {
                    Log.i(TAG, "3110 hard key SIRI duplicate UP suppressed code=" + code);
                    return true;
                }
                lastSiriTriggerMs = now;
                if (performCarPlaySiri(true)) {
                    performCarPlaySiri(false);
                    Log.i(TAG, "3110 hard key SIRI code=" + code + " action=UP -> requestSiri(2)+(3)");
                    IncidentArchiveManager.recordEvent(
                            IncidentArchiveManager.CAT_KEYS,
                            "SIRI code=" + code + " long=" + longPress);
                    return true;
                }
            } else if (forwardWheelKey(code, down, longPress) || performAction(cpAction, code, down)) {
                Log.i(TAG, "3110 hard key code=" + code + " action=" + cpAction + " down=" + down);
                if (down) {
                    IncidentArchiveManager.recordEvent(
                            IncidentArchiveManager.CAT_KEYS,
                            "key code=" + code + " action=" + cpAction + " long=" + longPress);
                }
                return true;
            }
        }
        return false;
    }

    /** 仅当两次 SIRI UP 间隔在 [0, 600ms) 内时抑制重复触发（跨来源双发）。 */
    static boolean shouldDebounceSiriTrigger(long lastMs, long nowMs) {
        return lastMs > 0L && nowMs >= lastMs && (nowMs - lastMs) < SIRI_TRIGGER_DEBOUNCE_MS;
    }

    private static boolean isSystemReservedKey(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE
                || code == KeyEvent.KEYCODE_BACK
                || code == KeyEvent.KEYCODE_HOME
                || code == KeyEvent.KEYCODE_POWER;
    }

    private static boolean isPhoneKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_CALL
                || keyCode == KeyEvent.KEYCODE_ENDCALL
                || keyCode == KeyEvent.KEYCODE_HEADSETHOOK;
    }

    /** 参照实现 l00.java:318-326（同 HostKeyPolicy.phoneAction）：5/79 依实时通话态切换 接听/长按拒接/挂断，空闲态统一返回 ANSWER(1)。 */
    public static String resolvePhoneAction(int keyCode, boolean longPress) {
        if (keyCode == KeyEvent.KEYCODE_ENDCALL) {
            return "HANG_UP";
        }
        if (keyCode == KeyEvent.KEYCODE_CALL || keyCode == KeyEvent.KEYCODE_HEADSETHOOK) {
            if (FawHudCallBridge.hasRingingCall()) {
                return longPress ? "HANG_UP" : "ANSWER";
            }
            if (FawHudCallBridge.hasActiveOrDialingCall()) {
                return "HANG_UP";
            }
            return "ANSWER";
        }
        return null;
    }

    private static String carPlayActionFor(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                return "NEXT";
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                return "PREVIOUS";
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                return "PLAY_PAUSE";
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                return "PLAY";
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                return "PAUSE";
            case 219: // KEYCODE_ASSIST
            case 231: // KEYCODE_VOICE_ASSIST
                return "SIRI";
            default:
                return null;
        }
    }

    private static boolean hasCarPlaySession() {
        return com.carup.car.hs5.Hs5SessionState.hasSession();
    }

    private static boolean performCarPlaySiri(boolean pressed) {
        com.carup.car.hs5.Hs5SessionState.dispatchSiri(pressed);
        return true;
    }

    private static boolean forwardWheelKey(int keyCode, boolean down, boolean longPress) {
        if (!down) {
            com.carup.car.hs5.Hs5SessionState.dispatchMediaKey(keyCode);
        }
        return true;
    }

    private static boolean performAction(String actionName, int keyCode, boolean down) {
        if ("SIRI".equals(actionName)) {
            com.carup.car.hs5.Hs5SessionState.dispatchSiri(down);
            return true;
        }
        if (down) {
            return true;
        }
        int mapped = keyCode;
        if ("ANSWER".equals(actionName)) {
            mapped = KeyEvent.KEYCODE_CALL;
        } else if ("HANG_UP".equals(actionName)) {
            mapped = KeyEvent.KEYCODE_ENDCALL;
        } else if ("PLAY_PAUSE".equals(actionName)) {
            mapped = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        } else if ("PLAY".equals(actionName)) {
            mapped = KeyEvent.KEYCODE_MEDIA_PLAY;
        } else if ("PAUSE".equals(actionName)) {
            mapped = KeyEvent.KEYCODE_MEDIA_PAUSE;
        } else if ("NEXT".equals(actionName)) {
            mapped = KeyEvent.KEYCODE_MEDIA_NEXT;
        } else if ("PREVIOUS".equals(actionName)) {
            mapped = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        }
        com.carup.car.hs5.Hs5SessionState.dispatchMediaKey(mapped);
        return true;
    }

    /** 循环切换到下一个仪表布局并热生效，返回新布局中文名称。 */
    public static String cycleNextLayout(Context ctx) {
        if (ctx == null) return "";
        String cur = MerchantUi.getSavedLayout(ctx);
        int idx = 0;
        for (int i = 0; i < LAYOUT_CYCLE.length; i++) {
            if (LAYOUT_CYCLE[i].equals(cur)) {
                idx = i;
                break;
            }
        }
        int nextIdx = (idx + 1) % LAYOUT_CYCLE.length;
        String nextMode = LAYOUT_CYCLE[nextIdx];
        try {
            UltraClusterWindow.applyClusterLayout(ctx, nextMode);
        } catch (Throwable ignored) {}
        Log.i(TAG, "cycled cluster layout: " + cur + " -> " + nextMode);
        return LAYOUT_LABELS[nextIdx];
    }

    private static void sendCtrl(int what) throws Exception {
        if (serviceMessenger == null) return;
        Bundle b = new Bundle();
        b.putString("faw.system.view.ACTIVITY_ID", "com.shilapi.xcertplay.CarPlayHostActivity");
        Message m = Message.obtain(null, what);
        m.replyTo = replyMessenger;
        m.setData(b);
        serviceMessenger.send(m);
    }
}
