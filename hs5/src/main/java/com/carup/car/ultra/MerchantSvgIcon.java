package com.carup.car.ultra;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 参照实现 lx1.y(String) 的等价实现：livi-ui/icons/&lt;name&gt;.svg → 字形。
 * 对应参照实现的 ix1（Glyph：viewBox 的 minX / minY / 宽 / 高 + 形状列表）与 jx1（Shape：是否填充 + 描边宽度）。
 *
 * 这里只放不依赖 Android 类的那一半，XML 事件由调用方从 XmlPullParser 喂进来（lx1，字节码 2831-3510 逐段核对）：
 * <ul>
 *   <li>元素只认 circle / line / path / rect（lx1，字节码 3199 的 sparse-switch），其余（text、g、polygon、
 *       polyline、ellipse）不出形状；</li>
 *   <li>fill / stroke / stroke-width 逐层继承：本元素没写就沿用上一层，根层默认「填充、不描边、宽 0」
 *       （lx1，字节码 2842-2854）；fill 或 stroke 写 none 即关闭，stroke-width 不是数（含带 px 后缀）即继承；</li>
 *   <li>stroke 开着时宽度不大于 0 按 1 算，stroke 关着时宽度记 0（lx1，字节码 3379-3413）；</li>
 *   <li>viewBox 只认 svg 元素上的：按空格 / 逗号切开，能解析成数的正好 4 个才生效，否则保持原值，默认 0 0 24 24；</li>
 *   <li>宽或高不大于 0 的字形无效（参照实现 yo0.u 抛异常，lx1.d 缓存 null、不画）。</li>
 * </ul>
 * 包内可见，供 JVM 单测。
 */
final class MerchantSvgIcon {

    /** 一个开始标签的属性读取器，XmlPullParser 的最小抽象。 */
    interface Tag {
        String name();

        /** 没有该属性时返回 null（同 XmlPullParser.getAttributeValue(null, name)）。 */
        String attr(String name);
    }

    static final byte PATH = 0;
    static final byte CIRCLE = 1;
    static final byte LINE = 2;
    static final byte RECT = 3;

    /** 参照实现 jx1：一条形状。type 是元素类型，d 是 path 的路径串，geom 见各类型注释。 */
    static final class Shape {
        final byte type;
        final String d;
        /** circle：(cx, cy, r)；line：(x1, y1, x2, y2)；rect：(左, 上, 右, 下)；path 不用。 */
        final float[] geom;
        final boolean fill;
        final float strokeWidth;

        Shape(byte type, String d, float[] geom, boolean fill, float strokeWidth) {
            this.type = type;
            this.d = d;
            this.geom = geom;
            this.fill = fill;
            this.strokeWidth = strokeWidth;
        }
    }

    private static final Pattern VIEWBOX_SPLIT = Pattern.compile("[ ,]+");
    /** kx1(0f, fill = true, stroke = false)：根层样式。 */
    private static final float[] ROOT_STYLE = {0f, 1f, 0f};

    /** 继承栈，每项是 {stroke-width, fill 是否开, stroke 是否开}。 */
    private final List<float[]> styles = new ArrayList<>();
    private List<Float> viewBox = new ArrayList<>(Arrays.asList(0f, 0f, 24f, 24f));

    float minX;
    float minY;
    float width = 24f;
    float height = 24f;
    final List<Shape> shapes = new ArrayList<>();

    MerchantSvgIcon() {
        styles.add(ROOT_STYLE);
    }

    /** ip3.I：toFloatOrNull，空串或不是数返回 null。 */
    static Float toFloatOrNull(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 开始标签：先把自己的样式压栈（所有元素都压，含不出形状的），再按元素类型出形状。 */
    void startTag(Tag tag) {
        String name = tag.name();
        float[] parent = styles.get(styles.size() - 1);
        String fill = tag.attr("fill");
        boolean hasFill = fill != null ? !"none".equals(fill) : parent[1] == 1f;
        Float strokeWidth = toFloatOrNull(tag.attr("stroke-width"));
        float width = strokeWidth != null ? strokeWidth : parent[0];
        String stroke = tag.attr("stroke");
        boolean hasStroke = stroke != null ? !"none".equals(stroke) : parent[2] == 1f;
        float[] style = {width, hasFill ? 1f : 0f, hasStroke ? 1f : 0f};
        styles.add(style);

        if ("svg".equals(name)) {
            String attribute = tag.attr("viewBox");
            if (attribute != null) {
                List<Float> parsed = parseViewBox(attribute);
                if (parsed.size() == 4) {
                    viewBox = parsed;
                }
            }
        }
        if ("circle".equals(name)) {
            add(CIRCLE, null, new float[]{attrFloat(tag, "cx"), attrFloat(tag, "cy"), attrFloat(tag, "r")}, style);
        } else if ("line".equals(name)) {
            add(LINE, null, new float[]{attrFloat(tag, "x1"), attrFloat(tag, "y1"),
                    attrFloat(tag, "x2"), attrFloat(tag, "y2")}, style);
        } else if ("path".equals(name)) {
            String d = tag.attr("d");
            if (d != null) {
                add(PATH, d, new float[0], style);
            }
        } else if ("rect".equals(name)) {
            float left = attrFloat(tag, "x");
            float top = attrFloat(tag, "y");
            add(RECT, null, new float[]{left, top, left + attrFloat(tag, "width"),
                    top + attrFloat(tag, "height")}, style);
        }
    }

    /** 结束标签：弹出本层的样式。根层的默认项留着。 */
    void endTag() {
        if (styles.size() > 1) {
            styles.remove(styles.size() - 1);
        }
    }

    /**
     * 文档结束（lx1，字节码 3450）：写回 viewBox，宽或高不大于 0 返回 false。
     * 用 Float.compare 是参照实现 cmpl-float 的口径：NaN 也算「大于 0」。
     */
    boolean finish() {
        minX = viewBox.get(0);
        minY = viewBox.get(1);
        width = viewBox.get(2);
        height = viewBox.get(3);
        return Float.compare(width, 0f) > 0 && Float.compare(height, 0f) > 0;
    }

    private void add(byte type, String d, float[] geom, float[] style) {
        boolean fill = style[1] == 1f;
        float strokeWidth = style[2] == 1f ? (style[0] > 0f ? style[0] : 1f) : 0f;
        shapes.add(new Shape(type, d, geom, fill, strokeWidth));
    }

    /** lx1.z：属性缺失或不是数按 0。 */
    private static float attrFloat(Tag tag, String name) {
        Float value = toFloatOrNull(tag.attr(name));
        return value != null ? value : 0f;
    }

    /** 参照实现按正则 "[ ,]+" 手工切分（lx1.java:640-663），不是数（含空串）的片段丢掉。 */
    private static List<Float> parseViewBox(String value) {
        List<String> parts = new ArrayList<>(10);
        Matcher matcher = VIEWBOX_SPLIT.matcher(value);
        if (matcher.find()) {
            int end = 0;
            do {
                parts.add(value.substring(end, matcher.start()));
                end = matcher.end();
            } while (matcher.find());
            parts.add(value.substring(end));
        } else {
            parts.add(value);
        }
        List<Float> out = new ArrayList<>(parts.size());
        for (String part : parts) {
            Float number = toFloatOrNull(part);
            if (number != null) {
                out.add(number);
            }
        }
        return out;
    }
}
