package com.carup.car.ultra.theme;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 参照实现主题元数据的三类校验（q30 + b22.V、e40.h、e40.d + mo1.o0 + n30）。
 *  - identity：asset:version:sdk 必须三段；
 *  - manifest：字段白名单、identity 与请求一致、两个 SHA-256 为 64 位 hex 且常量时间比较（e40.j → MessageDigest.isEqual）；
 *  - 元数据：palette 1..128、每个 display 的 layouts ≤ 128、恰好 1 个 centerConsole + 1 个 cluster、cluster layouts 非空、
 *    palette 引用必须存在、每个 zone 的 DCA_Map 组件 0 或 1 个、各类 id 不重复、标识符规则、canvas 整数字面量 1..8192。
 * 失败一律抛 {@link ValidationException}，分类照参照实现 r30(s30)：IDENTITY_MISMATCH / DIGEST_MISMATCH / TOO_LARGE /
 * INVALID_JSON / INVALID_METADATA。纯 Java，不依赖 org.json 与 android.*。
 */
public final class ThemeMetadata {
    /** w30 / e40：单个 JSON ≤ 2 MiB。 */
    public static final int MAX_FILE_BYTES = 2097152;
    /** mo1.o0：palette 1..128。 */
    public static final int MAX_PALETTES = 128;
    /** mo1.o0：每个 display 的 layouts ≤ 128。 */
    public static final int MAX_LAYOUTS_PER_DISPLAY = 128;
    /** mo1.o0：每个 layout 的 palette 引用 ≤ 128、地图 zone ≤ 128。 */
    public static final int MAX_PALETTE_REFS_PER_LAYOUT = 128;
    public static final int MAX_MAP_ZONES_PER_LAYOUT = 128;
    /** n30 / e40.e：canvas 每维 1..8192。 */
    public static final int MAX_CANVAS = 8192;
    /** e40.i / mo1.F0：标识符 ≤ 512 字符。 */
    public static final int MAX_IDENTIFIER_CHARS = 512;

    private static final List<String> MANIFEST_FIELDS =
            Collections.unmodifiableList(Arrays.asList("identity", "packageSha256", "themeSha256"));
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern ASSET = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final Pattern VERSION = Pattern.compile("0|[1-9][0-9]{0,9}");
    private static final Pattern SDK = Pattern.compile("[0-9]{1,10}(\\.[0-9]{1,10}){0,3}");

    private ThemeMetadata() {
    }

    /** 参照实现 s30（r30.X）的 5 类。 */
    public enum Error {
        IDENTITY_MISMATCH,
        DIGEST_MISMATCH,
        TOO_LARGE,
        INVALID_JSON,
        INVALID_METADATA
    }

    /** 参照实现 r30 的对应物。 */
    public static final class ValidationException extends IllegalArgumentException {
        public final Error error;

        public ValidationException(Error error, String message) {
            super(message);
            this.error = error;
        }

        public ValidationException(Error error, String message, Throwable cause) {
            super(message, cause);
            this.error = error;
        }
    }

    public static ValidationException invalid(String message) {
        return new ValidationException(Error.INVALID_METADATA, message);
    }

    /** l0 的失败 → r30 分类：超限 → TOO_LARGE，畸形 / 重复键 / 孤立代理项 / 非 UTF-8 → INVALID_JSON，顶层非对象 → INVALID_METADATA。 */
    public static ValidationException translate(ThemeJson.ParseException e) {
        switch (e.kind) {
            case DEPTH_OR_ITEM_LIMIT:
            case STRING_LIMIT:
                return new ValidationException(Error.TOO_LARGE, e.getMessage(), e);
            case ROOT_NOT_OBJECT:
                return new ValidationException(Error.INVALID_METADATA, e.getMessage(), e);
            default:
                return new ValidationException(Error.INVALID_JSON, e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------- identity（b22.V + q30）

    public static final class Identity {
        public final String asset;
        public final String version;
        public final String sdk;

        private Identity(String asset, String version, String sdk) {
            this.asset = asset;
            this.version = version;
            this.sdk = sdk;
        }

        /** 三段式 asset:version:sdk；任何不符抛 INVALID_METADATA。 */
        public static Identity parse(String text) {
            if (text == null) throw invalid("Theme must be asset:version:sdk");
            String[] parts = text.split(":", -1);
            if (parts.length != 3) throw invalid("Theme must be asset:version:sdk");
            if (!ASSET.matcher(parts[0]).matches()) throw invalid("Invalid theme asset identifier");
            if (!VERSION.matcher(parts[1]).matches()) {
                throw invalid("Theme asset version must be a canonical decimal u32");
            }
            long value;
            try {
                value = Long.parseLong(parts[1]);
            } catch (NumberFormatException e) {
                throw invalid("Theme asset version must be a canonical decimal u32");
            }
            if (value < 0L || value > 4294967295L) {
                throw invalid("Theme asset version must be a canonical decimal u32");
            }
            if (!SDK.matcher(parts[2]).matches()) throw invalid("Invalid theme SDK version");
            return new Identity(parts[0], parts[1], parts[2]);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof Identity)) return false;
            Identity o = (Identity) obj;
            return asset.equals(o.asset) && version.equals(o.version) && sdk.equals(o.sdk);
        }

        @Override
        public int hashCode() {
            return (asset.hashCode() * 31 + version.hashCode()) * 31 + sdk.hashCode();
        }

        @Override
        public String toString() {
            return asset + ":" + version + ":" + sdk;
        }
    }

    // ---------------------------------------------------------------- 结果模型（h40 / o30 / u30 / i40）

    /** t30。 */
    public static final class Manifest {
        public final Identity identity;
        public final String packageSha256;
        public final String themeSha256;

        Manifest(Identity identity, String packageSha256, String themeSha256) {
            this.identity = identity;
            this.packageSha256 = packageSha256;
            this.themeSha256 = themeSha256;
        }
    }

    /** i40：含唯一 DCA_Map 组件的 zone。 */
    public static final class Zone {
        public final String zoneId;
        public final String componentId;

        Zone(String zoneId, String componentId) {
            this.zoneId = zoneId;
            this.componentId = componentId;
        }
    }

    /** u30。 */
    public static final class Layout {
        public final String id;
        public final List<String> paletteIds;
        public final List<Zone> mapZones;

        Layout(String id, Set<String> paletteIds, List<Zone> mapZones) {
            this.id = id;
            this.paletteIds = Collections.unmodifiableList(new ArrayList<>(paletteIds));
            this.mapZones = Collections.unmodifiableList(new ArrayList<>(mapZones));
        }
    }

    /** o30 + n30；width/height 为 0 表示没有 canvas。 */
    public static final class Display {
        public final String id;
        public final boolean cluster;
        public final List<Layout> layouts;
        public final int width;
        public final int height;

        Display(String id, boolean cluster, List<Layout> layouts, int width, int height) {
            this.id = id;
            this.cluster = cluster;
            this.layouts = Collections.unmodifiableList(new ArrayList<>(layouts));
            this.width = width;
            this.height = height;
        }
    }

    /** h40。 */
    public static final class Metadata {
        public final Identity identity;
        public final List<Display> displays;
        public final List<String> paletteIds;

        Metadata(Identity identity, List<Display> displays, List<String> paletteIds) {
            this.identity = identity;
            this.displays = Collections.unmodifiableList(new ArrayList<>(displays));
            this.paletteIds = Collections.unmodifiableList(new ArrayList<>(paletteIds));
        }

        public Display display(boolean cluster) {
            for (Display d : displays) {
                if (d.cluster == cluster) return d;
            }
            return null;
        }
    }

    // ---------------------------------------------------------------- manifest（e40.h）

    public static Manifest parseManifest(byte[] bytes) {
        if (bytes.length > MAX_FILE_BYTES) {
            throw new ValidationException(Error.TOO_LARGE, "manifest.json exceeds the per-file byte limit");
        }
        ThemeJson.Obj root = root(bytes, "manifest.json");
        for (String key : root.keys()) {
            if (!MANIFEST_FIELDS.contains(key)) {
                throw invalid("manifest.json contains unsupported fields: " + key);
            }
        }
        String identity = string(root, "identity");
        try {
            return new Manifest(Identity.parse(identity), string(root, "packageSha256"),
                    string(root, "themeSha256"));
        } catch (ValidationException e) {
            throw invalid("manifest identity must be asset:version:sdk");
        }
    }

    // ---------------------------------------------------------------- 完整校验（e40.d + mo1.o0）

    /**
     * requested：会话请求的 identity；manifest：主题包的 manifest.json；packageJson / themeJson：主题包里的实际字节。
     */
    public static Metadata validate(Identity requested, Manifest manifest, byte[] packageJson, byte[] themeJson) {
        if (!manifest.identity.equals(requested)) {
            throw new ValidationException(Error.IDENTITY_MISMATCH, "Manifest identity does not match requested theme");
        }
        if (packageJson.length > MAX_FILE_BYTES || themeJson.length > MAX_FILE_BYTES) {
            throw new ValidationException(Error.TOO_LARGE, "Theme JSON exceeds the per-file byte limit");
        }
        if (!SHA256.matcher(manifest.packageSha256).matches() || !SHA256.matcher(manifest.themeSha256).matches()) {
            throw new ValidationException(Error.DIGEST_MISMATCH,
                    "Manifest SHA-256 must contain exactly 64 hexadecimal digits");
        }
        verifyDigest(manifest.packageSha256, "package.json", packageJson);
        verifyDigest(manifest.themeSha256, "theme.json", themeJson);
        return parseMetadata(requested, packageJson, themeJson);
    }

    /**
     * 参照实现 w30.d 读出缓存后的 {@code e40.d(q30, new t30(q30, packageSha256, themeSha256), package.json, theme.json)}
     * manifest 记录（t30）由缓存头部的 identity 与两个摘要还原。
     */
    public static Metadata validateCached(String identityText, String packageSha256, String themeSha256,
                                          byte[] packageJson, byte[] themeJson) {
        Identity identity = Identity.parse(identityText);
        return validate(identity, new Manifest(identity, packageSha256, themeSha256), packageJson, themeJson);
    }

    /** 没有可用 manifest 时的元数据规则（不做摘要对照；requested 只用于回填结果）。 */
    public static Metadata parseMetadata(Identity requested, byte[] packageJson, byte[] themeJson) {
        if (packageJson.length > MAX_FILE_BYTES || themeJson.length > MAX_FILE_BYTES) {
            throw new ValidationException(Error.TOO_LARGE, "Theme JSON exceeds the per-file byte limit");
        }
        ThemeJson.Obj pkg = root(packageJson, "package.json");
        ThemeJson.Obj theme = root(themeJson, "theme.json");

        ThemeJson.Obj paletteObj = requireObject(theme.get("palettes"), "palettes");
        List<String> paletteIds = new ArrayList<>();
        for (String key : paletteObj.keys()) {
            requireObject(paletteObj.get(key), "palette");
            paletteIds.add(key);
        }
        ThemeJson.Obj defaultPaletteIds = optionalObject(theme, "defaultPaletteIDs");
        ThemeJson.Obj layoutStyles = optionalObject(theme, "layoutStyles");

        ThemeJson.Arr displays = requireArray(pkg.get("displays"), "displays");
        List<Display> out = new ArrayList<>();
        for (int i = 0; i < displays.size(); i++) {
            ThemeJson.Obj d = requireObject(displays.get(i), "display");
            String type = string(d, "type");
            boolean cluster;
            if ("cluster".equals(type)) {
                cluster = true;
            } else if ("centerConsole".equals(type)) {
                cluster = false;
            } else {
                continue;
            }
            ThemeJson.Arr layouts = cluster
                    ? requireArray(d.get("layouts"), "layouts") : optionalArray(d, "layouts");
            String displayId = string(d, "id");

            List<Layout> parsedLayouts = new ArrayList<>();
            for (int j = 0; j < layouts.size(); j++) {
                ThemeJson.Obj l = requireObject(layouts.get(j), "layout");
                String style = string(l, "layoutStyleID");
                identifier(style, "layout style");
                LinkedHashSet<String> palettes = new LinkedHashSet<>();
                if (defaultPaletteIds != null && defaultPaletteIds.has(style)) {
                    palettes.add(string(defaultPaletteIds, style));
                }
                if (layoutStyles != null && layoutStyles.has(style)) {
                    palettes.addAll(requireObject(layoutStyles.get(style), "layout style palettes").keys());
                }
                ThemeJson.Arr zones = optionalArray(l, "zones");
                Set<String> zoneIds = new HashSet<>();
                Set<String> componentIds = new HashSet<>();
                List<Zone> mapZones = new ArrayList<>();
                for (int z = 0; z < zones.size(); z++) {
                    ThemeJson.Obj zone = requireObject(zones.get(z), "zone");
                    String zoneId = string(zone, "id");
                    identifier(zoneId, "zone");
                    if (!zoneIds.add(zoneId)) throw invalid("Duplicate zone identifier");
                    ThemeJson.Arr components = requireArray(zone.get("components"), "components");
                    int mapCount = 0;
                    String mapComponent = null;
                    for (int c = 0; c < components.size(); c++) {
                        ThemeJson.Obj component = requireObject(components.get(c), "component");
                        String componentId = string(component, "id");
                        identifier(componentId, "component");
                        if (!componentIds.add(componentId)) {
                            throw invalid("Duplicate component identifier within a layout");
                        }
                        if ("DCA_Map".equals(string(component, "name"))) {
                            mapCount++;
                            mapComponent = componentId;
                        }
                    }
                    if (mapCount > 1) throw invalid("A map zone must identify exactly one DCA_Map component");
                    if (mapCount == 1) mapZones.add(new Zone(zoneId, mapComponent));
                }
                parsedLayouts.add(new Layout(string(l, "id"), palettes, mapZones));
            }

            int[] canvas = canvas(d);
            out.add(new Display(displayId, cluster, parsedLayouts,
                    canvas == null ? 0 : canvas[0], canvas == null ? 0 : canvas[1]));
        }
        return finish(requested, out, paletteIds);
    }

    /** mo1.o0。 */
    private static Metadata finish(Identity requested, List<Display> displays, List<String> paletteIds) {
        if (displays.size() != 2) throw invalid("Theme requires one Center and one Cluster display");
        for (Display d : displays) {
            if (d.layouts.size() > MAX_LAYOUTS_PER_DISPLAY) throw invalid("Too many theme layouts");
            for (Layout l : d.layouts) {
                if (l.paletteIds.size() > MAX_PALETTE_REFS_PER_LAYOUT
                        || l.mapZones.size() > MAX_MAP_ZONES_PER_LAYOUT) {
                    throw invalid("Theme layout is too large");
                }
            }
        }
        if (paletteIds.size() < 1 || paletteIds.size() > MAX_PALETTES) {
            throw invalid("Theme palette metadata is not ready");
        }
        uniqueIds("palette", paletteIds);

        List<String> displayIds = new ArrayList<>();
        int centerCount = 0;
        int clusterCount = 0;
        for (Display d : displays) {
            displayIds.add(d.id);
            if (d.cluster) clusterCount++; else centerCount++;
        }
        uniqueIds("display", displayIds);
        if (centerCount != 1 || clusterCount != 1) {
            throw invalid("Theme requires one Center and one Cluster display");
        }

        List<String> layoutIds = new ArrayList<>();
        for (Display d : displays) {
            for (Layout l : d.layouts) layoutIds.add(l.id);
        }
        uniqueIds("layout", layoutIds);
        for (Display d : displays) {
            if (d.cluster && d.layouts.isEmpty()) throw invalid("Cluster layout metadata is not ready");
            for (Layout l : d.layouts) {
                if (l.paletteIds.isEmpty()) throw invalid("Layout palette references are not ready");
                uniqueIds("layout palette", l.paletteIds);
                if (!paletteIds.containsAll(l.paletteIds)) {
                    throw invalid("Layout references an unknown palette");
                }
                List<String> zoneIds = new ArrayList<>();
                for (Zone z : l.mapZones) zoneIds.add(z.zoneId);
                uniqueIds("zone", zoneIds);
                for (Zone z : l.mapZones) identifier(z.componentId, "zone component");
            }
        }
        return new Metadata(requested, displays, paletteIds);
    }

    // ---------------------------------------------------------------- 归一化主题 JSON（v2 hqplay_ultra.theme）

    /**
     * v2 自有的归一化 JSON（{id, displays:[{id,kind,layouts,size,density}], palettes:{id:{dark,light}}}），
     * 把参照实现规则里不依赖 Apple 原始字段的部分套上来：identity 三段式、palette 1..128、恰好 1 center + 1 cluster、
     * cluster layouts 非空、layouts ≤ 128、palette 引用可缺/≤128/必须存在、layout / zone id 不重复、
     * zone 的 component 必填、标识符规则、
     * canvas 整数字面量 1..8192（两种 display：可选，给了必须 2 维且各在范围内）；density 必须是正整数——
     * 仪表 display 必填（v2 自有扩展，保留），主屏 display 可选、给了必须 > 0（参照实现 oq2.n / c60 的 displayDensityDpi）。
     * 校验通过后调用方可按约定类型直接取值。
     */
    public static void validateNormalized(ThemeJson.Obj theme) {
        Identity.parse(string(theme, "id"));

        ThemeJson.Obj paletteObj = requireObject(theme.get("palettes"), "palettes");
        List<String> paletteIds = new ArrayList<>(paletteObj.keys());
        for (String key : paletteIds) {
            ThemeJson.Obj p = requireObject(paletteObj.get(key), "palette");
            string(p, "dark");
            string(p, "light");
        }
        if (paletteIds.size() < 1 || paletteIds.size() > MAX_PALETTES) {
            throw invalid("Theme palette metadata is not ready");
        }
        uniqueIds("palette", paletteIds);

        ThemeJson.Arr displays = requireArray(theme.get("displays"), "displays");
        int centerCount = 0;
        int clusterCount = 0;
        Set<String> displayIds = new HashSet<>();
        Set<String> layoutIds = new HashSet<>();
        for (int i = 0; i < displays.size(); i++) {
            ThemeJson.Obj d = requireObject(displays.get(i), "display");
            String kind = string(d, "kind");
            boolean cluster;
            if ("cluster".equals(kind)) {
                cluster = true;
            } else if ("center".equals(kind)) {
                cluster = false;
            } else {
                continue;
            }
            String displayId = string(d, "id");
            identifier(displayId, "display");
            if (!displayIds.add(displayId)) throw invalid("Duplicate theme display ID");
            if (cluster) clusterCount++; else centerCount++;

            ThemeJson.Arr layouts = cluster
                    ? requireArray(d.get("layouts"), "layouts") : optionalArray(d, "layouts");
            if (layouts.size() > MAX_LAYOUTS_PER_DISPLAY) throw invalid("Too many theme layouts");
            if (cluster && layouts.size() == 0) throw invalid("Cluster layout metadata is not ready");
            canvas(d);
            // 参照实现 c60：displayDensityDpi 可选，给了必须 > 0（oq2.n：非整数或 ≤ 0 → "Invalid theme display density"，整包拒绝）；
            // v2 自有扩展（保留）：仪表 display 的 density 必填。
            if ((cluster || d.has("density")) && !isPositiveInteger(d.get("density"))) throw invalid("density must be a positive integer");

            for (int j = 0; j < layouts.size(); j++) {
                ThemeJson.Obj l = requireObject(layouts.get(j), "layout");
                String layoutId = string(l, "id");
                identifier(layoutId, "layout");
                if (!layoutIds.add(layoutId)) throw invalid("Duplicate theme layout ID");
                if (l.has("name")) string(l, "name");
                if (!cluster) {
                    ThemeJson.Arr wallpapers = optionalArray(l, "wallpapers");
                    for (int w = 0; w < wallpapers.size(); w++) {
                        ThemeJson.Obj wallpaper = requireObject(wallpapers.get(w), "wallpaper");
                        string(wallpaper, "id");
                        string(wallpaper, "name");
                        string(wallpaper, "palette");
                    }
                    continue;
                }
                // 参照实现 oq2.java:392-405——palettes 可缺，缺了是空表（不再要求非空）
                ThemeJson.Arr paletteRefs = optionalArray(l, "palettes");
                List<String> refs = new ArrayList<>();
                for (int k = 0; k < paletteRefs.size(); k++) {
                    refs.add(string(paletteRefs.get(k), "palette reference"));
                }
                if (refs.size() > MAX_PALETTE_REFS_PER_LAYOUT) throw invalid("Theme layout is too large");
                uniqueIds("layout palette", refs);
                if (!paletteIds.containsAll(refs)) throw invalid("Layout references an unknown palette");

                // 参照实现 oq2.java:382 的 getString("component")——component 必填，缺键整包拒收。
                // 唯一的例外是 v2 归一化写下的「不带 DCA_Map 的区」（对象里只有 id 一个键）：那是旧版的输出形状，
                // 读取时当作不存在（UltraThemePackage.parseThemeStrict 丢弃），其余缺键一律拒收。
                ThemeJson.Arr zones = optionalArray(l, "zones");
                Set<String> zoneIds = new HashSet<>();
                int mapZones = 0;
                for (int k = 0; k < zones.size(); k++) {
                    ThemeJson.Obj zone = requireObject(zones.get(k), "zone");
                    String zoneId = string(zone, "id");
                    identifier(zoneId, "zone");
                    if (!zoneIds.add(zoneId)) throw invalid("Duplicate theme zone ID");
                    if (isLegacyZoneWithoutComponent(zone)) continue;
                    identifier(string(zone, "component"), "zone component");
                    mapZones++;
                }
                if (mapZones > MAX_MAP_ZONES_PER_LAYOUT) throw invalid("Theme layout is too large");
            }
        }
        if (centerCount != 1 || clusterCount != 1) {
            throw invalid("Theme requires one Center and one Cluster display");
        }
    }

    /**
     * v2 归一化（UltraThemePackage.normalize）写下的「不带 DCA_Map 的区」：对象里只有 id 一个键
     * （旧写法是 {@code {"id": zid}}，带组件时才是 {@code {"id", "component"}}）。参照实现 e40 根本不输出这种条目，
     * 解析方 oq2 对缺 component 的区是整包拒收；这里只把它认成旧版形状，读取时丢弃。
     */
    public static boolean isLegacyZoneWithoutComponent(ThemeJson.Obj zone) {
        return zone != null && !zone.has("component") && zone.size() == 1 && zone.has("id");
    }

    /** v2 自有扩展（保留）：density 必须是数值、整数、> 0。 */
    public static boolean isPositiveInteger(ThemeJson.Node node) {
        if (!(node instanceof ThemeJson.Num)) return false;
        double d;
        try {
            d = Double.parseDouble(((ThemeJson.Num) node).raw());
        } catch (NumberFormatException e) {
            return false;
        }
        return !Double.isInfinite(d) && !Double.isNaN(d) && d == Math.floor(d) && (int) d > 0;
    }

    // ---------------------------------------------------------------- 标识符 / canvas / 摘要

    /** 参照实现 e40.i / mo1.F0：非空白、≤ 512、trim 后不变、无 ISO 控制字符（空白定义同 Kotlin：isWhitespace || isSpaceChar）。 */
    public static boolean isValidIdentifier(String text) {
        if (text == null || text.length() > MAX_IDENTIFIER_CHARS) return false;
        int start = 0;
        int end = text.length();
        while (start < end && isKotlinBlank(text.charAt(start))) start++;
        if (start == end) return false;
        while (end > start && isKotlinBlank(text.charAt(end - 1))) end--;
        if (start != 0 || end != text.length()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isKotlinBlank(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static void identifier(String text, String label) {
        if (!isValidIdentifier(text)) throw invalid("Invalid theme " + label + " ID");
    }

    /** mo1.E0：逐个标识符规则 + 不重复。 */
    private static void uniqueIds(String label, List<String> ids) {
        for (String id : ids) identifier(id, label);
        if (new HashSet<>(ids).size() != ids.size()) throw invalid("Duplicate theme " + label + " ID");
    }

    /** n30 / e40.e：size 可选；出现则必须是 2 维，每维是整数字面量且在 1..8192。 */
    private static int[] canvas(ThemeJson.Obj display) {
        ThemeJson.Node node = display.get("size");
        if (node == null) return null;
        ThemeJson.Arr size = requireArray(node, "size");
        if (size.size() != 2) throw invalid("Theme canvas needs two dimensions");
        return new int[]{dimension(size.get(0)), dimension(size.get(1))};
    }

    private static int dimension(ThemeJson.Node node) {
        if (!(node instanceof ThemeJson.Num)) throw invalid("Invalid theme canvas dimension");
        String raw = ((ThemeJson.Num) node).raw();
        // 参照实现 jp3.P(10, raw)（toIntOrNull）：JSON 文法下只有纯十进制整数、且不溢出 Int 时才解析成功
        if (raw.length() > 10) throw invalid("Invalid theme canvas dimension");
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') throw invalid("Invalid theme canvas dimension");
        }
        int value = raw.isEmpty() ? 0 : Integer.parseInt(raw);
        if (value < 1 || value > MAX_CANVAS) throw invalid("Invalid theme canvas dimension");
        return value;
    }

    /** e40.j：常量时间比较（MessageDigest.isEqual）。 */
    private static void verifyDigest(String hex, String name, byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            byte[] expected = new byte[32];
            for (int i = 0; i < 32; i++) {
                expected[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            if (!MessageDigest.isEqual(digest, expected)) {
                throw new ValidationException(Error.DIGEST_MISMATCH, name + " does not match the manifest SHA-256");
            }
        } catch (ValidationException e) {
            throw e;
        } catch (Exception e) {
            throw new ValidationException(Error.DIGEST_MISMATCH,
                    name + " does not match the manifest SHA-256", e);
        }
    }

    // ---------------------------------------------------------------- JSON 取值辅助（e40.a/b/c、a40.a/b）

    static ThemeJson.Obj root(byte[] bytes, String name) {
        try {
            return ThemeJson.parseObject(bytes, name);
        } catch (ThemeJson.ParseException e) {
            throw translate(e);
        }
    }

    /** a40.b + e40.c：缺失 → Missing theme metadata field；非字符串 → must be a string。 */
    static String string(ThemeJson.Obj obj, String key) {
        ThemeJson.Node node = obj.get(key);
        if (node == null) throw invalid("Missing theme metadata field " + key);
        return string(node, key);
    }

    static String string(ThemeJson.Node node, String label) {
        if (!(node instanceof ThemeJson.Str)) throw invalid(label + " must be a string");
        return ((ThemeJson.Str) node).value();
    }

    static ThemeJson.Obj requireObject(ThemeJson.Node node, String label) {
        if (node == null) throw invalid("Missing theme metadata field " + label);
        if (!(node instanceof ThemeJson.Obj)) throw invalid(label + " must be an object");
        return (ThemeJson.Obj) node;
    }

    static ThemeJson.Arr requireArray(ThemeJson.Node node, String label) {
        if (node == null) throw invalid("Missing theme metadata field " + label);
        if (!(node instanceof ThemeJson.Arr)) throw invalid(label + " must be an array");
        return (ThemeJson.Arr) node;
    }

    /** a40.a：缺失返回 null；出现则必须是数组。 */
    static ThemeJson.Arr optionalArray(ThemeJson.Obj obj, String key) {
        ThemeJson.Node node = obj.get(key);
        return node == null ? ThemeJson.emptyArray() : requireArray(node, key);
    }

    static ThemeJson.Obj optionalObject(ThemeJson.Obj obj, String key) {
        ThemeJson.Node node = obj.get(key);
        return node == null ? null : requireObject(node, key);
    }
}
