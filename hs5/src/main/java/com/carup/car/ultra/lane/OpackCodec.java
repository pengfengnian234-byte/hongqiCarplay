package com.carup.car.ultra.lane;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OPACK 编解码，移植自 ultra-lite（LIVI opack.rs 同构，GPL-3.0）。
 *
 * 支持类型：null、Boolean、Long、Double、String、byte[](data)、Uuid、
 * List、有序 Map，以及 Raw（已是 OPACK 的字节，原样写入）。encode 不产生
 * 反向引用，便于任意拼装应答。
 */
public final class OpackCodec {
    static final class Uuid {
        final byte[] b;

        Uuid(byte[] b) {
            this.b = b;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Uuid && java.util.Arrays.equals(b, ((Uuid) o).b);
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.hashCode(b);
        }
    }

    /** 已是 OPACK 编码的值，encode 时原样输出。 */
    static final class Raw {
        final byte[] b;

        Raw(byte[] b) {
            this.b = b;
        }
    }

    // ---- decode ----

    /** 参照实现 j50.b：值嵌套深度上限 16。 */
    private static final int MAX_DEPTH = 16;
    /** 参照实现 j50.a：展开引用预算 16384。 */
    private static final int MAX_REF_BUDGET = 16384;
    /** 参照实现 j50.a：展开字节预算 4 MiB。 */
    private static final long MAX_BYTE_BUDGET = 4L * 1024L * 1024L;
    /** 参照实现 j50：String UTF-8 ≤ 65536（value）/ byte[] ≤ 262144（body）。 */
    private static final int MAX_STRING_BYTES = 65536;
    private static final int MAX_BODY_BYTES = 262144;

    private final byte[] buf;
    private int at;
    private int depth;
    private final List<Object> seen = new ArrayList<Object>();
    private int refs;
    private long bytes;

    private OpackCodec(byte[] buf) {
        this.buf = buf;
    }

    /** 整段 buf 必须恰好是一个 OPACK 值，否则抛 IllegalArgumentException。 */
    public static Object decode(byte[] buf) {
        try {
            OpackCodec d = new OpackCodec(buf);
            Object v = d.value();
            if (d.at != buf.length) {
                throw new IllegalArgumentException("trailing bytes");
            }
            return v;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(e.toString());
        }
    }

    private int take() {
        if (at >= buf.length) {
            throw new IllegalArgumentException("short");
        }
        return buf[at++] & 0xff;
    }

    private byte[] take(int n) {
        if (n < 0 || at + n > buf.length) {
            throw new IllegalArgumentException("short");
        }
        byte[] b = java.util.Arrays.copyOfRange(buf, at, at + n);
        at += n;
        return b;
    }

    private long unsigned(int width) {
        long v = 0;
        for (int i = 0; i < width; i++) {
            v |= (long) take() << (8 * i);
        }
        return v;
    }

    private int len(int tag, int base) {
        int n = tag - base;
        if (n <= 0x20) {
            return n;
        }
        long v = unsigned(n - 0x20);
        if (v < 0 || v > buf.length) {
            throw new IllegalArgumentException("length");
        }
        return (int) v;
    }

    private Object remember(Object v) {
        // 参照实现 j50.a(j)：每记一个值 +1 引用；超 16384 拒绝。
        if (refs > MAX_REF_BUDGET || 1 > MAX_REF_BUDGET - refs) {
            throw new IllegalArgumentException("ref budget exceeded");
        }
        refs++;
        seen.add(v);
        return v;
    }

    private Object value() {
        // 参照实现 j50.b(i, obj)：b(0, root) 起得层，i > 16 拒绝；v2 value() 入口 depth = i+1，故 depth > 17 拒绝。
        if (++depth > MAX_DEPTH + 1) {
            throw new IllegalArgumentException("deep");
        }
        try {
            return item();
        } finally {
            depth--;
        }
    }

    private Object item() {
        int tag = take();
        if (tag == 0x01) {
            return Boolean.TRUE;
        }
        if (tag == 0x02) {
            return Boolean.FALSE;
        }
        if (tag == 0x04) {
            return null;
        }
        if (tag == 0x05) {
            return remember(new Uuid(take(16)));
        }
        if (tag == 0x06) {
            throw new IllegalArgumentException("Unsupported OPACK absolute-time tag 0x06");
        }
        if (tag == 0x36) {
            return remember(Double.longBitsToDouble(unsigned(8)));
        }
        if (tag == 0x35) {
            return remember(Float.valueOf(Float.intBitsToFloat((int) unsigned(4))));
        }
        if (tag >= 0x08 && tag < 0x30) {
            return (long) (tag - 0x08);
        }
        if (tag >= 0x30 && tag <= 0x33) {
            int width = 1 << (tag - 0x30);
            long raw = unsigned(width);
            int shift = 64 - 8 * width;
            return remember((raw << shift) >> shift);
        }
        if (tag >= 0x40 && tag <= 0x64) {
            byte[] s = take(len(tag, 0x40));
            charge(s.length + 40L);
            if (s.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("string exceeds byte limit");
            }
            return remember(new String(s, java.nio.charset.StandardCharsets.UTF_8));
        }
        if (tag >= 0x70 && tag <= 0x94) {
            byte[] d = take(len(tag, 0x70));
            charge(d.length + 16L);
            if (d.length > MAX_BODY_BYTES) {
                throw new IllegalArgumentException("body exceeds byte limit");
            }
            return remember(d);
        }
        if (tag >= 0xA0 && tag <= 0xC0) {
            return ref(tag - 0xA0);
        }
        if (tag >= 0xC1 && tag <= 0xC4) {
            return ref((int) unsigned(tag - 0xC0));
        }
        if (tag >= 0xD0 && tag <= 0xDF) {
            boolean open = tag == 0xDF;
            List<Object> items = new ArrayList<Object>();
            for (int i = 0; open || i < tag - 0xD0; i++) {
                if (open && at < buf.length && (buf[at] & 0xff) == 0x03) {
                    at++;
                    break;
                }
                items.add(value());
            }
            return items;
        }
        if (tag >= 0xE0 && tag <= 0xEF) {
            boolean open = tag == 0xEF;
            Map<Object, Object> m = new LinkedHashMap<Object, Object>();
            for (int i = 0; open || i < tag - 0xE0; i++) {
                if (open && at < buf.length && (buf[at] & 0xff) == 0x03) {
                    at++;
                    break;
                }
                Object k = value();
                Object v = value();
                // 参照实现 r7.H（r7.java:418-440）：dict 重复键 → 拒绝整条消息（j.k + return null）。
                if (m.containsKey(k)) {
                    throw new IllegalArgumentException("duplicate dict key " + k);
                }
                m.put(k, v);
            }
            return m;
        }
        throw new IllegalArgumentException("tag 0x" + Integer.toHexString(tag));
    }

    private Object ref(int i) {
        if (i < 0 || i >= seen.size()) {
            throw new IllegalArgumentException("ref " + i);
        }
        return seen.get(i);
    }

    /** 参照实现 j50.a(j)：展开字节预算 4 MiB。 */
    private void charge(long n) {
        if (bytes > MAX_BYTE_BUDGET || n > MAX_BYTE_BUDGET - bytes) {
            throw new IllegalArgumentException("byte budget exceeded");
        }
        bytes += n;
    }

    // ---- encode ----

    static byte[] encode(Object v) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, v);
        return out.toByteArray();
    }

    static void writeLen(ByteArrayOutputStream out, int base, int n) {
        if (n <= 0x20) {
            out.write(base + n);
            return;
        }
        int width = n <= 0xFF ? 1 : n <= 0xFFFF ? 2 : n <= 0xFFFFFF ? 3 : 4;
        out.write(base + 0x20 + width);
        for (int i = 0; i < width; i++) {
            out.write(n >>> (8 * i));
        }
    }

    /** 元素超过 14 个时需要结束标记，返回 true。 */
    static boolean writeCount(ByteArrayOutputStream out, int base, int n) {
        if (n <= 14) {
            out.write(base + n);
            return false;
        }
        out.write(base + 0x0F);
        return true;
    }

    @SuppressWarnings("unchecked")
    static void write(ByteArrayOutputStream out, Object v) {
        if (v == null) {
            out.write(0x04);
        } else if (v instanceof Raw) {
            byte[] b = ((Raw) v).b;
            out.write(b, 0, b.length);
        } else if (v instanceof Boolean) {
            out.write((Boolean) v ? 0x01 : 0x02);
        } else if (v instanceof Integer || v instanceof Long) {
            long n = ((Number) v).longValue();
            if (n >= 0 && n <= 39) {
                out.write(0x08 + (int) n);
                return;
            }
            int width = n == (byte) n ? 1 : n == (short) n ? 2 : n == (int) n ? 4 : 8;
            out.write(0x30 + Integer.numberOfTrailingZeros(width));
            for (int i = 0; i < width; i++) {
                out.write((int) (n >>> (8 * i)));
            }
        } else if (v instanceof Float) {
            int bits = Float.floatToRawIntBits((Float) v);
            out.write(0x35);
            for (int i = 0; i < 4; i++) {
                out.write(bits >>> (8 * i));
            }
        } else if (v instanceof Double) {
            long bits = Double.doubleToLongBits((Double) v);
            out.write(0x36);
            for (int i = 0; i < 8; i++) {
                out.write((int) (bits >>> (8 * i)));
            }
        } else if (v instanceof String) {
            byte[] s = ((String) v).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeLen(out, 0x40, s.length);
            out.write(s, 0, s.length);
        } else if (v instanceof byte[]) {
            byte[] d = (byte[]) v;
            writeLen(out, 0x70, d.length);
            out.write(d, 0, d.length);
        } else if (v instanceof Uuid) {
            out.write(0x05);
            out.write(((Uuid) v).b, 0, 16);
        } else if (v instanceof List) {
            List<Object> items = (List<Object>) v;
            boolean open = writeCount(out, 0xD0, items.size());
            for (Object item : items) {
                write(out, item);
            }
            if (open) {
                out.write(0x03);
            }
        } else if (v instanceof Map) {
            Map<Object, Object> m = (Map<Object, Object>) v;
            boolean open = writeCount(out, 0xE0, m.size());
            for (Map.Entry<Object, Object> e : m.entrySet()) {
                write(out, e.getKey());
                write(out, e.getValue());
            }
            if (open) {
                out.write(0x03);
            }
        } else {
            throw new IllegalArgumentException("can't write " + v.getClass().getName());
        }
    }

    /** 读回为 long，失败返回 null。 */
    static Long asLong(Object v) {
        if (v instanceof Long) return (Long) v;
        if (v instanceof Integer) return Long.valueOf((Integer) v);
        if (v instanceof Short) return Long.valueOf((Short) v);
        if (v instanceof Byte) return Long.valueOf((Byte) v);
        return null;
    }
}
