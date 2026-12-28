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
 * read-only Qisi capability queries (module 31 ICarEOLManager).
 *
 * Codes: part number tx 4 (String), isSupportADB tx 22,
 * isSupportActiveFullScreenNavigation tx 202, isSupportACHardKey tx 209.
 * Boolean AIDL results are encoded as int.
 */
public final class QisiCapabilityBridge {
    private static final String TAG = "CARUP-QISI-CAP";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String EOL_DESC = "ltd.qisi.adapterproxy.ICarEOLManager";
    private static final int MODULE_EOL = 31;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder eol;
    private static boolean binding;
    private static Context app;

    private QisiCapabilityBridge() { }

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
            eol = null;
            binding = false;
        }
        if (context == null) return;
        MAIN.post(() -> {
            try { context.unbindService(CONNECTION); } catch (RuntimeException ignored) { }
        });
    }

    public static String getPartNumber() { return stringCall(4); }
    public static boolean supportsAdb() { return boolCall(22); }
    public static boolean supportsActiveFullScreenNavigation() { return boolCall(202); }
    public static boolean supportsAchHardKey() { return boolCall(209); }

    /** Logs all known capabilities; never changes vehicle state. */
    public static String snapshot() {
        String result = "part=" + getPartNumber()
                + " adb=" + supportsAdb()
                + " fullScreen=" + supportsActiveFullScreenNavigation()
                + " achKey=" + supportsAchHardKey();
        Log.i(TAG, result);
        return result;
    }

    private static boolean boolCall(int code) {
        Parcel reply = transact(code);
        try {
            return reply != null && reply.dataAvail() >= 4 && reply.readInt() != 0;
        } catch (Throwable failure) {
            return false;
        } finally {
            if (reply != null) reply.recycle();
        }
    }

    private static String stringCall(int code) {
        Parcel reply = transact(code);
        try {
            return reply == null ? null : reply.readString();
        } catch (Throwable failure) {
            return null;
        } finally {
            if (reply != null) reply.recycle();
        }
    }

    private static Parcel transact(int code) {
        IBinder module = eol;
        if (module == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        boolean returnReply = false;
        try {
            data.writeInterfaceToken(EOL_DESC);
            boolean handled = module.transact(code, data, reply, 0);
            if (!handled) {
                return null;
            }
            reply.readException();
            returnReply = true;
            return reply;
        } catch (Throwable failure) {
            Log.w(TAG, "eol tx=" + code + " failed", failure);
            return null;
        } finally {
            data.recycle();
            if (!returnReply) {
                reply.recycle();
            }
        }
    }

    private static void ensureBind(Context context) {
        synchronized (LOCK) {
            if (eol != null || binding || app == null) return;
            binding = true;
        }
        try {
            boolean bound = context.bindService(new Intent().setComponent(SERVICE),
                    CONNECTION, Context.BIND_AUTO_CREATE);
            if (!bound) {
                synchronized (LOCK) { binding = false; }
                Log.i(TAG, "Qisi service not available");
            }
        } catch (Throwable failure) {
            synchronized (LOCK) { binding = false; }
            Log.w(TAG, "bind failed: " + failure.getClass().getSimpleName());
        }
    }

    private static IBinder queryModule(IBinder rootBinder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESC);
            data.writeInt(MODULE_EOL);
            if (!rootBinder.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder module = reply.readStrongBinder();
            if (module == null) return null;
            String desc = module.getInterfaceDescriptor();
            if (!EOL_DESC.equals(desc)) {
                Log.i(TAG, "module descriptor mismatch: " + desc);
                return null;
            }
            return module;
        } catch (Throwable failure) {
            Log.w(TAG, "module query failed", failure);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            IBinder module = queryModule(service);
            synchronized (LOCK) {
                binding = false;
                eol = module;
            }
            if (module != null) snapshot();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (LOCK) { eol = null; binding = false; }
        }
    };
}
