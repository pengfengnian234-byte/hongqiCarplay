package com.carup.car.wireless;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 定向 DNS（{@code _carplay-ctrl._tcp.local}）应答的解析，纯 Java、不依赖 Android
 * 对应参照实现的主机包 {@code xx.h()}（{@code xx，字节码 497-975}）、名字读取
 * {@code xx.g()}（{@code xx，字节码 317-496}）与实例名判定 {@code uo2.i()}（{@code uo2.java:210-215}）。
 *
 * <p>任一条不满足即抛 {@link MalformedResponse}（参照实现 dt3），调用方整包丢弃：
 * <ul>
 *   <li>长度 12..9000 且不超过数据长度；ID 等于查询 ID 或 0；QR=1、opcode=0、TC=0（未截断）、RCODE=0，
 *       AA / RD / RA 位不参与校验（{@code xx，字节码 545-561}；真机上 AA=1 的应答照收）。</li>
 *   <li>问题数 ≤ 65，记录总数 ≤ 128；每条记录 CLASS（去掉最高位）必须为 IN(1)，其余类型整条跳过。</li>
 *   <li>PTR：owner 等于服务名，rdata 恰好被一个名字读完，目标是实例名；不是实例名的 PTR 只跳过这一条。</li>
 *   <li>SRV：owner 是实例名，rdlen ≥ 7，target 恰好填满 rdata；port 为 0 或 target 为空记为「离场」。</li>
 *   <li>TXT：owner 是实例名；{@code id=} 键名忽略大小写，值不裁空白、只去掉行尾 NUL，空白记 null，后出现的覆盖先出现的。</li>
 *   <li>名字：压缩指针只能指回 {@code [12, 当前偏移)}，跳转 ≤ 128 次，总长 ≤ 255，字符 ≥ 空格且 ≠ 127，严格 UTF-8。</li>
 *   <li>记完所有记录必须正好读到报文末尾。</li>
 * </ul>
 */
final class DirectedControlDns {

    private DirectedControlDns() {
    }

    /** 参照实现 dt3：应答畸形。 */
    static final class MalformedResponse extends Exception {
        private static final long serialVersionUID = 1L;

        MalformedResponse() {
            super("malformed carplay-ctrl response", null, false, false);
        }
    }

    /** 参照实现 ft3：标签保持原大小写；{@link #key} 是各段按 ASCII 小写后用 {@code \0} 拼接（ft3.b）。 */
    static final class Name {
        final List<String> labels;
        final String key;

        Name(List<String> labels) {
            this.labels = labels;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < labels.size(); i++) {
                if (i > 0) {
                    sb.append('\0');
                }
                sb.append(asciiLower(labels.get(i)));
            }
            this.key = sb.toString();
        }
    }

    /** 参照实现 kt3：PTR 的 {@link #name} 是目标名（实例全名），SRV / TXT 的是 owner。 */
    static final class Record {
        final int type;
        final Name name;
        final long ttl;
        /** 仅 SRV：端口。 */
        final int port;
        /** 仅 SRV：port ≠ 0 且 target 非空（参照实现 lt3 非 null）。 */
        final boolean alive;
        /** 仅 TXT：{@code id} 的值；没有这一段或值为空白时为 null。 */
        final String id;

        private Record(int type, Name name, long ttl, int port, boolean alive, String id) {
            this.type = type;
            this.name = name;
            this.ttl = ttl;
            this.port = port;
            this.alive = alive;
            this.id = id;
        }

        static Record pointer(Name target, long ttl) {
            return new Record(SERVICE_TYPE_PTR, target, ttl, 0, true, null);
        }

        static Record server(Name owner, long ttl, int port, boolean alive) {
            return new Record(SERVICE_TYPE_SRV, owner, ttl, port, alive, null);
        }

        static Record text(Name owner, long ttl, String id) {
            return new Record(SERVICE_TYPE_TXT, owner, ttl, 0, true, id);
        }
    }

    /** 查询里的一问：名字的各段与记录类型。 */
    static final class Question {
        final List<String> labels;
        final int type;

        Question(List<String> labels, int type) {
            this.labels = labels;
            this.type = type;
        }
    }

    static final int SERVICE_TYPE_PTR = 12;
    static final int SERVICE_TYPE_TXT = 16;
    static final int SERVICE_TYPE_SRV = 33;
    static final int CLASS_IN = 1;
    static final int MAX_PACKET_BYTES = 9_000;
    static final int MAX_QUESTIONS = 65;
    static final int MAX_RECORDS = 128;
    static final List<String> SERVICE_LABELS =
            Arrays.asList("_carplay-ctrl", "_tcp", "local");
    static final String SERVICE_KEY = new Name(SERVICE_LABELS).key;
    static final int INSTANCE_LABEL_COUNT = SERVICE_LABELS.size() + 1;
    /** 参照实现 xx.g：一个名字最多跟 128 次标签 / 指针。 */
    private static final int MAX_NAME_STEPS = 128;
    /** DNS 名字的线格式上限（含结尾的根标记）。 */
    private static final int MAX_NAME_WIRE_LENGTH = 255;
    private static final int HEADER_BYTES = 12;

    private static final class NameEnd {
        final Name name;
        final int end;

        NameEnd(Name name, int end) {
            this.name = name;
            this.end = end;
        }
    }

    private static MalformedResponse malformed() {
        return new MalformedResponse();
    }

    /** 参照实现 ft3.b 的拼接规则：只把 ASCII 的 A-Z 小写，其余字符原样。 */
    static String asciiLower(String label) {
        char[] chars = label.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (c >= 'A' && c <= 'Z') {
                chars[i] = (char) (c + 32);
            }
        }
        return new String(chars);
    }

    /** 参照实现 uo2.i(ft3)：恰好 4 段，且后三段等于 {@code _carplay-ctrl._tcp.local}。 */
    static boolean isInstanceName(Name name) {
        return name.labels.size() == INSTANCE_LABEL_COUNT
                && new Name(name.labels.subList(1, name.labels.size())).key.equals(SERVICE_KEY);
    }

    /** 参照实现 xx.h(txId)：解析整包；任何畸形都抛 {@link MalformedResponse}。 */
    static List<Record> parse(byte[] data, int length, int txId) throws MalformedResponse {
        if (data == null || length < HEADER_BYTES || length > MAX_PACKET_BYTES || length > data.length) {
            throw malformed();
        }
        int id = u16(data, length, 0);
        int flags = u16(data, length, 2);
        boolean headerOk = (id == txId || id == 0)
                && (flags & 0x8000) != 0 // QR
                && (flags & 0x7800) == 0 // opcode = QUERY
                && (flags & 0x0200) == 0 // TC（未截断）
                && (flags & 0x000F) == 0; // RCODE
        if (!headerOk) {
            throw malformed();
        }
        int questions = u16(data, length, 4);
        int records = u16(data, length, 6) + u16(data, length, 8) + u16(data, length, 10);
        if (questions > MAX_QUESTIONS || records > MAX_RECORDS) {
            throw malformed();
        }
        List<Record> out = new ArrayList<>();
        int offset = HEADER_BYTES;
        for (int i = 0; i < questions; i++) {
            offset = readName(data, length, offset).end + 4;
            requireRange(data, length, offset - 4, 4);
        }
        for (int i = 0; i < records; i++) {
            NameEnd owner = readName(data, length, offset);
            offset = owner.end;
            requireRange(data, length, offset, 10);
            int type = u16(data, length, offset);
            int recordClass = u16(data, length, offset + 2) & 0x7FFF;
            long ttl = ((long) u16(data, length, offset + 4) << 16) | u16(data, length, offset + 6);
            int rdata = offset + 10;
            int rdataLength = u16(data, length, offset + 8);
            int end = rdata + rdataLength;
            requireRange(data, length, rdata, rdataLength);
            if (recordClass == CLASS_IN) {
                if (type == SERVICE_TYPE_PTR) {
                    if (owner.name.key.equals(SERVICE_KEY)) {
                        NameEnd target = readName(data, length, rdata);
                        if (target.end != end) {
                            throw malformed();
                        }
                        if (isInstanceName(target.name)) {
                            out.add(Record.pointer(target.name, ttl));
                        }
                    }
                } else if (type == SERVICE_TYPE_SRV) {
                    if (isInstanceName(owner.name)) {
                        if (rdataLength < 7) {
                            throw malformed();
                        }
                        int port = u16(data, length, rdata + 4);
                        NameEnd target = readName(data, length, rdata + 6);
                        if (target.end != end) {
                            throw malformed();
                        }
                        out.add(Record.server(owner.name, ttl, port, port != 0 && !target.name.labels.isEmpty()));
                    }
                } else if (type == SERVICE_TYPE_TXT) {
                    if (isInstanceName(owner.name)) {
                        out.add(Record.text(owner.name, ttl, readBluetoothId(data, length, rdata, end)));
                    }
                }
            }
            offset = end;
        }
        if (offset != length) {
            throw malformed();
        }
        return out;
    }

    /** 参照实现 xx（字节码 840-902）：TXT 的 {@code id=} 段。 */
    static String readBluetoothId(byte[] data, int length, int rdata, int end) throws MalformedResponse {
        String id = null;
        int cursor = rdata;
        while (cursor < end) {
            int segmentLength = u8(data, length, cursor);
            int next = cursor + 1 + segmentLength;
            if (next > end) {
                throw malformed();
            }
            boolean isId = segmentLength >= 3
                    && equalsAsciiIgnoreCase(u8(data, length, cursor + 1), 'i')
                    && equalsAsciiIgnoreCase(u8(data, length, cursor + 2), 'd')
                    && u8(data, length, cursor + 3) == '=';
            if (isId) {
                String value = trimEndNul(strictUtf8(data, length, cursor + 4, segmentLength - 3));
                id = isBlank(value) ? null : value;
            }
            cursor = next;
        }
        return id;
    }

    private static boolean equalsAsciiIgnoreCase(int a, int lower) {
        return a == lower || (a >= 'A' && a <= 'Z' && a + 32 == lower);
    }

    /** 参照实现 cp3.u0(str, '\0')：只去掉行尾的 NUL，不裁空白。 */
    static String trimEndNul(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\0') {
            end--;
        }
        return end == s.length() ? s : s.substring(0, end);
    }

    /** 参照实现 cp3.b0：长度为 0 或全是空白。 */
    static boolean isBlank(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                return false;
            }
        }
        return true;
    }

    /** 参照实现 xx.g(offset)：返回名字与其在报文里的结束偏移（跟过压缩指针的按指针之后算）。 */
    private static NameEnd readName(byte[] data, int length, int firstOffset) throws MalformedResponse {
        List<String> labels = new ArrayList<>();
        Set<Integer> visited = new LinkedHashSet<>();
        int endAfterPointer = -1;
        int total = 1;
        int offset = firstOffset;
        for (int steps = 1; steps <= MAX_NAME_STEPS; steps++) {
            if (!visited.add(offset)) {
                throw malformed();
            }
            int labelLength = u8(data, length, offset);
            if ((labelLength & 0xC0) == 0xC0) {
                int pointer = ((labelLength & 0x3F) << 8) | u8(data, length, offset + 1);
                if (pointer < HEADER_BYTES || pointer >= offset) {
                    throw malformed();
                }
                if (endAfterPointer < 0) {
                    endAfterPointer = offset + 2;
                }
                offset = pointer;
            } else {
                if ((labelLength & 0xC0) != 0) {
                    throw malformed();
                }
                offset++;
                if (labelLength == 0) {
                    return new NameEnd(new Name(labels), endAfterPointer >= 0 ? endAfterPointer : offset);
                }
                total += labelLength + 1;
                if (total > MAX_NAME_WIRE_LENGTH) {
                    throw malformed();
                }
                String label = strictUtf8(data, length, offset, labelLength);
                for (int i = 0; i < label.length(); i++) {
                    char c = label.charAt(i);
                    if (c < 0x20 || c == 0x7F) {
                        throw malformed();
                    }
                }
                labels.add(label);
                offset += labelLength;
            }
        }
        throw malformed();
    }

    private static String strictUtf8(byte[] data, int length, int offset, int count) throws MalformedResponse {
        requireRange(data, length, offset, count);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, offset, count))
                    .toString();
        } catch (CharacterCodingException e) {
            throw malformed();
        }
    }

    private static void requireRange(byte[] data, int length, int offset, int count) throws MalformedResponse {
        if (offset < 0 || count < 0 || offset > length - count || offset > data.length - count) {
            throw malformed();
        }
    }

    private static int u8(byte[] data, int length, int offset) throws MalformedResponse {
        requireRange(data, length, offset, 1);
        return data[offset] & 0xFF;
    }

    private static int u16(byte[] data, int length, int offset) throws MalformedResponse {
        return (u8(data, length, offset) << 8) | u8(data, length, offset + 1);
    }
}
