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
 * Qisi instrument-cluster TBT client for HS5 3092/3090.
 *
 * QisiAdapterService exposes ICarInstrumentRelatedManager (module 8):
 *   sendNaviInfoToCluster(QisiNaviInfo) at transaction 6.
 * QisiNaviInfo.writeToParcel order (from the firmware disassembly):
 *   String naviTBTDistance, int naviTBTRange, String naviTBTNextRoadName,
 *   String naviDestinationDistance, String naviDestinationTime,
 *   int naviTBTDirection, int naviTBTRoundAboutExitCross.
 * The proxy writes a non-null flag (int 1) before the struct.
 */
public final class QisiClusterBridge {
    private static final String TAG = "CARUP-QISI-CLUSTER";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String INSTR_DESC = "ltd.qisi.adapterproxy.ICarInstrumentRelatedManager";
    private static final int MODULE_INSTRUMENT = 8;
    private static final int TRANSACT_SEND_NAVI = 6;
    private static final int TRANSACT_SEND_MUSIC = 1;
    private static final int TRANSACT_SEND_CALL = 8;
    private static final int TRANSACT_SEND_NEWS = 2;
    private static final int TRANSACT_SEND_RADIO = 3;
    private static final int TRANSACT_SEND_VIDEO = 4;
    private static final int TRANSACT_SET_SOURCE = 7;
    private static final int TRANSACT_NAVI_STATUS = 5;
    private static final int TRANSACT_FULL_MAP = 10;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder root;
    private static volatile IBinder instrument;
    private static volatile Boolean serviceInstalled;
    private static boolean binding;
    private static Context app;

    private QisiClusterBridge() {
    }

    public static boolean available(Context context) {
        try {
            Intent intent = new Intent().setComponent(SERVICE);
            return context.getPackageManager().resolveService(intent, 0) != null;
        } catch (Throwable failure) {
            Log.w(TAG, "service probe failed: " + failure.getClass().getSimpleName());
            return false;
        }
    }

    public static void start(Context context) {
        if (context == null) return;
        final Context application = context.getApplicationContext();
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
            root = null;
            instrument = null;
            binding = false;
        }
        if (context == null) return;
        MAIN.post(() -> {
            try {
                context.unbindService(CONNECTION);
            } catch (RuntimeException ignored) {
            }
        });
    }

    /** Sends one TBT update. distanceText is the display text (e.g. "500 m"). */
    public static boolean send(Context context, int direction, int exit,
                               String distanceText, String road) {
        IBinder module = instrument;
        if (module == null) {
            if (context != null) ensureBind(context.getApplicationContext());
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INSTR_DESC);
            data.writeInt(1); // QisiNaviInfo != null
            data.writeString(distanceText == null ? "" : distanceText);
            data.writeInt(0); // naviTBTRange
            data.writeString(road == null ? "" : road);
            data.writeString(""); // naviDestinationDistance
            data.writeString(""); // naviDestinationTime
            data.writeInt(direction);
            data.writeInt(exit);
            if (!module.transact(TRANSACT_SEND_NAVI, data, reply, 0)) {
                Log.w(TAG, "sendNaviInfoToCluster not handled");
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            if (result < 0) {
                Log.w(TAG, "TBT rejected result=" + result);
                return false;
            }
            Log.i(TAG, "TBT sent direction=" + direction + " exit=" + exit
                    + " distance=" + distanceText + " road=" + road + " result=" + result);
            return true;
        } catch (Throwable failure) {
            Log.w(TAG, "TBT failed: " + failure.getClass().getSimpleName(), failure);
            resetBinders();
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** cluster media info. QisiMusicInfo.writeToParcel order is
     *  album, artist, path, status, title, type. transaction 1. */
    public static boolean sendMusic(Context context, String title, String artist, String album,
                                    String path, int status, int type) {
        IBinder module = instrument;
        if (module == null) {
            if (context != null) ensureBind(context.getApplicationContext());
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INSTR_DESC);
            data.writeInt(1); // QisiMusicInfo != null
            data.writeString(album == null ? "" : album);
            data.writeString(artist == null ? "" : artist);
            data.writeString(path == null ? "" : path);
            data.writeInt(status);
            data.writeString(title == null ? "" : title);
            data.writeInt(type);
            if (!module.transact(TRANSACT_SEND_MUSIC, data, reply, 0)) {
                Log.w(TAG, "sendMusicInfoToCluster not handled");
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "music sent title=" + title + " artist=" + artist
                    + " status=" + status + " type=" + type + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "music failed: " + failure.getClass().getSimpleName(), failure);
            resetBinders();
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** navigation start/stop status, transaction 5. 1=start, 0=stop. */
    public static boolean sendNaviStatus(Context context, int status) {
        IBinder module = instrument;
        if (module == null) {
            if (context != null) ensureBind(context.getApplicationContext());
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INSTR_DESC);
            data.writeInt(status);
            if (!module.transact(TRANSACT_NAVI_STATUS, data, reply, 0)) {
                Log.w(TAG, "sendNAVIStatusToCluster not handled");
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "navi status=" + status + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "navi status failed: " + failure.getClass().getSimpleName(), failure);
            resetBinders();
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** cluster call info. QisiCallInfo order: type, name, time, phone, status. */
    public static boolean sendCallInfo(Context context, int callType, String callName,
                                       int callTime, String callPhone, int callStatus) {
        return structVoid(context, TRANSACT_SEND_CALL, callType, callName, callTime,
                callPhone, callStatus);
    }

    /** cluster news. QisiNewsInfo order: path, status, title, type. */
    public static boolean sendNewsInfo(Context context, String path, int status,
                                       String title, int type) {
        return structVoid(context, TRANSACT_SEND_NEWS, path, status, title, type);
    }

    /** cluster radio. QisiRadioInfo order: frequency, path, status, type. */
    public static boolean sendRadioInfo(Context context, String frequency, String path,
                                        int status, int type) {
        return structVoid(context, TRANSACT_SEND_RADIO, frequency, path, status, type);
    }

    /** cluster video. QisiVideoInfo order: path, status, title, type. */
    public static boolean sendVideoInfo(Context context, String path, int status,
                                        String title, int type) {
        return structVoid(context, TRANSACT_SEND_VIDEO, path, status, title, type);
    }

    /** cluster media source. */
    public static boolean setCurrentSource(Context context, int sourceType, int status) {
        return structVoid(context, TRANSACT_SET_SOURCE, sourceType, status);
    }

    /** Writes the non-null flag, then the struct fields in Qisi parcel order. */
    private static boolean structVoid(Context context, int transaction, Object... fields) {
        IBinder module = instrument;
        if (module == null) {
            if (context != null) ensureBind(context.getApplicationContext());
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INSTR_DESC);
            data.writeInt(1);
            for (Object field : fields) {
                if (field instanceof Integer) {
                    data.writeInt((Integer) field);
                } else {
                    data.writeString(field == null ? "" : String.valueOf(field));
                }
            }
            if (!module.transact(transaction, data, reply, 0)) return false;
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "struct tx=" + transaction + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "struct tx=" + transaction + " failed", failure);
            resetBinders();
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** sends an empty QisiNaviInfo to clear the cluster TBT fields. */
    public static boolean clearNavi(Context context) {
        return send(context, 0, 0, "", "");
    }

    /** Full-map state: QisiFullMapInfo.writeToParcel sends exactly these two ints. */
    public static boolean sendFullMap(Context context, int status, int loadStatus) {
        IBinder module = instrument;
        if (module == null) {
            if (context != null) ensureBind(context.getApplicationContext());
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INSTR_DESC);
            data.writeInt(1); // QisiFullMapInfo != null
            data.writeInt(status);      // Navi_FullMapStatus
            data.writeInt(loadStatus);  // Navi_FullMapLoadStatus
            if (!module.transact(TRANSACT_FULL_MAP, data, reply, 0)) {
                Log.w(TAG, "sendFullMapInfoToCluster not handled");
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "full map status=" + status + " load=" + loadStatus
                    + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "full map failed: " + failure.getClass().getSimpleName(), failure);
            resetBinders();
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void resetBinders() {
        synchronized (LOCK) {
            root = null;
            instrument = null;
            binding = false;
        }
    }

    private static void ensureBind(Context context) {
        if (context == null) return;
        Boolean present = serviceInstalled;
        if (present == null) {
            present = Boolean.valueOf(available(context));
            serviceInstalled = present;
            if (!present.booleanValue()) {
                Log.i(TAG, "Qisi service not installed on this device; disabling Qisi cluster bind");
                return;
            }
        } else if (!present.booleanValue()) {
            return;
        }
        synchronized (LOCK) {
            if (root != null || binding || app == null) return;
            binding = true;
        }
        try {
            Intent intent = new Intent().setComponent(SERVICE);
            boolean bound = context.bindService(intent, CONNECTION, Context.BIND_AUTO_CREATE);
            if (!bound) {
                synchronized (LOCK) {
                    binding = false;
                }
                Log.i(TAG, "Qisi service not available");
            }
        } catch (Throwable failure) {
            synchronized (LOCK) {
                binding = false;
            }
            Log.w(TAG, "bind failed: " + failure.getClass().getSimpleName());
        }
    }

    private static IBinder queryModule(IBinder rootBinder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESC);
            data.writeInt(MODULE_INSTRUMENT);
            if (!rootBinder.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder module = reply.readStrongBinder();
            if (module == null) return null;
            String desc = module.getInterfaceDescriptor();
            if (!INSTR_DESC.equals(desc)) {
                Log.i(TAG, "module descriptor mismatch: " + desc);
                return null;
            }
            return module;
        } catch (Throwable failure) {
            Log.w(TAG, "module query failed: " + failure.getClass().getSimpleName());
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            Log.i(TAG, "Qisi service connected: " + name);
            IBinder module = queryModule(service);
            synchronized (LOCK) {
                binding = false;
                root = service;
                instrument = module;
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            Log.i(TAG, "Qisi service disconnected: " + name);
            resetBinders();
        }

        @Override
        public void onBindingDied(ComponentName name) {
            Log.i(TAG, "Qisi service binding died: " + name);
            resetBinders();
        }
    };
}
