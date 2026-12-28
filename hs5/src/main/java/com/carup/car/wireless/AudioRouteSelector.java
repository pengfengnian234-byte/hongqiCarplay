package com.carup.car.wireless;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Locale;

/**
 * CarPlay Siri/ringtone bus preference.
 *
 * USAGE_ASSISTANT -> BUS09_CARPLAY_SIRI
 * USAGE_NOTIFICATION_RINGTONE -> BUS10_CARPLAY_RINGTONE
 *
 * The 3092/3110 audio policy exposes these as TYPE_BUS device ports. The route
 * is requested on the AudioTrack and verified once after playback starts; a
 * mismatch triggers one retry. Missing devices keep the system default.
 */
public final class AudioRouteSelector {
    private static final String TAG = "CarUpAudioRoute";
    private static volatile Handler mainHandler;
    private static volatile Context app;

    private static Handler mainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        return h;
    }
    /** 22hs5play speech_output_trim_db_v1 = -3 dB (linear gain 10^(-3/20)). */
    private static final float HS5_SPEECH_TRIM = 0.70794576f;
    private static final java.util.Map<AudioTrack, Float> TRACK_TRIM =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<AudioTrack, Float>());

    private AudioRouteSelector() { }

    /** Idempotent; never caches a "device missing" failure. */
    public static void init(Context context) {
        if (context == null) return;
        Context application = context.getApplicationContext();
        if (application != null) {
            app = application;
            MicInputRouter.init(application);
        }
    }

    public static void route(AudioTrack track) {
        routeInternal(track, -1);
    }

    public static void routeWithMeta(AudioTrack track, Object mappedChannel, int streamType) {
        if (track == null) return;
        int usage = -1;
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                AudioAttributes attributes = track.getAudioAttributes();
                usage = attributes == null ? -1 : attributes.getUsage();
            } catch (Throwable ignored) {}
        }
        if (usage < 0) {
            usage = inferUsage(mappedChannel, streamType);
        }
        routeInternal(track, usage);
    }

    private static int inferUsage(Object mappedChannel, int streamType) {
        if (mappedChannel != null) {
            String name = String.valueOf(mappedChannel).toUpperCase(Locale.US);
            if (name.contains("NAV")) {
                return AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE;
            }
            if (name.contains("MEDIA") || name.contains("MUSIC") || name.contains("MAIN")) {
                return AudioAttributes.USAGE_MEDIA;
            }
            if (name.contains("SPEECH") || name.contains("SIRI") || name.contains("ASSIST")) {
                return adjustUsage(AudioAttributes.USAGE_ASSISTANT);
            }
            if (name.contains("RING") || name.contains("ALERT")) {
                return adjustUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE);
            }
            if (name.contains("PHONE") || name.contains("CALL") || name.contains("TELE") || name.contains("VOICE")) {
                return AudioAttributes.USAGE_VOICE_COMMUNICATION;
            }
        }
        switch (streamType) {
            case AudioManager.STREAM_VOICE_CALL:
                return AudioAttributes.USAGE_VOICE_COMMUNICATION;
            case AudioManager.STREAM_RING:
                return adjustUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE);
            case AudioManager.STREAM_NOTIFICATION:
                return AudioAttributes.USAGE_NOTIFICATION;
            case AudioManager.STREAM_SYSTEM:
                return AudioAttributes.USAGE_ASSISTANCE_SONIFICATION;
            case AudioManager.STREAM_MUSIC:
                return AudioAttributes.USAGE_MEDIA;
            default:
                return -1;
        }
    }

    public static Context getAppContext() {
        return app;
    }

    /**
     * 直接使用参照实现 22hs5play 的 audio_focus_enabled_v1（不再兼容旧键）。
     */
    public static boolean isAudioFocusEnabled(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            return ctx.getSharedPreferences("xcertplay_airplay", 0)
                    .getBoolean("audio_focus_enabled_v1", true);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static float duckGainForPercent(int percent) {
        return Math.max(0, Math.min(100, percent)) / 100.0f;
    }

    public static float resolveDuckGain(float rawDuckGain) {
        if (rawDuckGain > 0.001f && rawDuckGain < 0.99f && app != null) {
            try {
                android.content.SharedPreferences sp = app.getSharedPreferences("xcertplay_airplay", 0);
                boolean duckEnabled = sp.getBoolean("audio_duck_enabled_v1", true);
                if (!duckEnabled) {
                    return 1.0f;
                }
                int pct = sp.getInt("audio_duck_percent_v1", 80);
                return duckGainForPercent(pct);
            } catch (Throwable ignored) {
            }
        }
        return rawDuckGain;
    }

    /** 参照实现 el zk case3 同款：非 MEDIA 通道 gain=10^((speechTrim + (NAV?navTrim:0))/20)。 */
    public static float merchantTrimGain(Object mappedChannel) {
        if (app == null) return 1.0f;
        try {
            String name = mappedChannel == null ? "" : String.valueOf(mappedChannel).toUpperCase(Locale.US);
            if (name.contains("MEDIA")) return 1.0f;
            android.content.SharedPreferences sp =
                    app.getSharedPreferences("xcertplay_airplay", 0);
            int speech = Math.max(-12, Math.min(0, sp.getInt("speech_output_trim_db_v1", -3)));
            int db = speech;
            if (name.contains("NAV")) {
                db += Math.max(-20, Math.min(0, sp.getInt("hs5_navigation_trim_db", 0)));
            }
            if (db == 0) return 1.0f;
            return (float) Math.pow(10.0d, db / 20.0d);
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    public static float applyTrim(AudioTrack track, float volume) {
        if (track == null) return volume;
        Float trim = TRACK_TRIM.get(track);
        float scaled = volume * (trim == null ? 1.0f : trim.floatValue());
        return scaled < 0f ? 0f : (scaled > 1f ? 1f : scaled);
    }

    private static boolean isHs5Unit() {
        try {
            return app != null && com.carup.car.panel.Hs5FirmwareCheck.detect(app).isHs5SosCapable;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean routeInternal(AudioTrack track, int explicitUsage) {
        if (track == null || app == null || Build.VERSION.SDK_INT < 23) return false;
        try {
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                Log.i(TAG, "track not initialized; keep default route");
                return false;
            }
            int usage = explicitUsage;
            if (usage < 0 && Build.VERSION.SDK_INT >= 29) {
                AudioAttributes attributes = track.getAudioAttributes();
                usage = attributes == null ? -1 : attributes.getUsage();
            }
            boolean isHs5 = isHs5Unit();
            float gain = 1.0f;
            if (usage == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE) {
                int navDb = 0;
                int speechDb = 0;
                try {
                    android.content.SharedPreferences sp = app.getSharedPreferences("xcertplay_airplay", 0);
                    navDb = sp.getInt("hs5_navigation_trim_db", 0);
                    navDb = Math.max(-20, Math.min(0, navDb));
                    if (isHs5) {
                        speechDb = sp.getInt("speech_output_trim_db_v1", -3);
                        speechDb = Math.max(-12, Math.min(0, speechDb));
                    }
                } catch (Throwable ignored) {
                }
                int totalDb = navDb + speechDb;
                if (totalDb != 0) {
                    gain = (float) Math.pow(10.0, totalDb / 20.0);
                }
                if (gain < 1.0f) {
                    TRACK_TRIM.put(track, gain);
                    if (Build.VERSION.SDK_INT >= 21) {
                        track.setVolume(gain);
                    }
                    Log.i(TAG, "applied nav trim=" + totalDb + "dB (nav=" + navDb + ", speech=" + speechDb + ")");
                } else {
                    TRACK_TRIM.remove(track);
                }
            } else if (isHs5 && usage > 0 && usage != AudioAttributes.USAGE_MEDIA) {
                int speechDb = -3;
                try {
                    speechDb = app.getSharedPreferences("xcertplay_airplay", 0)
                            .getInt("speech_output_trim_db_v1", -3);
                    speechDb = Math.max(-12, Math.min(0, speechDb));
                } catch (Throwable ignored) {
                }
                gain = speechDb == 0 ? 1.0f : (float) Math.pow(10.0, speechDb / 20.0);
                if (gain < 1.0f) {
                    TRACK_TRIM.put(track, gain);
                    if (Build.VERSION.SDK_INT >= 21) {
                        track.setVolume(gain);
                    }
                    Log.i(TAG, "applied HS5 speech trim=" + speechDb + "dB usage=" + usage);
                } else {
                    TRACK_TRIM.remove(track);
                }
            } else if (usage == AudioAttributes.USAGE_MEDIA) {
                TRACK_TRIM.remove(track);
            }
            String[] target = targetFor(usage);
            if (target == null) return false;
            final String bus = target[0];
            final String keyword = target[1];
            AudioManager manager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) {
                Log.i(TAG, "AudioManager unavailable usage=" + usage);
                return false;
            }
            AudioDeviceInfo selected = findBus(manager, bus, keyword);
            if (selected == null) {
                Log.i(TAG, "bus not visible usage=" + usage + " want=" + bus
                        + " devices=" + describe(manager));
                return false;
            }
            boolean accepted = track.setPreferredDevice(selected);
            String routed = routedOf(track);
            Log.i(TAG, "usage=" + usage + " want=" + bus + " accepted=" + accepted
                    + " routed=" + routed);
            if (Build.VERSION.SDK_INT >= 24) {
                final int finalUsage = usage;
                final AudioDeviceInfo expected = selected;
                mainHandler().postDelayed(() -> verifyLater(track, finalUsage, bus, expected), 500L);
            }
            return accepted;
        } catch (Throwable failure) {
            // Never break AudioTrack creation because of an optional route hint.
            Log.w(TAG, "route failed", failure);
            return false;
        }
    }

    private static void verifyLater(AudioTrack track, int usage, String bus,
                                    AudioDeviceInfo expected) {
        try {
            if (track.getState() != AudioTrack.STATE_INITIALIZED || track.getPlayState() ==
                    AudioTrack.PLAYSTATE_STOPPED) {
                return;
            }
            AudioDeviceInfo actual = track.getRoutedDevice();
            if (actual != null && actual.getType() == AudioDeviceInfo.TYPE_BUS
                    && expected.getAddress() != null
                    && expected.getAddress().equals(actual.getAddress())) {
                return;
            }
            boolean retried = track.setPreferredDevice(expected);
            Log.i(TAG, "route retry usage=" + usage + " bus=" + bus + " accepted=" + retried
                    + " routed=" + routedOf(track));
        } catch (Throwable failure) {
            Log.w(TAG, "route retry failed", failure);
        }
    }

    /** Adjusts assistant/ringtone usages to VOICE_COMMUNICATION (2 -> BUS03_CALL). */
    public static int adjustUsage(int usage) {
        if (usage == AudioAttributes.USAGE_ASSISTANT
                || usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE) {
            return AudioAttributes.USAGE_VOICE_COMMUNICATION;
        }
        return usage;
    }

    /** Usage -> {BUSxx, address keyword} from the 3092/3110 audio policy (Siri/ringtone routed to BUS03 on HS5). */
    private static String[] targetFor(int usage) {
        boolean isHs5 = isHs5Unit();
        switch (usage) {
            case AudioAttributes.USAGE_MEDIA:
                return new String[]{"BUS00", "MEDIA"};
            case AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE:
                return new String[]{"BUS01", "NAVIGATION"};
            case AudioAttributes.USAGE_NOTIFICATION:
            case AudioAttributes.USAGE_ASSISTANCE_SONIFICATION:
                return new String[]{"BUS02", "SYSTEM"};
            case AudioAttributes.USAGE_VOICE_COMMUNICATION:
            case AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING:
                return new String[]{"BUS03", "CALL"};
            case AudioAttributes.USAGE_ASSISTANT:
                return isHs5 ? new String[]{"BUS03", "CALL"} : new String[]{"BUS09", "CARPLAY_SIRI"};
            case AudioAttributes.USAGE_NOTIFICATION_RINGTONE:
                return isHs5 ? new String[]{"BUS03", "CALL"} : new String[]{"BUS10", "CARPLAY_RINGTONE"};
            default:
                return null;
        }
    }

    private static AudioDeviceInfo findBus(AudioManager manager, String bus, String keyword) {
        java.util.List<AudioDeviceInfo> matches = new java.util.ArrayList<>();
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device == null || device.getType() != AudioDeviceInfo.TYPE_BUS) continue;
            String address = device.getAddress();
            if (address == null) continue;
            String upper = address.toUpperCase(Locale.US);
            if (upper.contains(bus) || upper.contains(keyword)) {
                matches.add(device);
            }
        }
        if (matches.size() == 1) {
            return matches.get(0);
        }
        for (AudioDeviceInfo device : matches) {
            String upper = device.getAddress().toUpperCase(Locale.US);
            if (upper.startsWith(bus)) {
                return device;
            }
        }
        return null;
    }

    private static String routedOf(AudioTrack track) {
        if (Build.VERSION.SDK_INT < 24) return "api<24";
        try {
            AudioDeviceInfo actual = track.getRoutedDevice();
            return actual == null ? "null"
                    : actual.getType() + "/" + actual.getAddress();
        } catch (Throwable failure) {
            return "error:" + failure.getClass().getSimpleName();
        }
    }

    private static String describe(AudioManager manager) {
        StringBuilder out = new StringBuilder();
        try {
            for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (out.length() > 0) out.append(',');
                out.append(device.getType()).append(':').append(device.getAddress());
            }
        } catch (Throwable ignored) {
        }
        return out.toString();
    }
}
