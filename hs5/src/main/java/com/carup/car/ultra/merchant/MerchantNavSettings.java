package com.carup.car.ultra.merchant;

import com.carup.car.ultra.UltraEntertainmentConfig;

import java.util.Objects;

/** 参照实现 j74 的 25 字段设置快照；原始浮点值保留，使用时再按参照实现方法钳位。 */
public final class MerchantNavSettings {
    public final boolean enabled;
    public final boolean navigation;
    public final boolean album;
    public final float mapZoom;
    public final boolean parkedLyrics;
    public final boolean navigationSafeArea;
    public final float navigationScale;
    public final boolean parkedMusic;
    public final boolean linkedLyrics;
    public final boolean ambientRhythm;
    public final boolean immersiveP;
    public final boolean immersiveN;
    public final int ambientMinimum;
    public final int ambientMaximum;
    public final long ambientPeriodMs;
    public final boolean ambientMusicBeat;
    public final int rhythmMode;
    public final int beatSensitivity;
    public final int beatsPerColor;
    public final int beatDecayMs;
    public final boolean nightAmbientRhythm;
    public final boolean ambientEdge;
    public final boolean foliaLyrics;
    public final int foliaEffect;
    public final boolean onlineLyrics;

    public MerchantNavSettings(boolean enabled, boolean navigation, boolean album, float mapZoom,
                               boolean parkedLyrics, boolean navigationSafeArea, float navigationScale,
                               boolean parkedMusic, boolean linkedLyrics, boolean ambientRhythm,
                               boolean immersiveP, boolean immersiveN, int ambientMinimum,
                               int ambientMaximum, long ambientPeriodMs, boolean ambientMusicBeat,
                               int rhythmMode, int beatSensitivity, int beatsPerColor, int beatDecayMs,
                               boolean nightAmbientRhythm, boolean ambientEdge, boolean foliaLyrics,
                               int foliaEffect, boolean onlineLyrics) {
        this.enabled = enabled;
        this.navigation = navigation;
        this.album = album;
        this.mapZoom = mapZoom;
        this.parkedLyrics = parkedLyrics;
        this.navigationSafeArea = navigationSafeArea;
        this.navigationScale = navigationScale;
        this.parkedMusic = parkedMusic;
        this.linkedLyrics = linkedLyrics;
        this.ambientRhythm = ambientRhythm;
        this.immersiveP = immersiveP;
        this.immersiveN = immersiveN;
        this.ambientMinimum = ambientMinimum;
        this.ambientMaximum = ambientMaximum;
        this.ambientPeriodMs = ambientPeriodMs;
        this.ambientMusicBeat = ambientMusicBeat;
        this.rhythmMode = rhythmMode;
        this.beatSensitivity = beatSensitivity;
        this.beatsPerColor = beatsPerColor;
        this.beatDecayMs = beatDecayMs;
        this.nightAmbientRhythm = nightAmbientRhythm;
        this.ambientEdge = ambientEdge;
        this.foliaLyrics = foliaLyrics;
        this.foliaEffect = foliaEffect;
        this.onlineLyrics = onlineLyrics;
    }

    /** 兼容已有调用：j74 中固定的七个节拍字段使用参照实现默认值。 */
    public MerchantNavSettings(boolean enabled, boolean navigation, boolean album, float mapZoom,
                               boolean parkedLyrics, boolean navigationSafeArea, float navigationScale,
                               boolean parkedMusic, boolean linkedLyrics, boolean ambientRhythm,
                               boolean immersiveP, boolean immersiveN, boolean nightAmbientRhythm,
                               boolean ambientEdge, boolean foliaLyrics, int foliaEffect,
                               boolean onlineLyrics, int rhythmMode) {
        this(enabled, navigation, album, mapZoom, parkedLyrics, navigationSafeArea, navigationScale,
                parkedMusic, linkedLyrics, ambientRhythm, immersiveP, immersiveN, 5, 8, 1000L,
                true, rhythmMode, 100, 2, 350, nightAmbientRhythm, ambientEdge, foliaLyrics,
                foliaEffect, onlineLyrics);
    }

    public static MerchantNavSettings from(UltraEntertainmentConfig config) {
        UltraEntertainmentConfig v = config == null ? UltraEntertainmentConfig.defaults() : config;
        return new MerchantNavSettings(v.enabled, v.navigation, v.album, v.navMapZoom,
                v.parkedLyrics, v.navSafeArea, v.navGlassScale, v.parkedMusic, v.linkedLyrics,
                v.ambientRhythm, v.immersiveP, v.immersiveN, 5, 8, 1000L, true,
                v.ambientRhythmMode, 100, 2, 350, v.exteriorLightRhythm, v.ambientEdge,
                v.foliaLyrics, v.foliaEffect, v.onlineLyrics);
    }

    public static MerchantNavSettings defaults() { return from(UltraEntertainmentConfig.defaults()); }
    public float clampedScale() { return clamp(navigationScale, 0.8f, 1.5f); }
    public float clampedMapZoom() { return clamp(mapZoom, 1f, 1.6f); }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, Float.isFinite(value) ? value : 1f));
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MerchantNavSettings)) return false;
        MerchantNavSettings x = (MerchantNavSettings) o;
        return enabled == x.enabled && navigation == x.navigation && album == x.album
                && Float.compare(mapZoom, x.mapZoom) == 0 && parkedLyrics == x.parkedLyrics
                && navigationSafeArea == x.navigationSafeArea && Float.compare(navigationScale, x.navigationScale) == 0
                && parkedMusic == x.parkedMusic && linkedLyrics == x.linkedLyrics && ambientRhythm == x.ambientRhythm
                && immersiveP == x.immersiveP && immersiveN == x.immersiveN
                && ambientMinimum == x.ambientMinimum && ambientMaximum == x.ambientMaximum
                && ambientPeriodMs == x.ambientPeriodMs && ambientMusicBeat == x.ambientMusicBeat
                && rhythmMode == x.rhythmMode && beatSensitivity == x.beatSensitivity
                && beatsPerColor == x.beatsPerColor && beatDecayMs == x.beatDecayMs
                && nightAmbientRhythm == x.nightAmbientRhythm && ambientEdge == x.ambientEdge
                && foliaLyrics == x.foliaLyrics && foliaEffect == x.foliaEffect && onlineLyrics == x.onlineLyrics;
    }

    @Override public int hashCode() {
        return Objects.hash(enabled, navigation, album, mapZoom, parkedLyrics, navigationSafeArea,
                navigationScale, parkedMusic, linkedLyrics, ambientRhythm, immersiveP, immersiveN,
                ambientMinimum, ambientMaximum, ambientPeriodMs, ambientMusicBeat, rhythmMode,
                beatSensitivity, beatsPerColor, beatDecayMs, nightAmbientRhythm, ambientEdge,
                foliaLyrics, foliaEffect, onlineLyrics);
    }
}
