package com.carup.car.ultra.theme;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 参照实现 l0（l0.java）的严格 JSON 解析器（递归下降），限制逐项照抄：
 *  - 深度 ≤ 32（l0.f：i ≤ 32，根为 0）、条目 ≤ 50000（每个值计 1 个，含根）、字符串 ≤ 65536 字符（l0.d）；
 *  - 禁重复键、禁孤立代理项（解码后的字符串，已回查 l0，字节码 209-248）；
 *  - 转义白名单 " \/ \\ b f n r t uXXXX；未转义的 &lt; 0x20 字符拒绝；
 *  - 数字文法 -?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?，原始文本保留（参照实现 z30），尾随逗号拒绝；
 *  - 空白只允许 空格 \t \r \n（l0.g）；顶层入口要求消费完整输入（e40.g）。
 * 纯 Java，不依赖 org.json 与 android.*。
 */
public final class ThemeJson {
    public static final int MAX_DEPTH = 32;
    public static final int MAX_ITEMS = 50000;
    public static final int MAX_STRING_CHARS = 65536;

    private ThemeJson() {
    }

    private static final Arr EMPTY_ARRAY = new Arr(new ArrayList<Node>());

    /** 共享的空数组节点（只读）。 */
    static Arr emptyArray() {
        return EMPTY_ARRAY;
    }

    /** 失败种类。前两种在参照实现是 r30(s30.Z) → TOO_LARGE，其余是 r30(s30.c0) → INVALID_JSON。 */
    public enum ErrorKind {
        DEPTH_OR_ITEM_LIMIT,
        STRING_LIMIT,
        DUPLICATE_KEY,
        UNPAIRED_SURROGATE,
        MALFORMED,
        NOT_UTF8,
        ROOT_NOT_OBJECT
    }

    public static final class ParseException extends IllegalArgumentException {
        public final ErrorKind kind;
        /** 出错字符下标（参照实现 "Malformed JSON at character N"）。 */
        public final int position;

        ParseException(ErrorKind kind, String message, int position) {
            super(message);
            this.kind = kind;
            this.position = position;
        }

        ParseException(ErrorKind kind, String message, int position, Throwable cause) {
            super(message, cause);
            this.kind = kind;
            this.position = position;
        }
    }

    // ---------------------------------------------------------------- 只读树

    public abstract static class Node {
        Node() {
        }
    }

    /** 对象。键保持出现顺序；重复键在解析阶段拒绝。 */
    public static final class Obj extends Node {
        private final LinkedHashMap<String, Node> entries;

        Obj(LinkedHashMap<String, Node> entries) {
            this.entries = entries;
        }

        /** 缺失键返回 null（参照实现 Java null = 缺失；JSON null 是 {@link Null#INSTANCE}，两者不同）。 */
        public Node get(String key) {
            return entries.get(key);
        }

        public boolean has(String key) {
            return entries.containsKey(key);
        }

        public int size() {
            return entries.size();
        }

        public List<String> keys() {
            return Collections.unmodifiableList(new ArrayList<>(entries.keySet()));
        }
    }

    /** 数组。 */
    public static final class Arr extends Node {
        private final List<Node> values;

        Arr(List<Node> values) {
            this.values = Collections.unmodifiableList(new ArrayList<>(values));
        }

        public int size() {
            return values.size();
        }

        public Node get(int index) {
            return values.get(index);
        }
    }

    /** 字符串。 */
    public static final class Str extends Node {
        private final String value;

        Str(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }
    }

    /** 数字，保留原始文本（参照实现 z30.a）；"1.0"、"1e2"、"1920" 互不相同。 */
    public static final class Num extends Node {
        private final String raw;

        Num(String raw) {
            this.raw = raw;
        }

        public String raw() {
            return raw;
        }
    }

    public static final class Bool extends Node {
        private final boolean value;

        Bool(boolean value) {
            this.value = value;
        }

        public boolean value() {
            return value;
        }
    }

    /** JSON null 字面量（参照实现 b40.a 单例）。 */
    public static final class Null extends Node {
        public static final Null INSTANCE = new Null();
    }

    // ---------------------------------------------------------------- 入口

    /** 解析完整文本，顶层可以是任意类型（l0.f(0) + e40.g 的尾随检查）。 */
    public static Node parse(String json) {
        if (json == null) throw new NullPointerException("json");
        Parser p = new Parser(json);
        Node root = p.value(0);
        p.ws();
        if (p.pos != json.length()) throw p.malformed();
        return root;
    }

    /** 解析完整文本，顶层必须是对象（e40.g）。 */
    public static Obj parseObject(String json, String name) {
        Node root = parse(json);
        if (!(root instanceof Obj)) {
            throw new ParseException(ErrorKind.ROOT_NOT_OBJECT, name + " must be an object", 0);
        }
        return (Obj) root;
    }

    /** 参照实现 e40.g：严格 UTF-8 解码（REPORT）后解析，顶层必须是对象。 */
    public static Obj parseObject(byte[] utf8, String name) {
        return parseObject(decodeStrictUtf8(utf8, name), name);
    }

    static String decodeStrictUtf8(byte[] utf8, String name) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(utf8)).toString();
        } catch (CharacterCodingException e) {
            throw new ParseException(ErrorKind.NOT_UTF8, name + " is not strict UTF-8 JSON", 0, e);
        }
    }

    // ---------------------------------------------------------------- 解析器（l0）

    private static final class Parser {
        final String s;
        int pos;
        int items;

        Parser(String s) {
            this.s = s;
        }

        ParseException malformed() {
            return new ParseException(ErrorKind.MALFORMED, "Malformed JSON at character " + pos, pos);
        }

        ParseException fail(ErrorKind kind, String message) {
            return new ParseException(kind, message, pos);
        }

        /** l0.f。 */
        Node value(int depth) {
            if (depth > MAX_DEPTH) {
                throw fail(ErrorKind.DEPTH_OR_ITEM_LIMIT, "Theme JSON exceeds depth or item limits");
            }
            items++;
            if (items > MAX_ITEMS) {
                throw fail(ErrorKind.DEPTH_OR_ITEM_LIMIT, "Theme JSON exceeds depth or item limits");
            }
            ws();
            if (pos >= s.length()) throw malformed();
            char c = s.charAt(pos);
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return new Str(string());
            if (c == 't') {
                literal("true");
                return new Bool(true);
            }
            if (c == 'f') {
                literal("false");
                return new Bool(false);
            }
            if (c == 'n') {
                literal("null");
                return Null.INSTANCE;
            }
            if (c != '-' && (c < '0' || c > '9')) throw malformed();
            int start = pos;
            consume('-');
            if (pos >= s.length()) throw malformed();
            if (!consume('0')) {
                char d = s.charAt(pos);
                if (d < '1' || d > '9') throw malformed();
                digits();
            }
            if (consume('.')) digits();
            if (consume('e') || consume('E')) {
                if (!consume('+')) consume('-');
                digits();
            }
            return new Num(s.substring(start, pos));
        }

        private Node object(int depth) {
            pos++;
            LinkedHashMap<String, Node> map = new LinkedHashMap<>();
            ws();
            if (!consume('}')) {
                do {
                    ws();
                    if (pos >= s.length() || s.charAt(pos) != '"') throw malformed();
                    String key = string();
                    if (map.containsKey(key)) {
                        throw fail(ErrorKind.DUPLICATE_KEY, "Theme JSON contains a duplicate object key");
                    }
                    ws();
                    if (!consume(':')) throw malformed();
                    map.put(key, value(depth + 1));
                    ws();
                } while (consume(','));
                if (!consume('}')) throw malformed();
            }
            return new Obj(map);
        }

        private Node array(int depth) {
            pos++;
            ArrayList<Node> list = new ArrayList<>();
            ws();
            if (!consume(']')) {
                do {
                    list.add(value(depth + 1));
                    ws();
                } while (consume(','));
                if (!consume(']')) throw malformed();
            }
            return new Arr(list);
        }

        /** l0.d。 */
        String string() {
            if (!consume('"')) throw malformed();
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= s.length()) throw malformed();
                char c = s.charAt(pos++);
                if (c == '"') {
                    String value = sb.toString();
                    if (value.length() > MAX_STRING_CHARS) {
                        throw fail(ErrorKind.STRING_LIMIT, "Theme JSON string exceeds its character limit");
                    }
                    checkSurrogates(value);
                    return value;
                }
                if (c < 0x20) throw malformed();
                if (c != '\\') {
                    sb.append(c);
                } else {
                    if (pos >= s.length()) throw malformed();
                    char e = s.charAt(pos++);
                    if (e == '"' || e == '/' || e == '\\') {
                        sb.append(e);
                    } else if (e == 'b') {
                        sb.append('\b');
                    } else if (e == 'f') {
                        sb.append('\f');
                    } else if (e == 'n') {
                        sb.append('\n');
                    } else if (e == 'r') {
                        sb.append('\r');
                    } else if (e == 't') {
                        sb.append('\t');
                    } else if (e == 'u') {
                        if (s.length() - pos < 4) throw malformed();
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            char h = s.charAt(pos++);
                            int v;
                            if (h >= '0' && h <= '9') v = h - '0';
                            else if (h >= 'a' && h <= 'f') v = h - 'W';
                            else if (h >= 'A' && h <= 'F') v = h - '7';
                            else throw malformed();
                            code = (code << 4) | v;
                        }
                        sb.append((char) code);
                    } else {
                        throw malformed();
                    }
                }
                // 参照实现 do-while 条件 sb.length() <= 65536
                if (sb.length() > MAX_STRING_CHARS) {
                    throw fail(ErrorKind.STRING_LIMIT, "Theme JSON string exceeds its character limit");
                }
            }
        }

        private void checkSurrogates(String value) {
            for (int i = 0; i < value.length(); ) {
                char c = value.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
                        throw fail(ErrorKind.UNPAIRED_SURROGATE, "Theme JSON contains an unpaired surrogate");
                    }
                    i += 2;
                } else if (Character.isLowSurrogate(c)) {
                    throw fail(ErrorKind.UNPAIRED_SURROGATE, "Theme JSON contains an unpaired surrogate");
                } else {
                    i++;
                }
            }
        }

        /** l0.a：至少一个十进制数字。 */
        private void digits() {
            int start = pos;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c < '0' || c > '9') break;
                pos++;
            }
            if (pos == start) throw malformed();
        }

        /** l0.b。 */
        private void literal(String lit) {
            if (!s.startsWith(lit, pos)) throw malformed();
            pos += lit.length();
        }

        private boolean consume(char c) {
            if (pos < s.length() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        /** l0.g：空白只允许 空格 \t \r \n。 */
        private void ws() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\r' && c != '\n') return;
                pos++;
            }
        }
    }
}
