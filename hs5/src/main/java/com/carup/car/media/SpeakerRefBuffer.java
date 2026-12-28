package com.carup.car.media;

import android.os.SystemClock;

/**
 * Lock-free-style synchronized ring buffer holding the latest ~400ms of 16 kHz mono speaker PCM16
 * reference samples for {@link SpeexAec}.
 */
public final class SpeakerRefBuffer {

    private static final int REF_RATE = 16_000;
    private static final int CAP_SAMPLES = 6400; // 400ms @ 16kHz
    private static final long STALE_MS = 250L;

    private static final short[] RING = new short[CAP_SAMPLES];
    private static final Object LOCK = new Object();
    private static int writePos = 0;
    private static int validCount = 0;
    private static long lastFeedMs = 0L;
    /**
     * 最近一次 PCM 写入时的 AudioTrack 播放头（帧），原样保存（参照实现 vf2.a 每次取当前值）。
     * 轨道重建、pause+flush 之后它会从 0 重新计。改前只在变大时更新，新轨的回放头要追过旧值才算「动」，
     * 期间氛围灯节拍一直停在 head_stalled。
     */
    private static volatile long playbackHeadAtFeed = 0L;
    /** 本线程刚写入的回放头：媒体、导航等几个 sink 交替写同一个槽，消费方只取自己写入线程上的那一份。 */
    private static final ThreadLocal<long[]> HEAD_SET_HERE = ThreadLocal.withInitial(() -> new long[]{-1L});

    public static long playbackHeadFrames() {
        return playbackHeadAtFeed;
    }

    public static void setPlaybackHeadFrames(long frames) {
        playbackHeadAtFeed = frames;
        HEAD_SET_HERE.get()[0] = frames;
    }

    /** 本线程最近一次经 {@link #setPlaybackHeadFrames} 写入的回放头；本线程没写过返回 -1。 */
    public static long playbackHeadFramesSetHere() {
        return HEAD_SET_HERE.get()[0];
    }

    private static volatile int currentMediaRate = 0;

    public static void setCurrentMediaRate(int rate) {
        if (rate > 0) {
            currentMediaRate = rate;
        }
    }

    public static int currentMediaRate() {
        return currentMediaRate;
    }

    private SpeakerRefBuffer() {
    }

    public static void feedPcm16(byte[] pcm, int offset, int length, int sampleRate, int channels) {
        if (pcm == null || length <= 0 || sampleRate <= 0 || channels <= 0) {
            return;
        }
        int frameBytes = channels * 2;
        int totalFrames = length / frameBytes;
        if (totalFrames <= 0) {
            return;
        }
        double step = (double) sampleRate / (double) REF_RATE;
        synchronized (LOCK) {
            for (double pos = 0.0; pos < totalFrames; pos += step) {
                int f = (int) pos;
                int base = offset + f * frameBytes;
                if (base + frameBytes > offset + length) {
                    break;
                }
                int sum = 0;
                for (int ch = 0; ch < channels; ch++) {
                    int b = base + ch * 2;
                    short s = (short) ((pcm[b] & 0xFF) | (pcm[b + 1] << 8));
                    sum += s;
                }
                RING[writePos] = (short) (sum / channels);
                writePos = (writePos + 1) % CAP_SAMPLES;
                if (validCount < CAP_SAMPLES) {
                    validCount++;
                }
            }
            lastFeedMs = SystemClock.elapsedRealtime();
        }
    }

    public static boolean drainRef16k(short[] out, int count) {
        if (out == null || count <= 0 || out.length < count) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            if (validCount < count || (now - lastFeedMs) > STALE_MS) {
                return false;
            }
            int start = (writePos - count + CAP_SAMPLES) % CAP_SAMPLES;
            for (int i = 0; i < count; i++) {
                out[i] = RING[(start + i) % CAP_SAMPLES];
            }
            return true;
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            writePos = 0;
            validCount = 0;
            lastFeedMs = 0L;
        }
    }
}
