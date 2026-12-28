package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 22 款 HS5（3090 / 3092 / 3110）原车收音机控制桥（PATEO_RadioApp / IRadioCommand）。
 *
 * <p>服务与事务码严格对齐本车固件 {@code PATEO_RadioApp.apk}（{@code exported="true"}、零权限限制）：
 * <ul>
 *   <li>服务：{@code com.faw.hqzl3.radioapp.service/.RadioService}（Action {@code com.faw.hqzl3.radio.RadioService}）</li>
 *   <li>接口描述符：{@code com.faw.hqzl3.radioapp.common.core.IRadioCommand}</li>
 *   <li>读：28=getBand()（1=FM, 0=AM）、29=getFrequencyKhz()、40=getAMChannelInfoList()、
 *       41=getFMChannelInfoList()、63=getLocalRadioPlayState()（3=播放中）、21=isRadioPlaying()</li>
 *   <li>写：206=playRadioByBandAndFrequency(actionSourceType, band, freqKhz)、
 *       54=turnOnLocalRadio()、55=turnOffLocalRadio()、
 *       51=playNextLocalRadio(actionSourceType)、50=playPrevLocalRadio(actionSourceType)</li>
 * </ul>
 * 仅在未接入 Qisi 3212 适配服务的 22 款车机启用；3212 仍优先走 {@link QisiRadioBridge} 原生 Qisi 路径。
 */
public final class HqRadioBridge {
    private static final String TAG = "CARUP-HQ-RADIO";
    public static final String SOURCE_HQ = "hq";

    static final String SERVICE_PACKAGE = "com.faw.hqzl3.radioapp.service";
    static final String SERVICE_CLASS = "com.faw.hqzl3.radioapp.service.RadioService";
    static final String SERVICE_ACTION = "com.faw.hqzl3.radio.RadioService";
    static final String DESCRIPTOR = "com.faw.hqzl3.radioapp.common.core.IRadioCommand";

    static final int TX_IS_RADIO_PLAYING = 0x15;          // 21 -> byte (0/1)
    static final int TX_GET_BAND = 0x1c;                  // 28 -> byte (1=FM, 0=AM)
    static final int TX_GET_FREQUENCY_KHZ = 0x1d;         // 29 -> int
    static final int TX_GET_AM_CHANNELS = 0x28;           // 40 -> TypedList<ChannelInfo>
    static final int TX_GET_FM_CHANNELS = 0x29;           // 41 -> TypedList<ChannelInfo>
    static final int TX_PLAY_PREV_LOCAL = 0x32;           // 50 (int actionSourceType)
    static final int TX_PLAY_NEXT_LOCAL = 0x33;           // 51 (int actionSourceType)
    static final int TX_TURN_ON_LOCAL = 0x36;             // 54 ()
    static final int TX_TURN_OFF_LOCAL = 0x37;            // 55 ()
    static final int TX_GET_LOCAL_PLAY_STATE = 0x3f;      // 63 -> byte (3=PLAYING)
    static final int TX_PLAY_BY_BAND_FREQ = 0xce;         // 206 (int src, byte band, int freqKhz)

    /** LocalRadioManager.isLocalRadioPlaying(): mPlayState == 3。 */
    static final byte PLAY_STATE_PLAYING = 3;
    private static final int ACTION_SOURCE_APP = 0;
    private static final int MAX_STATIONS = 256;
    private static final long LIST_REFRESH_INTERVAL_MS = 5_000L;

    /** 可替换底层事务通道，供 JVM 单测验证所有事务码与 Parcel 协议。 */
    interface Transport {
        boolean isAvailable();
        byte readBand();
        int readFrequencyKhz();
        byte readLocalPlayState();
        List<QisiRadioBridge.Station> readChannels(int tx);
        boolean playByBandAndFrequency(int actionSource, byte band, int khz);
        boolean turnOnLocal();
        boolean turnOffLocal();
        boolean playNextLocal(int actionSource);
        boolean playPrevLocal(int actionSource);
    }

    private static final HqRadioBridge INSTANCE = new HqRadioBridge();

    public static HqRadioBridge get() {
        return INSTANCE;
    }

    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, QisiRadioBridge.Station> stationCache = new LinkedHashMap<>();
    private volatile IBinder remote;
    private boolean binding;
    private Context app;
    private volatile String lastError = "";
    private volatile long lastListFetchMs = 0L;
    private volatile Transport testTransport;

    private final Transport binderTransport = new Transport() {
        @Override
        public boolean isAvailable() {
            IBinder b = remote;
            return b != null && b.isBinderAlive();
        }

        @Override
        public byte readBand() {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return -1;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (!b.transact(TX_GET_BAND, data, reply, 0)) return -1;
                reply.readException();
                return reply.dataAvail() >= 1 ? reply.readByte() : -1;
            } catch (Throwable ignored) {
                return -1;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public int readFrequencyKhz() {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return -1;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (!b.transact(TX_GET_FREQUENCY_KHZ, data, reply, 0)) return -1;
                reply.readException();
                return reply.dataAvail() >= 4 ? reply.readInt() : -1;
            } catch (Throwable ignored) {
                return -1;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public byte readLocalPlayState() {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return -1;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (!b.transact(TX_GET_LOCAL_PLAY_STATE, data, reply, 0)) return -1;
                reply.readException();
                return reply.dataAvail() >= 1 ? reply.readByte() : -1;
            } catch (Throwable ignored) {
                return -1;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public List<QisiRadioBridge.Station> readChannels(int tx) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return Collections.emptyList();
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (!b.transact(tx, data, reply, 0)) return Collections.emptyList();
                reply.readException();
                return readChannelTypedList(reply);
            } catch (Throwable ignored) {
                return Collections.emptyList();
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean playByBandAndFrequency(int actionSource, byte band, int khz) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(actionSource);
                data.writeByte(band);
                data.writeInt(khz);
                if (!b.transact(TX_PLAY_BY_BAND_FREQ, data, reply, 0)) return false;
                reply.readException();
                return true;
            } catch (Throwable ignored) {
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean turnOnLocal() {
            return transactVoidNoArg(TX_TURN_ON_LOCAL);
        }

        @Override
        public boolean turnOffLocal() {
            return transactVoidNoArg(TX_TURN_OFF_LOCAL);
        }

        @Override
        public boolean playNextLocal(int actionSource) {
            return transactVoidInt(TX_PLAY_NEXT_LOCAL, actionSource);
        }

        @Override
        public boolean playPrevLocal(int actionSource) {
            return transactVoidInt(TX_PLAY_PREV_LOCAL, actionSource);
        }

        private boolean transactVoidNoArg(int tx) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (!b.transact(tx, data, reply, 0)) return false;
                reply.readException();
                return true;
            } catch (Throwable ignored) {
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        private boolean transactVoidInt(int tx, int arg) {
            IBinder b = remote;
            if (b == null || !b.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(arg);
                if (!b.transact(tx, data, reply, 0)) return false;
                reply.readException();
                return true;
            } catch (Throwable ignored) {
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
    };

    private HqRadioBridge() {
    }

    /** 按 ChannelInfo.writeToParcel 精确顺序解包 Parcel.writeTypedList，无需依赖系统类。 */
    static List<QisiRadioBridge.Station> readChannelTypedList(Parcel reply) {
        if (reply == null || reply.dataAvail() < 4) {
            return Collections.emptyList();
        }
        int count = reply.readInt();
        if (count <= 0) {
            return Collections.emptyList();
        }
        int safeCount = Math.min(count, MAX_STATIONS);
        List<QisiRadioBridge.Station> out = new ArrayList<>(safeCount);
        for (int i = 0; i < count; i++) {
            if (reply.dataAvail() < 4) break;
            int present = reply.readInt();
            if (present == 0) continue;
            byte band = reply.readByte();
            int freqKhz = reply.readInt();
            String chineseName = reply.readString();
            reply.readByte();   // favoriteState
            reply.readString(); // sid
            reply.readLong();   // updateTime
            if (out.size() < MAX_STATIONS && isValidBandFreq(band, freqKhz)) {
                String cleanName = chineseName == null ? "" : chineseName.trim();
                if (cleanName.length() > 128) cleanName = cleanName.substring(0, 128);
                out.add(new QisiRadioBridge.Station(band, freqKhz, cleanName, ""));
            }
        }
        return out;
    }

    void setTransportForTest(Transport transport) {
        synchronized (lock) {
            testTransport = transport;
            stationCache.clear();
            lastListFetchMs = 0L;
            lastError = "";
        }
    }

    private Transport activeTransport() {
        Transport t = testTransport;
        return t != null ? t : binderTransport;
    }

    public void start(Context context) {
        if (context == null) return;
        Context application = context.getApplicationContext();
        if (application == null) return;
        synchronized (lock) {
            app = application;
        }
        ensureBind(application);
    }

    public void stop() {
        final Context context;
        synchronized (lock) {
            context = app;
            app = null;
            remote = null;
            binding = false;
            stationCache.clear();
            lastListFetchMs = 0L;
            lastError = "";
        }
        if (context == null) return;
        main.post(() -> {
            try {
                context.unbindService(connection);
            } catch (RuntimeException ignored) {
            }
        });
    }

    public boolean isAvailable() {
        return activeTransport().isAvailable();
    }

    private void ensureBind(Context ctx) {
        if (ctx == null || testTransport != null) return;
        synchronized (lock) {
            if (remote != null && remote.isBinderAlive()) return;
            if (binding) return;
            binding = true;
            if (app == null) app = ctx.getApplicationContext();
        }
        final Context target = ctx.getApplicationContext();
        main.post(() -> {
            try {
                Intent intent = new Intent(SERVICE_ACTION);
                intent.setComponent(new ComponentName(SERVICE_PACKAGE, SERVICE_CLASS));
                boolean ok = target.bindService(intent, connection, Context.BIND_AUTO_CREATE);
                if (!ok) {
                    synchronized (lock) {
                        binding = false;
                    }
                }
            } catch (Throwable ignored) {
                synchronized (lock) {
                    binding = false;
                }
            }
        });
    }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            synchronized (lock) {
                remote = service;
                binding = false;
                lastListFetchMs = 0L;
                lastError = "";
            }
            Log.i(TAG, "PATEO_RadioApp RadioService connected");
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (lock) {
                remote = null;
                binding = false;
                stationCache.clear();
                lastListFetchMs = 0L;
            }
            Log.i(TAG, "PATEO_RadioApp RadioService disconnected");
        }

        @Override
        public void onBindingDied(ComponentName name) {
            synchronized (lock) {
                remote = null;
                binding = false;
                stationCache.clear();
                lastListFetchMs = 0L;
            }
        }
    };

    /** 读取 22 款原车 FM/AM 快照（供 QisiRadioBridge 在无 Qisi 服务时无缝回退）。 */
    public QisiRadioBridge.Snapshot snapshot() {
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            return new QisiRadioBridge.Snapshot(
                    false, false, null,
                    Collections.<QisiRadioBridge.Station>emptyList(),
                    QisiRadioBridge.ERROR_NOT_CONNECTED, SOURCE_HQ,
                    Collections.<String, String>emptyMap(), 0);
        }
        refreshStationsIfNeeded(t, false);
        byte band = t.readBand();
        int freqKhz = t.readFrequencyKhz();
        byte playState = t.readLocalPlayState();
        boolean playing = (playState == PLAY_STATE_PLAYING);

        QisiRadioBridge.Station current = null;
        List<QisiRadioBridge.Station> stations;
        synchronized (lock) {
            if (isValidBandFreq(band, freqKhz)) {
                String curId = stationId(band, freqKhz);
                QisiRadioBridge.Station known = stationCache.get(curId);
                if (known != null) {
                    current = known;
                } else {
                    current = new QisiRadioBridge.Station(band, freqKhz, "", "");
                    stationCache.put(curId, current);
                    trimStationCacheLocked();
                }
            }
            stations = new ArrayList<>(stationCache.values());
        }
        return new QisiRadioBridge.Snapshot(
                true, playing, current,
                Collections.unmodifiableList(stations),
                lastError == null ? "" : lastError,
                SOURCE_HQ,
                Collections.<String, String>emptyMap(),
                1);
    }

    public boolean play(int band, int khz) {
        return tune(band, khz);
    }

    public boolean playCurrent() {
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            lastError = QisiRadioBridge.ERROR_NOT_CONNECTED;
            return false;
        }
        byte band = t.readBand();
        int freqKhz = t.readFrequencyKhz();
        boolean ok;
        if (isValidBandFreq(band, freqKhz)) {
            ok = t.playByBandAndFrequency(ACTION_SOURCE_APP, band, freqKhz);
        } else {
            ok = t.turnOnLocal();
        }
        lastError = ok ? "" : QisiRadioBridge.ERROR_COMMAND_REJECTED;
        if (ok) invalidateListCache();
        Log.i(TAG, "HQ radio playCurrent band=" + band + " khz=" + freqKhz + " ok=" + ok);
        return ok;
    }

    public boolean pause() {
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            lastError = QisiRadioBridge.ERROR_NOT_CONNECTED;
            return false;
        }
        boolean ok = t.turnOffLocal();
        lastError = ok ? "" : QisiRadioBridge.ERROR_COMMAND_REJECTED;
        Log.i(TAG, "HQ radio pause (turnOffLocalRadio) ok=" + ok);
        return ok;
    }

    public boolean tune(int band, int khz) {
        if (!isValidBandFreq(band, khz)) {
            lastError = QisiRadioBridge.ERROR_COMMAND_REJECTED;
            return false;
        }
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            lastError = QisiRadioBridge.ERROR_NOT_CONNECTED;
            return false;
        }
        boolean ok = t.playByBandAndFrequency(ACTION_SOURCE_APP, (byte) band, khz);
        lastError = ok ? "" : QisiRadioBridge.ERROR_COMMAND_REJECTED;
        if (ok) invalidateListCache();
        Log.i(TAG, "HQ radio tune band=" + band + " khz=" + khz + " ok=" + ok);
        return ok;
    }

    public boolean tuneByIdentifier(String identifier) {
        if (identifier == null || identifier.trim().isEmpty()) {
            lastError = QisiRadioBridge.ERROR_NO_STATIONS;
            return false;
        }
        QisiRadioBridge.Station target;
        synchronized (lock) {
            target = stationCache.get(identifier);
        }
        if (target != null) {
            return tune(target.band, target.khz);
        }
        // 支持直接解析 "qisi:fm:94200" / "qisi:am:639" 格式，防止缓存尚未刷新时选台失败
        String[] parts = identifier.trim().split(":");
        if (parts.length == 3) {
            int band = "fm".equalsIgnoreCase(parts[1]) ? QisiRadioBridge.BAND_FM
                    : ("am".equalsIgnoreCase(parts[1]) ? QisiRadioBridge.BAND_AM : -1);
            try {
                int khz = Integer.parseInt(parts[2]);
                if (isValidBandFreq(band, khz)) {
                    return tune(band, khz);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        lastError = QisiRadioBridge.ERROR_NO_STATIONS;
        return false;
    }

    public boolean step(boolean next) {
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            lastError = QisiRadioBridge.ERROR_NOT_CONNECTED;
            return false;
        }
        refreshStationsIfNeeded(t, false);
        byte curBand = t.readBand();
        int curFreq = t.readFrequencyKhz();
        QisiRadioBridge.Station target = null;
        synchronized (lock) {
            List<QisiRadioBridge.Station> sorted = new ArrayList<>(stationCache.values());
            if (sorted.size() >= 2 && isValidBandFreq(curBand, curFreq)) {
                Collections.sort(sorted, Comparator
                        .comparingInt((QisiRadioBridge.Station s) -> s.band)
                        .thenComparingInt(s -> s.khz));
                String curId = stationId(curBand, curFreq);
                int curIdx = -1;
                for (int i = 0; i < sorted.size(); i++) {
                    if (sorted.get(i).identifier().equals(curId)) {
                        curIdx = i;
                        break;
                    }
                }
                if (curIdx >= 0) {
                    int nextIdx = (curIdx + (next ? 1 : sorted.size() - 1)) % sorted.size();
                    target = sorted.get(nextIdx);
                }
            }
        }
        boolean ok;
        if (target != null) {
            ok = t.playByBandAndFrequency(ACTION_SOURCE_APP, (byte) target.band, target.khz);
        } else {
            // 未扫描过台表时直接调用原车电台下一台/上一台搜台接口
            ok = next ? t.playNextLocal(ACTION_SOURCE_APP) : t.playPrevLocal(ACTION_SOURCE_APP);
        }
        lastError = ok ? "" : QisiRadioBridge.ERROR_COMMAND_REJECTED;
        if (ok) invalidateListCache();
        Log.i(TAG, "HQ radio step next=" + next + " target="
                + (target != null ? target.identifier() : "native_seek") + " ok=" + ok);
        return ok;
    }

    private void refreshStationsIfNeeded(Transport t, boolean force) {
        long now = testTransport != null ? System.currentTimeMillis() : SystemClock.elapsedRealtime();
        if (!force && lastListFetchMs > 0L && (now - lastListFetchMs) < LIST_REFRESH_INTERVAL_MS) {
            return;
        }
        List<QisiRadioBridge.Station> fm = t.readChannels(TX_GET_FM_CHANNELS);
        List<QisiRadioBridge.Station> am = t.readChannels(TX_GET_AM_CHANNELS);
        synchronized (lock) {
            if (!fm.isEmpty() || !am.isEmpty()) {
                stationCache.clear();
                for (QisiRadioBridge.Station s : fm) {
                    stationCache.put(s.identifier(), s);
                }
                for (QisiRadioBridge.Station s : am) {
                    stationCache.put(s.identifier(), s);
                }
                trimStationCacheLocked();
            }
            lastListFetchMs = now;
        }
    }

    private void invalidateListCache() {
        lastListFetchMs = 0L;
    }

    private void trimStationCacheLocked() {
        while (stationCache.size() > MAX_STATIONS) {
            Map.Entry<String, QisiRadioBridge.Station> first = stationCache.entrySet().iterator().next();
            stationCache.remove(first.getKey());
        }
    }

    /** CommonUtils.isFrequencyKhzIn(byte, int): FM 87500..108000 kHz, AM 531..1602 kHz。 */
    static boolean isValidBandFreq(int band, int khz) {
        if (band == QisiRadioBridge.BAND_FM) {
            return khz >= 87_500 && khz <= 108_000;
        }
        if (band == QisiRadioBridge.BAND_AM) {
            return khz >= 531 && khz <= 1_602;
        }
        return false;
    }

    private static String stationId(int band, int khz) {
        return "qisi:" + (band == QisiRadioBridge.BAND_FM ? "fm" : "am") + ":" + khz;
    }
}
