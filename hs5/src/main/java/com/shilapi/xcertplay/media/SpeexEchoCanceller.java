package com.shilapi.xcertplay.media;

import android.util.Log;

/**
 * Speex AEC 的 JNI 桥（全限定名必须与 libspeex_echo.so 的静态导出符号严格一致）。
 *
 * so 内符号（arm64/armv7/x86_64 实测，无 JNI_OnLoad、非 RegisterNatives 动态注册）：
 *   Java_com_shilapi_xcertplay_media_SpeexEchoCanceller_nativeCreate
 *   Java_com_shilapi_xcertplay_media_SpeexEchoCanceller_nativeProcess
 *   Java_com_shilapi_xcertplay_media_SpeexEchoCanceller_nativeDestroy
 * 因此本类包名/类名/方法签名不可更改，否则 System.loadLibrary 后调用即
 * UnsatisfiedLinkError。业务封装见 com.carup.car.media.SpeexAec。
 */
public final class SpeexEchoCanceller {

    private static final String TAG = "CarUp-AEC";
    private static volatile Boolean libraryAvailable;

    private SpeexEchoCanceller() {
    }

    /** 库是否可加载（只探测一次；x86 ABI 参照实现未提供 so，返回 false 走旁路）。 */
    public static boolean isAvailable() {
        Boolean cached = libraryAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (SpeexEchoCanceller.class) {
            if (libraryAvailable == null) {
                boolean ok;
                try {
                    System.loadLibrary("speex_echo");
                    ok = true;
                } catch (Throwable t) {
                    Log.w(TAG, "speex_echo library unavailable, AEC bypassed: "
                            + t.getClass().getSimpleName());
                    ok = false;
                }
                libraryAvailable = ok;
            }
            return libraryAvailable;
        }
    }

    public static native long nativeCreate(int frameSize, int filterLength, int sampleRate,
                                           int suppressDb, int activeDb);

    public static native void nativeDestroy(long handle);

    public static native boolean nativeProcess(long handle, short[] mic,
                                               short[] speakerRef, short[] out);
}
