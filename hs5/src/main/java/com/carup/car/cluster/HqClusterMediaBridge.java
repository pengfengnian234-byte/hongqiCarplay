package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

/**
 * HS5 22款（3090/3092/3110）原车仪表多媒体歌名/歌手/播放状态桥（HQVehicleService / IVehicleRemoteClienter）。
 *
 * <p>事务码与 Parcel 结构严格对齐本车固件 PATEO_HQVehicleService.apk（IVehicleRemoteClienter$Stub /
 * CarInstrumentRelatedManagerSDKImpl / MediaPlayInfo）：
 * <ul>
 *   <li>TX 23 (0x17): {@code setMediaStateToCluster(int state)}（0=PLAY，1=PAUSE）</li>
 *   <li>TX 24 (0x18): {@code setMediaTypeToCluster(int mediaType, int mediaSourceStatus)}
 *       （mediaType=5 ONLINE_MUSIC → SourceType.Online_Audio=7，sourceStatus=0 NORMAL；
 *       避开 BT=4 与原车蓝牙断开状态冲突，同时确保与原车默认 BT 源不同从而触发 setCurrentSource）</li>
 *   <li>TX 25 (0x19): {@code setMediaContentToCluster(MediaPlayInfo)}，Parcel 字段顺序：
 *       {@code [nonNull=1, title, album, artist, status, path, type, info, frequence]}；
 *       注意服务端 {@code CarInstrumentRelatedManagerSDKImpl.setMediaContentToCluster} 会把
 *       {@code status==0} 翻转为 {@code MusicInfo.Status.Play(1)}、非 0 翻转为 {@code Pause(0)}，
 *       因此播放态必须传 {@code 0 (MEDIA_STATE_PLAY)}、暂停/停止传 {@code 1 (MEDIA_STATE_PAUSE)}。</li>
 * </ul>
 * 仅在 3212 Qisi 通道不可用（{@link QisiClusterBridge#sendMusic} 返回 false）时作为 22款兜底启用。
 */
public final class HqClusterMediaBridge {
    private static final String TAG = "CARUP-HQ-MEDIA";
    static final String SERVICE_PACKAGE = "com.faw.hqzl3.hqvehicleservice";
    static final String SERVICE_CLASS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    static final String DESCRIPTOR = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";

    static final int TX_SET_MEDIA_STATE = 23;
    static final int TX_SET_MEDIA_TYPE = 24;
    static final int TX_SET_MEDIA_CONTENT = 25;

    /** Constants.MEDIA_STATE_PLAY / MEDIA_STATE_PAUSE（入参；SDK 内部 0->Play(1), !=0->Pause(0)）。 */
    static final int MEDIA_STATE_PLAY = 0;
    static final int MEDIA_STATE_PAUSE = 1;

    /** Constants.MEDIA_TYPE_ONLINE_MUSIC=5 -> changeToSourceType(5)=7 (SourceType.Online_Audio)。 */
    static final int MEDIA_TYPE_ONLINE_MUSIC = 5;
    /** Constants.STATUS_CONNECT_SOURCE_NORMAL=0。 */
    static final int SOURCE_STATUS_NORMAL = 0;

    interface Transport {
        boolean isAvailable();
        boolean setMediaType(int mediaType, int sourceStatus);
        boolean setMediaContent(String title, String album, String artist,
                                int wireStatus, String path, int mediaType);
        boolean setMediaState(int wireState);
    }

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder ownRemote;
    private static boolean binding;
    private static Context app;
    private static volatile Transport testTransport;
    private static volatile String pendingTitle;
    private static volatile String pendingArtist;
    private static volatile String pendingAlbum;
    private static volatile int pendingStatus = -1;

    private static IBinder resolveBinder() {
        IBinder shared = HqClimateBridge.rawBinder();
        if (shared != null && shared.isBinderAlive()) {
            return shared;
        }
        IBinder own = ownRemote;
        return (own != null && own.isBinderAlive()) ? own : null;
    }

    private static final Transport BINDER_TRANSPORT = new Transport() {
        @Override
        public boolean isAvailable() {
            return resolveBinder() != null;
        }

        @Override
        public boolean setMediaType(int mediaType, int sourceStatus) {
            IBinder b = resolveBinder();
            if (b == null) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(mediaType);
                data.writeInt(sourceStatus);
                if (!b.transact(TX_SET_MEDIA_TYPE, data, reply, 0)) return false;
                reply.readException();
                return reply.dataAvail() >= 4 && reply.readInt() >= 0;
            } catch (Throwable t) {
                Log.w(TAG, "setMediaTypeToCluster failed: " + t.getClass().getSimpleName());
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean setMediaContent(String title, String album, String artist,
                                       int wireStatus, String path, int mediaType) {
            IBinder b = resolveBinder();
            if (b == null) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(1); // non-null MediaPlayInfo
                data.writeString(nonNull(title));
                data.writeString(nonNull(album));
                data.writeString(nonNull(artist));
                data.writeInt(wireStatus);
                data.writeString(nonNull(path));
                data.writeInt(mediaType);
                data.writeString(""); // info
                data.writeString(""); // frequence
                if (!b.transact(TX_SET_MEDIA_CONTENT, data, reply, 0)) return false;
                reply.readException();
                return reply.dataAvail() >= 4 && reply.readInt() >= 0;
            } catch (Throwable t) {
                Log.w(TAG, "setMediaContentToCluster failed: " + t.getClass().getSimpleName());
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public boolean setMediaState(int wireState) {
            IBinder b = resolveBinder();
            if (b == null) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(wireState);
                if (!b.transact(TX_SET_MEDIA_STATE, data, reply, 0)) return false;
                reply.readException();
                return reply.dataAvail() >= 4 && reply.readInt() >= 0;
            } catch (Throwable t) {
                Log.w(TAG, "setMediaStateToCluster failed: " + t.getClass().getSimpleName());
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
    };

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            final String title;
            final String artist;
            final String album;
            final int status;
            synchronized (LOCK) {
                ownRemote = service;
                binding = false;
                title = pendingTitle;
                artist = pendingArtist;
                album = pendingAlbum;
                status = pendingStatus;
                pendingTitle = null;
                pendingArtist = null;
                pendingAlbum = null;
                pendingStatus = -1;
            }
            Log.i(TAG, "HQVehicleService connected for cluster media");
            if (title != null && !title.isEmpty() && status >= 0) {
                new Thread(() -> sendMusic(null, title, artist, album, status), "hq-cluster-media-replay").start();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (LOCK) {
                ownRemote = null;
                binding = false;
            }
        }
    };

    private HqClusterMediaBridge() {
    }

    static void setTransportForTest(Transport transport) {
        testTransport = transport;
    }

    private static Transport activeTransport() {
        Transport t = testTransport;
        return t != null ? t : BINDER_TRANSPORT;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    /** 将 QisiMediaBridge 状态（0=停止 1=播放 2=暂停）转为 HQVehicleService 入参（0=PLAY 1=PAUSE）。 */
    static int toWirePlayState(int qisiStatus) {
        return qisiStatus == 1 ? MEDIA_STATE_PLAY : MEDIA_STATE_PAUSE;
    }

    public static void start(Context context) {
        if (context == null) return;
        Context application = context.getApplicationContext();
        if (application == null) return;
        synchronized (LOCK) {
            app = application;
        }
        ensureBind(application);
    }

    public static void stop() {
        final Context context;
        synchronized (LOCK) {
            context = app;
            app = null;
            ownRemote = null;
            binding = false;
            pendingTitle = null;
            pendingArtist = null;
            pendingAlbum = null;
            pendingStatus = -1;
        }
        if (context == null) return;
        MAIN.post(() -> {
            try {
                context.unbindService(CONNECTION);
            } catch (RuntimeException ignored) {
            }
        });
    }

    private static void ensureBind(Context context) {
        if (context == null || resolveBinder() != null) return;
        synchronized (LOCK) {
            if (binding || resolveBinder() != null) return;
            binding = true;
        }
        final Context application = context.getApplicationContext();
        MAIN.post(() -> {
            try {
                Intent intent = new Intent();
                intent.setComponent(new ComponentName(SERVICE_PACKAGE, SERVICE_CLASS));
                boolean ok = application.bindService(intent, CONNECTION, Context.BIND_AUTO_CREATE);
                if (!ok) {
                    synchronized (LOCK) {
                        binding = false;
                    }
                }
            } catch (Throwable ignored) {
                synchronized (LOCK) {
                    binding = false;
                }
            }
        });
    }

    /**
     * 推送当前 CarPlay 曲目到 22款原车仪表多媒体页。
     *
     * @param qisiStatus QisiMediaBridge 播放态：0=停止，1=播放，2=暂停。
     */
    public static boolean sendMusic(Context context, String title, String artist, String album,
                                    int qisiStatus) {
        Transport t = activeTransport();
        if (!t.isAvailable()) {
            synchronized (LOCK) {
                pendingTitle = nonNull(title);
                pendingArtist = nonNull(artist);
                pendingAlbum = nonNull(album);
                pendingStatus = qisiStatus;
            }
            if (context != null) ensureBind(context);
            return false;
        }
        String safeTitle = nonNull(title);
        String safeArtist = nonNull(artist);
        String safeAlbum = nonNull(album);
        int wireState = toWirePlayState(qisiStatus);
        if (safeTitle.isEmpty()) {
            boolean contentOk = t.setMediaContent("", "", "", MEDIA_STATE_PAUSE, "", MEDIA_TYPE_ONLINE_MUSIC);
            boolean stateOk = t.setMediaState(MEDIA_STATE_PAUSE);
            Log.i(TAG, "cluster media cleared contentOk=" + contentOk + " stateOk=" + stateOk);
            return contentOk || stateOk;
        }
        boolean typeOk = t.setMediaType(MEDIA_TYPE_ONLINE_MUSIC, SOURCE_STATUS_NORMAL);
        boolean contentOk = t.setMediaContent(
                safeTitle, safeAlbum, safeArtist, wireState, "", MEDIA_TYPE_ONLINE_MUSIC);
        boolean stateOk = t.setMediaState(wireState);
        Log.i(TAG, "cluster media sent title=" + safeTitle + " artist=" + safeArtist
                + " wireState=" + wireState + " typeOk=" + typeOk
                + " contentOk=" + contentOk + " stateOk=" + stateOk);
        return contentOk;
    }
}
