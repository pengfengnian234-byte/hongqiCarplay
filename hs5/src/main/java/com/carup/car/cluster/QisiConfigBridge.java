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
 * read-only Qisi car configuration (module 51 ICarConfigManager).
 *
 * Transaction codes are from the firmware Stub.Proxy:
 * 1 displayId, 2 vehicleType, 3 driveModeOptions, 4 ldwSensitivity,
 * 5 takeHomeTimes, 6 themeOptions, 7 hudOptions, 8 volumeTypeOptions,
 * 9 timbreRange, 10 soundFieldRange, 11 aboutOptions, 12 powerType,
 * 13 carName, 14 screenSizeType, 15 skinList, 16 insMode, 17 hardwareVersion,
 * 18 osVersion, 19 dockList, 21 carPlatform.
 */
public final class QisiConfigBridge {
    private static final String TAG = "CARUP-QISI-CONFIG";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String CONFIG_DESC = "ltd.qisi.adapterproxy.ICarConfigManager";
    private static final int MODULE_CONFIG = 51;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder config;
    private static boolean binding;
    private static Context app;

    private QisiConfigBridge() { }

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
            config = null;
            binding = false;
        }
        if (context == null) return;
        MAIN.post(() -> {
            try { context.unbindService(CONNECTION); } catch (RuntimeException ignored) { }
        });
    }

    public static int getDisplayId() { return noArgInt(1); }
    public static String getVehicleType() { return noArgString(2); }
    public static int[] getDriveModeOptions() { return noArgIntArray(3); }
    public static int[] getLdwSensitivity() { return noArgIntArray(4); }
    public static int[] getTakeHomeTimes() { return noArgIntArray(5); }
    public static int[] getThemeOptions() { return noArgIntArray(6); }
    public static int[] getHudOptions() { return noArgIntArray(7); }
    public static int[] getVolumeTypeOptions() { return noArgIntArray(8); }
    public static int[] getTimbreRange() { return noArgIntArray(9); }
    public static int[] getSoundFieldRange() { return noArgIntArray(10); }
    public static int[] getAboutOptions() { return noArgIntArray(11); }
    public static int getPowerType() { return noArgInt(12); }
    public static String getCarName() { return noArgString(13); }
    public static String getScreenSizeType() { return noArgString(14); }
    public static String[] getSkinList() { return noArgStringArray(15); }
    public static int getInsMode() { return noArgInt(16); }
    public static String getHardwareVersion() { return noArgString(17); }
    public static String getOsVersion() { return noArgString(18); }
    public static int[] getDockList() { return noArgIntArray(19); }
    public static String getCarPlatform() { return noArgString(21); }

    /** Convenience snapshot for logs/diagnostics. */
    public static String snapshot() {
        return "displayId=" + getDisplayId()
                + " car=" + getCarName()
                + " platform=" + getCarPlatform()
                + " screen=" + getScreenSizeType()
                + " insMode=" + getInsMode()
                + " skins=" + java.util.Arrays.toString(getSkinList())
                + " themes=" + java.util.Arrays.toString(getThemeOptions())
                + " hudOptions=" + java.util.Arrays.toString(getHudOptions());
    }

    private static Parcel transact(int code) throws Exception {
        IBinder module = config;
        if (module == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        boolean returnReply = false;
        try {
            data.writeInterfaceToken(CONFIG_DESC);
            boolean handled = module.transact(code, data, reply, 0);
            if (!handled) {
                return null;
            }
            reply.readException();
            returnReply = true;
            return reply;
        } finally {
            data.recycle();
            if (!returnReply) {
                reply.recycle();
            }
        }
    }

    private static int noArgInt(int code) {
        Parcel reply = null;
        try {
            reply = transact(code);
            if (reply == null || reply.dataAvail() < 4) return -1;
            int v = reply.readInt();
            // 参照实现 a13.e()：-65535 视为无效
            return v == -65535 ? -1 : v;
        } catch (Throwable failure) {
            Log.w(TAG, "config tx=" + code + " failed", failure);
            return -1;
        } finally {
            if (reply != null) reply.recycle();
        }
    }

    private static String noArgString(int code) {
        Parcel reply = null;
        try {
            reply = transact(code);
            if (reply == null) return null;
            String v = reply.readString();
            // 参照实现 a13.f()：空白或占位字符串视为无效
            if (v == null) return null;
            String t = v.trim();
            if (t.isEmpty() || t.equals("-0xffff") || t.equals("-65535")
                    || t.equals("null") || t.equals("NULL")) {
                return null;
            }
            return v;
        } catch (Throwable failure) {
            Log.w(TAG, "config tx=" + code + " failed", failure);
            return null;
        } finally {
            if (reply != null) reply.recycle();
        }
    }

    private static int[] noArgIntArray(int code) {
        Parcel reply = null;
        try {
            reply = transact(code);
            return reply == null ? null : reply.createIntArray();
        } catch (Throwable failure) {
            Log.w(TAG, "config tx=" + code + " failed", failure);
            return null;
        } finally {
            if (reply != null) reply.recycle();
        }
    }

    private static String[] noArgStringArray(int code) {
        Parcel reply = null;
        try {
            reply = transact(code);
            return reply == null ? null : reply.createStringArray();
        } catch (Throwable failure) {
            Log.w(TAG, "config tx=" + code + " failed", failure);
            return null;
        } finally {
            if (reply != null) reply.recycle();
        }
    }

    private static void ensureBind(Context context) {
        synchronized (LOCK) {
            if (config != null || binding || app == null) return;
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
            data.writeInt(MODULE_CONFIG);
            if (!rootBinder.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder module = reply.readStrongBinder();
            if (module == null) return null;
            String desc = module.getInterfaceDescriptor();
            if (!CONFIG_DESC.equals(desc)) {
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
                config = module;
            }
            Log.i(TAG, "connected module=" + (module != null));
            if (module != null) {
                Log.i(TAG, "config snapshot " + snapshot());
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (LOCK) { config = null; binding = false; }
        }
    };
}
