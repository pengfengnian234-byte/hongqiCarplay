package com.carup.car.usb;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure-Java local adbd TCP client (`127.0.0.1:5555` + active non-loopback IPv4 `:5555`)
 * aligned with 22hs5play `fy1.java` / `yn2.java`, plus persistent 2048-bit RSA `AUTH` signing.
 */
public final class LocalAdbClient {

    public static final int ADB_PORT = 5555;
    private static final int CONNECT_TIMEOUT_MS = 2_000;
    private static final int SO_TIMEOUT_MS = 10_000;
    private static final int AUTH_READ_TIMEOUT_MS = 5_000;
    private static final int MAX_FRAME_LEN = 4 * 1024 * 1024;
    private static final int MAX_OUTPUT_BYTES = 16 * 1024 * 1024;

    private static final int CMD_CNXN = cmd("CNXN");
    private static final int CMD_AUTH = cmd("AUTH");
    private static final int CMD_OPEN = cmd("OPEN");
    private static final int CMD_OKAY = cmd("OKAY");
    private static final int CMD_WRTE = cmd("WRTE");
    private static final int CMD_CLSE = cmd("CLSE");

    private static final int ADB_VERSION = 0x01000000;
    private static final int ADB_MAXDATA = 4096;
    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSAPUBLICKEY = 3;

    private static final byte[] SHA1_DIGEST_INFO_PREFIX = new byte[]{
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private static final String KEY_PRIV_FILE = "adb_local_rsa.pk8";
    private static final String KEY_PUB_FILE = "adb_local_rsa.x509";
    private static final Object KEY_LOCK = new Object();

    private LocalAdbClient() {
    }

    public static String runShell(Context context, String shellCommand) throws IOException {
        if (shellCommand == null || shellCommand.trim().isEmpty()) {
            throw new IllegalArgumentException("shellCommand must not be blank");
        }
        File keyDir = context != null ? context.getFilesDir() : null;
        KeyPair keyPair = keyDir != null ? loadOrCreateKeyPairSafe(keyDir) : null;

        List<String> candidates = candidateHosts();
        List<String> failedHosts = new ArrayList<>();
        for (String host : candidates) {
            try {
                return execOnHost(host, shellCommand, keyPair);
            } catch (IOException e) {
                String msg = e.getMessage();
                if (msg != null && msg.contains("RSA")) {
                    throw e;
                }
                failedHosts.add(host);
            }
        }
        throw new IOException("本机 adbd 连接失败（已试 "
                + String.join("、", failedHosts) + ":5555）——网络 adb 未开启或被拒");
    }

    public static String getEnabledAccessibilityServices(Context context) throws IOException {
        String raw = runShell(context, "settings get secure enabled_accessibility_services");
        return normalizeServicesRaw(raw);
    }

    public static String setAccessibilityServiceEnabled(
            Context context, String componentName, boolean enable) throws IOException {
        if (componentName == null || componentName.trim().isEmpty()) {
            throw new IllegalArgumentException("componentName must not be blank");
        }
        String comp = componentName.trim();
        String current = getEnabledAccessibilityServices(context);
        String next = mergeAccessibilityService(current, comp, enable);
        String quotedNext = shellDoubleQuoted(next);
        if (enable) {
            runShell(context, "settings put secure enabled_accessibility_services " + quotedNext
                    + " && settings put secure accessibility_enabled 1");
            String readBack = getEnabledAccessibilityServices(context);
            if (!containsAccessibilityComponent(readBack, comp)) {
                throw new IOException("写入后回读未包含本服务，启用未生效");
            }
        } else if (next.isEmpty()) {
            runShell(context, "settings delete secure enabled_accessibility_services"
                    + " && settings put secure accessibility_enabled 0");
        } else {
            runShell(context, "settings put secure enabled_accessibility_services " + quotedNext);
        }
        return next;
    }

    /** 值放进 adb shell 的双引号里：转义 shell 会解释的四个字符；普通组件名（字母数字点斜杠）原样不变。 */
    static String shellDoubleQuoted(String value) {
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("$", "\\$").replace("`", "\\`");
        return "\"" + escaped + "\"";
    }

    static boolean containsAccessibilityComponent(String services, String componentName) {
        String normalized = normalizeServicesRaw(services);
        if (normalized.isEmpty() || componentName == null || componentName.trim().isEmpty()) {
            return false;
        }
        String target = componentName.trim();
        for (String part : normalized.split(":")) {
            if (target.equals(part.trim())) {
                return true;
            }
        }
        return false;
    }

    /** Pure helper for JVM tests and accessibility component list maintenance. */
    public static String normalizeServicesRaw(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if ("null".equalsIgnoreCase(s)) {
            return "";
        }
        // settings get 在键没设置时输出字面量 null；别的服务也可能把它留在列表里。按子串清掉（值里只有组件名与冒号），
        // 再收掉因此留下的空项。不含 null 的值原样返回。
        if (!s.contains("null")) {
            return s;
        }
        String[] parts = s.replace("null", "").split(":");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            String p = part.trim();
            if (!p.isEmpty()) {
                if (out.length() > 0) {
                    out.append(':');
                }
                out.append(p);
            }
        }
        return out.toString();
    }

    /** Pure helper matching Android `:`-separated `enabled_accessibility_services` merge/remove semantics. */
    public static String mergeAccessibilityService(String current, String component, boolean enable) {
        String cleanComp = component == null ? "" : component.trim();
        Set<String> items = new LinkedHashSet<>();
        String normalized = normalizeServicesRaw(current);
        if (!normalized.isEmpty()) {
            String[] parts = normalized.split(":");
            for (String part : parts) {
                String p = part == null ? "" : part.trim();
                if (!p.isEmpty() && !"null".equalsIgnoreCase(p)) {
                    items.add(p);
                }
            }
        }
        if (!cleanComp.isEmpty()) {
            if (enable) {
                items.add(cleanComp);
            } else {
                items.remove(cleanComp);
            }
        }
        return String.join(":", items);
    }

    private static List<String> candidateHosts() {
        LinkedHashSet<String> hosts = new LinkedHashSet<>();
        hosts.add("127.0.0.1");
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && !ip.isEmpty()) {
                            hosts.add(ip);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<>(hosts);
    }

    private static String execOnHost(String host, String shellCommand, KeyPair keyPair)
            throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, ADB_PORT), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(SO_TIMEOUT_MS);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            writePacket(out, "CNXN", ADB_VERSION, ADB_MAXDATA,
                    "host::features=shell_v2\0".getBytes(StandardCharsets.UTF_8));
            ByteBuffer resp = readPacket(in);
            int type = resp.getInt(0);

            if (type == CMD_AUTH) {
                if (keyPair == null) {
                    throw new IOException("adbd 要求 RSA 认证（ro.adb.secure=1），本机自动启用不可用");
                }
                int authType = resp.getInt(4);
                int len = resp.getInt(12);
                if (authType != AUTH_TOKEN || len <= 0) {
                    throw new IOException("adbd 握手 AUTH 帧异常");
                }
                byte[] token = new byte[len];
                resp.position(24);
                resp.get(token);

                byte[] sig = signAdbToken(keyPair.getPrivate(), token);
                if (sig != null) {
                    writePacket(out, "AUTH", AUTH_SIGNATURE, 0, sig);
                    socket.setSoTimeout(AUTH_READ_TIMEOUT_MS);
                    resp = readPacket(in);
                    type = resp.getInt(0);
                }
                if (type == CMD_AUTH) {
                    byte[] pubPayload = encodeAdbPublicKey((RSAPublicKey) keyPair.getPublic());
                    writePacket(out, "AUTH", AUTH_RSAPUBLICKEY, 0, pubPayload);
                    resp = readPacket(in);
                    type = resp.getInt(0);
                }
                socket.setSoTimeout(SO_TIMEOUT_MS);
                if (type != CMD_CNXN) {
                    throw new IOException("adbd 要求 RSA 认证（ro.adb.secure=1），本机自动启用不可用");
                }
            } else if (type != CMD_CNXN) {
                throw new IOException("adbd 握手收到意外帧");
            }

            byte[] openPayload = ("shell:" + shellCommand + "\0").getBytes(StandardCharsets.UTF_8);
            writePacket(out, "OPEN", 1, 0, openPayload);
            ByteBuffer openResp = readPacket(in);
            int openCmd = openResp.getInt(0);
            if (openCmd == CMD_CLSE) {
                throw new IOException("adbd 拒绝了 shell 流（CLSE）");
            }
            if (openCmd != CMD_OKAY) {
                throw new IOException("OPEN 后收到意外帧");
            }
            int remoteId = openResp.getInt(4);

            ByteArrayOutputStream output = new ByteArrayOutputStream();
            long readDeadlineNs = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(SO_TIMEOUT_MS);
            while (true) {
                if (System.nanoTime() >= readDeadlineNs) {
                    throw new IOException("adbd 读取超时");
                }
                ByteBuffer pkt = readPacket(in);
                int pktCmd = pkt.getInt(0);
                if (pktCmd == CMD_WRTE) {
                    int len = pkt.getInt(12);
                    if (len > 0) {
                        if (output.size() + len > MAX_OUTPUT_BYTES) {
                            throw new IOException("adbd 输出超过上限");
                        }
                        byte[] chunk = new byte[len];
                        pkt.position(24);
                        pkt.get(chunk);
                        output.write(chunk);
                    }
                    writePacket(out, "OKAY", 1, remoteId, new byte[0]);
                } else if (pktCmd == CMD_CLSE) {
                    return output.toString("UTF-8");
                } else if (pktCmd != CMD_OKAY) {
                    throw new IOException("数据阶段收到意外帧");
                }
            }
        }
    }

    private static KeyPair loadOrCreateKeyPairSafe(File dir) {
        try {
            synchronized (KEY_LOCK) {
                File privFile = new File(dir, KEY_PRIV_FILE);
                File pubFile = new File(dir, KEY_PUB_FILE);
                if (privFile.isFile() && pubFile.isFile()) {
                    byte[] privBytes = readAll(privFile);
                    byte[] pubBytes = readAll(pubFile);
                    KeyFactory kf = KeyFactory.getInstance("RSA");
                    PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes));
                    RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new X509EncodedKeySpec(pubBytes));
                    return new KeyPair(pub, priv);
                }
                KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
                gen.initialize(2048);
                KeyPair kp = gen.generateKeyPair();
                writeAll(privFile, kp.getPrivate().getEncoded());
                writeAll(pubFile, kp.getPublic().getEncoded());
                return kp;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] signAdbToken(PrivateKey privateKey, byte[] token) {
        try {
            byte[] padded = new byte[SHA1_DIGEST_INFO_PREFIX.length + token.length];
            System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, padded, 0, SHA1_DIGEST_INFO_PREFIX.length);
            System.arraycopy(token, 0, padded, SHA1_DIGEST_INFO_PREFIX.length, token.length);
            Signature sig = Signature.getInstance("NONEwithRSA");
            sig.initSign(privateKey);
            sig.update(padded);
            return sig.sign();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Encodes a 2048-bit RSA public key in ADB `RSAPublicKey` base64 + `user@host\0` wire format. */
    static byte[] encodeAdbPublicKey(RSAPublicKey pub) {
        final int words = 64; // 2048 bits = 64 * 32-bit words
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger r = BigInteger.ONE.shiftLeft(words * 32);
        BigInteger rr = r.multiply(r).mod(n);
        BigInteger n0 = n.mod(r32);
        long n0inv = r32.subtract(n0.modInverse(r32)).longValue();

        ByteBuffer bb = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(words);
        bb.putInt((int) n0inv);
        putWords(bb, n, words);
        putWords(bb, rr, words);
        bb.putInt(pub.getPublicExponent().intValue());

        String b64 = java.util.Base64.getEncoder().encodeToString(bb.array());
        return (b64 + " carup@local\0").getBytes(StandardCharsets.UTF_8);
    }

    private static void putWords(ByteBuffer bb, BigInteger val, int words) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        BigInteger cur = val;
        for (int i = 0; i < words; i++) {
            bb.putInt(cur.and(mask).intValue());
            cur = cur.shiftRight(32);
        }
    }

    private static int cmd(String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
    }

    private static ByteBuffer readPacket(InputStream in) throws IOException {
        byte[] hdr = new byte[24];
        readFully(in, hdr, 24);
        ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        int len = hb.getInt(12);
        if (len < 0 || len > MAX_FRAME_LEN) {
            throw new IOException("adbd 帧长度异常: " + len);
        }
        ByteBuffer full = ByteBuffer.allocate(24 + len).order(ByteOrder.LITTLE_ENDIAN);
        full.put(hdr);
        if (len > 0) {
            byte[] body = new byte[len];
            readFully(in, body, len);
            full.put(body);
        }
        full.flip();
        return full;
    }

    private static void readFully(InputStream in, byte[] dst, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(dst, off, len - off);
            if (n < 0) {
                throw new IOException("adbd 连接提前关闭");
            }
            off += n;
        }
    }

    private static void writePacket(OutputStream out, String command, int arg0, int arg1, byte[] payload)
            throws IOException {
        int c = cmd(command);
        long crc = 0;
        for (byte b : payload) {
            crc += (b & 0xFF);
        }
        ByteBuffer bb = ByteBuffer.allocate(24 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(c);
        bb.putInt(arg0);
        bb.putInt(arg1);
        bb.putInt(payload.length);
        bb.putInt((int) crc);
        bb.putInt(~c);
        bb.put(payload);
        out.write(bb.array());
        out.flush();
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] buf = new byte[(int) f.length()];
        try (FileInputStream fis = new FileInputStream(f)) {
            readFully(fis, buf, buf.length);
        }
        return buf;
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }
}
