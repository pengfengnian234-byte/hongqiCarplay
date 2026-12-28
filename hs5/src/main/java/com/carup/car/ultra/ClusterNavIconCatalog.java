package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.LruCache;

import androidx.core.graphics.PathParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Vector navigation icon loader and renderer backed by `assets/cluster-visual/navigation-icons.json`
 * (pure-Java JSON parser so unit tests run identically on pure JVM and Android).
 */
public final class ClusterNavIconCatalog {
    public static final String ASSET_PATH = "cluster-visual/navigation-icons.json";
    public static final String DEFAULT_KEY = "autosdk_hud_sou4";

    public static final class LayerSpec {
        public final String pathData;
        public final boolean evenOdd;

        public LayerSpec(String pathData, boolean evenOdd) {
            this.pathData = pathData == null ? "" : pathData;
            this.evenOdd = evenOdd;
        }
    }

    public static final class IconSpec {
        public final float width;
        public final float height;
        public final List<LayerSpec> layers;

        public IconSpec(float width, float height, List<LayerSpec> layers) {
            this.width = width > 0f ? width : 140f;
            this.height = height > 0f ? height : 140f;
            this.layers = layers == null ? Collections.emptyList() : Collections.unmodifiableList(layers);
        }
    }

    private static final Object LOCK = new Object();
    private static volatile Map<String, IconSpec> cachedCatalog;
    private static final LruCache<String, Bitmap> BITMAP_CACHE = new LruCache<>(64);
    /** 参照实现 wo.c0（LinkedHashMap）：iconKey → 已解析 Path 列表。 */
    private static final Map<String, List<Path>> PATH_CACHE = new LinkedHashMap<>();

    private ClusterNavIconCatalog() {
    }

    public static String keyForManeuver(int maneuverCode) {
        if (maneuverCode > 0) {
            return "autosdk_hud_sou" + maneuverCode;
        }
        return DEFAULT_KEY;
    }

    public static Map<String, IconSpec> load(Context ctx) {
        Map<String, IconSpec> existing = cachedCatalog;
        if (existing != null) {
            return existing;
        }
        if (ctx == null) {
            return Collections.emptyMap();
        }
        synchronized (LOCK) {
            if (cachedCatalog != null) {
                return cachedCatalog;
            }
            try (InputStream in = ctx.getApplicationContext().getAssets().open(ASSET_PATH)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(65_536);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
                Map<String, IconSpec> parsed = parseJson(new String(baos.toByteArray(), StandardCharsets.UTF_8));
                cachedCatalog = parsed;
                return parsed;
            } catch (Throwable ignored) {
                return Collections.emptyMap();
            }
        }
    }

    /** 参照实现 wo.s：解析 layers 为 Path 列表（evenOdd → EVEN_ODD），按 key 缓存；参照实现用 cs2.g 解析。 */
    public static List<Path> pathsFor(Context ctx, String iconKey, IconSpec spec) {
        if (spec == null || spec.layers.isEmpty()) return Collections.emptyList();
        synchronized (LOCK) {
            List<Path> cached = PATH_CACHE.get(iconKey);
            if (cached != null) return cached;
            List<Path> out = new ArrayList<>(spec.layers.size());
            for (LayerSpec layer : spec.layers) {
                if (layer.pathData.isEmpty()) continue;
                Path path = PathParser.createPathFromPathData(layer.pathData);
                if (path != null) {
                    path.setFillType(layer.evenOdd ? Path.FillType.EVEN_ODD : Path.FillType.WINDING);
                    out.add(path);
                }
            }
            List<Path> immutable = Collections.unmodifiableList(out);
            PATH_CACHE.put(iconKey, immutable);
            return immutable;
        }
    }

    public static Bitmap renderBitmap(Context ctx, String iconKey, int sizePx, int colorArgb) {
        if (ctx == null || sizePx <= 0) {
            return null;
        }
        Map<String, IconSpec> catalog = load(ctx);
        if (catalog.isEmpty()) {
            return null;
        }
        String resolvedKey = (iconKey != null && catalog.containsKey(iconKey))
                ? iconKey
                : (catalog.containsKey(DEFAULT_KEY) ? DEFAULT_KEY : catalog.keySet().iterator().next());
        String cacheKey = resolvedKey + "#" + sizePx + "#" + colorArgb;
        Bitmap cached = BITMAP_CACHE.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        IconSpec spec = catalog.get(resolvedKey);
        if (spec == null || spec.layers.isEmpty()) {
            return null;
        }
        try {
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            float sx = sizePx / spec.width;
            float sy = sizePx / spec.height;
            float scale = Math.min(sx, sy);
            float dx = (sizePx - spec.width * scale) * 0.5f;
            float dy = (sizePx - spec.height * scale) * 0.5f;
            canvas.save();
            canvas.translate(dx, dy);
            canvas.scale(scale, scale);

            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(colorArgb);

            for (LayerSpec layer : spec.layers) {
                if (layer.pathData.isEmpty()) continue;
                Path path = PathParser.createPathFromPathData(layer.pathData);
                if (path != null) {
                    path.setFillType(layer.evenOdd ? Path.FillType.EVEN_ODD : Path.FillType.WINDING);
                    canvas.drawPath(path, paint);
                }
            }
            canvas.restore();
            BITMAP_CACHE.put(cacheKey, bmp);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, IconSpec> parseJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            Object parsed = new JsonScanner(json).readValue();
            if (!(parsed instanceof Map)) {
                return Collections.emptyMap();
            }
            Map<String, Object> root = (Map<String, Object>) parsed;
            Map<String, IconSpec> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : root.entrySet()) {
                if (!(entry.getValue() instanceof Map)) continue;
                Map<String, Object> iconObj = (Map<String, Object>) entry.getValue();
                float w = toFloat(iconObj.get("width"), 140f);
                float h = toFloat(iconObj.get("height"), 140f);
                Object rawLayers = iconObj.get("layers");
                List<LayerSpec> layers = new ArrayList<>();
                if (rawLayers instanceof List) {
                    for (Object item : (List<Object>) rawLayers) {
                        if (!(item instanceof Map)) continue;
                        Map<String, Object> layerMap = (Map<String, Object>) item;
                        Object p = layerMap.get("path");
                        String pathData = p instanceof String ? (String) p : "";
                        boolean evenOdd = Boolean.TRUE.equals(layerMap.get("evenOdd"));
                        if (!pathData.isEmpty()) {
                            layers.add(new LayerSpec(pathData, evenOdd));
                        }
                    }
                }
                if (!layers.isEmpty()) {
                    out.put(entry.getKey(), new IconSpec(w, h, layers));
                }
            }
            return Collections.unmodifiableMap(out);
        } catch (Throwable ignored) {
            return Collections.emptyMap();
        }
    }

    private static float toFloat(Object o, float def) {
        if (o instanceof Number) {
            return ((Number) o).floatValue();
        }
        return def;
    }

    private static final class JsonScanner {
        private final String s;
        private final int n;
        private int pos;

        JsonScanner(String s) {
            this.s = s;
            this.n = s.length();
        }

        private void skipWs() {
            while (pos < n) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object readValue() {
            skipWs();
            if (pos >= n) return null;
            char c = s.charAt(pos);
            if (c == '{') return readObject();
            if (c == '[') return readArray();
            if (c == '"') return readString();
            if (c == 't' && s.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (c == 'f' && s.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            if (c == 'n' && s.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            return readNumber();
        }

        private Map<String, Object> readObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < n && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < n) {
                skipWs();
                String key = readString();
                skipWs();
                if (pos < n && s.charAt(pos) == ':') pos++;
                Object val = readValue();
                if (key != null) map.put(key, val);
                skipWs();
                if (pos < n && s.charAt(pos) == ',') {
                    pos++;
                } else {
                    if (pos < n && s.charAt(pos) == '}') pos++;
                    break;
                }
            }
            return map;
        }

        private List<Object> readArray() {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (pos < n && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (pos < n) {
                list.add(readValue());
                skipWs();
                if (pos < n && s.charAt(pos) == ',') {
                    pos++;
                } else {
                    if (pos < n && s.charAt(pos) == ']') pos++;
                    break;
                }
            }
            return list;
        }

        private String readString() {
            if (pos >= n || s.charAt(pos) != '"') return null;
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < n) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\' && pos < n) {
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"': case '\\': case '/': sb.append(esc); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 <= n) {
                                sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                                pos += 4;
                            }
                            break;
                        default: sb.append(esc); break;
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Double readNumber() {
            int start = pos;
            while (pos < n) {
                char c = s.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            return Double.valueOf(s.substring(start, pos));
        }
    }
}
