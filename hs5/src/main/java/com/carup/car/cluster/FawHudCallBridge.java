package com.carup.car.cluster;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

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
    private static boolean retryDirty = false;
    private static long lastErrorLogMs = 0L;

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
        boolean enabled = false;
        boolean qisi = false;
        try {
            enabled = Hs5FirmwareCheck.detect(app).isHs5SosCapable;
        } catch (Throwable ignored) {}
        try {
            qisi = !enabled && QisiClusterBridge.available(app);
        } catch (Throwable ignored) {}
        synchronized (LOCK) {
            appCtx = app;
            hs5Enabled = enabled;
            qisiCallEnabled = qisi;
            activeCalls.clear();
            lastDisplayedLabel = null;
            latestRetryTarget = null;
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
            if (enabled && retryScheduler == null) {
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
        final boolean enabled;
        final ExecutorService exec;
        synchronized (LOCK) {
            enabled = hs5Enabled || qisiCallEnabled;
            exec = worker;
        }
        if (!enabled || exec == null) {
            return;
        }
        final byte[] copy = payload.clone();
        try {
            exec.execute(() -> handleCallPayload(copy));
        } catch (Throwable ignored) {}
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
        CallEntry qisiEntry = null;
        synchronized (LOCK) {
            doHs5 = hs5Enabled;
            doQisi = qisiCallEnabled;
            if (!doHs5 && !doQisi) return;
            if (!parseAndApplyCallUpdate(payload)) {
                return;
            }
            labelToShow = selectHighestPriorityLabel();
            if (doQisi) {
                qisiEntry = selectHighestPriorityEntry();
            }
            if (!doQisi && equalsNullable(labelToShow, lastDisplayedLabel)) {
                return;
            }
        }
        IncidentArchiveManager.recordEvent(
                IncidentArchiveManager.CAT_CALL,
                "hud call update qisi=" + doQisi + " hs5=" + doHs5 + " hasLabel=" + (labelToShow != null));
        if (doQisi) {
            syncQisiCall(qisiEntry);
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
            } else {
                int qisiStatus = (entry.status == 2) ? 1 : (entry.status == 4 || entry.status == 1 || entry.status == 3 || entry.status == 5 ? 2 : 0);
                QisiClusterBridge.sendCallInfo(ctx, 0,
                        entry.displayName == null ? "" : entry.displayName,
                        0,
                        entry.remoteId == null ? "" : entry.remoteId,
                        qisiStatus);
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

            List<byte[]> frames = new ArrayList<byte[]>();
            frames.add(frame2(244, 1));
            int chunkIdx = 0;
            for (int offset = 0; offset < bytes.length; offset += 24) {
                byte[] chunk = new byte[25];
                chunk[0] = (byte) (241 + chunkIdx);
                Arrays.fill(chunk, 1, 25, (byte) 48);
                int copyLen = Math.min(24, bytes.length - offset);
                System.arraycopy(bytes, offset, chunk, 1, copyLen);
                frames.add(chunk);
                chunkIdx++;
            }
            frames.add(frame2(245, 0));
            frames.add(frame2(248, bytes.length));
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
        if (sub != 230 && sub != 241 && sub != 242 && sub != 243
                && sub != 244 && sub != 245 && sub != 248) {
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
