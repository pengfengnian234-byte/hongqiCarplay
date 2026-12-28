package com.shilapi.xcertplay.airplay.ultra;

import android.util.Log;

/**
 * JNI bridge for reference implementation libhqplay_ultra.so (auth-free CarPlay Ultra state machine).
 */
public final class LiviUltraNative {
    private static final String TAG = "CARUP-ULTRA-JNI";
    private static volatile boolean loaded;

    static {
        try {
            System.loadLibrary("hqplay_ultra");
            loaded = true;
        } catch (Throwable t) {
            loaded = false;
            try {
                Log.w(TAG, "libhqplay_ultra not loaded: " + t.getClass().getSimpleName());
            } catch (Throwable ignored) {
            }
        }
    }

    private LiviUltraNative() {
    }

    public static boolean isNativeAvailable() {
        return loaded;
    }

    public static native long create(byte[] configBplist);

    public static native byte[] call(long handle, byte[] requestBplist);

    public static native byte[] dashboard(byte[] geometryBplist);

    public static native void destroy(long handle);
}
