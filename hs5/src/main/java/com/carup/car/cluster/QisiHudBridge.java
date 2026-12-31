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
 * Qisi HUD navigation output for HS5 3092/3090.
 *
 * QisiAdapterService exposes ICarHUDManager (module 23). Transaction codes are
 * taken from the firmware Stub.Proxy disassembly:
 *   setHUDFuncStatus 1, setHUDNaviDisplayFuncStatus 3, getHUDNaviDisplayStatus 4,
 *   sendNaviDisplayDirection 5, sendHUDNaviRoundaboutExitCross 6,
 *   sendHUDNextCrossDistance 7, getHUDThemeStatus 12, setHUDThemeId 11,
 *   sendHUDNavigationStatus 36, sendHUDDestinationDistance 38,
 *   sendHUDCurrentExitNumber 45, sendHUDNaviRemainingTime 46,
 *   sendHUDNextRoadName 49.
 * All methods take one parameter and return an int result; -2 means the car
 * implementation does not support the call.
 */
public final class QisiHudBridge {
    private static final String TAG = "CARUP-QISI-HUD";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String HUD_DESC = "ltd.qisi.adapterproxy.ICarHUDManager";
    private static final int MODULE_HUD = 23;

    private static final int TRANSACT_SET_FUNC = 1;
    private static final int TRANSACT_NAVI_DISPLAY_FUNC = 3;
    private static final int TRANSACT_GET_NAVI_DISPLAY = 4;
    private static final int TRANSACT_NAVI_DIRECTION = 5;
    private static final int TRANSACT_ROUNDABOUT_EXIT = 6;
    private static final int TRANSACT_NEXT_CROSS_DISTANCE = 7;
    private static final int TRANSACT_SET_THEME = 11;
    private static final int TRANSACT_GET_THEME = 12;
    private static final int TRANSACT_INCOME_TEL_STATUS = 15;
    private static final int TRANSACT_GET_CRUISE = 21;
    private static final int TRANSACT_GET_SPEED = 23;
    private static final int TRANSACT_INTERSECTION = 24;
    private static final int TRANSACT_LEFT_LANE = 33;
    private static final int TRANSACT_RIGHT_LANE = 34;
    private static final int TRANSACT_ROAD_TYPE = 35;
    private static final int TRANSACT_NAVI_STATUS = 36;
    private static final int TRANSACT_DESTINATION_NAME = 37;
    private static final int TRANSACT_DESTINATION_DISTANCE = 38;
    private static final int TRANSACT_TARGET_EXIT = 44;
    private static final int TRANSACT_CURRENT_EXIT = 45;
    private static final int TRANSACT_REMAINING_TIME = 46;
    private static final int TRANSACT_TOTAL_DISTANCE = 47;
    private static final int TRANSACT_CAMERA_DISTANCE = 48;
    private static final int TRANSACT_NEXT_ROAD_NAME = 49;
    private static final int TRANSACT_LANE_TYPE = 57;
    private static final int TRANSACT_INCOME_TEL_INFO = 68;
    private static final int TRANSACT_CROSS_RANGE_DISTANCE = 70;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder root;
    private static volatile IBinder hud;
    private static boolean binding;
    private static Context app;

    private QisiHudBridge() {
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
            hud = null;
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

    /** Called once when the CarPlay route becomes active. */
    public static void begin() {
        if (!com.carup.car.hs5.Hs5DevicePolicy.isHudForwardingEnabled(app)) return;
        intCall(TRANSACT_NAVI_DISPLAY_FUNC, 1);
        intCall(TRANSACT_NAVI_STATUS, 1);
    }

    /** Per-turn HUD update. */
    public static void update(int direction, int exit, String road, int meters,
                              long remainingMeters, long remainingSeconds) {
        if (!com.carup.car.hs5.Hs5DevicePolicy.isHudForwardingEnabled(app)) return;
        intCall(TRANSACT_NAVI_DIRECTION, direction);
        intCall(TRANSACT_NEXT_CROSS_DISTANCE, meters);
        stringCall(TRANSACT_NEXT_ROAD_NAME, road);
        intCall(TRANSACT_ROUNDABOUT_EXIT, exit);
        if (remainingMeters >= 0 && remainingMeters <= Integer.MAX_VALUE) {
            intCall(TRANSACT_DESTINATION_DISTANCE, (int) remainingMeters);
        }
        if (remainingSeconds >= 0 && remainingSeconds <= Integer.MAX_VALUE) {
            intCall(TRANSACT_REMAINING_TIME, (int) ((remainingSeconds + 59L) / 60L));
        }
    }

    /** Called when navigation ends or CarPlay disconnects. */
    public static void end() {
        if (!com.carup.car.hs5.Hs5DevicePolicy.isHudForwardingEnabled(app)) return;
        intCall(TRANSACT_NAVI_STATUS, 0);
        intCall(TRANSACT_NAVI_DISPLAY_FUNC, 0);
    }

    private static boolean intCall(int code, int value) {
        IBinder module = hud;
        if (module == null) {
            Context context;
            synchronized (LOCK) {
                context = app;
            }
            if (context != null) ensureBind(context);
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUD_DESC);
            data.writeInt(value);
            if (!module.transact(code, data, reply, 0)) {
                Log.w(TAG, "transaction " + code + " not handled");
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "hud tx=" + code + " value=" + value + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "hud tx=" + code + " failed: "
                    + failure.getClass().getSimpleName(), failure);
            hud = null;
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean stringCall(int code, String value) {
        IBinder module = hud;
        if (module == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUD_DESC);
            data.writeString(value == null ? "" : value);
            if (!module.transact(code, data, reply, 0)) {
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "hud tx=" + code + " string=" + value + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "hud tx=" + code + " failed: "
                    + failure.getClass().getSimpleName(), failure);
            hud = null;
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean setFuncStatus(int status) {
        return intCall(TRANSACT_SET_FUNC, status);
    }

    public static boolean setNaviDisplayFuncStatus(int status) {
        return intCall(TRANSACT_NAVI_DISPLAY_FUNC, status);
    }

    public static int getNaviDisplayStatus() {
        return noArgInt(TRANSACT_GET_NAVI_DISPLAY);
    }

    public static int getThemeId() {
        return noArgInt(TRANSACT_GET_THEME);
    }

    public static boolean setThemeId(int themeId) {
        return intCall(TRANSACT_SET_THEME, themeId);
    }

    public static int getCarSpeed() {
        return noArgInt(TRANSACT_GET_SPEED);
    }

    public static int getCruiseStatus() {
        return noArgInt(TRANSACT_GET_CRUISE);
    }

    public static boolean sendIntersectionType(int type) {
        return intCall(TRANSACT_INTERSECTION, type);
    }

    public static boolean sendLaneLines(int left, int right) {
        boolean a = intCall(TRANSACT_LEFT_LANE, left);
        boolean b = intCall(TRANSACT_RIGHT_LANE, right);
        return a && b;
    }

    public static boolean sendLaneType(int type) {
        return intCall(TRANSACT_LANE_TYPE, type);
    }

    public static boolean sendRoadType(int type) {
        return intCall(TRANSACT_ROAD_TYPE, type);
    }

    public static boolean sendDestinationName(String name) {
        return stringCall(TRANSACT_DESTINATION_NAME, name);
    }

    public static boolean sendDestinationDistance(int meters) {
        return intCall(TRANSACT_DESTINATION_DISTANCE, meters);
    }

    public static boolean sendCurrentExit(int exit) {
        return intCall(TRANSACT_CURRENT_EXIT, exit);
    }

    public static boolean sendTargetExit(int exit) {
        return intCall(TRANSACT_TARGET_EXIT, exit);
    }

    public static boolean sendRemainingTime(int minutes) {
        return intCall(TRANSACT_REMAINING_TIME, minutes);
    }

    public static boolean sendTotalDistance(int meters) {
        return intCall(TRANSACT_TOTAL_DISTANCE, meters);
    }

    public static boolean sendCameraDistance(int meters) {
        return intCall(TRANSACT_CAMERA_DISTANCE, meters);
    }

    public static boolean isConnected() {
        IBinder module = hud;
        return module != null && module.isBinderAlive();
    }

    /**
     * 3092/3090 Qisi 原生 HUD 来电状态（ICarHUDManager tx=15 -> CAN 125）。
     * 实证有效值：1=来电振铃，2=通话中，3=挂断/清除。
     */
    public static boolean setIncomeTelStatus(int status) {
        return intCall(TRANSACT_INCOME_TEL_STATUS, status);
    }

    /**
     * 3092/3090 Qisi 原生 HUD 来电姓名/号码（ICarHUDManager tx=68 -> CarConnectManager.sendHUDIncomeTelInfo）。
     */
    public static boolean sendIncomeTelInfo(String name, String number) {
        IBinder module = hud;
        if (module == null) {
            Context context;
            synchronized (LOCK) {
                context = app;
            }
            if (context != null) ensureBind(context);
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUD_DESC);
            data.writeString(name == null ? "" : name);
            data.writeString(number == null ? "" : number);
            if (!module.transact(TRANSACT_INCOME_TEL_INFO, data, reply, 0)) {
                Log.w(TAG, "transaction " + TRANSACT_INCOME_TEL_INFO + " not handled");
                return false;
            }
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "hud incomeTel name=" + name + " number=" + number + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "hud incomeTel failed: " + failure.getClass().getSimpleName(), failure);
            hud = null;
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean sendCrossRangeAndDistance(int range, int meters) {
        IBinder module = hud;
        if (module == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUD_DESC);
            data.writeInt(range);
            data.writeInt(meters);
            if (!module.transact(TRANSACT_CROSS_RANGE_DISTANCE, data, reply, 0)) return false;
            reply.readException();
            int result = reply.dataAvail() >= 4 ? reply.readInt() : -1;
            Log.i(TAG, "hud cross range=" + range + " meters=" + meters + " result=" + result);
            return result >= 0;
        } catch (Throwable failure) {
            Log.w(TAG, "hud cross failed", failure);
            hud = null;
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int noArgInt(int code) {
        IBinder module = hud;
        if (module == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUD_DESC);
            if (!module.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : -1;
        } catch (Throwable failure) {
            Log.w(TAG, "hud get tx=" + code + " failed", failure);
            hud = null;
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void ensureBind(Context context) {
        synchronized (LOCK) {
            if (hud != null || binding || app == null) return;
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
            data.writeInt(MODULE_HUD);
            if (!rootBinder.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder module = reply.readStrongBinder();
            if (module == null) return null;
            String desc = module.getInterfaceDescriptor();
            if (!HUD_DESC.equals(desc)) {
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
                hud = module;
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            Log.i(TAG, "Qisi service disconnected: " + name);
            synchronized (LOCK) {
                binding = false;
                root = null;
                hud = null;
            }
        }

        @Override
        public void onBindingDied(ComponentName name) {
            Log.i(TAG, "Qisi service binding died: " + name);
            synchronized (LOCK) {
                binding = false;
                root = null;
                hud = null;
            }
        }
    };
}
