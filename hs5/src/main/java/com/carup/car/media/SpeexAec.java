package com.carup.car.media;

import android.util.Log;

import com.shilapi.xcertplay.media.SpeexEchoCanceller;

/**
 * Speex 回声消除业务封装（参照实现 22hs5play SpeexEchoCanceller 同构，去 Kotlin 委托）。
 *
 * JNI 实际绑定在 {@link SpeexEchoCanceller}——其全限定名与 libspeex_echo.so 的静态
 * 导出符号严格对应（so 无 JNI_OnLoad，不能换包名）。本类只负责分帧、缓冲与旁路降级。
 *
 * 库缺失/加载失败时 available=false，调用方全程旁路，行为与无 AEC 时完全一致。
 * x86 ABI 参照实现包未提供 speex 库，运行时自动旁路。
 */
public final class SpeexAec {

    private static final String TAG = "CarUp-AEC";
    private static final int DEFAULT_TAIL_MS = 128;
    private static final int ECHO_SUPPRESS_DB = -40;
    private static final int ECHO_SUPPRESS_ACTIVE_DB = -15;

    private long handle;
    private final int frameSamples;
    private final short[] mic;
    private final short[] ref;
    private final short[] out;

    private SpeexAec(long handle, int frameSamples) {
        this.handle = handle;
        this.frameSamples = frameSamples;
        this.mic = new short[frameSamples];
        this.ref = new short[frameSamples];
        this.out = new short[frameSamples];
    }

    /** 库是否可用（探测在 JNI 桥内只做一次）。 */
    public static boolean isAvailable() {
        return SpeexEchoCanceller.isAvailable();
    }

    /**
     * 创建 AEC 实例（默认 128ms 尾长，对齐参照实现 22hs5play：16kHz -> 2048 样本）。
     *
     * @param frameSamples 每帧采样数（16kHz/10ms = 160）
     * @param sampleRate   采样率
     * @return 实例；库不可用或 native 返回 0 时返回 null
     */
    public static SpeexAec create(int frameSamples, int sampleRate) {
        return create(frameSamples, sampleRate, DEFAULT_TAIL_MS);
    }

    /**
     * 滤波器长度：参照实现 nativeCreate 的第二个参数 {@code max(frameSamples, (tailMs * rate) / 1000)}，没有 rate/4 上限。
     */
    static int filterLength(int frameSamples, int sampleRate, int tailMs) {
        return Math.max(frameSamples, (tailMs * sampleRate) / 1000);
    }

    /**
     * 创建指定尾长的 AEC 实例。
     */
    public static SpeexAec create(int frameSamples, int sampleRate, int tailMs) {
        // 参照实现 SpeexEchoCanceller.Companion.create（SpeexEchoCanceller.java:111-115）：只判库可用与 frameSamples > 0，
        // 不校验采样率与尾长；滤波器长度见 filterLength()，不设上限。
        if (!isAvailable() || frameSamples <= 0) {
            return null;
        }
        try {
            int filterLength = filterLength(frameSamples, sampleRate, tailMs);
            long h = SpeexEchoCanceller.nativeCreate(frameSamples, filterLength, sampleRate,
                    ECHO_SUPPRESS_DB, ECHO_SUPPRESS_ACTIVE_DB);
            if (h == 0L) {
                Log.w(TAG, "nativeCreate returned 0, AEC bypassed");
                return null;
            }
            Log.i(TAG, "AEC created frame=" + frameSamples + " filter=" + filterLength
                    + " tailMs=" + tailMs + " rate=" + sampleRate);
            return new SpeexAec(h, frameSamples);
        } catch (Throwable t) {
            Log.w(TAG, "nativeCreate failed, AEC bypassed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    public int getFrameSamples() {
        return frameSamples;
    }

    /**
     * 处理一帧 PCM16（就地写回 mic）。
     *
     * @param micPcm 长度 ≥ frameSamples*2 的麦克风小端 PCM16
     * @param refPcm 长度 ≥ frameSamples 的远端参考采样（扬声器播放侧）
     * @return true=已消除并写回 micPcm；false=旁路未处理
     */
    public synchronized boolean processFrame(byte[] micPcm, short[] refPcm) {
        long h = handle;
        if (h == 0L || micPcm == null || refPcm == null
                || micPcm.length < frameSamples * 2 || refPcm.length < frameSamples) {
            return false;
        }
        try {
            for (int i = 0; i < frameSamples; i++) {
                int b = i * 2;
                mic[i] = (short) ((micPcm[b] & 0xFF) | (micPcm[b + 1] << 8));
                ref[i] = refPcm[i];
            }
            if (!SpeexEchoCanceller.nativeProcess(h, mic, ref, out)) {
                return false;
            }
            for (int i = 0; i < frameSamples; i++) {
                int b = i * 2;
                short s = out[i];
                micPcm[b] = (byte) s;
                micPcm[b + 1] = (byte) (s >> 8);
            }
            return true;
        } catch (Throwable t) {
            // native 异常后关闭实例，避免持续刷错
            Log.w(TAG, "nativeProcess failed, AEC disabled: " + t.getClass().getSimpleName());
            closeQuietly();
            return false;
        }
    }

    public synchronized void closeQuietly() {
        long h = handle;
        handle = 0L;
        if (h != 0L) {
            try {
                SpeexEchoCanceller.nativeDestroy(h);
            } catch (Throwable ignored) {
            }
        }
    }
}
