package com.carup.car.ultra;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.carup.car.ultra.theme.ThemeJson;
import com.carup.car.ultra.theme.ThemeMetadata;
import com.carup.car.ultra.theme.ThemeMetadataCache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 参照实现 r7.E()/r7.t() + e40 + oq2.n + cs2.p 的内置 Ultra 主题包导入/校验/布局选择（精简同构）：
 *  - 资产包：assets/carplay-ultra-theme/{manifest.json,package.json,theme.json}（与 44C9FA31EC-985.zip 同内容）；
 *  - 校验：manifest 三字段、每文件 ≤2MiB、SHA-256 比对、theme.json id 正则、center/cluster 存在；
 *  - 归一化：cluster layouts（id/name/palettes/zones）、center layouts/wallpapers、palettes（key→dark/light）；
 *  - 首装（按参照实现 r7.t → r7.r）：xcertplay_airplay.ultra_theme_identity 为空才导入；校验通过后写
 *      CPTCACHE 缓存（files/carplay-ultra-themes，ThemeMetadataCache）→ 写 hqplay_ultra：theme / theme_assets="" /
 *      layout / palette / center_layout / center_palette（参照实现 p74.i），外加 v2 自有键 assetIdentifier /
 *      localDashboard=true / bundledThemeHandled=985 / localLayout="livi.clusterFull" → 写 ultra_theme_identity；
 *  - 切换：selectClusterLayout(id,palette) 按 s74.b 规则回退并持久化 layout/palette。
 */
public final class UltraThemePackage {
    private static final String TAG = "CARUP-ULTRA-THEME";
    private static final String PREFS = "hqplay_ultra";
    private static final String ASSET_DIR = "carplay-ultra-theme";
    private static final int BUNDLED_VERSION = 985;
    private static final String BUNDLED_ASSET = "44C9FA31EC";
    public static final String BUNDLED_IDENTITY = "44C9FA31EC:985:19.0";
    /** 全幅地图仪表布局（MapsMedia，frame=[[0,0],[1920,720]]），避免未刷 V14 原厂双表盘中间再嵌套一套空白双表盘。 */
    public static final String FULL_MAP_LAYOUT_ID = "DB7C6944-5DFF-58DF-94E9-91006781FA93";
    private static final String KEY_USER_SELECTED_LAYOUT = "user_selected_layout";
    private static final String KEY_FULL_MAP_MIGRATED = "default_full_map_migrated_v2";
    private static final String KEY_FORCE_FULL_MAP_SYNC = "force_full_map_sync_v2";
    private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    /** 参照实现 r7.t（r7.java:995）/ r7.r（:1281）：已选主题 identity 的读写位置。 */
    public static final String AIRPLAY_PREFS = "xcertplay_airplay";
    public static final String IDENTITY_KEY = "ultra_theme_identity";
    /** 内置主题的 identity（参照实现 r7.t 对同值有特判）。必须是三段式 asset:version:sdk。 */
    /**
     * 参照实现 q30 + b22.V：identity 必须是三段式 asset:version:sdk，两段式不再合法；
     * version 的 u32 数值范围由 ThemeMetadata.Identity.parse 把关。
     */
    private static final Pattern ID_PATTERN = Pattern.compile(
            "[A-Za-z0-9][A-Za-z0-9._-]{0,127}:(?:0|[1-9][0-9]{0,9}):[0-9]{1,10}(?:\\.[0-9]{1,10}){0,3}");

    private UltraThemePackage() {
    }

    public static final class Layout {
        public final String id;
        public final String name;
        public final List<String> palettes;
        /** zoneId → 该区唯一的 DCA_Map 组件 id（恰有 1 个 DCA_Map 的区才输出条目）。 */
        public final Map<String, String> zones;

        Layout(String id, String name, List<String> palettes, Map<String, String> zones) {
            this.id = id;
            this.name = name;
            this.palettes = palettes;
            this.zones = zones;
        }
    }

    public static final class Wallpaper {
        public final String id;
        public final String name;
        public final String palette;

        Wallpaper(String id, String name, String palette) {
            this.id = id;
            this.name = name;
            this.palette = palette;
        }
    }

    public static final class CenterLayout {
        public final String id;
        public final String name;
        public final List<Wallpaper> wallpapers;

        CenterLayout(String id, String name, List<Wallpaper> wallpapers) {
            this.id = id;
            this.name = name;
            this.wallpapers = wallpapers;
        }

        public Wallpaper wallpaperById(String id) {
            for (Wallpaper w : wallpapers) {
                if (w.id.equals(id)) return w;
            }
            return null;
        }
    }

    public static final class Theme {
        public final String id;
        public final List<Layout> clusterLayouts;
        public final List<CenterLayout> centerLayouts;
        /** paletteId → [dark, light]；即参照实现 s74.f 的 colors。 */
        public final Map<String, String[]> palettes; // paletteId -> [dark, light]
        // 参照实现 s74（s74.java:10-19）里 v2 模型原先缺的字段，取值处见 oq2.java:545-577
        /** 主屏 display id（s74.b，oq2.n：kind=center 的 display id）。 */
        public final String mainDisplay;
        /** 仪表 display id（s74.c，oq2.n：kind=cluster 的 display id）。 */
        public final String clusterDisplay;
        /** 主屏画布宽 / 高（s74.g / s74.h，主屏 display 的 size）；0 = 主题没给。 */
        public final int mainCanvasWidthPixels;
        public final int mainCanvasHeightPixels;
        /** 仪表画布宽 / 高（Cluster_Display 的 size，默认 1920×720）；0 = 主题没给。 */
        public final int clusterCanvasWidthPixels;
        public final int clusterCanvasHeightPixels;
        /** display density（s74.i，主屏 display 的 density）；0 = 主题没给。 */
        public final int displayDensityDpi;

        Theme(String id, List<Layout> clusterLayouts, List<CenterLayout> centerLayouts,
              Map<String, String[]> palettes) {
            this(id, clusterLayouts, centerLayouts, palettes, null, null, 0, 0, 0, 0, 0);
        }

        Theme(String id, List<Layout> clusterLayouts, List<CenterLayout> centerLayouts,
              Map<String, String[]> palettes, String mainDisplay, String clusterDisplay,
              int mainCanvasWidthPixels, int mainCanvasHeightPixels, int displayDensityDpi) {
            this(id, clusterLayouts, centerLayouts, palettes, mainDisplay, clusterDisplay,
                    mainCanvasWidthPixels, mainCanvasHeightPixels, 0, 0, displayDensityDpi);
        }

        Theme(String id, List<Layout> clusterLayouts, List<CenterLayout> centerLayouts,
              Map<String, String[]> palettes, String mainDisplay, String clusterDisplay,
              int mainCanvasWidthPixels, int mainCanvasHeightPixels,
              int clusterCanvasWidthPixels, int clusterCanvasHeightPixels, int displayDensityDpi) {
            this.id = id;
            this.clusterLayouts = clusterLayouts;
            this.centerLayouts = centerLayouts == null ? new ArrayList<CenterLayout>() : centerLayouts;
            this.palettes = palettes;
            this.mainDisplay = mainDisplay;
            this.clusterDisplay = clusterDisplay;
            this.mainCanvasWidthPixels = mainCanvasWidthPixels;
            this.mainCanvasHeightPixels = mainCanvasHeightPixels;
            this.clusterCanvasWidthPixels = clusterCanvasWidthPixels;
            this.clusterCanvasHeightPixels = clusterCanvasHeightPixels;
            this.displayDensityDpi = displayDensityDpi;
        }

        public Layout layoutById(String id) {
            for (Layout l : clusterLayouts) {
                if (l.id.equals(id)) return l;
            }
            return null;
        }
    }

    public static final class Selection {
        public final String layoutId;
        public final String paletteId;

        Selection(String layoutId, String paletteId) {
            this.layoutId = layoutId;
            this.paletteId = paletteId;
        }
    }

    /** 参照实现缓存目录 files/carplay-ultra-themes（r7.java:1003、:1276）。 */
    public static File cacheDirectory(Context ctx) {
        return new File(ctx.getApplicationContext().getFilesDir(), ThemeMetadataCache.DIRECTORY_NAME);
    }

    /**
     * 内置主题首装（按参照实现 r7.t → r7.r，r7.java:988-1015、:1266-1283）：
     *  - 触发：xcertplay_airplay.ultra_theme_identity 为空才导入（不再看 bundledThemeHandled）；
     *  - 导入：解析 manifest → 归一化 → 完整校验 → 写 CPTCACHE 缓存 → 写 hqplay_ultra 主题键 → 写 identity；
     *  - identity 已有、等于内置主题、而 hqplay_ultra.theme 的 id 与它不一致：重读一遍缓存做校验（参照实现 r7.t，坏则抛）。
     * v2 自有的升级补齐（参照实现没有这个状态）：identity 为空但 hqplay_ultra.theme 已有（旧版安装的）时不重装、
     * 不动任何已选键，只把内置主题按 assets 补进缓存并补 identity。幂等；异常只记录，返回 false。
     */
    public static synchronized boolean ensureBundledInstalled(Context ctx) {
        if (ctx == null) return false;
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences airplay = app.getSharedPreferences(AIRPLAY_PREFS, Context.MODE_PRIVATE);
            String identity = airplay.getString(IDENTITY_KEY, "");
            if (identity == null) identity = "";
            if (!ThemeMetadataCache.isBlank(identity)) {
                if (BUNDLED_IDENTITY.equals(identity) && !identity.equals(selectedIdentity(app))) {
                    readCache(app, identity);
                }
                return false;
            }
            if (backfillBundledCache(app, airplay)) return false;
            return installBundled(app, airplay);
        } catch (Throwable t) {
            Log.w(TAG, "bundled theme install failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
            return false;
        }
    }

    /** hqplay_ultra.theme 里的 id（参照实现 oq2.n(strP).a）；没装或解析不了返回 null。 */
    static String selectedIdentity(Context app) {
        Theme theme = parseTheme(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("theme", ""));
        return theme == null ? null : theme.id;
    }

    /** 参照实现 r7.t：读缓存并做完整校验；条目缺失、损坏、内容不合规都抛 IOException。 */
    static void readCache(Context app, String identity) throws java.io.IOException {
        new ThemeMetadataCache(cacheDirectory(app)).read(identity, MERCHANT_VALIDATOR);
    }

    /** 参照实现 w30.d → e40.d(q30, t30, package.json, theme.json)：manifest 记录（t30）来自缓存头部的两个摘要。 */
    static final ThemeMetadataCache.Validator MERCHANT_VALIDATOR = ThemeMetadata::validateCached;

    /**
     * v2 自有的升级补齐：identity 为空但 hqplay_ultra 里已经装着主题（旧版安装的）。参照实现的 identity 只在内置主题
     * 安装（r7.r，r7.java:1281）时写、缓存始终以内置 identity 为键，这里照此只把内置主题按 assets 写进缓存并补 identity；
     * hqplay_ultra 的任何键都不动（已选布局 / 调色板、导入的第三方主题保持原样）。没装过主题返回 false，交给参照实现首装。
     */
    private static boolean backfillBundledCache(Context app, SharedPreferences airplay) throws Exception {
        String installed = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("theme", "");
        if (installed == null || installed.isEmpty()) return false;
        writeBundledCache(app);
        airplay.edit().putString(IDENTITY_KEY, BUNDLED_IDENTITY).apply();
        Log.i(TAG, "bundled theme cache backfilled for a legacy install");
        return true;
    }

    /**
     * 参照实现 r7.s（r7.java:939-986）：导入上限 + 完整校验通过后把内置主题包写进 CPTCACHE 缓存（临时文件 → 原子改名）。
     * 校验不过、assets 缺失、文件系统不支持原子改名都抛，不留下半截条目。
     */
    private static void writeBundledCache(Context app) throws Exception {
        byte[] manifest = readAsset(app, ASSET_DIR + "/manifest.json");
        byte[] pkg = readAsset(app, ASSET_DIR + "/package.json");
        byte[] themeBytes = readAsset(app, ASSET_DIR + "/theme.json");
        if (manifest == null || pkg == null || themeBytes == null) {
            throw new java.io.IOException("Bundled theme assets are missing");
        }
        new ThemeMetadataCache(cacheDirectory(app)).write(manifest, pkg, themeBytes);
    }

    /**
     * 参照实现 r7.r：e40.h(manifest) → cs2.p 归一化 → oq2.n 解析 → r7.s（完整校验 + 写缓存）→ 校验选择一致 → p74.i → 写 identity。
     */
    private static boolean installBundled(Context app, SharedPreferences airplay) throws Exception {
        byte[] manifest = readAsset(app, ASSET_DIR + "/manifest.json");
        byte[] pkg = readAsset(app, ASSET_DIR + "/package.json");
        byte[] themeBytes = readAsset(app, ASSET_DIR + "/theme.json");
        if (manifest == null || pkg == null || themeBytes == null) {
            Log.w(TAG, "bundled theme assets missing");
            return false;
        }
        // 参照实现 e40.h：manifest 字段白名单、三段式 identity
        String identity = ThemeMetadata.parseManifest(manifest).identity.toString();
        if (!BUNDLED_IDENTITY.equals(identity)) {
            Log.w(TAG, "manifest identity mismatch: " + identity);
            return false;
        }
        String pkgJson = new String(pkg, StandardCharsets.UTF_8);
        String rawThemeJson = new String(themeBytes, StandardCharsets.UTF_8);
            // 参照实现 cs2.p(pkg, theme, explicitId)：把 Apple 原始 package.json + theme.json 归一化为
            // {id, displays:[{id,kind,layouts,size,density}], palettes:{id:{dark,light}}}
            String themeJson = normalize(pkgJson, rawThemeJson, identity);
            if (themeJson == null) return false;
            Theme theme = parseTheme(themeJson);
            if (theme == null) return false;
            // 参照实现 r7.s：导入上限 + 完整校验通过后写 CPTCACHE 缓存（临时文件 → 原子改名）
            new ThemeMetadataCache(cacheDirectory(app)).write(manifest, pkg, themeBytes);
            if (!identity.equals(theme.id)) {
                throw new IllegalStateException("Bundled theme selections disagree");
            }
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            Selection sel = select(theme, preferredDefaultLayoutId(theme), null);
            String centerLayout = "";
            String centerPalette = "";
            if (!theme.centerLayouts.isEmpty()) {
                CenterLayout cl = theme.centerLayouts.get(0);
                centerLayout = cl.id;
                if (!cl.wallpapers.isEmpty()) centerPalette = cl.wallpapers.get(0).palette;
            }
            // 参照实现 p74.i 写 theme / theme_assets("") / layout / palette / center_layout / center_palette；
            // assetIdentifier / localDashboard / bundledThemeHandled / localLayout 是 v2 自有键，照旧写
            SharedPreferences.Editor ed = sp.edit()
                    .putString("theme", themeJson)
                    .putString("theme_assets", "")
                    .putString("assetIdentifier", BUNDLED_ASSET)
                    .putString("layout", sel.layoutId)
                    .putString("palette", sel.paletteId)
                    .putString("center_layout", centerLayout)
                    .putString("center_palette", centerPalette)
                    .putBoolean("localDashboard", true)
                    .putInt("bundledThemeHandled", BUNDLED_VERSION)
                    .putString("localLayout", "livi.clusterFull")
                    .putBoolean(KEY_FULL_MAP_MIGRATED, true)
                    .putBoolean(KEY_FORCE_FULL_MAP_SYNC, FULL_MAP_LAYOUT_ID.equals(sel.layoutId));
            ed.apply();
            airplay.edit().putString(IDENTITY_KEY, identity).apply();
            Log.i(TAG, "bundled theme installed id=" + theme.id + " layouts=" + theme.clusterLayouts.size()
                    + " layout=" + sel.layoutId + " palette=" + sel.paletteId);
            return true;
    }

    /** 读取已安装主题（hqplay_ultra.theme 解析）。 */
    public static Theme loadTheme(Context ctx) {
        if (ctx == null) return null;
        try {
            String json = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("theme", "");
            if (json == null || json.isEmpty()) return null;
            return parseTheme(json);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 主题解析结果缓存。键是 prefs 里那份主题 JSON 字符串本身（按引用比较）。 */
    private static final Object THEME_CACHE_LOCK = new Object();
    private static volatile String cachedThemeJson;
    private static volatile Theme cachedTheme;
    /** 单测观测用：{@link #parseThemeCached} 实际调用 {@link #parseTheme} 的次数。 */
    static int themeParseCountForTest;

    /**
     * 同 {@link #loadTheme}，但同一份主题 JSON（按引用比较）只解析并校验一次。主题包重装或切换后 prefs 里是另一个
     * 字符串实例，缓存自然失效；解析失败的 null 同样缓存，不逐次重试（参照实现拿到主题元数据后只建一次表）。
     */
    public static Theme loadThemeCached(Context ctx) {
        if (ctx == null) return null;
        try {
            String json = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("theme", "");
            return parseThemeCached(json);
        } catch (Throwable t) {
            return null;
        }
    }

    /** {@link #loadThemeCached} 的纯值入口：同一份 JSON 字符串（按引用比较）只解析一次。 */
    static Theme parseThemeCached(String themeJson) {
        final String json = themeJson == null ? "" : themeJson;
        String seen = cachedThemeJson;
        if (seen == json) {
            return cachedTheme;
        }
        synchronized (THEME_CACHE_LOCK) {
            if (cachedThemeJson == json) {
                return cachedTheme;
            }
            themeParseCountForTest++;
            Theme theme = parseTheme(json);
            cachedTheme = theme;
            cachedThemeJson = json;
            return theme;
        }
    }

    /** 当前选中的仪表布局/调色板（s74.b 回退：layout 找不到→首个；palette 不在列表→首个）。 */
    /**
     * 会话前校验的输入快照（不改任何 prefs 键）：
     *  - identity / cacheDir（参照实现 r7.w 只读缓存）：xcertplay_airplay.ultra_theme_identity 与 files/carplay-ultra-themes；
     *  - themeJson：hqplay_ultra.theme（归一化 JSON，v2 解析成 Theme 用）；
     *  - themeDir / manifestFallback：只在 identity 为空的旧安装上使用（按主题目录里的 package.json / theme.json 校验），
     *    内置主题目录里没有 manifest.json 时用 assets/carplay-ultra-theme/manifest.json 兜底。
     */
    public static final class VerifyInput {
        public final String themeJson;
        public final File themeDir;
        public final byte[] manifestFallback;
        /** 为空 = 尚未补 identity 的旧安装，走主题目录。 */
        public final String identity;
        public final File cacheDir;

        VerifyInput(String themeJson, File themeDir, byte[] manifestFallback, String identity, File cacheDir) {
            this.themeJson = themeJson;
            this.themeDir = themeDir;
            this.manifestFallback = manifestFallback;
            this.identity = identity;
            this.cacheDir = cacheDir;
        }
    }

    /** 供 ThemeAssembly.verify 使用；任何读取异常都按「没有已选主题」处理。 */
    public static VerifyInput snapshotForVerify(Context ctx) {
        if (ctx == null) return new VerifyInput(null, null, null, null, null);
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = sp.getString("theme", "");
            String identity = app.getSharedPreferences(AIRPLAY_PREFS, Context.MODE_PRIVATE)
                    .getString(IDENTITY_KEY, "");
            if (!ThemeMetadataCache.isBlank(identity)) {
                return new VerifyInput(json, null, null, identity, cacheDirectory(app));
            }
            String dir = sp.getString("theme_assets", "");
            File themeDir = dir == null || dir.isEmpty() ? null : new File(dir);
            byte[] manifest = null;
            if (themeDir == null || !new File(themeDir, "manifest.json").isFile()) {
                manifest = readAsset(app, ASSET_DIR + "/manifest.json");
            }
            return new VerifyInput(json, themeDir, manifest, null, null);
        } catch (Throwable t) {
            return new VerifyInput(null, null, null, null, null);
        }
    }

    /** 优先默认使用全幅地图（MapsMedia），主题不含该款式时回退 null（交给 select 取首个款式）。 */
    static String preferredDefaultLayoutId(Theme theme) {
        if (theme != null && theme.layoutById(FULL_MAP_LAYOUT_ID) != null) {
            return FULL_MAP_LAYOUT_ID;
        }
        return null;
    }

    /**
     * 仪表屏（Cluster_Display）强制锁定全幅地图（MapsMedia）：
     * 红旗 HS5（无论未刷 V14 还是已刷 V14 运动主题）均由原车/V14 固件负责表盘层，
     * Ultra 主题包内其余 5 个双表盘款式在 111 流中左右为空槽且默认页为黑屏 ADAS，
     * 因此当主题含 MapsMedia 时，Cluster_Display 始终解析为全幅地图（Center_Display 主屏壁纸/配色不受影响）。
     */
    public static Selection enforceClusterFullMapLayout(Theme theme, String requestedLayoutId, String requestedPaletteId) {
        if (theme == null || theme.clusterLayouts.isEmpty()) return null;
        if (theme.layoutById(FULL_MAP_LAYOUT_ID) != null) {
            return select(theme, FULL_MAP_LAYOUT_ID, requestedPaletteId);
        }
        return select(theme, requestedLayoutId, requestedPaletteId);
    }

    public static Selection currentSelection(Context ctx, Theme theme) {
        if (ctx == null || theme == null) return null;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String savedLayout = sp.getString("layout", null);
        String savedPalette = sp.getString("palette", null);
        boolean hasFullMap = theme.layoutById(FULL_MAP_LAYOUT_ID) != null;
        if (hasFullMap && (!sp.getBoolean(KEY_FULL_MAP_MIGRATED, false)
                || !FULL_MAP_LAYOUT_ID.equals(savedLayout))) {
            Selection migrated = enforceClusterFullMapLayout(theme, FULL_MAP_LAYOUT_ID, savedPalette);
            if (migrated != null) {
                sp.edit()
                        .putString("layout", migrated.layoutId)
                        .putString("palette", migrated.paletteId)
                        .putBoolean(KEY_USER_SELECTED_LAYOUT, false)
                        .putBoolean(KEY_FULL_MAP_MIGRATED, true)
                        .putBoolean(KEY_FORCE_FULL_MAP_SYNC, true)
                        .apply();
                return migrated;
            }
        }
        return enforceClusterFullMapLayout(theme, savedLayout, savedPalette);
    }

    /** 是否需要在下次 Ultra 会话就绪时强制向 iPhone 下发一次 MapsMedia（覆盖 iPhone 旧缓存款式）。 */
    public static boolean isForceFullMapSyncPending(Context ctx) {
        if (ctx == null) return false;
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_FORCE_FULL_MAP_SYNC, false);
    }

    /** 标记已向 iPhone 推送完一次性全幅地图迁移。 */
    public static void clearForceFullMapSync(Context ctx) {
        if (ctx == null) return;
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_FORCE_FULL_MAP_SYNC, false)
                .apply();
    }

    /** 用户在车机端显式切换仪表布局/调色板并持久化（参照实现 p74.k：layoutId 必须存在）。 */
    public static boolean selectClusterLayout(Context ctx, String layoutId, String paletteId) {
        return persistClusterLayout(ctx, layoutId, paletteId, true);
    }

    /** 同步 iPhone 端下发的仪表布局/调色板（不标记为车机端显式覆盖）。 */
    public static boolean syncClusterLayoutFromRemote(Context ctx, String layoutId, String paletteId) {
        return persistClusterLayout(ctx, layoutId, paletteId, false);
    }

    private static boolean persistClusterLayout(Context ctx, String layoutId, String paletteId, boolean userSelected) {
        if (ctx == null) return false;
        Theme theme = loadTheme(ctx);
        if (theme == null || theme.layoutById(layoutId) == null) return false;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String curPalette = paletteId != null ? paletteId : sp.getString("palette", null);
        Selection sel = enforceClusterFullMapLayout(theme, layoutId, curPalette);
        if (sel == null) return false;
        SharedPreferences.Editor ed = sp.edit()
                .putString("layout", sel.layoutId)
                .putString("palette", sel.paletteId)
                .putBoolean(KEY_FULL_MAP_MIGRATED, true);
        if (userSelected) {
            ed.putBoolean(KEY_USER_SELECTED_LAYOUT, true)
                    .putBoolean(KEY_FORCE_FULL_MAP_SYNC, false);
        } else if (FULL_MAP_LAYOUT_ID.equals(sel.layoutId)) {
            ed.putBoolean(KEY_FORCE_FULL_MAP_SYNC, false);
        }
        ed.apply();
        return true;
    }

    public static Selection select(Theme theme, String layoutId, String paletteId) {
        if (theme == null || theme.clusterLayouts.isEmpty()) return null;
        Layout layout = theme.layoutById(layoutId);
        if (layout == null) layout = theme.clusterLayouts.get(0);
        String palette;
        if (paletteId == null) {
            palette = layout.palettes.isEmpty() ? "" : layout.palettes.get(0);
        } else if (layout.palettes.contains(paletteId)) {
            palette = paletteId;
        } else {
            palette = layout.palettes.isEmpty() ? "" : layout.palettes.get(0);
        }
        return new Selection(layout.id, palette);
    }

    /**
     * 参照实现 cs2.p(pkg, theme, explicitId)：归一化 Apple 原始主题文件（结构实测自 assets 内置主题包）。
     */
    public static String normalize(String packageJson, String themeJson, String explicitId) {
        try {
            JSONObject pkg = new JSONObject(packageJson);
            JSONObject theme = new JSONObject(themeJson);
            JSONObject palettes = theme.optJSONObject("palettes");
            JSONObject defaultPaletteIDs = theme.optJSONObject("defaultPaletteIDs");
            JSONObject layoutStyles = theme.optJSONObject("layoutStyles");
            // palettes: {id: {dark: darkMode, light: lightMode}}
            JSONObject normPalettes = new JSONObject();
            if (palettes != null) {
                java.util.Iterator<String> pit = palettes.keys();
                while (pit.hasNext()) {
                    String key = pit.next();
                    JSONObject p = palettes.optJSONObject(key);
                    if (p == null) continue;
                    JSONObject accent = p.optJSONObject("accentColor");
                    JSONObject np = new JSONObject();
                    np.put("dark", accent != null ? accent.optString("darkMode", "") : "");
                    np.put("light", accent != null ? accent.optString("lightMode", "") : "");
                    normPalettes.put(key, np);
                }
            }
            JSONArray displaysOut = new JSONArray();
            boolean hasCenter = false, hasCluster = false;
            JSONArray displays = pkg.optJSONArray("displays");
            if (displays == null) return null;
            for (int i = 0; i < displays.length(); i++) {
                JSONObject d = displays.optJSONObject(i);
                if (d == null) continue;
                String type = d.optString("type", "");
                JSONArray layouts = d.optJSONArray("layouts");
                if ("cluster".equals(type)) {
                    hasCluster = true;
                    JSONObject out = new JSONObject();
                    out.put("id", d.optString("id", "Cluster_Display"));
                    out.put("kind", "cluster");
                    JSONArray oa = d.optJSONArray("size");
                    if (oa != null && oa.length() == 2) {
                        JSONArray sa = new JSONArray();
                        sa.put(oa.optInt(0));
                        sa.put(oa.optInt(1));
                        out.put("size", sa);
                    }
                    if (d.has("density")) out.put("density", d.optInt("density"));
                    JSONArray outLayouts = new JSONArray();
                    HashSetStr seen = new HashSetStr();
                    if (layouts != null) {
                        for (int j = 0; j < layouts.length(); j++) {
                            JSONObject l = layouts.optJSONObject(j);
                            if (l == null) continue;
                            String lid = l.optString("id", "");
                            if (lid.isEmpty() || !seen.add(lid)) continue;
                            String name = l.optString("displayName", "");
                            if (name.isEmpty()) name = lid;
                            String style = l.optString("layoutStyleID", "");
                            LinkedHashSet<String> pls = new LinkedHashSet<>();
                            if (defaultPaletteIDs != null && !style.isEmpty()) {
                                String def = defaultPaletteIDs.optString(style, "");
                                if (!def.isEmpty()) pls.add(def);
                            }
                            if (layoutStyles != null && !style.isEmpty()) {
                                JSONObject st = layoutStyles.optJSONObject(style);
                                if (st != null) {
                                    java.util.Iterator<String> it = st.keys();
                                    while (it.hasNext()) pls.add(it.next());
                                }
                            }
                            JSONObject nl = new JSONObject();
                            nl.put("id", lid);
                            nl.put("name", name);
                            JSONArray pl = new JSONArray();
                            for (String pid : pls) pl.put(pid);
                            nl.put("palettes", pl);
                            JSONArray zones = l.optJSONArray("zones");
                            JSONArray nz = new JSONArray();
                            if (zones != null) {
                                for (int z = 0; z < zones.length(); z++) {
                                    JSONObject zone = zones.optJSONObject(z);
                                    if (zone == null) continue;
                                    String zid = zone.optString("id", "");
                                    if (zid.isEmpty()) continue;
                                    String comp = "";
                                    int mapComponents = 0;
                                    JSONArray comps = zone.optJSONArray("components");
                                    if (comps != null) {
                                        for (int c = 0; c < comps.length(); c++) {
                                            JSONObject co = comps.optJSONObject(c);
                                            if (co != null && "DCA_Map".equals(co.optString("name", ""))) {
                                                mapComponents++;
                                                comp = co.optString("id", "");
                                            }
                                        }
                                    }
                                    JSONObject nzo = new JSONObject();
                                    nzo.put("id", zid);
                                    // 参照实现 e40.java:209-230 只在一个区恰有 1 个 DCA_Map
                                    // 组件时才生成这个区的条目（没有 DCA_Map 的区不输出；多于 1 个抛
                                    // "A map zone must identify exactly one DCA_Map component"）。改前这里不带组件的区
                                    // 也输出成只有 id 的对象，解析方对它只能当空串——参照实现解析方 oq2 对缺 component 是整包拒收。
                                    if (mapComponents > 1) {
                                        throw new IllegalArgumentException(
                                                "A map zone must identify exactly one DCA_Map component");
                                    }
                                    if (!comp.isEmpty()) nzo.put("component", comp);
                                    if (comp.isEmpty()) continue;
                                    nz.put(nzo);
                                }
                            }
                            nl.put("zones", nz);
                            outLayouts.put(nl);
                        }
                    }
                    if (outLayouts.length() == 0) return null;
                    out.put("layouts", outLayouts);
                    displaysOut.put(out);
                } else if ("centerConsole".equals(type)) {
                    hasCenter = true;
                    JSONObject out = new JSONObject();
                    out.put("id", d.optString("id", "Center_Display"));
                    out.put("kind", "center");
                    JSONArray oa = d.optJSONArray("size");
                    if (oa != null && oa.length() == 2) {
                        JSONArray sa = new JSONArray();
                        sa.put(oa.optInt(0));
                        sa.put(oa.optInt(1));
                        out.put("size", sa);
                    }
                    if (d.has("density")) out.put("density", d.optInt("density"));
                    JSONArray outLayouts = new JSONArray();
                    if (layouts != null) {
                        for (int j = 0; j < layouts.length(); j++) {
                            JSONObject l = layouts.optJSONObject(j);
                            if (l == null || !"primary".equals(l.optString("layoutType", ""))) continue;
                            String lid = l.optString("id", "");
                            if (lid.isEmpty()) continue;
                            String lname = l.optString("displayName", "");
                            if (lname.isEmpty()) lname = lid;
                            JSONArray wa = l.optJSONArray("wallpapers");
                            JSONArray nw = new JSONArray();
                            if (wa != null) {
                                for (int w = 0; w < wa.length(); w++) {
                                    JSONObject wo = wa.optJSONObject(w);
                                    if (wo == null) continue;
                                    String wid = wo.optString("id", "");
                                    if (wid.isEmpty()) continue;
                                    JSONObject nwo = new JSONObject();
                                    nwo.put("id", wid);
                                    String wname = wo.optString("displayName", "");
                                    nwo.put("name", wname.isEmpty() ? wid : wname);
                                    nwo.put("palette", wo.optString("associatedPaletteID", ""));
                                    nw.put(nwo);
                                }
                            }
                            if (nw.length() == 0) continue;
                            JSONObject nl = new JSONObject();
                            nl.put("id", lid);
                            nl.put("name", lname);
                            nl.put("wallpapers", nw);
                            outLayouts.put(nl);
                        }
                    }
                    out.put("layouts", outLayouts);
                    displaysOut.put(out);
                }
            }
            if (!hasCenter) throw new IllegalArgumentException("Theme has no center display");
            if (!hasCluster) throw new IllegalArgumentException("Theme has no cluster display");
            String id = explicitId;
            if (id == null || id.isEmpty()) {
                id = pkg.optString("identifier", "");
                if (id.isEmpty()) id = pkg.optString("contentIdentifier", "");
                if (id.isEmpty()) id = pkg.optString("assetIdentifier", "");
                if (id.isEmpty()) id = pkg.optString("id", "");
                if (id.isEmpty()) throw new IllegalArgumentException("Theme asset identifier/version missing");
                if (!id.contains(":")) {
                    id = id + ":" + pkg.optInt("version", 0) + ":" + pkg.optString("minimumSDKVersion", "19.0");
                }
            }
            if (!ID_PATTERN.matcher(id).matches()) {
                throw new IllegalArgumentException("Expected an Apple asset identifier and version");
            }
            JSONObject result = new JSONObject();
            result.put("id", id);
            result.put("displays", displaysOut);
            result.put("palettes", normPalettes);
            return result.toString();
        } catch (Throwable t) {
            Log.w(TAG, "normalize theme failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
            return null;
        }
    }

    private static final class HashSetStr {
        private final java.util.HashSet<String> set = new java.util.HashSet<>();
        boolean add(String v) { return set.add(v); }
    }

    /**
     * 解析归一化主题 JSON（{id, displays:[{id,kind,layouts,size,density}], palettes:{id:{dark,light}}}）。
     * 改走参照实现 l0 严格解析器（ThemeJson）+ 元数据规则（ThemeMetadata.validateNormalized），org.json 退出本路径；
     * 旧上限（262144 字符 / cluster layouts 100）换成参照实现的（单 JSON ≤ 2 MiB、每 display layouts ≤ 128、palette 1..128）。
     * 失败不抛，返回 null。
     */
    public static Theme parseTheme(String themeJson) {
        try {
            return parseThemeStrict(themeJson);
        } catch (ThemeMetadata.ValidationException e) {
            Log.w(TAG, "parseTheme failed: " + e.error + " " + e.getMessage());
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "parseTheme failed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /** 同 {@link #parseTheme}，但失败抛 ThemeMetadata.ValidationException（带参照实现 5 类原因码），供会话前校验取原因。 */
    public static Theme parseThemeStrict(String themeJson) {
        if (themeJson == null) throw ThemeMetadata.invalid("Missing theme metadata field theme");
        // 参照实现 w30 / e40.d：单个主题 JSON ≤ 2,097,152（超出 → TOO_LARGE）
        if (themeJson.length() > ThemeMetadata.MAX_FILE_BYTES) {
            throw new ThemeMetadata.ValidationException(ThemeMetadata.Error.TOO_LARGE,
                    "Theme JSON exceeds the per-file byte limit");
        }
        ThemeJson.Node root;
        try {
            root = ThemeJson.parse(themeJson);
        } catch (ThemeJson.ParseException e) {
            throw ThemeMetadata.translate(e);
        }
        if (!(root instanceof ThemeJson.Obj)) throw ThemeMetadata.invalid("theme must be an object");
        ThemeJson.Obj theme = (ThemeJson.Obj) root;
        ThemeMetadata.validateNormalized(theme);
        // validateNormalized 通过后，下面取值的类型都已验证
        String id = ((ThemeJson.Str) theme.get("id")).value();
        Map<String, String[]> palettes = parsePalettes((ThemeJson.Obj) theme.get("palettes"));
        List<Layout> layouts = new ArrayList<>();
        List<CenterLayout> centerLayouts = new ArrayList<>();
        ThemeJson.Arr displays = (ThemeJson.Arr) theme.get("displays");
        // 两个 display 的 id、主屏与仪表画布尺寸与 density（参照实现 oq2.java:545-577 → s74.b/c/g/h/i）
        String mainDisplay = null;
        String clusterDisplay = null;
        int canvasWidth = 0;
        int canvasHeight = 0;
        int clusterCanvasWidth = 0;
        int clusterCanvasHeight = 0;
        int densityDpi = 0;
        for (int i = 0; i < displays.size(); i++) {
            ThemeJson.Obj d = (ThemeJson.Obj) displays.get(i);
            String kind = ((ThemeJson.Str) d.get("kind")).value();
            boolean cluster = "cluster".equals(kind);
            if (!cluster && !"center".equals(kind)) continue;
            if (cluster) {
                clusterDisplay = ((ThemeJson.Str) d.get("id")).value();
                ThemeJson.Node sizeNode = d.get("size");
                if (sizeNode instanceof ThemeJson.Arr && ((ThemeJson.Arr) sizeNode).size() == 2) {
                    clusterCanvasWidth = Integer.parseInt(((ThemeJson.Num) ((ThemeJson.Arr) sizeNode).get(0)).raw());
                    clusterCanvasHeight = Integer.parseInt(((ThemeJson.Num) ((ThemeJson.Arr) sizeNode).get(1)).raw());
                }
            } else {
                mainDisplay = ((ThemeJson.Str) d.get("id")).value();
                ThemeJson.Node sizeNode = d.get("size");
                if (sizeNode instanceof ThemeJson.Arr && ((ThemeJson.Arr) sizeNode).size() == 2) {
                    // validateNormalized 已校验：两维、各是 1..8192 的十进制整数字面量
                    canvasWidth = Integer.parseInt(((ThemeJson.Num) ((ThemeJson.Arr) sizeNode).get(0)).raw());
                    canvasHeight = Integer.parseInt(((ThemeJson.Num) ((ThemeJson.Arr) sizeNode).get(1)).raw());
                }
                ThemeJson.Node densityNode = d.get("density");
                if (densityNode instanceof ThemeJson.Num) {
                    // validateNormalized 已校验：正整数
                    densityDpi = (int) Double.parseDouble(((ThemeJson.Num) densityNode).raw());
                }
            }
            ThemeJson.Node arrNode = d.get("layouts");
            if (arrNode == null) continue;
            ThemeJson.Arr arr = (ThemeJson.Arr) arrNode;
            if (!cluster) {
                for (int j = 0; j < arr.size(); j++) {
                    ThemeJson.Obj cl = (ThemeJson.Obj) arr.get(j);
                    String cid = ((ThemeJson.Str) cl.get("id")).value();
                    String cname = cl.get("name") == null ? cid : ((ThemeJson.Str) cl.get("name")).value();
                    List<Wallpaper> wps = new ArrayList<>();
                    ThemeJson.Node waNode = cl.get("wallpapers");
                    if (waNode != null) {
                        ThemeJson.Arr wa = (ThemeJson.Arr) waNode;
                        for (int k = 0; k < wa.size(); k++) {
                            ThemeJson.Obj wo = (ThemeJson.Obj) wa.get(k);
                            String wid = ((ThemeJson.Str) wo.get("id")).value();
                            // 参照实现 q74.a()（q74.java:31-38）取主屏布局下的背景 id 时
                            // 去掉空白（cp3.b0）再按 id 去重（qa0.W0），只保留首次出现的一个。
                            String wallpaperKey = wid == null ? "" : wid.trim();
                            if (wallpaperKey.isEmpty() || hasWallpaperId(wps, wallpaperKey)) continue;
                            ThemeJson.Node nameNode = wo.get("name");
                            ThemeJson.Node paletteNode = wo.get("palette");
                            wps.add(new Wallpaper(wid,
                                    nameNode == null ? wid : ((ThemeJson.Str) nameNode).value(),
                                    paletteNode == null ? "" : ((ThemeJson.Str) paletteNode).value()));
                        }
                    }
                    centerLayouts.add(new CenterLayout(cid, cname, wps));
                }
                continue;
            }
            for (int j = 0; j < arr.size(); j++) {
                ThemeJson.Obj l = (ThemeJson.Obj) arr.get(j);
                String lid = ((ThemeJson.Str) l.get("id")).value();
                String name = l.get("name") == null ? lid : ((ThemeJson.Str) l.get("name")).value();
                // palettes 可缺（参照实现 oq2.java:392-405 缺了是空表）。
                // 去重保持原样：validateNormalized 已拒重复的 palette 引用，这里的去重到不了；参照实现是「顺序与重复项都保留」。
                List<String> pls = new ArrayList<>();
                ThemeJson.Node paNode = l.get("palettes");
                if (paNode instanceof ThemeJson.Arr) {
                    ThemeJson.Arr pa = (ThemeJson.Arr) paNode;
                    for (int k = 0; k < pa.size(); k++) {
                        String p = ((ThemeJson.Str) pa.get(k)).value();
                        if (!pls.contains(p)) pls.add(p);
                    }
                }
                Map<String, String> zones = new LinkedHashMap<>();
                ThemeJson.Node zo = l.get("zones");
                if (zo != null) {
                    ThemeJson.Arr za = (ThemeJson.Arr) zo;
                    for (int k = 0; k < za.size(); k++) {
                        ThemeJson.Obj z = (ThemeJson.Obj) za.get(k);
                        if (ThemeMetadata.isLegacyZoneWithoutComponent(z)) {
                            // 归一化写下的「不带 DCA_Map 的区」，参照实现 e40 不输出这种条目：读取时丢弃
                            continue;
                        }
                        zones.put(((ThemeJson.Str) z.get("id")).value(),
                                ((ThemeJson.Str) z.get("component")).value());
                    }
                }
                layouts.add(new Layout(lid, name, pls, zones));
            }
        }
        Theme t = new Theme(id, layouts, centerLayouts, palettes, mainDisplay, clusterDisplay,
                canvasWidth, canvasHeight, clusterCanvasWidth, clusterCanvasHeight, densityDpi);
        return t;
    }

    /**
     * 素材目录（参照实现 s74.e；归一化 JSON 里恒为空串，运行时取自设置 p74.j，
     * CarPlayHostActivity.java:1766-1774）。v2 存在 hqplay_ultra.theme_assets。
     */
    public static String assetDirectory(Context ctx) {
        if (ctx == null) return "";
        try {
            String dir = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("theme_assets", "");
            return dir == null ? "" : dir;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 参照实现 b22.V + q30：identity 必须是三段式 asset:version:sdk（两段式不再合法）。
     */
    public static boolean isValidIdentity(String id) {
        try {
            ThemeMetadata.Identity.parse(id);
            return true;
        } catch (ThemeMetadata.ValidationException e) {
            return false;
        }
    }

    /** 纯值重载（单测用，不依赖 org.json）。参照实现 n30：size 两维均为整数，范围 1..8192。 */
    static boolean isValidDisplaySize(Object w, Object h) {
        if (!(w instanceof Number) || !(h instanceof Number)) return false;
        int iw = ((Number) w).intValue();
        int ih = ((Number) h).intValue();
        return iw >= 1 && iw <= 8192 && ih >= 1 && ih <= 8192;
    }

    /** v2 自有扩展（保留）：density 必须为整数 > 0。 */
    static boolean isValidDensity(Object density) {
        if (!(density instanceof Number)) return false;
        Number n = (Number) density;
        double d = n.doubleValue();
        if (!Double.isFinite(d) || d != Math.floor(d)) return false;
        return n.intValue() > 0;
    }

    private static boolean hasWallpaperId(List<Wallpaper> wps, String id) {
        for (Wallpaper w : wps) {
            if (w.id.equals(id)) return true;
        }
        return false;
    }

    private static Map<String, String[]> parsePalettes(ThemeJson.Obj paletteObj) {
        Map<String, String[]> out = new LinkedHashMap<>();
        for (String key : paletteObj.keys()) {
            ThemeJson.Obj p = (ThemeJson.Obj) paletteObj.get(key);
            out.put(key, new String[]{((ThemeJson.Str) p.get("dark")).value(),
                    ((ThemeJson.Str) p.get("light")).value()});
        }
        return out;
    }

    /** 参照实现 p74.j：设置中控（中心屏）布局/壁纸并持久化 center_layout / center_palette。 */
    public static boolean selectCenterLayout(Context ctx, String layoutId, String wallpaperId) {
        if (ctx == null) return false;
        Theme theme = loadTheme(ctx);
        if (theme == null) return false;
        CenterLayout cl = null;
        for (CenterLayout c : theme.centerLayouts) {
            if (c.id.equals(layoutId)) { cl = c; break; }
        }
        if (cl == null) return false;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String curLayout = sp.getString("center_layout", "");
        String curPalette = sp.getString("center_palette", "");
        Wallpaper wp = wallpaperId != null ? cl.wallpaperById(wallpaperId) : null;
        if (wp == null) {
            // wallpaper 缺省/不存在 → 同布局沿用当前 palette，否则首个壁纸
            if (layoutId.equals(curLayout) && curPalette != null && !curPalette.isEmpty()) {
                sp.edit().putString("center_layout", layoutId).apply();
                return true;
            }
            wp = cl.wallpapers.isEmpty() ? null : cl.wallpapers.get(0);
        }
        String palette = wp != null && wp.palette != null && !wp.palette.isEmpty()
                ? wp.palette : curPalette;
        sp.edit().putString("center_layout", layoutId)
                .putString("center_palette", palette == null ? "" : palette).apply();
        return true;
    }

    /** 参照实现 r7.E() 手动导入同构：从 zip/JSON 字节导入主题包（≤64MiB、条目路径安全、≤4096 条目）。 */
    public static String importZip(Context ctx, byte[] data) {
        if (ctx == null || data == null || data.length == 0) {
            throw new IllegalArgumentException("Theme package is empty");
        }
        if (data.length > 64 * 1024 * 1024) {
            throw new IllegalArgumentException("Theme package exceeds 64 MiB");
        }
        try {
            byte[] manifest = null, pkg = null, theme = null;
            if (data[0] == '{') {
                // 纯 JSON 文本（无 package.json）不支持
                throw new IllegalArgumentException("Theme package.json missing");
            }
            java.util.LinkedHashMap<String, byte[]> entries = new java.util.LinkedHashMap<>();
            try (java.util.zip.ZipInputStream zin =
                         new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(data))) {
                java.util.zip.ZipEntry e;
                long total = 0;
                while ((e = zin.getNextEntry()) != null) {
                    String name = e.getName().replace('\\', '/');
                    if (name.startsWith("/") || ("/" + name + "/").contains("/../")) {
                        throw new IllegalArgumentException("Unsafe theme path");
                    }
                    if (entries.size() >= 4096 || entries.containsKey(name)) {
                        throw new IllegalArgumentException("Too many or duplicate theme entries");
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = zin.read(buf)) > 0) {
                        total += n;
                        if (total > 64 * 1024 * 1024) {
                            throw new IllegalArgumentException("Theme package entry exceeds size limit");
                        }
                        bos.write(buf, 0, n);
                    }
                    entries.put(name, bos.toByteArray());
                }
            }
            for (Map.Entry<String, byte[]> en : entries.entrySet()) {
                String name = en.getKey();
                if (name.endsWith("/package.json")) pkg = en.getValue();
                else if (name.endsWith("/theme.json") || name.equals("theme.json")) theme = en.getValue();
                else if (name.endsWith("/manifest.json") || name.equals("manifest.json")) manifest = en.getValue();
            }
            if (pkg == null) throw new IllegalArgumentException("Theme package.json missing");
            if (theme == null) throw new IllegalArgumentException("Theme theme.json missing");
            if (manifest != null) {
                JSONObject m = new JSONObject(new String(manifest, StandardCharsets.UTF_8));
                String pkgSha = m.optString("packageSha256", "");
                String themeSha = m.optString("themeSha256", "");
                if (!pkgSha.matches("[0-9a-fA-F]{64}") || !themeSha.matches("[0-9a-fA-F]{64}")) {
                    throw new IllegalArgumentException("Manifest SHA-256 must contain exactly 64 hexadecimal digits");
                }
                if (!sha256Hex(pkg).equalsIgnoreCase(pkgSha)) {
                    throw new IllegalArgumentException("package.json does not match the manifest SHA-256");
                }
                if (!sha256Hex(theme).equalsIgnoreCase(themeSha)) {
                    throw new IllegalArgumentException("theme.json does not match the manifest SHA-256");
                }
            }
            String pkgJson = new String(pkg, StandardCharsets.UTF_8);
            String themeRaw = new String(theme, StandardCharsets.UTF_8);
            String normalized = normalize(pkgJson, themeRaw, null);
            if (normalized == null) throw new IllegalArgumentException("Invalid theme metadata");
            Theme parsed = parseTheme(normalized);
            if (parsed == null) throw new IllegalArgumentException("Invalid theme metadata");
            File dir = new File(new File(ctx.getFilesDir(), "livi-ultra-themes"),
                    parsed.id.replaceAll("[^A-Za-z0-9._-]", "_"));
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            writeFile(new File(dir, "package.json"), pkg);
            writeFile(new File(dir, "theme.json"), theme);
            if (manifest != null) writeFile(new File(dir, "manifest.json"), manifest);   // 没有identity的旧安装按主题目录校验时用
            Selection sel = select(parsed, null, null);
            String centerLayout = "";
            String centerPalette = "";
            if (!parsed.centerLayouts.isEmpty()) {
                CenterLayout cl = parsed.centerLayouts.get(0);
                centerLayout = cl.id;
                if (!cl.wallpapers.isEmpty()) centerPalette = cl.wallpapers.get(0).palette;
            }
            String assetId = parsed.id.contains(":") ? parsed.id.substring(0, parsed.id.indexOf(':')) : parsed.id;
            ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("theme", normalized)
                    .putString("theme_assets", dir.getAbsolutePath())
                    .putString("assetIdentifier", assetId)
                    .putString("layout", sel.layoutId)
                    .putString("palette", sel.paletteId)
                    .putString("center_layout", centerLayout)
                    .putString("center_palette", centerPalette)
                    .putBoolean("localDashboard", false)
                    .apply();
            Log.i(TAG, "theme imported id=" + parsed.id + " layouts=" + parsed.clusterLayouts.size());
            return parsed.id;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalArgumentException("Theme import failed: " + t.getClass().getSimpleName());
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static byte[] readAsset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int total = 0, n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_FILE_BYTES) throw new IllegalArgumentException("theme asset exceeds size limit");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            Log.w(TAG, "read asset " + name + " failed: " + t.getMessage());
            return null;
        }
    }

    private static void writeFile(File file, byte[] data) {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data);
        } catch (Throwable ignored) {
        }
    }
}
