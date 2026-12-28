package com.carup.car.wireless;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioTrack;
import android.util.Log;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * HS5 音乐时钟漂移 PI 校正（对齐 22hs5play el.java E() + s32）与导航空闲 2 秒释放焦点。
 */
public final class AudioClockAndNavHelper {
    private static final String TAG = "CarUpAudioClock";
    private static final String PREFS = "xcertplay_airplay";
    private static final String KEY_CLOCK_CORRECTION = "hs5_music_clock_correction";

    private static volatile double persistedBias = 0.0;
    private static volatile int persistedBaseRate = 0;
    private static volatile long lastClockTickNs = 0L;
    private static final long BIAS_RESET_IDLE_NS = 30_000_000_000L;
    private static final Map<AudioTrack, DriftState> DRIFT_STATES =
            Collections.synchronizedMap(new WeakHashMap<AudioTrack, DriftState>());
    private static final Map<AudioTrack, Boolean> NAV_IDLE_RELEASED =
            Collections.synchronizedMap(new WeakHashMap<AudioTrack, Boolean>());

    private AudioClockAndNavHelper() {
    }

    private static final class DriftState {
        final int baseRate;
        int lastRate;
        long lastHeadRaw;
        long headUnwrapped;
        Double smoothedErr;
        long lastSampleNs;
        long lastAdjustNs;
        boolean disabled;

        DriftState(int baseRate) {
            this.baseRate = baseRate;
            this.lastRate = baseRate;
        }

        long unwrapHead(int rawHead) {
            long unsigned = rawHead & 0xFFFFFFFFL;
            if (unsigned < lastHeadRaw && (lastHeadRaw - unsigned) > 0x80000000L) {
                headUnwrapped += 0x100000000L;
            }
            lastHeadRaw = unsigned;
            return headUnwrapped + unsigned;
        }
    }

    public static void onPlaybackTick(
            AudioTrack track,
            Object mappedChannel,
            long totalWrittenFrames,
            int startThresholdBytes,
            int frameBytes,
            boolean playbackStarted) {
        Context ctx = AudioRouteSelector.getAppContext();
        onPlaybackTick(ctx, track, mappedChannel, totalWrittenFrames, startThresholdBytes, frameBytes, playbackStarted);
    }

    public static void onPlaybackTick(
            Context ctx,
            AudioTrack track,
            Object mappedChannel,
            long totalWrittenFrames,
            int startThresholdBytes,
            int frameBytes,
            boolean playbackStarted) {
        if (track == null || !playbackStarted || frameBytes <= 0 || mappedChannel == null) {
            return;
        }
        String chName = String.valueOf(mappedChannel).toUpperCase(Locale.US);
        if (!chName.contains("MEDIA")) {
            return;
        }
        if (ctx == null) {
            return;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, 0);
            if (!sp.getBoolean(KEY_CLOCK_CORRECTION, true)) {
                return;
            }
        } catch (Throwable ignored) {
            return;
        }
        DriftState st = DRIFT_STATES.get(track);
        if (st == null) {
            int baseRate = 0;
            try {
                baseRate = track.getSampleRate();
            } catch (Throwable ignored) {
            }
            if (baseRate <= 0) {
                return;
            }
            long initNs = System.nanoTime();
            if (persistedBaseRate != baseRate || lastClockTickNs == 0L
                    || (initNs - lastClockTickNs) > BIAS_RESET_IDLE_NS) {
                persistedBias = 0.0;
                persistedBaseRate = baseRate;
            }
            st = new DriftState(baseRate);
            st.smoothedErr = persistedBias;
            DRIFT_STATES.put(track, st);
        }
        if (st.disabled) {
            return;
        }

        long targetFrames = Math.max(1L, ((long) startThresholdBytes) / frameBytes);
        long headFrames;
        try {
            headFrames = st.unwrapHead(track.getPlaybackHeadPosition());
        } catch (Throwable t) {
            return;
        }
        long bufferedFrames = Math.max(0L, totalWrittenFrames - headFrames);
        long nowNs = System.nanoTime();
        double err = ((double) (bufferedFrames - targetFrames)) / (double) targetFrames;
        if (st.smoothedErr == null || st.lastSampleNs == 0L || (nowNs - st.lastSampleNs) > 250_000_000L) {
            st.smoothedErr = err;
        } else {
            double alpha = 1.0 - Math.exp(-((double) (nowNs - st.lastSampleNs)) / 5.0e9);
            st.smoothedErr = st.smoothedErr + alpha * (err - st.smoothedErr);
        }
        st.lastSampleNs = nowNs;
        lastClockTickNs = nowNs;

        if (st.lastAdjustNs != 0L && (nowNs - st.lastAdjustNs) < 1_000_000_000L) {
            return;
        }
        double dtSec = st.lastAdjustNs == 0L
                ? 0.0
                : Math.min(2.0, ((double) (nowNs - st.lastAdjustNs)) / 1.0e9);
        st.lastAdjustNs = nowNs;

        double smoothed = st.smoothedErr;
        double bias = clamp(persistedBias + 0.001 * smoothed * dtSec, -0.015, 0.015);
        persistedBias = bias;
        double ratio = 1.0 + clamp(0.03 * smoothed + bias, -0.015, 0.015);
        int targetRate = (int) Math.round(st.baseRate * ratio);
        if (targetRate <= 0 || targetRate == st.lastRate) {
            return;
        }

        int res;
        try {
            res = track.setPlaybackRate(targetRate);
        } catch (Throwable t) {
            res = -1;
        }
        if (res == AudioTrack.SUCCESS) {
            st.lastRate = targetRate;
        } else {
            st.disabled = true;
            Log.w(TAG, "Audio: clock trim off audioType=" + chName
                    + " rate=" + targetRate + " result=" + res);
        }
    }

    public static boolean shouldReleaseIdleNavigation(
            Object mappedChannel, boolean playbackStarted, long lastArrivalNs) {
        return shouldReleaseIdleNavigation(null, mappedChannel, playbackStarted, lastArrivalNs);
    }

    public static boolean shouldReleaseIdleNavigation(
            AudioTrack track, Object mappedChannel, boolean playbackStarted, long lastArrivalNs) {
        if (mappedChannel == null || lastArrivalNs <= 0L) {
            return false;
        }
        String chName = String.valueOf(mappedChannel).toUpperCase(Locale.US);
        if (!chName.contains("NAV")) {
            return false;
        }
        long idleNs = System.nanoTime() - lastArrivalNs;
        if (idleNs >= 2_000_000_000L) {
            if (track != null) {
                NAV_IDLE_RELEASED.put(track, Boolean.TRUE);
            }
            Log.i(TAG, "audio focus released after navigation idle ms=" + (idleNs / 1_000_000L));
            return true;
        }
        return false;
    }

    public static void onDuckOrFocusChanged(AudioTrack track) {
        if (track == null) {
            return;
        }
        DriftState st = DRIFT_STATES.get(track);
        if (st != null) {
            st.smoothedErr = null;
            st.lastSampleNs = 0L;
            st.lastAdjustNs = 0L;
        }
    }

    public static boolean consumeNavFocusReacquireNeeded(AudioTrack track) {
        return track != null && Boolean.TRUE.equals(NAV_IDLE_RELEASED.remove(track));
    }

    public static void onTrackReleased(AudioTrack track) {
        if (track != null) {
            DRIFT_STATES.remove(track);
            NAV_IDLE_RELEASED.remove(track);
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
