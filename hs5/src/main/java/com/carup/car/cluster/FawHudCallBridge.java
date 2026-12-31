package com.carup.car.cluster;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.carup.car.hs5.Hs5DevicePolicy;
import com.carup.car.panel.Hs5FirmwareCheck;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 3110/HS5 HUD 来电显示 HIDL 桥（对齐 22hs5play df1/j90/rh/zk2/yk2）：
 * - 监听 iAP2 0x4155 (CallStateUpdate) 来电/通话状态；
 * - 反射调用 alfusos.hardware.rpc@1.0::IRpcControl ("default") tx=5 / cmd=1882 推送 25 字节载荷到 HUD；
 * - 记录 hud_phone_output.pending_length，异常退出后下次启动自动发送清理序列；
 * - 仅在 HS5 (isHs5SosCapable) 车机激活，非车机或 HIDL 不可用时静默降级，绝不阻塞 iAP2。
 */
public final class FawHudCallBridge {

    private static final String TAG = "CARUP-HUD-CALL";
    private static final int MSG_CALL_STATE_UPDATE = 0x4155;
    private static final String RPC_DESCRIPTOR = "alfusos.hardware.rpc@1.0::IRpcControl";
    private static final String IBASE_DESCRIPTOR = "android.hidl.base@1.0::IBase";
    private static final int RPC_CMD_TELEPHONE = 1882;
    private static final int RPC_TX_SEND = 5;
    private static final int IBASE_TX_INTERFACE_CHAIN = 256067662;
    private static final String PREFS = "hud_phone_output";
    private static final String KEY_PENDING_LEN = "pending_length";

    private static final Object LOCK = new Object();
    private static Context appCtx;
    private static boolean hs5Enabled;
    private static boolean qisiCallEnabled;
    private static ExecutorService worker;
    private static java.util.concurrent.ScheduledExecutorService retryScheduler;
    private static java.util.concurrent.ScheduledFuture<?> retryFuture;
    private static final Map<String, CallEntry> activeCalls = new LinkedHashMap<String, CallEntry>();
    private static int pendingLength = -1;
    private static String lastDisplayedLabel = null;
    private static String latestRetryTarget = null;
    private static volatile int activeHudTelStatus = 1;
    private static volatile String activeHudRawNumber = "";
    private static boolean retryDirty = false;
    private static long lastErrorLogMs = 0L;
    private static volatile java.util.concurrent.ScheduledFuture<?> testClearFuture;

    public interface TestCallback {
        void onResult(String message);
    }

    private static Rpc reflection;
    private static Object rpcService;

    private static final class CallEntry {
        final int status;
        final String displayName;
        final String remoteId;

        CallEntry(int status, String displayName, String remoteId) {
            this.status = status;
            this.displayName = displayName;
            this.remoteId = remoteId;
        }
    }

    private static final class Rpc {
        final Class<?> iHwBinderClass;
        final Constructor<?> parcelCtor;
        final Method getService;
        final Method transact;
        final Method writeInterfaceToken;
        final Method writeInt8;
        final Method writeInt32;
        final Method writeInt8Vector;
        final Method verifySuccess;
        final Method readBool;
        final Method readStringVector;
        final Method releaseTemp;
        final Method release;

        Rpc() throws Exception {
            Class<?> parcelClass = Class.forName("android.os.HwParcel");
            iHwBinderClass = Class.forName("android.os.IHwBinder");
            Class<?> hwBinderClass = Class.forName("android.os.HwBinder");
            parcelCtor = parcelClass.getConstructor();
            getService = hwBinderClass.getMethod("getService", String.class, String.class, boolean.class);
            transact = iHwBinderClass.getMethod("transact", int.class, parcelClass, parcelClass, int.class);
            writeInterfaceToken = parcelClass.getMethod("writeInterfaceToken", String.class);
            writeInt8 = parcelClass.getMethod("writeInt8", byte.class);
            writeInt32 = parcelClass.getMethod("writeInt32", int.class);
            writeInt8Vector = parcelClass.getMethod("writeInt8Vector", ArrayList.class);
            verifySuccess = parcelClass.getMethod("verifySuccess");
            readBool = parcelClass.getMethod("readBool");
            readStringVector = parcelClass.getMethod("readStringVector");
            releaseTemp = parcelClass.getMethod("releaseTemporaryStorage");
            release = parcelClass.getMethod("release");
        }
    }

    private FawHudCallBridge() {}

    public static void start(Context context) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        if (app == null) return;
        boolean qisi = false;
        boolean enabled = false;
        try {
            qisi = QisiClusterBridge.available(app);
        } catch (Throwable ignored) {}
        try {
            // 3090/3092 博泰 Qisi 版 isHs5SosCapable 也为 true，必须优先走 Qisi HUD 来电通道；
            // 仅非 Qisi 的东软 3110/3090 走 IRpcControl (cmd=1882)。
            enabled = !qisi && Hs5FirmwareCheck.detect(app).isHs5SosCapable;
        } catch (Throwable ignored) {}
        if (qisi) {
            try { QisiHudBridge.start(app); } catch (Throwable ignored) {}
        }
        synchronized (LOCK) {
            appCtx = app;
            hs5Enabled = enabled;
            qisiCallEnabled = qisi;
            activeCalls.clear();
            lastDisplayedLabel = null;
            latestRetryTarget = null;
            activeHudTelStatus = 1;
            activeHudRawNumber = "";
            retryDirty = false;
            if (!enabled && !qisi) {
                return;
            }
            if (worker == null) {
                worker = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "CarUp-HudCall");
                    t.setDaemon(true);
                    return t;
                });
            }
            if (retryScheduler == null) {
                retryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "CarUp-HudRetry");
                    t.setDaemon(true);
                    return t;
                });
            }
            if (enabled) {
                SharedPreferences sp = app.getSharedPreferences(PREFS, 0);
                int saved = sp.getInt(KEY_PENDING_LEN, -1);
                pendingLength = (saved >= 0 && saved < 73) ? saved : -1;
                if (pendingLength >= 0) {
                    submitClearAndUpdate(null);
                }
            }
        }
    }

    public static void stop() {
        ExecutorService exec;
        java.util.concurrent.ScheduledExecutorService sched;
        boolean needClear;
        synchronized (LOCK) {
            hs5Enabled = false;
            qisiCallEnabled = false;
            activeCalls.clear();
            lastDisplayedLabel = null;
            latestRetryTarget = null;
            retryDirty = false;
            cancelHidlRetryLocked();
            needClear = (pendingLength >= 0 && appCtx != null);
            exec = worker;
            sched = retryScheduler;
            retryScheduler = null;
            if (!needClear) {
                worker = null;
            }
        }
        if (sched != null) {
            try { sched.shutdownNow(); } catch (Throwable ignored) {}
        }
        if (exec != null) {
            if (needClear) {
                try {
                    exec.execute(() -> {
                        try {
                            syncDisplayLocked(null);
                        } catch (Throwable ignored) {
                        } finally {
                            synchronized (LOCK) {
                                rpcService = null;
                                if (worker == exec) {
                                    worker = null;
                                }
                            }
                            exec.shutdown();
                        }
                    });
                    return;
                } catch (Throwable ignored) {}
            }
            synchronized (LOCK) {
                rpcService = null;
                if (worker == exec) {
                    worker = null;
                }
            }
            exec.shutdown();
        }
    }

    public static void onSessionReset() {
        final ExecutorService exec;
        final boolean clearHs5;
        final boolean clearQisi;
        synchronized (LOCK) {
            activeCalls.clear();
            lastDisplayedLabel = null;
            latestRetryTarget = null;
            retryDirty = false;
            cancelHidlRetryLocked();
            clearHs5 = hs5Enabled && pendingLength >= 0;
            clearQisi = qisiCallEnabled;
            exec = worker;
        }
        if (exec == null || (!clearHs5 && !clearQisi)) {
            return;
        }
        try {
            exec.execute(() -> {
                if (clearQisi) {
                    syncQisiCall(null);
                }
                if (clearHs5) {
                    syncDisplayLocked(null);
                }
            });
        } catch (Throwable ignored) {}
    }

    public static void onFrame(int messageId, byte[] payload) {
        if (messageId != MSG_CALL_STATE_UPDATE || payload == null || payload.length == 0) {
            return;
        }
        final ExecutorService exec;
        synchronized (LOCK) {
            if (!hs5Enabled && !qisiCallEnabled) {
                // 非车机仍需维护 activeCalls 供方控按键查询，仅在未 start 时跳过
                if (appCtx == null) {
                    return;
                }
            }
            exec = worker;
        }
        if (exec == null) {
            return;
        }
        final byte[] copy = payload.clone();
        try {
            exec.execute(() -> handleCallPayload(copy));
        } catch (Throwable ignored) {}
    }

    /**
     * 设置页切换「来电同步到原车 HUD」开关时立即生效：
     * - 关闭：立即清 HUD 屏幕并停 2s 重发，不清空 activeCalls（方控接听/挂断不受影响）；
     * - 打开：若当前正有来电/通话，立即补推到 HUD。
     */
    public static void onHudCallForwardingChanged(boolean enabled) {
        final ExecutorService exec;
        final boolean doHs5;
        final boolean doQisi;
        final String labelToShow;
        final CallEntry qisiEntry;
        synchronized (LOCK) {
            doHs5 = hs5Enabled;
            doQisi = qisiCallEnabled;
            exec = worker;
            if (!enabled) {
                lastDisplayedLabel = null;
                latestRetryTarget = null;
                retryDirty = false;
                cancelHidlRetryLocked();
                labelToShow = null;
                qisiEntry = null;
            } else {
                qisiEntry = selectHighestPriorityEntry();
                labelToShow = selectHighestPriorityLabel();
                activeHudTelStatus = toHudTelStatus(qisiEntry);
                activeHudRawNumber = qisiEntry != null && qisiEntry.remoteId != null ? qisiEntry.remoteId : "";
            }
        }
        if (exec == null || (!doHs5 && !doQisi)) {
            return;
        }
        try {
            exec.execute(() -> {
                if (doQisi) {
                    syncQisiCall(enabled ? qisiEntry : null);
                }
                if (doHs5) {
                    syncDisplayLocked(enabled ? labelToShow : null);
                }
            });
        } catch (Throwable ignored) {}
    }

    /**
     * 上车一键测试 HUD 来电显示（推送 3 秒测试文本后自动清屏，并通过回调回报实际通道与结果）。
     */
    public static void runHudCallTest(Context context, TestCallback callback) {
        if (context == null) {
            if (callback != null) callback.onResult("✗ 无法执行测试：上下文不可用");
            return;
        }
        final Context app = context.getApplicationContext();
        if (app == null) {
            if (callback != null) callback.onResult("✗ 无法执行测试：上下文不可用");
            return;
        }
        Thread t = new Thread(() -> {
            String msg;
            try {
                boolean qisi = QisiClusterBridge.available(app);
                boolean sos = Hs5FirmwareCheck.detect(app).isHs5SosCapable;
                if (qisi) {
                    QisiHudBridge.start(app);
                    for (int i = 0; i < 10 && !QisiHudBridge.isConnected(); i++) {
                        try { Thread.sleep(50L); } catch (InterruptedException ignored) { break; }
                    }
                    boolean stOk = QisiHudBridge.setIncomeTelStatus(1);
                    boolean infoOk = QisiHudBridge.sendIncomeTelInfo("测试来电", "10086");
                    boolean clOk = QisiClusterBridge.sendCallInfo(app, 0, "测试来电", 0, "10086", 1);
                    if (stOk || infoOk) {
                        msg = "✓ 已通过博泰 Qisi 通道发送 3 秒测试来电（状态=" + stOk + "，文本=" + infoOk
                                + "），请看挡风玻璃 HUD";
                        scheduleTestClear(app, true);
                    } else {
                        msg = "✗ 博泰 Qisi HUD 接口未返回成功（服务已连=" + QisiHudBridge.isConnected()
                                + "，状态=" + stOk + "，文本=" + infoOk + "，仪表=" + clOk + "）";
                    }
                } else if (sos) {
                    String err = sendTestFramesHs5(app);
                    if (err == null) {
                        msg = "✓ 已通过东软 RPC (cmd=1882) 发送 3 秒测试来电，请看挡风玻璃 HUD";
                        scheduleTestClear(app, false);
                    } else {
                        msg = "✗ 东软 RPC (cmd=1882) 发送失败：" + err;
                    }
                } else {
                    msg = "ℹ 当前设备非红旗 HS5 车机（未检测到 Qisi 或 SOS/RPC 通道），无法驱动原车 HUD";
                }
            } catch (Throwable tr) {
                msg = "✗ 测试异常：" + tr.getClass().getSimpleName() + " " + tr.getMessage();
            }
            if (callback != null) {
                callback.onResult(msg);
            }
        }, "CarUp-HudCallTest");
        t.setDaemon(true);
        t.start();
    }

    private static void scheduleTestClear(final Context app, final boolean isQisi) {
        java.util.concurrent.ScheduledExecutorService sched;
        synchronized (LOCK) {
            if (testClearFuture != null) {
                try { testClearFuture.cancel(false); } catch (Throwable ignored) {}
            }
            if (retryScheduler == null || retryScheduler.isShutdown()) {
                retryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "CarUp-HudRetry");
                    t.setDaemon(true);
                    return t;
                });
            }
            sched = retryScheduler;
            testClearFuture = sched.schedule(() -> {
                synchronized (LOCK) {
                    if (!activeCalls.isEmpty()) {
                        return;
                    }
                }
                try {
                    if (isQisi) {
                        QisiHudBridge.setIncomeTelStatus(3);
                        QisiHudBridge.sendIncomeTelInfo("", "");
                        QisiClusterBridge.sendCallInfo(app, 0, "", 0, "", 0);
                    } else {
                        synchronized (FawHudCallBridge.class) {
                            if (pendingLength >= 0 && pendingLength < 73) {
                                sendFrame(frame2(244, 3));
                                sendFrame(frame2(248, pendingLength));
                                savePendingLength(app, -1);
                                pendingLength = -1;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }, 3000L, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    private static synchronized String sendTestFramesHs5(Context app) {
        try {
            if (pendingLength >= 0 && pendingLength < 73) {
                sendFrame(frame2(244, 3));
                sendFrame(frame2(248, pendingLength));
                savePendingLength(app, -1);
                pendingLength = -1;
            }
            sendFrame(frame2(230, 2));
            byte[] nameBytes = sanitizeLabel("测试来电").getBytes(StandardCharsets.UTF_8);
            byte[] numBytes = sanitizeNumberDigits("10086").getBytes(StandardCharsets.UTF_8);
            savePendingLength(app, nameBytes.length);
            pendingLength = nameBytes.length;
            List<byte[]> frames = buildHs5CallFrames(1, nameBytes, numBytes);
            for (byte[] f : frames) {
                sendFrame(f);
            }
            return null;
        } catch (Throwable t) {
            rpcService = null;
            reflection = null;
            String m = t.getMessage();
            return t.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : (": " + m));
        }
    }

    /** 将 iAP2 通话状态转为 3110/3092 原厂 HUD 状态码：1=振铃，2=通话中，3=挂断/空闲。 */
    static int toHudTelStatus(CallEntry entry) {
        if (entry == null) return 3;
        if (entry.status == 2) return 1;
        if (entry.status == 1 || entry.status == 3 || entry.status == 4 || entry.status == 5) return 2;
        return 3;
    }

    public static String sanitizeNumberDigits(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String cleaned = sanitizeCallNumber(raw);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cleaned.length() && sb.length() < 24; i++) {
            char c = cleaned.charAt(i);
            if ((c >= '0' && c <= '9') || c == '+') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 对齐 3110 原厂 Neu_Phone：发齐 244(状态) + 241..243(姓名3片) + 245..247(号码3片) + 248(长度结束帧)。 */
    public static List<byte[]> buildHs5CallFrames(int telStatus, byte[] nameBytes, byte[] numBytes) {
        List<byte[]> frames = new ArrayList<byte[]>();
        frames.add(frame2(244, telStatus));
        for (int chunkIdx = 0; chunkIdx < 3; chunkIdx++) {
            byte[] chunk = new byte[25];
            chunk[0] = (byte) (241 + chunkIdx);
            Arrays.fill(chunk, 1, 25, (byte) 48);
            int offset = chunkIdx * 24;
            if (nameBytes != null && offset < nameBytes.length) {
                int copyLen = Math.min(24, nameBytes.length - offset);
                System.arraycopy(nameBytes, offset, chunk, 1, copyLen);
            }
            frames.add(chunk);
        }
        for (int chunkIdx = 0; chunkIdx < 3; chunkIdx++) {
            byte[] chunk = new byte[25];
            chunk[0] = (byte) (245 + chunkIdx);
            int offset = chunkIdx * 24;
            if (numBytes != null && offset < numBytes.length) {
                int copyLen = Math.min(24, numBytes.length - offset);
                System.arraycopy(numBytes, offset, chunk, 1, copyLen);
            }
            frames.add(chunk);
        }
        byte[] endFrame = new byte[25];
        endFrame[0] = (byte) 248;
        endFrame[1] = (byte) (nameBytes == null ? 0 : Math.min(72, nameBytes.length));
        endFrame[2] = (byte) (numBytes == null ? 0 : Math.min(72, numBytes.length));
        frames.add(endFrame);
        return frames;
    }

    private static void submitClearAndUpdate(final String targetLabel) {
        submit(targetLabel, true);
    }

    /**
     * 2 秒重发（参照实现 df1.java:51 的 scheduleWithFixedDelay → df1.b()）把当前期望文本
     * 原样再写一次，不清屏；v2 改前走 submitClearAndUpdate，通话中 HUD 上的电话文本每 2 秒「清屏 → 重写」一遍。
     * 清屏只留给空标签（含清屏帧发送失败后的重试）与 onSessionReset。
     */
    private static void submitResend(final String targetLabel) {
        submit(targetLabel, resendClearsFirst(targetLabel));
    }

    /** 重发前要不要清屏：目标是空标签（或上次清屏没发成）才清。 */
    static boolean resendClearsFirst(String targetLabel) {
        return targetLabel == null || targetLabel.isEmpty();
    }

    /** 是否先发清屏两帧：屏上有内容（pendingLength >= 0）且这一次要求清屏。 */
    static boolean needsClearFrames(boolean clearFirst, int pendingLength) {
        return clearFirst && pendingLength >= 0;
    }

    private static void submit(final String targetLabel, final boolean clearFirst) {
        ExecutorService exec;
        synchronized (LOCK) {
            exec = worker;
        }
        if (exec == null) return;
        try {
            exec.execute(() -> syncDisplayLocked(targetLabel, clearFirst));
        } catch (Throwable ignored) {}
    }

    private static void handleCallPayload(byte[] payload) {
        String labelToShow;
        boolean doHs5;
        boolean doQisi;
        boolean hudCallAllowed;
        CallEntry qisiEntry = null;
        synchronized (LOCK) {
            doHs5 = hs5Enabled;
            doQisi = qisiCallEnabled;
            if (!parseAndApplyCallUpdate(payload)) {
                return;
            }
            if (!doHs5 && !doQisi) return;
            hudCallAllowed = Hs5DevicePolicy.isHudCallForwardingEnabled(appCtx);
            qisiEntry = selectHighestPriorityEntry();
            labelToShow = hudCallAllowed ? selectHighestPriorityLabel() : null;
            activeHudTelStatus = toHudTelStatus(qisiEntry);
            activeHudRawNumber = qisiEntry != null && qisiEntry.remoteId != null ? qisiEntry.remoteId : "";
            if (!hudCallAllowed) {
                if (lastDisplayedLabel == null && !doQisi) {
                    return;
                }
            } else if (!doQisi && equalsNullable(labelToShow, lastDisplayedLabel)) {
                return;
            }
        }
        IncidentArchiveManager.recordEvent(
                IncidentArchiveManager.CAT_CALL,
                "hud call update qisi=" + doQisi + " hs5=" + doHs5
                        + " allowed=" + hudCallAllowed + " hasLabel=" + (labelToShow != null));
        if (doQisi) {
            syncQisiCall(hudCallAllowed ? qisiEntry : null);
        }
        if (doHs5) {
            syncDisplayLocked(labelToShow);
        }
    }

    private static CallEntry selectHighestPriorityEntry() {
        CallEntry best = null;
        int bestRank = Integer.MAX_VALUE;
        for (CallEntry entry : activeCalls.values()) {
            int rank = statusRank(entry.status);
            if (best == null || rank < bestRank) {
                best = entry;
                bestRank = rank;
            }
        }
        return best;
    }

    private static void syncQisiCall(CallEntry entry) {
        Context ctx = appCtx;
        if (ctx == null) return;
        try {
            if (entry == null) {
                QisiClusterBridge.sendCallInfo(ctx, 0, "", 0, "", 0);
                QisiHudBridge.setIncomeTelStatus(3);
                QisiHudBridge.sendIncomeTelInfo("", "");
            } else {
                int qisiStatus = (entry.status == 2) ? 1 : (entry.status == 4 || entry.status == 1 || entry.status == 3 || entry.status == 5 ? 2 : 0);
                String name = entry.displayName == null ? "" : entry.displayName;
                String phone = entry.remoteId == null ? "" : entry.remoteId;
                QisiClusterBridge.sendCallInfo(ctx, 0, name, 0, phone, qisiStatus);
                int hudStatus = toHudTelStatus(entry);
                QisiHudBridge.setIncomeTelStatus(hudStatus);
                QisiHudBridge.sendIncomeTelInfo(name.isEmpty() ? phone : name, phone);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean parseAndApplyCallUpdate(byte[] data) {
        String remoteId = null;
        String displayName = null;
        Integer status = null;
        String callUuid = null;

        int off = 0;
        while (off + 4 <= data.length) {
            int paramLen = ((data[off] & 0xFF) << 8) | (data[off + 1] & 0xFF);
            int paramId = ((data[off + 2] & 0xFF) << 8) | (data[off + 3] & 0xFF);
            if (paramLen < 4 || off + paramLen > data.length) {
                break;
            }
            int vOff = off + 4;
            int vLen = paramLen - 4;
            if (paramId == 0) {
                remoteId = decodeUtf8Trimmed(data, vOff, vLen);
            } else if (paramId == 1) {
                displayName = decodeUtf8Trimmed(data, vOff, vLen);
            } else if (paramId == 2 && vLen >= 1) {
                status = Integer.valueOf(data[vOff] & 0xFF);
            } else if (paramId == 4) {
                callUuid = decodeUtf8Trimmed(data, vOff, vLen);
            }
            off += paramLen;
        }

        if (status == null) return false;
        int st = status.intValue();
        if (st < 0 || st >= 7) return false;

        String remoteKey = (remoteId != null && !remoteId.isEmpty())
                ? resolveExistingRemoteKey(remoteId)
                : null;

        String key;
        if (callUuid != null && !callUuid.isEmpty()) {
            key = "u:" + callUuid;
        } else if (remoteKey != null) {
            key = remoteKey;
        } else {
            if (activeCalls.isEmpty()) return false;
            key = activeCalls.keySet().iterator().next();
        }

        if (!activeCalls.containsKey(key) && remoteKey != null && remoteKey.startsWith("r:")
                && activeCalls.containsKey(remoteKey)) {
            CallEntry moved = activeCalls.remove(remoteKey);
            if (moved != null) {
                activeCalls.put(key, moved);
            }
        }

        if (st == 0 || st == 6) {
            activeCalls.remove(key);
        } else {
            if (!activeCalls.containsKey(key) && activeCalls.size() >= 8) {
                return false;
            }
            CallEntry prev = activeCalls.get(key);
            String finalName = displayName != null ? displayName : (prev != null ? prev.displayName : "");
            String finalRemote = remoteId != null ? remoteId : (prev != null ? prev.remoteId : "");
            activeCalls.put(key, new CallEntry(st, finalName, finalRemote));
        }
        return true;
    }

    private static String resolveExistingRemoteKey(String remoteId) {
        for (Map.Entry<String, CallEntry> e : activeCalls.entrySet()) {
            if (remoteId.equals(e.getValue().remoteId)) {
                return e.getKey();
            }
        }
        return "r:" + remoteId;
    }

    private static int statusRank(int status) {
        if (status == 2) return 0; // ringing
        if (status == 4) return 1; // active
        if (status == 5) return 2; // dialing
        return 3;
    }

    private static String selectHighestPriorityLabel() {
        CallEntry best = null;
        int bestRank = Integer.MAX_VALUE;
        for (CallEntry entry : activeCalls.values()) {
            int rank = statusRank(entry.status);
            if (best == null || rank < bestRank) {
                best = entry;
                bestRank = rank;
            }
        }
        if (best == null) return null;
        String label = !best.displayName.isEmpty() ? best.displayName : best.remoteId;
        if (label == null || label.isEmpty()) {
            label = "未知来电";
        }
        return label;
    }

    /** 供方控拦截模块查询当前是否有来电响铃（iAP2 status=2）。 */
    public static boolean hasRingingCall() {
        synchronized (LOCK) {
            for (CallEntry e : activeCalls.values()) {
                if (e != null && e.status == 2) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 供方控拦截模块查询当前是否处于去电/通话中/保持（iAP2 status=1/3/4/5）。 */
    public static boolean hasActiveOrDialingCall() {
        synchronized (LOCK) {
            for (CallEntry e : activeCalls.values()) {
                if (e != null && (e.status == 1 || e.status == 3 || e.status == 4 || e.status == 5)) {
                    return true;
                }
            }
            return false;
        }
    }

    public static int primaryCallState() {
        synchronized (LOCK) {
            if (hasRingingCall()) {
                return 2;
            }
            for (CallEntry e : activeCalls.values()) {
                if (e != null && e.status > 0) {
                    return e.status;
                }
            }
            return 0;
        }
    }

    public static String sanitizeCallNumber(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (!Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT) {
                sb.appendCodePoint(cp);
            }
            i += charCount;
        }
        String trimmed = sb.toString().trim();
        if (trimmed.regionMatches(true, 0, "tel:", 0, 4)) {
            trimmed = trimmed.substring(4).trim();
        }
        StringBuilder stripped = new StringBuilder();
        boolean phoneLike = !trimmed.isEmpty();
        boolean hasDigit = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= '0' && c <= '9') {
                stripped.append(c);
                hasDigit = true;
            } else if (c == '+') {
                stripped.append(c);
            } else if (c != '-' && c != '(' && c != ')' && c != ' ') {
                phoneLike = false;
                break;
            }
        }
        if (phoneLike && hasDigit) {
            return stripped.toString();
        }
        return trimmed;
    }

    private static String sanitizeLabel(String raw) {
        String trimmed = sanitizeCallNumber(raw);
        boolean allDigits = !trimmed.isEmpty();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if ((c < '0' || c > '9') && c != '+') {
                allDigits = false;
                break;
            }
        }
        int limit = allDigits ? 12 : 7;
        StringBuilder limited = new StringBuilder();
        int count = 0;
        for (int i = 0; i < trimmed.length() && count < limit; ) {
            int cp = trimmed.codePointAt(i);
            byte[] candidate = (limited.toString() + new String(Character.toChars(cp))).getBytes(StandardCharsets.UTF_8);
            if (candidate.length > 72) {
                break;
            }
            limited.appendCodePoint(cp);
            count++;
            i += Character.charCount(cp);
        }
        return limited.toString();
    }

    private static synchronized void syncDisplayLocked(String rawLabel) {
        syncDisplayLocked(rawLabel, true);
    }

    /** clearFirst=false 是 2 秒重发：屏上内容不动，按同一长度整段重写（见 submitResend）。 */
    private static synchronized void syncDisplayLocked(String rawLabel, boolean clearFirst) {
        Context ctx = appCtx;
        if (ctx == null) return;
        try {
            if (needsClearFrames(clearFirst, pendingLength)) {
                int clearLen = pendingLength;
                if (clearLen < 73) {
                    sendFrame(frame2(244, 3));
                    sendFrame(frame2(248, clearLen));
                }
                savePendingLength(ctx, -1);
                pendingLength = -1;
            }
            if (rawLabel == null || rawLabel.isEmpty()) {
                lastDisplayedLabel = null;
                latestRetryTarget = null;
                retryDirty = false;
                cancelHidlRetryLocked();
                return;
            }
            sendFrame(frame2(230, 2));
            String sanitized = sanitizeLabel(rawLabel);
            byte[] bytes = sanitized.getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length > 72) {
                lastDisplayedLabel = null;
                return;
            }
            savePendingLength(ctx, bytes.length);
            pendingLength = bytes.length;

            int telStatus = activeHudTelStatus;
            if (telStatus != 1 && telStatus != 2) {
                telStatus = 1;
            }
            byte[] numBytes = sanitizeNumberDigits(activeHudRawNumber).getBytes(StandardCharsets.UTF_8);
            List<byte[]> frames = buildHs5CallFrames(telStatus, bytes, numBytes);
            for (byte[] f : frames) {
                sendFrame(f);
            }
            lastDisplayedLabel = rawLabel;
            latestRetryTarget = rawLabel;
            retryDirty = false;
            scheduleHidlRetryLocked();
            Log.i(TAG, "HUD call display updated len=" + bytes.length);
        } catch (Throwable t) {
            rpcService = null;
            reflection = null;
            latestRetryTarget = rawLabel;
            retryDirty = true;
            scheduleHidlRetryLocked();
            long now = System.nanoTime() / 1000000L;
            if (lastErrorLogMs == 0L || now - lastErrorLogMs >= 30000L) {
                lastErrorLogMs = now;
                Log.w(TAG, "HUD telephone HIDL unavailable: " + t.getClass().getSimpleName()
                        + " " + t.getMessage());
            }
        }
    }

    private static void scheduleHidlRetryLocked() {
        boolean hasActive = latestRetryTarget != null && !latestRetryTarget.isEmpty();
        if (!hs5Enabled || (!retryDirty && !hasActive) || retryScheduler == null || retryScheduler.isShutdown()) {
            return;
        }
        if (retryFuture != null && !retryFuture.isDone()) {
            return;
        }
        retryFuture = retryScheduler.scheduleWithFixedDelay(() -> {
            final String target;
            final boolean shouldRun;
            synchronized (LOCK) {
                boolean active = latestRetryTarget != null && !latestRetryTarget.isEmpty();
                shouldRun = hs5Enabled && (retryDirty || active);
                target = latestRetryTarget;
            }
            if (!shouldRun) {
                synchronized (LOCK) {
                    cancelHidlRetryLocked();
                }
                return;
            }
            submitResend(target);
        }, 2000L, 2000L, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static void cancelHidlRetryLocked() {
        if (retryFuture != null) {
            try { retryFuture.cancel(false); } catch (Throwable ignored) {}
            retryFuture = null;
        }
    }

    private static void savePendingLength(Context ctx, int len) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, 0);
            if (len < 0) {
                sp.edit().remove(KEY_PENDING_LEN).commit();
            } else {
                sp.edit().putInt(KEY_PENDING_LEN, len).commit();
            }
        } catch (Throwable ignored) {}
    }

    private static byte[] frame2(int subcode, int arg) {
        byte[] buf = new byte[25];
        buf[0] = (byte) subcode;
        buf[1] = (byte) arg;
        return buf;
    }

    private static void sendFrame(byte[] payload) throws Exception {
        if (payload == null || payload.length != 25) {
            throw new IllegalArgumentException("invalid HUD frame length");
        }
        int sub = payload[0] & 0xFF;
        if (sub != 230 && (sub < 241 || sub > 248)) {
            throw new IllegalArgumentException("invalid HUD subcode=" + sub);
        }
        ensureRpcService();
        Object ok = invokeRpc(rpcService, RPC_TX_SEND, RPC_DESCRIPTOR, payload, reflection.readBool);
        if (!Boolean.TRUE.equals(ok)) {
            throw new IllegalStateException("HUD telephone RPC rejected subcode=" + sub);
        }
    }

    private static void ensureRpcService() throws Exception {
        if (rpcService != null && reflection != null) {
            return;
        }
        Rpc r = new Rpc();
        Object svc = r.getService.invoke(null, RPC_DESCRIPTOR, "default", Boolean.FALSE);
        if (svc == null || !r.iHwBinderClass.isInstance(svc)) {
            throw new IllegalStateException("IRpcControl service unavailable");
        }
        reflection = r;
        Object chain = invokeRpc(svc, IBASE_TX_INTERFACE_CHAIN, IBASE_DESCRIPTOR, null, r.readStringVector);
        if (!(chain instanceof List) || !((List<?>) chain).contains(RPC_DESCRIPTOR)) {
            throw new IllegalStateException("IRpcControl interface mismatch");
        }
        rpcService = svc;
    }

    private static Object invokeRpc(Object service, int tx, String iface, byte[] payload, Method readMethod)
            throws Exception {
        Rpc r = reflection;
        Object req = null;
        Object reply = null;
        try {
            req = r.parcelCtor.newInstance();
            reply = r.parcelCtor.newInstance();
            r.writeInterfaceToken.invoke(req, iface);
            if (payload != null) {
                r.writeInt8.invoke(req, (byte) 0);
                r.writeInt32.invoke(req, RPC_CMD_TELEPHONE);
                ArrayList<Byte> vec = new ArrayList<Byte>(payload.length);
                for (byte b : payload) {
                    vec.add(Byte.valueOf(b));
                }
                r.writeInt8Vector.invoke(req, vec);
            }
            r.transact.invoke(service, tx, req, reply, 0);
            r.verifySuccess.invoke(reply);
            return readMethod.invoke(reply);
        } finally {
            if (req != null) {
                try { r.releaseTemp.invoke(req); } catch (Throwable ignored) {}
                try { r.release.invoke(req); } catch (Throwable ignored) {}
            }
            if (reply != null) {
                try { r.release.invoke(reply); } catch (Throwable ignored) {}
            }
        }
    }

    private static String decodeUtf8Trimmed(byte[] buf, int off, int len) {
        if (len <= 0) return "";
        int end = off + len;
        while (end > off && buf[end - 1] == 0) {
            end--;
        }
        return new String(buf, off, end - off, StandardCharsets.UTF_8).trim();
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
