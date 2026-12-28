package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;
import android.view.Display;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Qisi system-control bridge for HS5 3092/3090.
 *
 * Module 13 ICarSystemControlManager:
 *   registerSystemControlListener(IVehicleSystemControlListener) tx 64
 *   unRegisterSystemControlListener()                            tx 65
 *   setFullScreenNavigationView(int status, boolean state)       tx 69
 *   setUpdateFullScreenNaviMode(int mode)                        tx 82
 *   createOrDestroyVirtualDisplay(boolean on)                    tx 89
 *   closeFullScreenNavigationViewActive()                        tx 90
 *
 * Callback binder IVehicleSystemControlListener:
 *   onHardKeySinglePress(int,int) tx 2
 *   onHardKeyLongPress(int,int)   tx 3
 *   onHardKeyLongPressComplete    tx 4
 *   onFullScreenNavigationRequest(String) tx 15
 *
 * Hard-key codes received here are Android KeyEvent key codes (the Qisi car
 * side converts vendor keys with KeyEvent.getKeyCode()). They are forwarded to
 * CarPlayMediaKeys.onWheelKey so the existing CarPlay key mapping is reused.
 */
public final class QisiSystemBridge {
    private static final String TAG = "CARUP-QISI-SYSTEM";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String SYS_DESC = "ltd.qisi.adapterproxy.ICarSystemControlManager";
    private static final String LISTENER_DESC =
            "ltd.qisi.adapterproxy.listener.IVehicleSystemControlListener";
    private static final int MODULE_SYSTEM = 13;

    private static final int TX_REGISTER = 64;
    private static final int TX_UNREGISTER = 65;
    private static final int TX_FULLSCREEN_VIEW = 69;
    private static final int TX_UPDATE_FULLSCREEN_MODE = 82;
    private static final int TX_VIRTUAL_DISPLAY = 89;
    private static final int TX_CLOSE_ACTIVE = 90;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder root;
    private static volatile IBinder system;
    private static boolean binding;
    private static boolean registered;
    private static volatile boolean fullScreenOn;
    private static volatile boolean fullScreenRequested;
    private static volatile boolean wroteClusterChoice;
    private static Context app;
    private static ListenerBinder listener;
    private static DisplayManager displayManager;
    private static DisplayManager.DisplayListener displayListener;

    private QisiSystemBridge() {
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
        exitFullScreen();
        IBinder module;
        synchronized (LOCK) {
            module = system;
        }
        if (module != null) unregister(module);
        final Context context;
        final ServiceConnection active;
        synchronized (LOCK) {
            context = app;
            active = CONNECTION;
            app = null;
            root = null;
            system = null;
            binding = false;
            registered = false;
        }
        if (context == null) return;
        MAIN.post(() -> {
            try {
                context.unbindService(active);
            } catch (RuntimeException ignored) {
            }
        });
    }

    /** Creates the Qisi virtual display and asks the cluster to show it. */
    public static void enterFullScreen() {
        fullScreenRequested = true;
        IBinder module = system;
        if (module == null) {
            Log.i(TAG, "full-screen pending: Qisi system module not connected");
            return;
        }
        performEnter(module);
    }

    private static void performEnter(IBinder module) {
        synchronized (LOCK) {
            if (fullScreenOn) return;
            fullScreenOn = true;
        }
        int created = intBoolCall(module, TX_VIRTUAL_DISPLAY, true);
        Log.i(TAG, "createOrDestroyVirtualDisplay(true) result=" + created);
        int mode = intCall(module, TX_UPDATE_FULLSCREEN_MODE, 1);
        int view = intBoolCall2(module, TX_FULLSCREEN_VIEW, 1, true);
        Log.i(TAG, "full-screen mode=" + mode + " view=" + view);
        startDisplayWatch();
    }

    /** Leaves full-screen and destroys the Qisi virtual display. */
    public static void exitFullScreen() {
        fullScreenRequested = false;
        IBinder module = system;
        synchronized (LOCK) {
            if (!fullScreenOn) return;
            fullScreenOn = false;
        }
        stopDisplayWatch();
        clearClusterDisplayChoice();
        if (module == null) return;
        int view = intBoolCall2(module, TX_FULLSCREEN_VIEW, 0, false);
        int close = intCall(module, TX_CLOSE_ACTIVE, 0);
        int mode = intCall(module, TX_UPDATE_FULLSCREEN_MODE, 0);
        int destroyed = intBoolCall(module, TX_VIRTUAL_DISPLAY, false);
        Log.i(TAG, "full-screen exit view=" + view + " close=" + close
                + " mode=" + mode + " destroy=" + destroyed);
    }

    private static void logSnapshot() {
        Log.i(TAG, "system snapshot displayMode=" + getDisplayScreenMode()
                + " light=" + getDisplayScreenLight()
                + " keyBackLight=" + getKeyBackLight()
                + " clusterBackLight=" + getClusterVehicleBackLight()
                + " vr=" + getVrServiceStatus()
                + " theme=" + getSystemTheme()
                + " screenOn=" + isScreenOn()
                + " gps=" + getGpsState()
                + " eyeProtect=" + getEyeProtectMode());
    }

    // ---- full ICarSystemControlManager surface ----

    private static IBinder module() {
        return system;
    }

    public static int getDisplayScreenMode() { return noArgInt(11); }
    public static boolean setDisplayScreenMode(int mode) { return intCall(module(), 10, mode) >= 0; }
    public static int getDisplayScreenLight() { return noArgInt(12); }
    public static boolean setDisplayScreenLight(int light) { return intCall(module(), 13, light) >= 0; }
    public static int getDisplayScreenLightRange() { return noArgInt(68); }
    public static int getKeyBackLight() { return noArgInt(88); }
    public static boolean setKeyBackLight(int value) { return intCall(module(), 87, value) >= 0; }
    public static int getClusterVehicleBackLight() { return noArgInt(67); }
    public static boolean setClusterVehicleBackLight(int value) { return intCall(module(), 66, value) >= 0; }
    public static int getVrServiceStatus() { return noArgInt(75); }
    public static boolean setVrServiceStatus(int status) { return intCall(module(), 74, status) >= 0; }
    public static int getVrServiceTimeLimit() { return noArgInt(92); }
    public static int getSystemTheme() { return noArgInt(34); }
    public static boolean setSystemTheme(int theme) { return intCall(module(), 46, theme) >= 0; }
    public static int getLocationStatus() { return noArgInt(71); }
    public static boolean setLocationStatus(int status) { return intCall(module(), 70, status) >= 0; }
    public static int getGpsState() { return noArgInt(28); }
    public static boolean setGpsState(boolean on) { return intBoolCall(module(), 29, on) >= 0; }
    public static int getEyeProtectMode() { return noArgInt(26); }
    public static boolean setEyeProtectMode(int mode) { return intCall(module(), 27, mode) >= 0; }
    public static int getBrightnessLinkage() { return noArgInt(15); }
    public static boolean setBrightnessLinkage(boolean on) {
        return intBoolCall(module(), 14, on) >= 0;
    }
    public static int getSmartSurfaceSwitch() { return noArgInt(84); }
    public static boolean setSmartSurfaceSwitch(int value) { return intCall(module(), 83, value) >= 0; }
    public static int getSmartSurfaceVibration() { return noArgInt(86); }
    public static boolean setSmartSurfaceVibration(int value) { return intCall(module(), 85, value) >= 0; }
    public static int isScreenOn() { return noArgInt(16); }
    public static boolean openScreen(int screen) { return intCall(module(), 17, screen) >= 0; }
    public static boolean closeScreen(int screen) { return intCall(module(), 18, screen) >= 0; }
    public static boolean setBottomNavigationBarStatus(int status) {
        return intCall(module(), 45, status) >= 0;
    }

    /** tx 5: requestDropMenu(String, boolean). */
    public static boolean requestDropMenu(String item, boolean open) {
        return stringBoolCall(module(), 5, item, open) >= 0;
    }

    /** tx 6: requestQuickPanel(). */
    public static boolean requestQuickPanel() {
        return noArgInt(6) >= 0;
    }

    /** tx 7: requestFloatHandle(boolean). */
    public static boolean requestFloatHandle(boolean show) {
        return intBoolCall(module(), 7, show) >= 0;
    }

    /** tx 8: requestRseDropMenu(String, boolean). */
    public static boolean requestRseDropMenu(String item, boolean open) {
        return stringBoolCall(module(), 8, item, open) >= 0;
    }

    private static int noArgInt(int code) {
        IBinder module = module();
        if (module == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_DESC);
            if (!module.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : 0;
        } catch (Throwable failure) {
            Log.w(TAG, "tx=" + code + " failed", failure);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int stringBoolCall(IBinder module, int code, String value, boolean open) {
        if (module == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_DESC);
            data.writeString(value == null ? "" : value);
            data.writeInt(open ? 1 : 0);
            if (!module.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : 0;
        } catch (Throwable failure) {
            Log.w(TAG, "tx=" + code + " failed", failure);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void ensureBind(Context context) {
        synchronized (LOCK) {
            if (system != null || binding || app == null) return;
            binding = true;
        }
        try {
            boolean bound = context.bindService(new Intent().setComponent(SERVICE),
                    CONNECTION, Context.BIND_AUTO_CREATE);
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
            data.writeInt(MODULE_SYSTEM);
            if (!rootBinder.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder module = reply.readStrongBinder();
            if (module == null) return null;
            String desc = module.getInterfaceDescriptor();
            if (!SYS_DESC.equals(desc)) {
                Log.i(TAG, "system module descriptor mismatch: " + desc);
                return null;
            }
            return module;
        } catch (Throwable failure) {
            Log.w(TAG, "system module query failed: "
                    + failure.getClass().getSimpleName());
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void register(IBinder module) {
        if (module == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            synchronized (LOCK) {
                if (listener == null) listener = new ListenerBinder();
            }
            data.writeInterfaceToken(SYS_DESC);
            data.writeStrongBinder(listener);
            boolean handled = module.transact(TX_REGISTER, data, reply, 0);
            if (handled) reply.readException();
            synchronized (LOCK) {
                registered = handled;
            }
            Log.i(TAG, "registerSystemControlListener handled=" + handled);
        } catch (Throwable failure) {
            Log.w(TAG, "register listener failed", failure);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void unregister(IBinder module) {
        if (module == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_DESC);
            boolean handled = module.transact(TX_UNREGISTER, data, reply, 0);
            if (handled) reply.readException();
            Log.i(TAG, "unRegisterSystemControlListener handled=" + handled);
        } catch (Throwable failure) {
            Log.w(TAG, "unregister listener failed", failure);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int intCall(IBinder module, int code, int value) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_DESC);
            data.writeInt(value);
            if (!module.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : 0;
        } catch (Throwable failure) {
            Log.w(TAG, "tx=" + code + " failed", failure);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int intBoolCall(IBinder module, int code, boolean on) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_DESC);
            data.writeInt(on ? 1 : 0);
            if (!module.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : 0;
        } catch (Throwable failure) {
            Log.w(TAG, "tx=" + code + " failed", failure);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int intBoolCall2(IBinder module, int code, int value, boolean state) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_DESC);
            data.writeInt(value);
            data.writeInt(state ? 1 : 0);
            if (!module.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : 0;
        } catch (Throwable failure) {
            Log.w(TAG, "tx=" + code + " failed", failure);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void startDisplayWatch() {
        DisplayManager manager;
        synchronized (LOCK) {
            if (displayListener != null || app == null) return;
            manager = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            if (manager == null) return;
            displayManager = manager;
            displayListener = new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) {
                    logDisplay("added", displayId);
                    rememberClusterDisplay(displayId);
                }

                @Override
                public void onDisplayRemoved(int displayId) {
                    Log.i(TAG, "display removed id=" + displayId);
                }

                @Override
                public void onDisplayChanged(int displayId) {
                }
            };
        }
        manager.registerDisplayListener(displayListener, MAIN);
        for (Display display : manager.getDisplays()) {
            logDisplay("present", display.getDisplayId());
        }
    }

    private static void stopDisplayWatch() {
        final DisplayManager manager;
        final DisplayManager.DisplayListener active;
        synchronized (LOCK) {
            manager = displayManager;
            active = displayListener;
            displayManager = null;
            displayListener = null;
        }
        if (manager != null && active != null) {
            try { manager.unregisterDisplayListener(active); } catch (Throwable ignored) { }
        }
    }

    /**
     * If the user has not chosen a cluster display, point CarUp's existing
     * cluster selection at the Qisi virtual display so the Presentation starts.
     */
    private static void rememberClusterDisplay(int displayId) {
        DisplayManager manager;
        Context context;
        synchronized (LOCK) {
            manager = displayManager;
            context = app;
            if (!fullScreenOn || wroteClusterChoice) return;
        }
        if (manager == null || context == null) return;
        try {
            Display display = manager.getDisplay(displayId);
            if (display == null || display.getDisplayId() == Display.DEFAULT_DISPLAY) return;
            SharedPreferences prefs = context.getSharedPreferences(
                    "free_auto_cluster_display", 0);
            if (prefs.getString("name", null) != null) return;
            prefs.edit()
                    .putString("name", display.getName())
                    .putInt("width", display.getWidth())
                    .putInt("height", display.getHeight())
                    .apply();
            wroteClusterChoice = true;
            Log.i(TAG, "cluster display selected name=" + display.getName()
                    + " " + display.getWidth() + "x" + display.getHeight());
        } catch (Throwable failure) {
            Log.w(TAG, "cluster display preference failed", failure);
        }
    }

    private static void clearClusterDisplayChoice() {
        Context context;
        synchronized (LOCK) {
            if (!wroteClusterChoice) return;
            wroteClusterChoice = false;
            context = app;
        }
        if (context == null) return;
        try {
            SharedPreferences prefs = context.getSharedPreferences(
                    "free_auto_cluster_display", 0);
            prefs.edit().remove("name").remove("width").remove("height").apply();
            Log.i(TAG, "cluster display preference cleared");
        } catch (Throwable failure) {
            Log.w(TAG, "cluster display preference clear failed", failure);
        }
    }

    private static void logDisplay(String event, int displayId) {
        try {
            DisplayManager manager;
            synchronized (LOCK) {
                manager = displayManager;
            }
            Display display = manager == null ? null : manager.getDisplay(displayId);
            if (display == null) {
                Log.i(TAG, "display " + event + " id=" + displayId + " (null)");
                return;
            }
            Log.i(TAG, "display " + event + " id=" + displayId
                    + " name=" + display.getName()
                    + " flags=" + display.getFlags()
                    + " state=" + display.getState()
                    + " " + display.getWidth() + "x" + display.getHeight());
        } catch (Throwable failure) {
            Log.w(TAG, "display log failed", failure);
        }
    }

    private static void onHardKey(String kind, int keyCode, int extra) {
        if (keyCode <= 0) return;
        boolean down = !"longComplete".equals(kind);
        boolean longPress = "long".equals(kind) || "longComplete".equals(kind);
        if (isVolumeKey(keyCode)) {
            boolean changed = adjustVolume(keyCode);
            Log.i(TAG, "hard key " + kind + " code=" + keyCode + " volume changed=" + changed);
            return;
        }
        String phoneAction = FawClusterKeyController.resolvePhoneAction(keyCode, longPress);
        if (phoneAction != null) {
            if ("long".equals(kind)) {
                return;
            }
            if (performAction(phoneAction, keyCode, true)) {
                MAIN.postDelayed(() -> performAction(phoneAction, keyCode, false), 60L);
                Log.i(TAG, "hard key " + kind + " phone code=" + keyCode + " -> " + phoneAction);
            }
            return;
        }
        String action = actionFor(keyCode);
        if (action != null && performAction(action, keyCode, down)) {
            if ("SIRI".equals(action) && down && !"long".equals(kind)) {
                MAIN.postDelayed(() -> performAction("SIRI", keyCode, false), 120L);
            }
            Log.i(TAG, "hard key " + kind + " code=" + keyCode + " extra=" + extra
                    + " action=" + action + " down=" + down);
            return;
        }
        boolean handled = forwardWheelKey(keyCode, down, longPress);
        Log.i(TAG, "hard key " + kind + " code=" + keyCode + " extra=" + extra
                + " action=" + action + " forwarded=" + handled);
    }

    private static boolean isVolumeKey(int keyCode) {
        return keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_MUTE;
    }

    private static boolean adjustVolume(int keyCode) {
        Context context;
        synchronized (LOCK) {
            context = app;
        }
        if (context == null) return false;
        try {
            android.media.AudioManager manager = (android.media.AudioManager)
                    context.getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) return false;
            int direction;
            if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
                direction = android.media.AudioManager.ADJUST_RAISE;
            } else if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
                direction = android.media.AudioManager.ADJUST_LOWER;
            } else {
                direction = android.media.AudioManager.ADJUST_TOGGLE_MUTE;
            }
            manager.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    direction, 0);
            return true;
        } catch (Throwable failure) {
            Log.w(TAG, "volume adjust failed", failure);
            return false;
        }
    }

    /** Android KeyEvent keyCode -> CarPlay WheelAction name. */
    private static String actionFor(int keyCode) {
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                return "PLAY_PAUSE";
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY:
                return "PLAY";
            case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:
                return "PAUSE";
            case android.view.KeyEvent.KEYCODE_MEDIA_STOP:
                return "PAUSE";
            case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:
                return "NEXT";
            case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                return "PREVIOUS";
            case android.view.KeyEvent.KEYCODE_SEARCH:
            case 219: // KEYCODE_ASSIST
            case 231: // KEYCODE_VOICE_ASSIST
                return "SIRI";
            case android.view.KeyEvent.KEYCODE_HOME:
                return "HOME";
            case android.view.KeyEvent.KEYCODE_BACK:
                return "BACK";
            case android.view.KeyEvent.KEYCODE_MENU:
                return "MODE";
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
                return "KNOB_UP";
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                return "KNOB_DOWN";
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                return "KNOB_LEFT";
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                return "KNOB_RIGHT";
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
            case android.view.KeyEvent.KEYCODE_ENTER:
                return "KNOB_SELECT";
            default:
                return null;
        }
    }

    private static boolean performAction(String actionName, int keyCode, boolean down) {
        if ("SIRI".equals(actionName)) {
            if (down) {
                com.carup.car.hs5.Hs5SessionState.dispatchSiri(true);
            }
            return true;
        }
        if (down) {
            return true;
        }
        int mapped = keyCode;
        if ("ANSWER".equals(actionName)) {
            mapped = android.view.KeyEvent.KEYCODE_CALL;
        } else if ("HANG_UP".equals(actionName)) {
            mapped = android.view.KeyEvent.KEYCODE_ENDCALL;
        } else if ("PLAY_PAUSE".equals(actionName)) {
            mapped = android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        } else if ("PLAY".equals(actionName)) {
            mapped = android.view.KeyEvent.KEYCODE_MEDIA_PLAY;
        } else if ("PAUSE".equals(actionName)) {
            mapped = android.view.KeyEvent.KEYCODE_MEDIA_PAUSE;
        } else if ("NEXT".equals(actionName)) {
            mapped = android.view.KeyEvent.KEYCODE_MEDIA_NEXT;
        } else if ("PREVIOUS".equals(actionName)) {
            mapped = android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        }
        com.carup.car.hs5.Hs5SessionState.dispatchMediaKey(mapped);
        return true;
    }

    private static boolean forwardWheelKey(int keyCode, boolean down, boolean longPress) {
        if (keyCode == android.view.KeyEvent.KEYCODE_SEARCH || keyCode == 219 || keyCode == 231) {
            if (down) {
                com.carup.car.hs5.Hs5SessionState.dispatchSiri(true);
            }
            return true;
        }
        if (!down) {
            com.carup.car.hs5.Hs5SessionState.dispatchMediaKey(keyCode);
        }
        return true;
    }

    private static final class ListenerBinder extends Binder {
        @Override
        public String getInterfaceDescriptor() {
            return LISTENER_DESC;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            try {
                data.enforceInterface(LISTENER_DESC);
                switch (code) {
                    case 2: {
                        int keyCode = data.readInt();
                        int extra = data.readInt();
                        onHardKey("single", keyCode, extra);
                        break;
                    }
                    case 3: {
                        int keyCode = data.readInt();
                        int extra = data.readInt();
                        onHardKey("long", keyCode, extra);
                        break;
                    }
                    case 4: {
                        int keyCode = data.readInt();
                        int extra = data.readInt();
                        onHardKey("longComplete", keyCode, extra);
                        break;
                    }
                    case 15: {
                        String request = data.readString();
                        Log.i(TAG, "full-screen request=" + request);
                        break;
                    }
                    default:
                        break;
                }
                if (reply != null) reply.writeNoException();
                return true;
            } catch (Throwable failure) {
                Log.w(TAG, "callback tx=" + code + " failed", failure);
                return false;
            }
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
                system = module;
            }
            if (module != null) {
                register(module);
                logSnapshot();
                if (fullScreenRequested) performEnter(module);
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            Log.i(TAG, "Qisi service disconnected: " + name);
            synchronized (LOCK) {
                binding = false;
                registered = false;
                root = null;
                system = null;
            }
        }
    };
}
