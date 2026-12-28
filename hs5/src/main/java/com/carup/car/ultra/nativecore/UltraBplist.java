package com.carup.car.ultra.nativecore;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 二进制 plist（bplist00）编解码。
 *
 * 格式为 Apple 公开的 binary plist 规范；libhqplay_ultra 的 create/call/dashboard
 * 输入输出都用它。支持 Map/List/String/byte[]/Boolean/Integer/Long/Double。
 * 键一律按字符串处理。
 */
public final class UltraBplist {
    private static final byte[] MAGIC = {0x62, 0x70, 0x6C, 0x69, 0x73, 0x74, 0x30, 0x30};
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Charset UTF16 = Charset.forName("UTF-16BE");

    private UltraBplist() {
    }

    // ---------------- encode ----------------

    private static final class Node {
        Object value;
        int[] refs;
        boolean dict;
    }

    public static byte[] encode(Object root) {
        List<Node> table = new ArrayList<>();
        // 样本 or.c 同款：父节点先占位（top=0），子节点追加在后
        int topIndex = flatten(table, root);
        int n = table.size();
        int refSize = n > 0xFFFF ? 4 : n > 0xFF ? 2 : 1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(MAGIC, 0, MAGIC.length);
        long[] offsets = new long[n];
        for (int i = 0; i < n; i++) {
            offsets[i] = out.size();
            writeNode(out, table.get(i), refSize);
        }
        long tableOffset = out.size();
        int offSize = bytesFor(out.size());
        for (int i = 0; i < n; i++) {
            writeIntBE(out, offsets[i], offSize);
        }
        byte[] trailer = new byte[32];
        trailer[6] = (byte) offSize;
        trailer[7] = (byte) refSize;
        writeIntBE(trailer, n, 8, 8);
        writeIntBE(trailer, topIndex, 16, 8);
        writeIntBE(trailer, tableOffset, 24, 8);
        out.write(trailer, 0, trailer.length);
        return out.toByteArray();
    }

    private static int flatten(List<Node> table, Object v) {
        int idx = table.size();
        Node node = new Node();
        table.add(node);
        if (v instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) v;
            node.dict = true;
            List<Map.Entry<?, ?>> entries = new ArrayList<>(m.entrySet());
            int count = entries.size();
            int[] keyRefs = new int[count];
            int[] valRefs = new int[count];
            for (int i = 0; i < count; i++) {
                keyRefs[i] = flatten(table, String.valueOf(entries.get(i).getKey()));
            }
            for (int i = 0; i < count; i++) {
                valRefs[i] = flatten(table, entries.get(i).getValue());
            }
            node.refs = new int[count * 2];
            System.arraycopy(keyRefs, 0, node.refs, 0, count);
            System.arraycopy(valRefs, 0, node.refs, count, count);
            return idx;
        }
        if (v instanceof List) {
            List<?> l = (List<?>) v;
            node.refs = new int[l.size()];
            for (int i = 0; i < l.size(); i++) {
                node.refs[i] = flatten(table, l.get(i));
            }
            return idx;
        }
        node.value = v;
        return idx;
    }

    private static void writeNode(ByteArrayOutputStream out, Node node, int refSize) {
        Object v = node.value;
        if (node.refs != null) {
            if (node.dict) {
                // node.refs stores [keyRefs..., valRefs...] matching reference implementation or.java
                int pairs = node.refs.length / 2;
                writeMarker(out, 0xD, pairs);
                for (int ref : node.refs) {
                    writeIntBE(out, ref, refSize);
                }
            } else {
                writeMarker(out, 0xA, node.refs.length);
                for (int ref : node.refs) {
                    writeIntBE(out, ref, refSize);
                }
            }
            return;
        }
        if (v == null) {
            out.write(0x40); // empty data
            return;
        }
        if (v instanceof Boolean) {
            out.write(((Boolean) v) ? 0x09 : 0x08);
            return;
        }
        if (v instanceof BigInteger) {
            BigInteger bi = (BigInteger) v;
            if (bi.signum() < 0) {
                throw new IllegalArgumentException("bplist: negative BigInteger is not supported");
            }
            int bitLen = bi.bitLength();
            if (bitLen > 64) {
                throw new IllegalArgumentException("bplist: BigInteger exceeds 64 bits");
            }
            int size = bitLen > 32 ? 8 : bitLen > 16 ? 4 : bitLen > 8 ? 2 : 1;
            int nibble = size == 1 ? 0 : size == 2 ? 1 : size == 4 ? 2 : 3;
            byte[] raw = bi.toByteArray();
            byte[] fixed = new byte[size];
            int copyLen = Math.min(raw.length, size);
            System.arraycopy(raw, raw.length - copyLen, fixed, size - copyLen, copyLen);
            out.write(0x10 | nibble);
            out.write(fixed, 0, size);
            return;
        }
        if (v instanceof Byte || v instanceof Short || v instanceof Integer || v instanceof Long) {
            long value = ((Number) v).longValue();
            // plistlib 约定：非负数按无符号最小字节（1/2/4/8），负数用 8 字节补码
            int size;
            if (value < 0) {
                size = 8;
            } else if (value <= 0xFFL) {
                size = 1;
            } else if (value <= 0xFFFFL) {
                size = 2;
            } else if (value <= 0xFFFFFFFFL) {
                size = 4;
            } else {
                size = 8;
            }
            // 0x1n 的 n 是字节长度 log2（1/2/4/8 字节 → n=0/1/2/3）
            int nibble = size == 1 ? 0 : size == 2 ? 1 : size == 4 ? 2 : 3;
            out.write(0x10 | nibble);
            writeIntBE(out, value, size);
            return;
        }
        if (v instanceof Float || v instanceof Double) {
            out.write(0x23);
            writeIntBE(out, Double.doubleToRawLongBits(((Number) v).doubleValue()), 8);
            return;
        }
        if (v instanceof byte[]) {
            byte[] data = (byte[]) v;
            writeMarker(out, 0x4, data.length);
            out.write(data, 0, data.length);
            return;
        }
        if (v instanceof String) {
            String s = (String) v;
            if (isAscii(s)) {
                byte[] bytes = s.getBytes(ASCII);
                writeMarker(out, 0x5, bytes.length);
                out.write(bytes, 0, bytes.length);
            } else {
                byte[] bytes = s.getBytes(UTF16);
                writeMarker(out, 0x6, s.length()); // UTF-16 code units
                out.write(bytes, 0, bytes.length);
            }
            return;
        }
        // 未知类型按空 data 兜底，不让单字段炸掉整条消息
        out.write(0x40);
    }

    private static void writeMarker(ByteArrayOutputStream out, int nibble, int length) {
        if (length < 15) {
            out.write((nibble << 4) | length);
        } else {
            out.write((nibble << 4) | 0x0F);
            int size = bytesFor(length);
            int sizeExp = size == 1 ? 0 : size == 2 ? 1 : 2;
            out.write(0x10 | sizeExp);
            writeIntBE(out, length, size);
        }
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 0x7F) {
                return false;
            }
        }
        return true;
    }

    private static int bytesFor(int value) {
        if (value <= 0xFF) {
            return 1;
        }
        if (value <= 0xFFFF) {
            return 2;
        }
        return 4;
    }

    private static void writeIntBE(ByteArrayOutputStream out, long value, int size) {
        for (int shift = size * 8 - 8; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
    }

    private static void writeIntBE(byte[] out, long value, int offset, int size) {
        for (int i = 0; i < size; i++) {
            out[offset + i] = (byte) ((value >>> ((size - 1 - i) * 8)) & 0xFF);
        }
    }

    // ---------------- decode ----------------

    private static final int MAX_DEPTH = 16;
    private static final int MAX_REF_BUDGET = 16384;
    private static final int MAX_BYTE_BUDGET = 4 * 1024 * 1024;

    /** 参照实现 i50.java:265：UI Sync 入站对象表 1..8192（其余调用方仍用 65536）。 */
    static final int UI_MAX_OBJECTS = 8192;
    /** 参照实现 i50.java:330-340：单值上限——data 262144 字节、ASCII 65536 字节、UTF-16 32768 码元、数组与字典 1024 项。 */
    static final int UI_MAX_DATA = 262144;
    static final int UI_MAX_ASCII = 65536;
    static final int UI_MAX_UTF16_UNITS = 32768;
    static final int UI_MAX_CONTAINER = 1024;

    private static final class ParseState {
        final byte[] color;
        /** UI Sync 入站严格口径（parseUiSync）：拒绝超 8 字节整数与 UUID/UID 标记。 */
        final boolean uiSync;
        int refs = 0;
        int bytes = 0;
        /** 以下三项只在 UI Sync 入站用（参照实现 h50.f / i50.f / i50.g）：节点分配字节、子树展开引用数与字节数的备忘。 */
        long[] alloc;
        final long[] subRefs;
        final long[] subBytes;

        ParseState(int numObjects, boolean uiSync) {
            this.color = new byte[numObjects];
            this.uiSync = uiSync;
            this.subRefs = uiSync ? new long[numObjects] : null;
            this.subBytes = uiSync ? new long[numObjects] : null;
        }

        /**
         * 通用解析（native 桥 / 仪表）的净载荷计费。UI Sync 入站不在这里计——改按参照实现 i50.a() 的展开口径，
         * 在 {@link #readObject} 每个引用槽位上计一次。
         */
        void chargeRefs(int n) {
            if (!uiSync) {
                addRefs(n);
            }
        }

        void chargeBytes(int n) {
            if (!uiSync) {
                addBytes(n);
            }
        }

        /** UI Sync 展开口径：进入一个节点，计 1 个引用和它的分配字节（参照实现 i50.a() 的 {@code j3 = 1}、{@code j2 = node.f}）。 */
        void enter(int index) {
            addRefs(1);
            addBytes((int) alloc[index]);
        }

        /** UI Sync 展开口径：一个已经被展开过的子树又被引用了一次，整棵子树的引用数与字节再计一遍（参照实现 i50.a() 的备忘返回）。 */
        void reenter(int index) {
            addRefs((int) subRefs[index]);
            addBytes((int) subBytes[index]);
        }

        void addRefs(int n) {
            if (n < 0 || n > MAX_REF_BUDGET - refs) {
                throw new IllegalArgumentException("bplist ref budget exceeded");
            }
            refs += n;
        }

        void addBytes(int n) {
            if (n < 0 || n > MAX_BYTE_BUDGET - bytes) {
                throw new IllegalArgumentException("bplist byte budget exceeded");
            }
            bytes += n;
        }
    }

    public static Object parse(byte[] d) {
        return parse(d, false);
    }

    /**
     * UI Sync 入站专用。在 {@link #parse} 之上，把参照实现校验器 j50 必拒、而 v2 取值模型表示不了的
     * 两类取值直接判非法：超过 8 字节的整数（{@link #parse} 会截成 low 64 位）与 UUID/UID 标记 0x8n
     * （{@link #parse} 会解成 false）。参照实现解析器 i50 把它们产出成 BigInteger / UUID 交给 j50 拒绝。
     * 其余调用方（native 桥、仪表）仍走 {@link #parse}，行为不变。
     *
     * <p>起还带参照实现 i50.f() 的结构校验（对象数 8192、偏移表后不留字节、偏移不重复、
     * 类型白名单、单值上限、ASCII / UTF-16 严格、对象区间不重叠），展开预算改按含分配开销的字节数计，
     * 见 {@link #validateUiSyncStructure} 与 {@link ParseState#enter}。
     */
    public static Object parseUiSync(byte[] d) {
        return parse(d, true);
    }

    private static Object parse(byte[] d, boolean uiSync) {
        if (d == null || d.length < 40) {
            throw new IllegalArgumentException("bplist too short");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (d[i] != MAGIC[i]) {
                throw new IllegalArgumentException("bplist bad magic");
            }
        }
        int offSize = d[d.length - 26] & 0xFF;
        int refSize = d[d.length - 25] & 0xFF;
        long numObjects = readBE(d, d.length - 24, 8);
        long topObject = readBE(d, d.length - 16, 8);
        long tableOffset = readBE(d, d.length - 8, 8);
        if ((offSize != 1 && offSize != 2 && offSize != 4 && offSize != 8)
                || (refSize != 1 && refSize != 2 && refSize != 4 && refSize != 8)) {
            throw new IllegalArgumentException("bplist bad off/ref size");
        }
        // UI Sync 入站的对象表上限是参照实现的 8192（i50.java:265）；其余调用方保持 65536
        if (numObjects <= 0 || numObjects > (uiSync ? UI_MAX_OBJECTS : 65_536)) {
            throw new IllegalArgumentException("bplist object count invalid");
        }
        if (topObject < 0 || topObject >= numObjects) {
            throw new IllegalArgumentException("bplist topObject out of range");
        }
        if (tableOffset < 8 || tableOffset > d.length - 32L - numObjects * offSize) {
            throw new IllegalArgumentException("bplist offset table out of range");
        }
        if (uiSync && tableOffset + numObjects * offSize != d.length - 32L) {
            // 参照实现 i50.java:271-277：offSize * numObjects + tableOffset 必须正好等于 length - 32，偏移表后不留字节
            throw new IllegalArgumentException("bplist bytes after offset table");
        }
        long[] offsets = new long[(int) numObjects];
        for (int i = 0; i < offsets.length; i++) {
            long off = readBE(d, (int) (tableOffset + (long) i * offSize), offSize);
            if (off < 8 || off >= tableOffset) {
                throw new IllegalArgumentException("bplist object offset out of range");
            }
            offsets[i] = off;
        }
        ParseState state = new ParseState((int) numObjects, uiSync);
        if (uiSync) {
            state.alloc = validateUiSyncStructure(d, refSize, (int) numObjects, (int) tableOffset, offsets);
        }
        return readObject(d, offsets, refSize, (int) topObject, new HashMap<Integer, Object>(), 0, state);
    }

    /**
     * UI Sync 入站的结构校验，照参照实现 {@code i50.f()}（i50.java:237-555）。在按引用取值
     * 之前先把对象表线性扫一遍，拒绝：
     * <ul>
     *   <li>偏移重复（i50.java:285-287）；</li>
     *   <li>参照实现不认的对象类型（i50.java:316-318、457-459）：set 0xC、转义标记 0xFn、0x3、0x8n，以及 0x0n 里
     *       0x00 / 0x08 / 0x09 以外的标记；整型宽度不在 1/2/4/8、浮点宽度不是 4/8（"Invalid plist scalar width"）；</li>
     *   <li>单值超长（i50.java:330-340）：data 262144、ASCII 65536、UTF-16 32768 码元、数组与字典 1024 项；</li>
     *   <li>内容越过偏移表、引用越界（"Truncated plist …"、"Plist reference is out of range"）；</li>
     *   <li>ASCII 字节大于 127（i50.java:359-364）、UTF-16 畸形（i50.java:407-418）；</li>
     *   <li>对象区间重叠（i50.java:525-542）。</li>
     * </ul>
     * 同时按参照实现 h50 的口径算出每个对象的分配字节（标量 24、data len+16、ASCII len*2+40、UTF-16 bytes+40、
     * 数组 count*8+32、字典 count*48+64），交给展开预算（{@link ParseState#enter}）。
     *
     * @return 每个对象的分配字节数，下标是对象号
     */
    private static long[] validateUiSyncStructure(byte[] d, int refSize, int numObjects, int limit,
                                                  long[] offsets) {
        long[] sorted = offsets.clone();
        java.util.Arrays.sort(sorted);
        for (int i = 1; i < sorted.length; i++) {
            if (sorted[i] == sorted[i - 1]) {
                throw new IllegalArgumentException("bplist duplicate object offset");
            }
        }
        long[] alloc = new long[numObjects];
        int[] end = new int[numObjects];
        for (int i = 0; i < numObjects; i++) {
            int pos = (int) offsets[i];
            int marker = d[pos] & 0xFF;
            int type = marker >> 4;
            int info = marker & 0x0F;
            if (type == 0x0) {
                if (info != 0x0 && info != 0x8 && info != 0x9) {
                    throw new IllegalArgumentException("bplist unsupported marker 0x"
                            + Integer.toHexString(marker));
                }
                end[i] = pos;
                alloc[i] = 24L;
                continue;
            }
            if (type == 0x1 || type == 0x2) {
                int width = 1 << info;
                if (type == 0x1 && width > 8) {
                    // 既有口径与文案
                    throw new IllegalArgumentException("bplist integer exceeds 64 bits");
                }
                if (type == 0x2 && width != 4 && width != 8) {
                    throw new IllegalArgumentException("bplist scalar width invalid");
                }
                if (pos > limit - width) {
                    throw new IllegalArgumentException("bplist truncated");
                }
                end[i] = pos + width;
                alloc[i] = 24L;
                continue;
            }
            if (type != 0x4 && type != 0x5 && type != 0x6 && type != 0xA && type != 0xD) {
                if (type == 0x8) {
                    // 既有口径与文案
                    throw new IllegalArgumentException("bplist UUID/UID is not a UI Sync value");
                }
                throw new IllegalArgumentException("bplist unsupported marker 0x"
                        + Integer.toHexString(marker));
            }
            long len = info;
            int header = 1;
            if (info == 0x0F) {
                if (pos + 1 >= limit) {
                    throw new IllegalArgumentException("bplist truncated");
                }
                int sizeMarker = d[pos + 1] & 0xFF;
                if ((sizeMarker >> 4) != 0x1) {
                    throw new IllegalArgumentException("bplist bad length marker");
                }
                int countSize = 1 << (sizeMarker & 0x0F);
                if (countSize > 8 || pos + 2 + countSize > limit) {
                    throw new IllegalArgumentException("bplist bad length marker");
                }
                len = readBE(d, pos + 2, countSize);
                header = 2 + countSize;
            }
            long cap = type == 0x4 ? UI_MAX_DATA
                    : type == 0x5 ? UI_MAX_ASCII
                    : type == 0x6 ? UI_MAX_UTF16_UNITS : UI_MAX_CONTAINER;
            if (len < 0 || len > cap) {
                throw new IllegalArgumentException("bplist value exceeds its length limit");
            }
            int n = (int) len;
            int bytes;
            if (type == 0x4) {
                bytes = n;
                alloc[i] = n + 16L;
            } else if (type == 0x5) {
                bytes = n;
                alloc[i] = n * 2L + 40L;
            } else if (type == 0x6) {
                bytes = n * 2;
                alloc[i] = bytes + 40L;
            } else if (type == 0xA) {
                bytes = n * refSize;
                alloc[i] = n * 8L + 32L;
            } else {
                bytes = 2 * n * refSize;
                alloc[i] = n * 48L + 64L;
            }
            int start = pos + header;
            if (start > limit - bytes) {
                throw new IllegalArgumentException("bplist truncated");
            }
            if (type == 0x5) {
                for (int p = start, stop = start + bytes; p < stop; p++) {
                    if ((d[p] & 0xFF) > 127) {
                        throw new IllegalArgumentException("bplist invalid ASCII string");
                    }
                }
            } else if (type == 0x6) {
                try {
                    UTF16.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(d, start, bytes));
                } catch (java.nio.charset.CharacterCodingException e) {
                    throw new IllegalArgumentException("bplist malformed UTF-16 string");
                }
            } else if (type == 0xA || type == 0xD) {
                int count = bytes / refSize;
                for (int r = 0; r < count; r++) {
                    long ref = readBE(d, start + r * refSize, refSize);
                    if (ref < 0 || ref >= numObjects) {
                        throw new IllegalArgumentException("bplist ref out of range: " + ref);
                    }
                }
            }
            end[i] = start + bytes;
        }
        java.util.HashMap<Long, Integer> indexOf = new java.util.HashMap<>(numObjects * 2);
        for (int i = 0; i < numObjects; i++) {
            indexOf.put(Long.valueOf(offsets[i]), Integer.valueOf(i));
        }
        for (int k = 0; k < sorted.length; k++) {
            long next = k + 1 < sorted.length ? sorted[k + 1] : (long) limit;
            if (end[indexOf.get(Long.valueOf(sorted[k])).intValue()] > next) {
                throw new IllegalArgumentException("bplist overlapping objects");
            }
        }
        return alloc;
    }

    private static Object readObject(byte[] d, long[] offsets, int refSize, int index,
                                     Map<Integer, Object> memo, int depth, ParseState state) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("bplist nesting too deep");
        }
        if (index < 0 || index >= offsets.length) {
            throw new IllegalArgumentException("bplist ref out of range: " + index);
        }
        if (state.color[index] == 1) {
            throw new IllegalArgumentException("bplist cyclic reference: " + index);
        }
        Integer key = index;
        if (state.uiSync) {
            // 展开预算按参照实现 i50.a() 的口径——每个引用槽位各计一次，
            // 字节按节点分配字节（含开销）计；整棵子树的引用数 / 字节数按对象备忘，再次被引用时整棵重计。
            if (memo.containsKey(key)) {
                state.reenter(index);
                return memo.get(key);
            }
            int refsBefore = state.refs;
            int bytesBefore = state.bytes;
            state.color[index] = 1;
            try {
                state.enter(index);
                return readObjectInner(d, offsets, refSize, index, key, memo, depth, state);
            } finally {
                state.color[index] = 2;
                // 这次递归新增的量就是以 index 为根的子树展开量（预算只增不减）
                state.subRefs[index] = state.refs - refsBefore;
                state.subBytes[index] = state.bytes - bytesBefore;
            }
        }
        if (memo.containsKey(key)) {
            return memo.get(key);
        }
        state.color[index] = 1;
        try {
            return readObjectInner(d, offsets, refSize, index, key, memo, depth, state);
        } finally {
            state.color[index] = 2;
        }
    }

    private static Object readObjectInner(byte[] d, long[] offsets, int refSize, int index,
                                          Integer key, Map<Integer, Object> memo,
                                          int depth, ParseState state) {
        int pos = (int) offsets[index];
        int marker = d[pos] & 0xFF;
        int nibble = marker & 0x0F;
        // 转义标记 0xFt + size-int：>14 元素的 string/data/array/set/dict/int/real
        if ((marker >> 4) == 0xF) {
            int type = marker & 0x0F;
            int sizeByte = d[pos + 1] & 0xFF;
            if ((sizeByte >> 4) != 0x1) {
                throw new IllegalArgumentException("bplist bad escape size marker");
            }
            int countSize = 1 << (sizeByte & 0x0F);
            long count = readBE(d, pos + 2, countSize);
            int header = 2 + countSize;
            switch (type) {
                case 0x1: {
                    if (state.uiSync && count > 8L) {
                        throw new IllegalArgumentException("bplist integer exceeds 64 bits");
                    }
                    Object result = readBE(d, pos + header, (int) count);
                    memo.put(key, result);
                    return result;
                }
                case 0x2: {
                    Object result = Double.longBitsToDouble(
                            readBE(d, pos + header, (int) count));
                    memo.put(key, result);
                    return result;
                }
                case 0x4: {
                    state.chargeBytes((int) count);
                    byte[] data = new byte[(int) count];
                    System.arraycopy(d, pos + header, data, 0, (int) count);
                    Object result = data;
                    memo.put(key, result);
                    return result;
                }
                case 0x5: {
                    state.chargeBytes((int) count);
                    Object result = new String(d, pos + header, (int) count, ASCII);
                    memo.put(key, result);
                    return result;
                }
                case 0x6: {
                    state.chargeBytes((int) count * 2);
                    Object result = new String(d, pos + header, (int) count * 2, UTF16);
                    memo.put(key, result);
                    return result;
                }
                case 0xA:
                case 0xC: {
                    state.chargeRefs((int) count);
                    List<Object> list = new ArrayList<>((int) count);
                    memo.put(key, list);
                    for (int i = 0; i < count; i++) {
                        int ref = (int) readBE(d, pos + header + i * refSize, refSize);
                        list.add(readObject(d, offsets, refSize, ref, memo, depth + 1, state));
                    }
                    return list;
                }
                case 0xD: {
                    state.chargeRefs((int) count * 2);
                    Map<String, Object> map = new java.util.LinkedHashMap<>((int) count * 2);
                    memo.put(key, map);
                    long base = pos + header;
                    int[] keyIdx = new int[(int) count];
                    int[] valIdx = new int[(int) count];
                    for (int i = 0; i < count; i++) {
                        keyIdx[i] = (int) readBE(d, (int) (base + i * refSize), refSize);
                        valIdx[i] = (int) readBE(d, (int) (base + (count + i) * refSize), refSize);
                    }
                    for (int i = 0; i < count; i++) {
                        Object keyObj = readObject(d, offsets, refSize, keyIdx[i], memo, depth + 1, state);
                        if (!(keyObj instanceof String)) {
                            throw new IllegalArgumentException("bplist dict key must be string");
                        }
                        String ks = (String) keyObj;
                        if (map.containsKey(ks)) {
                            throw new IllegalArgumentException("bplist duplicate dict key: " + ks);
                        }
                        Object valObj = readObject(d, offsets, refSize, valIdx[i], memo, depth + 1, state);
                        map.put(ks, valObj);
                    }
                    return map;
                }
                default:
                    throw new IllegalArgumentException("bplist bad escape type 0x"
                            + Integer.toHexString(type));
            }
        }
        // bool 是整字节标记 0x08/0x09，不属于高 4 位类型族
        if (marker == 0x08) {
            Object result = Boolean.FALSE;
            memo.put(key, result);
            return result;
        }
        if (marker == 0x09) {
            Object result = Boolean.TRUE;
            memo.put(key, result);
            return result;
        }
        Object result;
        switch (marker >> 4) {
            case 0x1: {
                int size = 1 << nibble;
                if (state.uiSync && nibble > 3) {
                    throw new IllegalArgumentException("bplist integer exceeds 64 bits");
                }
                long value = readBE(d, pos + 1, size);
                // plistlib 约定：n 字节无符号；负数编码为 8 字节补码，这里还原符号
                if (nibble == 3 && (value & 0x8000000000000000L) != 0) {
                    result = value;
                } else {
                    result = value;
                }
                break;
            }
            case 0x2: {
                int size = 1 << nibble;
                long bits = readBE(d, pos + 1, size);
                result = size == 4 ? (Object) Float.intBitsToFloat((int) bits)
                        : (Object) Double.longBitsToDouble(bits);
                break;
            }
            case 0x3: {
                result = Double.longBitsToDouble(readBE(d, pos + 1, 8));
                break;
            }
            case 0x4: {
                int len = readLength(d, pos, nibble);
                state.chargeBytes(len);
                int start = pos + headerSize(d, pos, nibble);
                byte[] data = new byte[len];
                System.arraycopy(d, start, data, 0, len);
                result = data;
                break;
            }
            case 0x5: {
                int len = readLength(d, pos, nibble);
                state.chargeBytes(len);
                int start = pos + headerSize(d, pos, nibble);
                result = new String(d, start, len, ASCII);
                break;
            }
            case 0x6: {
                int units = readLength(d, pos, nibble);
                state.chargeBytes(units * 2);
                int start = pos + headerSize(d, pos, nibble);
                result = new String(d, start, units * 2, UTF16);
                break;
            }
            case 0x8:
            case 0x9: {
                if (state.uiSync && marker != 0x99) {
                    throw new IllegalArgumentException("bplist UUID/UID is not a UI Sync value");
                }
                result = marker == 0x99 ? Boolean.TRUE : Boolean.FALSE;
                break;
            }
            case 0xA:
            case 0xC: {
                int count = nibble == 15 ? (int) readLenValue(d, pos) : nibble;
                state.chargeRefs(count);
                int header = headerSize(d, pos, nibble);
                List<Object> list = new ArrayList<>(count);
                memo.put(key, list);
                for (int i = 0; i < count; i++) {
                    int ref = (int) readBE(d, pos + header + i * refSize, refSize);
                    list.add(readObject(d, offsets, refSize, ref, memo, depth + 1, state));
                }
                return list;
            }
            case 0xD: {
                int count = nibble == 15 ? (int) readLenValue(d, pos) : nibble;
                state.chargeRefs(count * 2);
                int header = headerSize(d, pos, nibble);
                Map<String, Object> map = new java.util.LinkedHashMap<>(count * 2);
                memo.put(key, map);
                int[] keyRefs = new int[count];
                int[] valRefs = new int[count];
                for (int i = 0; i < count; i++) {
                    keyRefs[i] = (int) readBE(d, pos + header + i * refSize, refSize);
                }
                int valueBase = pos + header + count * refSize;
                for (int i = 0; i < count; i++) {
                    valRefs[i] = (int) readBE(d, valueBase + i * refSize, refSize);
                }
                for (int i = 0; i < count; i++) {
                    Object k = readObject(d, offsets, refSize, keyRefs[i], memo, depth + 1, state);
                    if (!(k instanceof String)) {
                        throw new IllegalArgumentException("bplist dict key must be string");
                    }
                    String ks = (String) k;
                    if (map.containsKey(ks)) {
                        throw new IllegalArgumentException("bplist duplicate dict key: " + ks);
                    }
                    Object val = readObject(d, offsets, refSize, valRefs[i], memo, depth + 1, state);
                    map.put(ks, val);
                }
                return map;
            }
            default:
                throw new IllegalArgumentException("bplist unsupported marker 0x"
                        + Integer.toHexString(marker));
        }
        memo.put(key, result);
        return result;
    }

    private static int readLength(byte[] d, int pos, int nibble) {
        if (nibble < 15) {
            return nibble;
        }
        return (int) readLenValue(d, pos);
    }

    private static long readLenValue(byte[] d, int pos) {
        int marker = d[pos + 1] & 0xFF;
        if ((marker >> 4) != 0x1) {
            throw new IllegalArgumentException("bplist bad length marker");
        }
        int size = 1 << (marker & 0x0F);
        return readBE(d, pos + 2, size);
    }

    private static int headerSize(byte[] d, int pos, int nibble) {
        return nibble < 15 ? 1 : 2 + (1 << (d[pos + 1] & 0x0F));
    }

    private static long readBE(byte[] d, int offset, int size) {
        long value = 0;
        for (int i = 0; i < size; i++) {
            value = (value << 8) | (d[offset + i] & 0xFF);
        }
        return value;
    }

    private static long readSignedBE(byte[] d, int offset, int size) {
        long value = readBE(d, offset, size);
        int shift = 64 - size * 8;
        return size >= 8 ? value : (value << shift) >> shift;
    }

    /** 递归转可读字符串（日志用），截断大数组。 */
    public static String describe(Object value) {
        StringBuilder sb = new StringBuilder();
        describe(value, sb, 0);
        return sb.toString();
    }

    private static void describe(Object value, StringBuilder sb, int depth) {
        if (depth > 6) {
            sb.append("…");
            return;
        }
        if (value instanceof Map) {
            sb.append('{');
            int i = 0;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (i++ > 0) {
                    sb.append(',');
                }
                if (i > 24) {
                    sb.append("…");
                    break;
                }
                sb.append(e.getKey()).append(':');
                describe(e.getValue(), sb, depth + 1);
            }
            sb.append('}');
            return;
        }
        if (value instanceof List) {
            sb.append('[').append(((List<?>) value).size()).append(" items]");
            return;
        }
        if (value instanceof byte[]) {
            sb.append("bytes(").append(((byte[]) value).length).append(')');
            return;
        }
        sb.append(value);
    }
}

