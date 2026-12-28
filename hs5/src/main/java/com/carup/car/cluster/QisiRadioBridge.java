package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Qisi OEM 收音机桥（3092/3090，module 11 ICarRadioManager，对齐 22hs5play l13.java/f13.java/g13.java）。
 * - TX 12 注册 IAdapterRadioListener / TX 13 注销
 * - TX 6/4/5/3/17 初始化与打开调谐器
 * - TX 2 pause / TX 9 tune(band, khz) / TX 15 play(band, khz)
 */
public final class QisiRadioBridge {
    private static final String TAG = "CARUP-QISI-RADIO";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String RADIO_DESC = "ltd.qisi.adapterproxy.ICarRadioManager";
    private static final String LISTENER_DESC = "ltd.qisi.adapterproxy.listener.IAdapterRadioListener";
    private static final int MODULE_RADIO = 11;
    private static final int MAX_STATIONS = 256;

    public static final int BAND_AM = 0;
    public static final int BAND_FM = 1;

    private static final int TX_PAUSE = 2;
    private static final int TX_OPEN = 3;
    private static final int TX_INIT_A = 4;
    private static final int TX_INIT_B = 5;
    private static final int TX_CHECK_READY = 6;
    private static final int TX_TUNE = 9;
    private static final int TX_REGISTER_LISTENER = 12;
    private static final int TX_UNREGISTER_LISTENER = 13;
    private static final int TX_PLAY = 15;
    private static final int TX_POLL_STATE = 17;

    public static final class Station {
        public final int band;
        public final int khz;
        public final String name;
        public final String text;

        public Station(int band, int khz, String name, String text) {
            this.band = band;
            this.khz = khz;
            this.name = name == null ? "" : name;
            this.text = text == null ? "" : text;
        }

        public String identifier() {
            return "qisi:" + (band == BAND_FM ? "fm" : "am") + ":" + khz;
        }

        public String displayName() {
            if (!name.trim().isEmpty()) {
                return name.trim();
            }
            return band == BAND_FM
                    ? String.format(Locale.ROOT, "FM %.1f MHz", khz / 1000.0d)
                    : ("AM " + khz + " kHz");
        }
    }

    public static final class Snapshot {
        public final boolean available;
        public final boolean playing;
        public final Station current;
        public final List<Station> stations;
        public final String lastError;
        /** 参照实现 l13.d()/i() 的 "source" 字段；v2 仅有 Qisi 适配服务一条路径。 */
        public final String source;
        /**
         * lastError 对应参照实现 ej2.G 的占位实参（键 → 文本），没有实参是空表。
         * operation_failed 带 {status: 十六进制}（f13，字节码 523-548），tune_failed 带 {code}（f13，字节码 280-305）。
         * v2 的 lastError 存的是错误键（文案怎么呈现未定），实参放这里，供呈现层拼文案用；不上行。
         */
        public final Map<String, String> lastErrorArgs;
        /**
         * 参照实现 l13.i() 的 "moduleCount" = 收音机模块 binder 在手 ? 1 : 0
         * （l13.java:1087）。available 为真时 binder 必然在手，旧构造器据此取值。
         */
        public final int moduleCount;

        Snapshot(boolean available, boolean playing, Station current, List<Station> stations, String lastError) {
            this(available, playing, current, stations, lastError, SOURCE_QISI);
        }

        Snapshot(boolean available, boolean playing, Station current, List<Station> stations,
                String lastError, String source) {
            this(available, playing, current, stations, lastError, source,
                    Collections.<String, String>emptyMap());
        }

        Snapshot(boolean available, boolean playing, Station current, List<Station> stations,
                 String lastError, String source, Map<String, String> lastErrorArgs) {
            this(available, playing, current, stations, lastError, source, lastErrorArgs,
                    available ? 1 : 0);
        }

        Snapshot(boolean available, boolean playing, Station current, List<Station> stations,
                 String lastError, String source, Map<String, String> lastErrorArgs, int moduleCount) {
            this.available = available;
            this.playing = playing;
            this.current = current;
            this.stations = stations;
            this.lastError = lastError == null ? "" : lastError;
            this.source = source == null ? "" : source;
            this.lastErrorArgs = lastErrorArgs == null
                    ? Collections.<String, String>emptyMap() : lastErrorArgs;
            this.moduleCount = moduleCount;
        }
    }

    /** 参照实现 l13.java:817 `new dq2("source","qisi")`；v2 仅 Qisi 路径。 */
    public static final String SOURCE_QISI = "qisi";

    private static final QisiRadioBridge INSTANCE = new QisiRadioBridge();

    public static QisiRadioBridge get() {
        return INSTANCE;
    }

    private final Object lock = new Object();
    private final LinkedHashMap<String, Station> stationMap = new LinkedHashMap<>();
    private volatile Context appCtx;
    private volatile IBinder radioBinder;
    private volatile ListenerBinder activeListener;
    private volatile boolean bound = false;
    private volatile boolean closed = false;
    private volatile boolean listenerRegistered = false;
    private volatile boolean tunerOpen = false;
    private volatile boolean available = false;
    private volatile boolean playing = false;
    private volatile Station currentStation;
    private volatile long lastInitMs = 0L;
    private volatile String lastError = ERROR_WAITING_TUNER;
    /** lastError 的占位实参（见 Snapshot.lastErrorArgs）；与 lastError 成对写。 */
    private volatile Map<String, String> lastErrorArgs = Collections.emptyMap();
    private long broadcastProbeCacheUntilMs = 0L;

    /** 成对写 lastError 与实参；kv 是「键, 值, 键, 值…」，不传即空表。 */
    private void setError(String key, String... kv) {
        lastError = key;
        if (kv.length == 0) {
            lastErrorArgs = Collections.emptyMap();
            return;
        }
        Map<String, String> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            args.put(kv[i], kv[i + 1]);
        }
        lastErrorArgs = Collections.unmodifiableMap(args);
    }
    private String broadcastProbeLastReason = "";
    private String broadcastProbeLastLog = "";

    /** 参照实现 pe case4 + yf4.F：快照变化时计算三态通知（unavailable/waiting/pick）。 */
    public interface NoticeListener {
        void onRadioNotice(String titleKey, String supportKey, String detail);
    }

    private static volatile NoticeListener noticeListener;
    private static String lastNoticeKey = "";

    public static void setNoticeListener(NoticeListener l) {
        noticeListener = l;
    }

    /** 快照变化后调用：按参照实现 yf4.F 规则去重推送三态通知。 */
    public static void pushNoticeFromSnapshot() {
        NoticeListener l = noticeListener;
        if (l == null) {
            return;
        }
        try {
            Snapshot snap = get().snapshot();
            String[] notice = computeNotice(snap);
            if (notice == null) {
                lastNoticeKey = "";
                return;
            }
            if (notice[0].equals(lastNoticeKey)) {
                return;
            }
            lastNoticeKey = notice[0];
            l.onRadioNotice(notice[0], notice[1], notice[2]);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 参照实现 yf4.F(Map)：available/stations/current/unavailableReason/source → f74(title, support, detail)。
     * unavailable 时：已知原因码优先；否则 source=="qisi" → radio.reason.head_unit，其它 → radio.reason.none。
     * detail 仅在 source=="qisi" 且 reason 非空时转发（`(!qisi || blank(reason)) ? null : reason`）。
     */
    public static String[] computeNotice(Snapshot snap) {
        if (snap == null) {
            return null;
        }
        if (!snap.available) {
            String reason = snap.lastError == null ? "" : snap.lastError.trim();
            boolean qisi = SOURCE_QISI.equals(snap.source);
            String key;
            if ("service_unavailable".equals(reason)) {
                key = "radio.reason.no_service";
            } else if ("tuner_session_not_connected".equals(reason)) {
                key = "radio.reason.no_session";
            } else if ("listModules_unavailable".equals(reason)) {
                key = "radio.reason.no_modules";
            } else if (reason.contains("SecurityException")) {
                key = "radio.reason.permission";
            } else {
                key = qisi ? "radio.reason.head_unit" : "radio.reason.none";
            }
            String detail = (qisi && !reason.isEmpty()) ? reason : null;
            return new String[]{"radio.unavailable", key, detail};
        }
        boolean stationsEmpty = snap.stations == null || snap.stations.isEmpty();
        if (stationsEmpty && (snap.current == null)) {
            return new String[]{"radio.waiting", "radio.waiting.support", null};
        }
        if (snap.current == null) {
            int count = snap.stations == null ? 0 : snap.stations.size();
            return new String[]{"radio.pick", "radio.pick.support", "count=" + count};
        }
        return null;
    }

    /** 参照实现 l13/gf 的 radio.error.* 码表（ej2.G 查表，缺失时回退 key 本身）。 */
    public static final String ERROR_WAITING_TUNER = "radio.error.waiting_tuner";
    public static final String ERROR_CALLBACK_REFUSED = "radio.error.callback_refused";
    public static final String ERROR_INIT_FAILED = "radio.error.init_failed";
    public static final String ERROR_OPEN_FAILED = "radio.error.open_failed";
    public static final String ERROR_WAITING_MODULES = "radio.error.waiting_modules";
    public static final String ERROR_NO_STATIONS = "radio.error.no_stations";
    public static final String ERROR_COMMAND_REJECTED = "radio.error.command_rejected";
    // 参照实现回调侧（f13）与 l13.g() 的四个键，改前 v2 借用了发送侧的键
    /** f13（字节码 523-548）：code 1 且 status ∈ {17,19,33,49,51}，实参 {status: 十六进制}。 */
    public static final String ERROR_OPERATION_FAILED = "radio.error.operation_failed";
    /** f13（字节码 280-305）：code 3 调谐失败，实参 {code}。 */
    public static final String ERROR_TUNE_FAILED = "radio.error.tune_failed";
    /** f13（字节码 238-278）：code 4 / code 6 的参数为 0（tuner 不可用）。 */
    public static final String ERROR_UNAVAILABLE = "radio.error.unavailable";
    /** l13.java:960-963：发命令时收音机模块 binder 为空。 */
    public static final String ERROR_NOT_CONNECTED = "radio.error.not_connected";

    private QisiRadioBridge() {
    }

    public void start(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        closed = false;
        ensureBound();
        HqRadioBridge.get().start(ctx);
    }

    public void stop() {
        closed = true;
        unregisterAndReset();
        Context ctx = appCtx;
        if (bound && ctx != null) {
            try {
                ctx.unbindService(conn);
            } catch (Throwable ignored) {
            }
            bound = false;
        }
        radioBinder = null;
        HqRadioBridge.get().stop();
    }

    public Snapshot snapshot() {
        ensureBound();
        ensureInitializedIfConnected();
        boolean qisiReady;
        boolean noQisiBinder = false;
        synchronized (lock) {
            qisiReady = available && listenerRegistered && radioBinder != null;
            if (qisiReady) {
                List<Station> list = new ArrayList<>(stationMap.values());
                return new Snapshot(true, playing, currentStation,
                        Collections.unmodifiableList(list), lastError, SOURCE_QISI, lastErrorArgs, 1);
            }
            // 参照实现每次取状态都先走 l13.g()，收音机模块 binder 为空即写
            // radio.error.not_connected（l13.java:960-963）。
            if (radioBinder == null) {
                noQisiBinder = true;
            }
        }
        if (noQisiBinder) {
            if (HqRadioBridge.get().isAvailable()) {
                return HqRadioBridge.get().snapshot();
            }
            synchronized (lock) {
                if (radioBinder == null) {
                    setError(ERROR_NOT_CONNECTED);
                }
            }
        }
        if (appCtx != null) {
            String fbReason = probeAndroidBroadcastRadio(appCtx);
            if (fbReason != null && !fbReason.isEmpty()) {
                setError(fbReason);
            }
        }
        synchronized (lock) {
            List<Station> list = new ArrayList<>(stationMap.values());
            return new Snapshot(
                    available && listenerRegistered && radioBinder != null,
                    playing,
                    currentStation,
                    Collections.unmodifiableList(list),
                    lastError, SOURCE_QISI, lastErrorArgs, radioBinder != null ? 1 : 0);
        }
    }

    /** 22hs5play d7.java 同构：当 Qisi 收音机不可用时探测 Android BroadcastRadio 并缓存 10s 诊断状态。 */
    public String probeAndroidBroadcastRadio(Context context) {
        return probeAndroidBroadcastRadio(context, SystemClock.elapsedRealtime());
    }

    synchronized String probeAndroidBroadcastRadio(Context context, long nowElapsedMs) {
        if (broadcastProbeCacheUntilMs > 0L && nowElapsedMs < broadcastProbeCacheUntilMs) {
            return broadcastProbeLastReason;
        }
        if (context == null) {
            return cacheBroadcastFailure("service_unavailable", nowElapsedMs);
        }
        try {
            Object mgr = context.getSystemService("broadcastradio");
            if (mgr == null) {
                return cacheBroadcastFailure("service_unavailable", nowElapsedMs);
            }
            java.lang.reflect.Method listMethod = null;
            for (java.lang.reflect.Method m : mgr.getClass().getMethods()) {
                if ("listModules".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    listMethod = m;
                    break;
                }
            }
            if (listMethod == null) {
                return cacheBroadcastFailure("listModules_unavailable", nowElapsedMs);
            }
            List<Object> modules = new ArrayList<>();
            listMethod.invoke(mgr, modules);
            String msg = "BroadcastRadio service=" + mgr.getClass().getName()
                    + " modules=" + modules.size();
            if (!broadcastProbeLastLog.equals(msg)) {
                broadcastProbeLastLog = msg;
                Log.i(TAG, msg);
            }
            broadcastProbeLastReason = "tuner_session_not_connected";
            broadcastProbeCacheUntilMs = 0L;
            return broadcastProbeLastReason;
        } catch (Throwable t) {
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null
                    ? t.getCause() : t;
            return cacheBroadcastFailure(cause.getClass().getSimpleName(), nowElapsedMs);
        }
    }

    private String cacheBroadcastFailure(String reason, long nowElapsedMs) {
        String msg = "BroadcastRadio unavailable: " + reason;
        if (!broadcastProbeLastLog.equals(msg)) {
            broadcastProbeLastLog = msg;
            Log.i(TAG, msg);
        }
        broadcastProbeLastReason = reason;
        broadcastProbeCacheUntilMs = nowElapsedMs + 10_000L;
        return reason;
    }

    public boolean play(int band, int khz) {
        if (useHqFallback()) {
            return HqRadioBridge.get().play(band, khz);
        }
        return sendCommand("play", TX_PLAY, band, khz);
    }

    /**
     * 参照实现 gf.g() 的 play 分支（gf，字节码 2531-2991）只播当前台 k0，
     * 没有当前台 → radio.error.no_stations 并失败，不会去播列表里的第一个台。
     */
    public boolean playCurrent() {
        if (useHqFallback()) {
            return HqRadioBridge.get().playCurrent();
        }
        Station cur = currentStation;
        if (cur == null) {
            setError(ERROR_NO_STATIONS);
            return false;
        }
        return play(cur.band, cur.khz);
    }

    public boolean tune(int band, int khz) {
        if (useHqFallback()) {
            return HqRadioBridge.get().tune(band, khz);
        }
        return sendCommand("tune", TX_TUNE, band, khz);
    }

    /**
     * 参照实现 gf.g() 第二段（gf.java:568-592）：play / tune 发 tx 15 / 9，事务结果为 null 或不是 1 →
     * radio.error.command_rejected，实参 {command, result}（结果为 null 时 result 是 no_response 文案）。
     */
    private boolean sendCommand(String command, int tx, int band, int khz) {
        IBinder b = ensureReadyForCommand();
        if (b == null) return false;
        Integer res = tx == TX_PAUSE ? transactIntNoArg(b, tx) : transactBandFreq(b, tx, band, khz);
        if (res != null && res.intValue() == 1) {
            return true;
        }
        setError(ERROR_COMMAND_REJECTED, "command", command,
                "result", res == null ? "climate.error.no_response" : String.valueOf(res));
        return false;
    }

    public boolean tuneByIdentifier(String identifier) {
        if (useHqFallback()) {
            return HqRadioBridge.get().tuneByIdentifier(identifier);
        }
        if (identifier == null) return false;
        Station target;
        synchronized (lock) {
            target = stationMap.get(identifier);
        }
        // 参照实现 gf.g()：tune 的目标台取不到 → radio.error.no_stations（改前这里不写错误原因）
        if (target == null) {
            setError(ERROR_NO_STATIONS);
            return false;
        }
        return tune(target.band, target.khz);
    }

    public boolean pause() {
        if (useHqFallback()) {
            return HqRadioBridge.get().pause();
        }
        // 参照实现 gf.g() 的 pause 分支（gf.java:578-592）只看事务 2 的结果，
        // 不动播放态 j0；j0 只由回调 / 轮询改写。改前成功即置 playing=false，回调若报错（status 17/19/33/49/51）
        // 仍显示已暂停。
        return sendCommand("pause", TX_PAUSE, 0, 0);
    }

    public boolean step(boolean next) {
        if (useHqFallback()) {
            return HqRadioBridge.get().step(next);
        }
        IBinder b = ensureReadyForCommand();
        if (b == null) return false;
        Station target = null;
        synchronized (lock) {
            List<Station> sorted = new ArrayList<>(stationMap.values());
            if (sorted.size() < 2) {
                setError(ERROR_NO_STATIONS);
                return false;
            }
            Collections.sort(sorted, Comparator.comparingInt((Station s) -> s.band).thenComparingInt(s -> s.khz));
            int curIdx = -1;
            if (currentStation != null) {
                String curId = currentStation.identifier();
                for (int i = 0; i < sorted.size(); i++) {
                    if (sorted.get(i).identifier().equals(curId)) {
                        curIdx = i;
                        break;
                    }
                }
            }
            // 参照实现 gf.g()：列表不足 2 个或当前台不在列表里 → 不选台，置 no_stations 并失败
            if (curIdx < 0) {
                setError(ERROR_NO_STATIONS);
                return false;
            }
            int nextIdx = (curIdx + (next ? 1 : sorted.size() - 1)) % sorted.size();
            target = sorted.get(nextIdx);
        }
        return target != null
                && sendCommand(next ? "next" : "previous", TX_TUNE, target.band, target.khz);
    }

    private boolean useHqFallback() {
        IBinder b = radioBinder;
        return (b == null || !b.isBinderAlive()) && HqRadioBridge.get().isAvailable();
    }

    private IBinder ensureReadyForCommand() {
        ensureBound();
        ensureInitializedIfConnected();
        IBinder b = radioBinder;
        if (b == null || !b.isBinderAlive() || !listenerRegistered) {
            // 参照实现 l13.g()（l13.java:960-963）在收音机 binder 为空时写
            // radio.error.not_connected；改前这里直接回 null、不写原因。回调未注册（binder 还在）时原因已由
            // ensureInitializedIfConnected 写过，这里不覆盖。
            if (b == null || !b.isBinderAlive()) {
                setError(ERROR_NOT_CONNECTED);
            }
            return null;
        }
        return b;
    }

    private synchronized void ensureBound() {
        if (closed || bound || appCtx == null) {
            return;
        }
        try {
            Intent i = new Intent().setComponent(SERVICE);
            bound = appCtx.bindService(i, conn, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) {
            Log.i(TAG, "Qisi bind skipped: " + t.getClass().getSimpleName());
        }
    }

    private synchronized void ensureInitializedIfConnected() {
        IBinder b = radioBinder;
        if (closed || b == null || !b.isBinderAlive()) {
            return;
        }
        if (!listenerRegistered) {
            ListenerBinder lb = new ListenerBinder(b);
            activeListener = lb;
            Integer reg = transactBinder(b, TX_REGISTER_LISTENER, lb);
            listenerRegistered = (reg != null && reg.intValue() == 1);
            if (!listenerRegistered) {
                // 参照实现 l13（字节码 2305）：tx 0x0C 注册回调 ！= 1 → radio.error.callback_refused
                setError(ERROR_CALLBACK_REFUSED);
                return;
            }
        }
        long now = SystemClock.elapsedRealtime();
        // 参照实现 l13（字节码 2360-2640）初始化顺序：
        //  tx6 就绪? 否则 tx4·tx5（任一失败 → init_failed 并直接返回，不再往下）→ 重新 tx6
        //  → tx6==1 才 tx3 打开；否则 waiting_modules；tx17 每次都调并回写 available/playing。
        if (!tunerOpen && (now - lastInitMs) >= 10_000L) {
            lastInitMs = now;
            Integer ready = transactIntNoArg(b, TX_CHECK_READY);
            if (ready == null || ready.intValue() != 1) {
                Integer a = transactIntNoArg(b, TX_INIT_A);
                Integer bInit = null;
                if (a != null && a.intValue() == 1) {
                    bInit = transactIntNoArg(b, TX_INIT_B);
                }
                if (bInit == null || bInit.intValue() != 1) {
                    // 参照实现 l13（字节码 2437）：tx 6/4/5 初始化序列 ！= 1 → radio.error.init_failed
                    setError(ERROR_INIT_FAILED);
                    return;
                }
                ready = transactIntNoArg(b, TX_CHECK_READY);
            }
            if (ready != null && ready.intValue() == 1) {
                Integer openRes = transactIntNoArg(b, TX_OPEN);
                tunerOpen = (openRes != null && openRes.intValue() == 1);
                if (!tunerOpen) {
                    // 参照实现 l13（字节码 2516）：tx 3 打开 ！= 1 → radio.error.open_failed
                    setError(ERROR_OPEN_FAILED);
                }
            } else {
                // 参照实现 l13（字节码 2574）：tx 6 返回 0 → radio.error.waiting_modules
                setError(ERROR_WAITING_MODULES);
            }
        }
        // 参照实现 l13：tx17 每次调用并回写可用/播放态
        Integer stateRes = transactIntNoArg(b, TX_POLL_STATE);
        if (stateRes != null) {
            int st = stateRes.intValue();
            if (st >= 0 && st < 2) {
                synchronized (lock) {
                    available = (st == 1);
                    if (!available) {
                        playing = false;
                    }
                }
                if (st == 0 && now >= lastInitMs) {
                    tunerOpen = false;
                }
            }
        }
    }

    private void unregisterAndReset() {
        IBinder b = radioBinder;
        ListenerBinder lb = activeListener;
        activeListener = null;
        if (listenerRegistered && b != null && lb != null) {
            transactBinder(b, TX_UNREGISTER_LISTENER, lb);
        }
        listenerRegistered = false;
        tunerOpen = false;
        lastInitMs = 0L;
        synchronized (lock) {
            stationMap.clear();
            currentStation = null;
            playing = false;
            available = false;
        }
        setError(ERROR_WAITING_TUNER);
    }

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            IBinder mod = queryModule(service, MODULE_RADIO, RADIO_DESC);
            radioBinder = mod;
            if (mod != null) {
                ensureInitializedIfConnected();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            unregisterAndReset();
            radioBinder = null;
        }

        @Override
        public void onBindingDied(ComponentName name) {
            unregisterAndReset();
            radioBinder = null;
            bound = false;
        }
    };

    private static IBinder queryModule(IBinder root, int moduleId, String expectedDesc) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESC);
            data.writeInt(moduleId);
            if (!root.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder mod = reply.readStrongBinder();
            if (mod == null) return null;
            if (!expectedDesc.equals(mod.getInterfaceDescriptor())) return null;
            return mod;
        } catch (Throwable ignored) {
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private Integer transactIntNoArg(IBinder b, int code) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(RADIO_DESC);
            if (!b.transact(code, d, r, 0)) return null;
            r.readException();
            return r.dataAvail() >= 4 ? r.readInt() : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    private Integer transactBinder(IBinder b, int code, IBinder callback) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(RADIO_DESC);
            d.writeStrongBinder(callback);
            if (!b.transact(code, d, r, 0)) return null;
            r.readException();
            return r.dataAvail() >= 4 ? r.readInt() : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    private Integer transactBandFreq(IBinder b, int code, int band, int khz) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(RADIO_DESC);
            d.writeByte((byte) band);
            d.writeInt(khz);
            if (!b.transact(code, d, r, 0)) return null;
            r.readException();
            return r.dataAvail() >= 4 ? r.readInt() : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    private final class ListenerBinder extends Binder {
        private final IBinder ownerBinder;

        ListenerBinder(IBinder ownerBinder) {
            this.ownerBinder = ownerBinder;
        }

        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(LISTENER_DESC);
                return true;
            }
            if (code < 1 || code > 6) {
                try {
                    return super.onTransact(code, data, reply, flags);
                } catch (Throwable ignored) {
                    return false;
                }
            }
            data.enforceInterface(LISTENER_DESC);
            synchronized (lock) {
                if (!closed && activeListener == this && radioBinder == ownerBinder) {
                    handleCallback(code, data);
                }
            }
            // 参照实现 pe case4：电台状态流每次变化后重算三态通知
            pushNoticeFromSnapshot();
            if (reply != null) {
                reply.writeNoException();
            }
            return true;
        }

        /** Parcel 解包后交给 {@link #applyCallback}（状态机不碰 Parcel，便于单测直接驱动）。 */
        private void handleCallback(int code, Parcel data) {
            if (code == 1) {
                int status = data.readInt();
                int band = data.readInt();
                long freq = data.readLong();
                data.readInt();
                data.readInt();
                applyCallback(code, status, band, freq, null, null);
            } else if (code == 5) {
                data.readInt();
                if (data.readInt() != 0) {
                    data.readInt();
                    long freq = data.readLong();
                    data.readInt();
                    data.readInt();
                    data.readInt();
                    applyCallback(code, 0, 0, freq, data.readString(), data.readString());
                }
            } else if (code == 3 || code == 4 || code == 6) {
                applyCallback(code, data.readInt(), 0, 0L, null, null);
            }
        }
    }
    /**
     * 参照实现 f13.onTransact 的状态机（f13，字节码 100-566），入参是已解包的回调字段（调用方持有 lock；包私有供单测驱动）：
     *  - code 1：arg = status，band / freq 是台位。16 → 停播并清错误；17 / 19 / 33 / 49 / 51 →
     *            radio.error.operation_failed{status: 十六进制}（f13，字节码 523-548）；电台状态且频率合法 → 入表，
     *            18 / 32 / 50 设为当前台，18 置在播，清错误（f13，字节码 421-519）。
     *  - code 3：arg = 调谐错误码 → radio.error.tune_failed{code}（f13，字节码 280-305）。
     *  - code 4 / code 6：共用一段（f13，字节码 126、134 → :238-278）：arg != 0 → 可用并清错误；
     *            arg == 0 → tunerOpen / playing 置假，radio.error.unavailable。
     *  - code 5：只更新当前台的 name / text（名空白保留旧名），不动可用 / 播放 / 错误。
     * 工具输出（f13.java:129-143）把 case 6 显示成「Code duplicated」的反向分支，以字节码为准：参数 1 与参数 0 的处置
     * 与上一条相反，不能照它写；code 4 的不可用同样走上一条的 radio.error.unavailable，回调侧的错误键不借用发送侧的
     * command_rejected。
     */
    void applyCallback(int code, int arg, int band, long freq, String name, String text) {
        if (code == 1) {
            int status = arg;
            if (status == 16) {
                playing = false;
                setError("");
            } else if (status == 17 || status == 19 || status == 33 || status == 49 || status == 51) {
                setError(ERROR_OPERATION_FAILED, "status", Integer.toHexString(status));
            } else if (isStationStatus(status) && isValidFreq(band, freq)) {
                Station st = new Station(band, (int) freq, "", "");
                Station existing = stationMap.get(st.identifier());
                if (existing != null) st = existing;
                stationMap.put(st.identifier(), st);
                while (stationMap.size() > MAX_STATIONS) {
                    Iterator<String> it = stationMap.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                if (status == 18 || status == 32 || status == 50) {
                    currentStation = st;
                }
                available = true;
                if (status == 18) {
                    playing = true;
                }
                setError("");
            }
        } else if (code == 3) {
            Log.i(TAG, "radio tune callback error=" + arg);
            setError(ERROR_TUNE_FAILED, "code", String.valueOf(arg));
        } else if (code == 4 || code == 6) {
            available = arg != 0;
            if (available) {
                setError("");
            } else {
                tunerOpen = false;
                playing = false;
                setError(ERROR_UNAVAILABLE);
            }
        } else if (code == 5) {
            String sName = name == null ? "" : name;
            String sText = text == null ? "" : text;
            if (sName.length() > 128) sName = sName.substring(0, 128);
            if (sText.length() > 512) sText = sText.substring(0, 512);
            Station cur = currentStation;
            if (cur != null && cur.khz == freq) {
                String mergedName = sName.trim().isEmpty() ? cur.name : sName.trim();
                Station updated = new Station(cur.band, cur.khz, mergedName, sText.trim());
                currentStation = updated;
                stationMap.put(updated.identifier(), updated);
            }
        }
    }

    private static boolean isStationStatus(int status) {
        return status == 1 || status == 2 || status == 3 || status == 18
                || status == 32 || status == 48 || status == 50;
    }

    private static boolean isValidFreq(int band, long freq) {
        if (band == BAND_FM) {
            return freq >= 65_000L && freq <= 108_000L;
        }
        if (band == BAND_AM) {
            return freq >= 150L && freq <= 30_000L;
        }
        return false;
    }
}
