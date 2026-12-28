package com.carup.car.ultra;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Configuration store for CarPlay Ultra entertainment, lyrics, ambient rhythm,
 * and navigation glass/zoom controls.
 *
 * 各开关的缺省值与参照实现 qp2.E（qp2.java:81-116）一致：除 folia_lyrics=false、immersive_n=false 外默认开。
 * 已落盘的键原样读出，不做重置（参照实现没有「重置开关」的迁移）。
 */
public final class UltraEntertainmentConfig {
    public static final String PREFS_NAME = "hs5_ultra_v2";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_PARKED_MUSIC = "parked_music";
    public static final String KEY_ALBUM = "album";
    public static final String KEY_PARKED_LYRICS = "parked_lyrics";
    public static final String KEY_FOLIA_LYRICS = "folia_lyrics";
    public static final String KEY_FOLIA_EFFECT = "folia_effect";
    public static final String KEY_ONLINE_LYRICS = "online_lyrics";
    public static final String KEY_LINKED_LYRICS = "linked_lyrics";
    public static final String KEY_AMBIENT_RHYTHM = "ambient_rhythm";
    public static final String KEY_AMBIENT_RHYTHM_MODE = "rhythm_mode";
    public static final String KEY_AMBIENT_EDGE = "ambient_edge";
    public static final String KEY_NAVIGATION = "navigation";
    public static final String KEY_NAV_GLASS_SCALE = "navigation_scale";
    public static final String KEY_NAV_MAP_ZOOM = "map_zoom";
    public static final String KEY_IMMERSIVE_P = "immersive_p";
    public static final String KEY_IMMERSIVE_N = "immersive_n";
    public static final String KEY_EXTERIOR_LIGHT_RHYTHM = "night_ambient_rhythm";
    public static final String KEY_NAV_SAFE_AREA = "navigation_safe_area";

    private static final String LEGACY_PREFIX = "ultra_";
    private static final String KEY_RHYTHM_CONTROLS_REVISION = "rhythm_controls_revision";
    private static final String KEY_MAP_LAYOUT_REVISION = "map_layout_revision";
    /**
     * 旧键名保留：只在 save() 里当「已升级」标记写入，load() 不再据它重置任何开关。
     * 参照实现 qp2.E 只有三个迁移（节拍键、map_zoom、残留旧布局键），没有「把开关写回默认开」的迁移；
     * v2 旧版的「迁移 2」会把用户已关闭的开关强制打开，已去掉。
     */
    private static final String KEY_DEFAULTS_REVISION = "ultra_default_off_rev";
    private static final int CURRENT_DEFAULTS_REVISION = 2;
    private static final String KEY_LEGACY_AMBIENT_MUSIC_BEAT = "ambient_music_beat";
    /** 参照实现 j74.z：7 个旧节拍键。 */
    private static final String[] LEGACY_RHYTHM_KEYS = {
            "ambient_music_beat", "beat_sensitivity", "beats_per_color", "beat_decay_ms",
            "ambient_minimum", "ambient_maximum", "ambient_period_ms"};
    /** 参照实现 j74.A：16 个旧布局键。 */
    private static final String[] LEGACY_LAYOUT_KEYS = {
            "left", "right", "artwork_color", "night", "auto_night", "navigation_colors",
            "dial_scale", "native_v15_digits", "left_dial_x", "left_dial_y",
            "right_dial_x", "right_dial_y", "free_dial_cx", "free_dial_cy",
            "dynamic", "static_decoration_revision"};

    public static final int FOLIA_FUME = 0;
    public static final int FOLIA_LUMI = 1;
    public static final int FOLIA_CAD = 2;
    public static final int FOLIA_PAT = 3;
    public static final int FOLIA_CAPPELLA = 4;
    public static final int FOLIA_TILT = 5;
    public static final int FOLIA_DIORAMA = 6;
    public static final int FOLIA_PENDOLO = 7;

    public static final int RHYTHM_MODE_SMART = 0;
    public static final int RHYTHM_MODE_BASS = 1;

    public static final String[] FOLIA_EFFECT_NAMES = {
            "浮名", "流光", "心象", "云阶", "群唱", "倾诉", "镜台", "时计"
    };

    public static final String[] FOLIA_EFFECT_DESCS = {
            "整行如炊烟上浮，透明度与大小缓慢呼吸",
            "逐词从左向右点亮，扫描头词放大",
            "当前词脉冲放大，前后邻词微应",
            "逐词错峰上浮，像云一层层铺开",
            "双屏对唱：左屏左入、右屏右入，镜像呼吸",
            "整行轻微摇摆，词间垂直错峰",
            "每个词下方带压扁倒影",
            "整行钟摆式水平摆动，词垂直浮动"
    };

    public interface Listener {
        void onConfigChanged(UltraEntertainmentConfig config);
    }

    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    public final boolean enabled;
    public final boolean parkedMusic;
    public final boolean album;
    public final boolean parkedLyrics;
    public final boolean foliaLyrics;
    public final int foliaEffect;
    public final boolean onlineLyrics;
    public final boolean linkedLyrics;
    public final boolean ambientRhythm;
    public final int ambientRhythmMode;
    public final boolean ambientEdge;
    public final boolean navigation;
    public final float navGlassScale;
    public final float navMapZoom;
    public final boolean immersiveP;
    public final boolean immersiveN;
    public final boolean exteriorLightRhythm;
    public final boolean navSafeArea;

    public UltraEntertainmentConfig(
            boolean enabled,
            boolean parkedMusic,
            boolean album,
            boolean parkedLyrics,
            boolean foliaLyrics,
            int foliaEffect,
            boolean onlineLyrics,
            boolean linkedLyrics,
            boolean ambientRhythm,
            int ambientRhythmMode,
            boolean ambientEdge,
            boolean navigation,
            float navGlassScale,
            float navMapZoom) {
        this(enabled, parkedMusic, album, parkedLyrics, foliaLyrics, foliaEffect,
                onlineLyrics, linkedLyrics, ambientRhythm, ambientRhythmMode, ambientEdge,
                navigation, navGlassScale, navMapZoom, true, false, true, true);
    }

    public UltraEntertainmentConfig(
            boolean enabled,
            boolean parkedMusic,
            boolean album,
            boolean parkedLyrics,
            boolean foliaLyrics,
            int foliaEffect,
            boolean onlineLyrics,
            boolean linkedLyrics,
            boolean ambientRhythm,
            int ambientRhythmMode,
            boolean ambientEdge,
            boolean navigation,
            float navGlassScale,
            float navMapZoom,
            boolean immersiveP,
            boolean immersiveN,
            boolean exteriorLightRhythm,
            boolean navSafeArea) {
        this.enabled = enabled;
        this.parkedMusic = parkedMusic;
        this.album = album;
        this.parkedLyrics = parkedLyrics;
        this.foliaLyrics = foliaLyrics;
        this.foliaEffect = clampInt(foliaEffect, 0, FOLIA_EFFECT_NAMES.length - 1);
        this.onlineLyrics = onlineLyrics;
        this.linkedLyrics = linkedLyrics;
        this.ambientRhythm = ambientRhythm;
        this.ambientRhythmMode = (ambientRhythmMode == RHYTHM_MODE_BASS) ? RHYTHM_MODE_BASS : RHYTHM_MODE_SMART;
        this.ambientEdge = ambientEdge;
        this.navigation = navigation;
        this.navGlassScale = clampFloat(navGlassScale, 0.8f, 1.5f);
        this.navMapZoom = clampFloat(navMapZoom, 1.0f, 1.6f);
        this.immersiveP = immersiveP;
        this.immersiveN = immersiveN;
        this.exteriorLightRhythm = exteriorLightRhythm;
        this.navSafeArea = navSafeArea;
    }

    /** Exact reference implementation P/N gear gating (0=P, 2=N). */
    public boolean allowsGear(int gear) {
        // 参照实现 t54.b / r64.e：P(0) 只认 immersiveP，N(2) 只认 immersiveN（无 parkedMusic 回退）
        if (gear == 0) {
            return immersiveP;
        }
        if (gear == 2) {
            return immersiveN;
        }
        return false;
    }

    public static UltraEntertainmentConfig defaults() {
        return new UltraEntertainmentConfig(
                true, true, true, true, false, FOLIA_FUME,
                true, true, true, RHYTHM_MODE_BASS, true,
                true, 1.0f, 1.0f,
                true, false, true, true);
    }

    public static UltraEntertainmentConfig load(Context ctx) {
        if (ctx == null) {
            return defaults();
        }
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (sp == null) {
                return defaults();
            }
            return load(sp);
        } catch (Throwable ignored) {
            return defaults();
        }
    }

    /** 参照实现 qp2.E：三个迁移 + 按参照实现默认值读出各键。抽出来便于单测（不依赖 Context）。 */
    static UltraEntertainmentConfig load(SharedPreferences sp) {
        if (sp == null) {
            return defaults();
        }
        try {
            if (sp.getInt(KEY_RHYTHM_CONTROLS_REVISION, 0) < 1) {
                // 参照实现 qp2.java:49：ambient_music_beat / ambient_rhythm / night_ambient_rhythm 三个键的缺省值都是 true
                boolean beat = sp.getBoolean(KEY_LEGACY_AMBIENT_MUSIC_BEAT, true)
                        && (sp.getBoolean(KEY_AMBIENT_RHYTHM, true)
                        || sp.getBoolean(KEY_EXTERIOR_LIGHT_RHYTHM, true));
                // 参照实现 qp2.E：revision<1 → 迁移 + 物理删除 7 个旧节拍键
                android.content.SharedPreferences.Editor ed = sp.edit()
                        .putBoolean(KEY_AMBIENT_RHYTHM, beat)
                        .putBoolean(KEY_EXTERIOR_LIGHT_RHYTHM, beat)
                        .putBoolean(KEY_AMBIENT_EDGE, beat)
                        .putInt(KEY_RHYTHM_CONTROLS_REVISION, 1);
                for (String k : LEGACY_RHYTHM_KEYS) {
                    ed.remove(k);
                }
                ed.apply();
            } else {
                // 参照实现 qp2.E：revision>=1 但残留任一旧节拍键 → 整组删除
                for (String k : LEGACY_RHYTHM_KEYS) {
                    if (sp.contains(k)) {
                        android.content.SharedPreferences.Editor ed = sp.edit();
                        for (String kk : LEGACY_RHYTHM_KEYS) {
                            ed.remove(kk);
                        }
                        ed.apply();
                        break;
                    }
                }
            }
            if (sp.getInt(KEY_MAP_LAYOUT_REVISION, 0) < 1) {
                sp.edit()
                        .putFloat(KEY_NAV_MAP_ZOOM, 1.0f)
                        .putInt(KEY_MAP_LAYOUT_REVISION, 1)
                        .apply();
            }
            // 参照实现 qp2.E 没有「重置开关」的迁移：v2 旧版在这里把 8 个开关强制写回默认开
            //（从参照实现版覆盖安装的用户，关掉的驻车音乐 / 停车歌词 / 氛围节拍会被一次性打开），已去掉。
            // 参照实现 qp2.E：残留任一旧布局键（j74.A 16 个）→ 整组物理删除
            for (String k : LEGACY_LAYOUT_KEYS) {
                if (sp.contains(k)) {
                    android.content.SharedPreferences.Editor ed = sp.edit();
                    for (String kk : LEGACY_LAYOUT_KEYS) {
                        ed.remove(kk);
                    }
                    ed.apply();
                    break;
                }
            }
            // 各键缺省值 = 参照实现 qp2.java:81-116 的 getBoolean(key, 默认)：只有 folia_lyrics / immersive_n 默认关。
            return new UltraEntertainmentConfig(
                    readBool(sp, KEY_ENABLED, "ultra_entertainment_enabled", true),
                    readBool(sp, KEY_PARKED_MUSIC, "ultra_parked_music", true),
                    readBool(sp, KEY_ALBUM, "ultra_album", true),
                    readBool(sp, KEY_PARKED_LYRICS, "ultra_parked_lyrics", true),
                    readBool(sp, KEY_FOLIA_LYRICS, "ultra_folia_lyrics", false),
                    readInt(sp, KEY_FOLIA_EFFECT, "ultra_folia_effect", FOLIA_FUME),
                    readBool(sp, KEY_ONLINE_LYRICS, "ultra_online_lyrics", true),
                    readBool(sp, KEY_LINKED_LYRICS, "ultra_linked_lyrics", true),
                    readBool(sp, KEY_AMBIENT_RHYTHM, "ultra_ambient_rhythm", true),
                    readRhythmMode(sp),
                    readBool(sp, KEY_AMBIENT_EDGE, "ultra_ambient_edge", true),
                    readBool(sp, KEY_NAVIGATION, "ultra_navigation", true),
                    readFloat(sp, KEY_NAV_GLASS_SCALE, "ultra_nav_glass_scale", 1.0f),
                    readFloat(sp, KEY_NAV_MAP_ZOOM, "ultra_nav_map_zoom", 1.0f),
                    readBool(sp, KEY_IMMERSIVE_P, "ultra_immersive_p", true),
                    readBool(sp, KEY_IMMERSIVE_N, "ultra_immersive_n", false),
                    readBool(sp, KEY_EXTERIOR_LIGHT_RHYTHM, "ultra_night_ambient_rhythm", true),
                    readBool(sp, KEY_NAV_SAFE_AREA, "ultra_navigation_safe_area", true));
        } catch (Throwable ignored) {
            return defaults();
        }
    }

    private static boolean readBool(SharedPreferences sp, String key, String legacyKey, boolean fallback) {
        if (sp.contains(key)) return sp.getBoolean(key, fallback);
        if (sp.contains(legacyKey)) return sp.getBoolean(legacyKey, fallback);
        return fallback;
    }

    private static int readInt(SharedPreferences sp, String key, String legacyKey, int fallback) {
        if (sp.contains(key)) return sp.getInt(key, fallback);
        if (sp.contains(legacyKey)) return sp.getInt(legacyKey, fallback);
        return fallback;
    }

    private static float readFloat(SharedPreferences sp, String key, String legacyKey, float fallback) {
        if (sp.contains(key)) return sp.getFloat(key, fallback);
        if (sp.contains(legacyKey)) return sp.getFloat(legacyKey, fallback);
        return fallback;
    }

    private static int readRhythmMode(SharedPreferences sp) {
        if (sp.contains(KEY_AMBIENT_RHYTHM_MODE)) {
            try {
                String raw = sp.getString(KEY_AMBIENT_RHYTHM_MODE, null);
                // 参照实现 zf2 枚举按 name() 精确匹配，miss → BASS（大小写敏感）
                if ("SMART".equals(raw)) return RHYTHM_MODE_SMART;
                if ("BASS".equals(raw)) return RHYTHM_MODE_BASS;
            } catch (ClassCastException ignored) {
                return sp.getInt(KEY_AMBIENT_RHYTHM_MODE, RHYTHM_MODE_BASS);
            }
        }
        if (sp.contains(LEGACY_PREFIX + "ambient_rhythm_mode")) {
            return sp.getInt(LEGACY_PREFIX + "ambient_rhythm_mode", RHYTHM_MODE_BASS);
        }
        return RHYTHM_MODE_BASS;
    }

    public static void save(Context ctx, UltraEntertainmentConfig cfg) {
        if (ctx == null || cfg == null) {
            return;
        }
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (sp != null) {
                sp.edit()
                        .putBoolean(KEY_ENABLED, cfg.enabled)
                        .putBoolean(KEY_PARKED_MUSIC, cfg.parkedMusic)
                        .putBoolean(KEY_ALBUM, cfg.album)
                        .putBoolean(KEY_PARKED_LYRICS, cfg.parkedLyrics)
                        .putBoolean(KEY_FOLIA_LYRICS, cfg.foliaLyrics)
                        .putInt(KEY_FOLIA_EFFECT, cfg.foliaEffect)
                        .putBoolean(KEY_ONLINE_LYRICS, cfg.onlineLyrics)
                        .putBoolean(KEY_LINKED_LYRICS, cfg.linkedLyrics)
                        .putBoolean(KEY_AMBIENT_RHYTHM, cfg.ambientRhythm)
                        .putString(KEY_AMBIENT_RHYTHM_MODE, cfg.ambientRhythmMode == RHYTHM_MODE_SMART ? "SMART" : "BASS")
                        .putBoolean(KEY_AMBIENT_EDGE, cfg.ambientEdge)
                        .putBoolean(KEY_NAVIGATION, cfg.navigation)
                        .putFloat(KEY_NAV_GLASS_SCALE, cfg.navGlassScale)
                        .putFloat(KEY_NAV_MAP_ZOOM, cfg.navMapZoom)
                        .putBoolean(KEY_IMMERSIVE_P, cfg.immersiveP)
                        .putBoolean(KEY_IMMERSIVE_N, cfg.immersiveN)
                        .putBoolean(KEY_EXTERIOR_LIGHT_RHYTHM, cfg.exteriorLightRhythm)
                        .putBoolean(KEY_NAV_SAFE_AREA, cfg.navSafeArea)
                        .putInt(KEY_DEFAULTS_REVISION, CURRENT_DEFAULTS_REVISION)
                        .apply();
            }
        } catch (Throwable ignored) {
        }
        for (Listener listener : LISTENERS) {
            try {
                listener.onConfigChanged(cfg);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(Listener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    /** 参照实现 qp2.E：float 键先做 abs(v) 与 Float.MAX_VALUE 的 cmpg 检查，
     *  NaN/±Inf 回退默认值 1.0f 再进 clamp（不是 NaN→min / Inf→max）。 */
    private static float clampFloat(float v, float min, float max) {
        if (!(Math.abs(v) <= Float.MAX_VALUE)) { // NaN 或 ±Inf
            v = 1.0f;
        }
        return Math.max(min, Math.min(max, v));
    }

    public static final class Builder {
        private boolean enabled;
        private boolean parkedMusic;
        private boolean album;
        private boolean parkedLyrics;
        private boolean foliaLyrics;
        private int foliaEffect;
        private boolean onlineLyrics;
        private boolean linkedLyrics;
        private boolean ambientRhythm;
        private int ambientRhythmMode;
        private boolean ambientEdge;
        private boolean navigation;
        private float navGlassScale;
        private float navMapZoom;
        private boolean immersiveP;
        private boolean immersiveN;
        private boolean exteriorLightRhythm;
        private boolean navSafeArea;

        private Builder(UltraEntertainmentConfig src) {
            this.enabled = src.enabled;
            this.parkedMusic = src.parkedMusic;
            this.album = src.album;
            this.parkedLyrics = src.parkedLyrics;
            this.foliaLyrics = src.foliaLyrics;
            this.foliaEffect = src.foliaEffect;
            this.onlineLyrics = src.onlineLyrics;
            this.linkedLyrics = src.linkedLyrics;
            this.ambientRhythm = src.ambientRhythm;
            this.ambientRhythmMode = src.ambientRhythmMode;
            this.ambientEdge = src.ambientEdge;
            this.navigation = src.navigation;
            this.navGlassScale = src.navGlassScale;
            this.navMapZoom = src.navMapZoom;
            this.immersiveP = src.immersiveP;
            this.immersiveN = src.immersiveN;
            this.exteriorLightRhythm = src.exteriorLightRhythm;
            this.navSafeArea = src.navSafeArea;
        }

        public Builder setEnabled(boolean v) { this.enabled = v; return this; }
        public Builder setParkedMusic(boolean v) { this.parkedMusic = v; return this; }
        public Builder setAlbum(boolean v) { this.album = v; return this; }
        public Builder setParkedLyrics(boolean v) { this.parkedLyrics = v; return this; }
        public Builder setFoliaLyrics(boolean v) { this.foliaLyrics = v; return this; }
        public Builder setFoliaEffect(int v) { this.foliaEffect = v; return this; }
        public Builder setOnlineLyrics(boolean v) { this.onlineLyrics = v; return this; }
        public Builder setLinkedLyrics(boolean v) { this.linkedLyrics = v; return this; }
        public Builder setAmbientRhythm(boolean v) { this.ambientRhythm = v; return this; }
        public Builder setAmbientRhythmMode(int v) { this.ambientRhythmMode = v; return this; }
        public Builder setAmbientEdge(boolean v) { this.ambientEdge = v; return this; }
        public Builder setNavigation(boolean v) { this.navigation = v; return this; }
        public Builder setNavGlassScale(float v) { this.navGlassScale = v; return this; }
        public Builder setNavMapZoom(float v) { this.navMapZoom = v; return this; }
        public Builder setImmersiveP(boolean v) { this.immersiveP = v; return this; }
        public Builder setImmersiveN(boolean v) { this.immersiveN = v; return this; }
        public Builder setExteriorLightRhythm(boolean v) { this.exteriorLightRhythm = v; return this; }
        public Builder setNavSafeArea(boolean v) { this.navSafeArea = v; return this; }

        public UltraEntertainmentConfig build() {
            return new UltraEntertainmentConfig(
                    enabled, parkedMusic, album, parkedLyrics, foliaLyrics, foliaEffect,
                    onlineLyrics, linkedLyrics, ambientRhythm, ambientRhythmMode, ambientEdge,
                    navigation, navGlassScale, navMapZoom,
                    immersiveP, immersiveN, exteriorLightRhythm, navSafeArea);
        }
    }
}
