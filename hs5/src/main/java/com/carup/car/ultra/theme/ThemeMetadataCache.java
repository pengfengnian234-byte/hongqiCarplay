package com.carup.car.ultra.theme;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.UUID;

/**
 * 参照实现 w30（CPTCACHE 主题元数据缓存）的对应物。格式与边界逐项照
 * {@code w30} 与 {@code r7} 的 {@code s}：
 * <pre>
 * magic "CPTCACHE"(8) + int 版本(=1) + int identityLen + identity(ASCII) + packageSha256(32) + themeSha256(32)
 * + int len1 + int len2 + package.json(len1) + theme.json(len2)
 * </pre>
 * 整数一律 {@link DataOutputStream#writeInt}（大端）；固定头 88 字节。
 * <ul>
 *   <li>条目名 {@code <hex(SHA-256(identity 的 UTF-8))>.theme-cache}；identity 1..256 字节；单个 JSON 1..2,097,152；整条 91..4,194,648，且必须等于
 *       {@code identityLen + 88 + len1 + len2}（不允许尾随字节）。</li>
 *   <li>写：临时文件 {@code <条目名>.tmp-<UUID>}，{@code CREATE_NEW|WRITE|NOFOLLOW_LINKS}，重名最多重试 8 次；写完 {@code force(true)}、关通道，
 *       再 {@code ATOMIC_MOVE|REPLACE_EXISTING} 改名；文件系统不支持原子改名直接抛 {@link IOException}（不降级成拷贝）。</li>
 *   <li>读：synchronized；目录与条目拒绝符号链接；格式问题抛带参照实现原文的 {@link IOException}；
 *       读出后的元数据校验抛 {@link IllegalArgumentException} 时包成
 *       {@code IOException("Theme metadata cache identity is malformed")}（参照实现 {@code w30.d}）。</li>
 * </ul>
 * 只依赖 {@code java.nio.file}（minSdk 28 ≥ 26），不依赖 Android 类，可直接在 JVM 单测里跑。
 */
public final class ThemeMetadataCache {

    static final byte[] MAGIC = "CPTCACHE".getBytes(StandardCharsets.US_ASCII);
    /** 缓存格式版本（写入 1，读取只认 1）。 */
    static final int VERSION = 1;
    /** w30.b / w30.d：单个主题 JSON 的导入上限（0x200000）。 */
    public static final int MAX_IMPORTER_BYTES = 2097152;
    /** 整条缓存的最小 / 最大字节数：88 + 1 + 1 + 1 .. 88 + 256 + 2×2097152。 */
    static final int MIN_ENTRY_BYTES = 91;
    static final int MAX_ENTRY_BYTES = 4194648;
    static final int MAX_IDENTITY_BYTES = 256;
    static final int FIXED_HEADER_BYTES = 88;
    static final int DIGEST_BYTES = 32;
    public static final String ENTRY_SUFFIX = ".theme-cache";
    /** 参照实现缓存目录（files/ 下）。 */
    public static final String DIRECTORY_NAME = "carplay-ultra-themes";
    private static final String TMP_INFIX = ".tmp-";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** 读出条目后对内容做的校验（参照实现 {@code e40.d(q30, t30, package.json, theme.json)}）；抛 {@link IllegalArgumentException} 表示内容不合规。 */
    public interface Validator {
        void validate(String identity, String packageSha256, String themeSha256,
                      byte[] packageJson, byte[] themeJson);
    }

    /** 缓存里的一条：identity、两个摘要（小写 hex）与两份 JSON 的原始字节。 */
    public static final class Entry {
        public final String identity;
        public final String packageSha256;
        public final String themeSha256;
        public final byte[] packageJson;
        public final byte[] themeJson;

        Entry(String identity, String packageSha256, String themeSha256,
              byte[] packageJson, byte[] themeJson) {
            this.identity = identity;
            this.packageSha256 = packageSha256;
            this.themeSha256 = themeSha256;
            this.packageJson = packageJson;
            this.themeJson = themeJson;
        }
    }

    static final class TempEntry {
        final Path path;
        final FileChannel channel;

        TempEntry(Path path, FileChannel channel) {
            this.path = path;
            this.channel = channel;
        }
    }

    /** 参照实现 w30.a：缓存目录的绝对规范化路径。 */
    public final Path directory;

    /** 参照实现 w30.&lt;init&gt;：目录是符号链接、或建不出来 / 不是真实目录 → IOException。 */
    public ThemeMetadataCache(File directory) throws IOException {
        Path path = directory.toPath().toAbsolutePath().normalize();
        this.directory = path;
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(path)) {
            throw new IOException("Theme cache directory must not be a symbolic link");
        }
        Files.createDirectories(path, new FileAttribute<?>[0]);
        ensureRealDirectory();
    }

    /** 参照实现 w30.e。 */
    public void ensureRealDirectory() throws IOException {
        if (Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Theme cache path is not a real directory");
        }
    }

    /** 参照实现 w30.b：导入字节上限，超出抛 {@link IllegalArgumentException}（r30 / TOO_LARGE）。 */
    public static void checkImporterLimit(String name, byte[] data) {
        if (data.length > MAX_IMPORTER_BYTES) {
            throw new ThemeMetadata.ValidationException(ThemeMetadata.Error.TOO_LARGE,
                    name + " exceeds the importer byte limit");
        }
    }

    /** 参照实现 w30.c：在条目同目录建临时文件，重名最多试 8 次。 */
    static TempEntry allocateTemp(Path target) throws IOException {
        String fileName = target.getFileName().toString();
        for (int i = 0; i < 8; i++) {
            Path tmp = target.resolveSibling(fileName + TMP_INFIX + UUID.randomUUID());
            try {
                FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                return new TempEntry(tmp, channel);
            } catch (FileAlreadyExistsException ignored) {
                // 换一个 UUID 重试
            }
        }
        throw new IOException("Unable to allocate a temporary theme cache entry");
    }

    /** 参照实现 w30.f：按 {@link DataOutputStream} 的大端顺序写一条；identity 不在 1..256 字节内直接抛，什么都不写。 */
    static void writeEntry(DataOutputStream out, String identity, String packageSha256, String themeSha256,
                           byte[] packageJson, byte[] themeJson) throws IOException {
        byte[] id = identity.getBytes(StandardCharsets.US_ASCII);
        if (1 > id.length || id.length >= MAX_IDENTITY_BYTES + 1) {
            throw new IOException("Theme identity is too long for the cache format");
        }
        out.write(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(id.length);
        out.write(id);
        out.write(hexToDigest(packageSha256));
        out.write(hexToDigest(themeSha256));
        out.writeInt(packageJson.length);
        out.writeInt(themeJson.length);
        out.write(packageJson);
        out.write(themeJson);
    }

    /** 参照实现 w30.a：{@code <hex(SHA-256(identity 的 UTF-8))>.theme-cache}。 */
    public Path entryPath(String identity) {
        return directory.resolve(sha256Hex(identity.getBytes(StandardCharsets.UTF_8)) + ENTRY_SUFFIX);
    }

    /**
     * 参照实现 w30.d（y0 case 12 直接返回它，不捕获）：读一条并交给 validator 校验。
     * 任何格式问题、条目缺失、以及 validator 抛的 {@link IllegalArgumentException} 都以 {@link IOException} 抛出。
     */
    public synchronized Entry read(String identity, Validator validator) throws IOException {
        ensureRealDirectory();
        Path entry = entryPath(identity);
        if (Files.isSymbolicLink(entry)) {
            throw new IOException("Theme cache entries must not be symbolic links");
        }
        if (!Files.exists(entry, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Theme metadata cache entry is unavailable");
        }
        try (FileChannel channel = FileChannel.open(entry, StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS)) {
            return decode(channel, identity, validator);
        }
    }

    static Entry decode(FileChannel channel, String identity, Validator validator) throws IOException {
        long size = channel.size();
        if (MIN_ENTRY_BYTES > size || size >= MAX_ENTRY_BYTES + 1L) {
            throw new IOException("Theme metadata cache entry has an invalid size");
        }
        DataInputStream in = new DataInputStream(
                new BufferedInputStream(Channels.newInputStream(channel)));
        byte[] magic = new byte[MAGIC.length];
        in.readFully(magic);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new IOException("Theme metadata cache magic is invalid");
        }
        if (in.readInt() != VERSION) {
            throw new IOException("Unsupported theme metadata cache version");
        }
        int identityLength = in.readInt();
        if (1 > identityLength || identityLength >= MAX_IDENTITY_BYTES + 1) {
            throw new IOException("Theme metadata cache identity length is invalid");
        }
        byte[] identityBytes = new byte[identityLength];
        in.readFully(identityBytes);
        for (byte b : identityBytes) {
            if ((b & 255) > 127) {
                throw new IOException("Theme metadata cache identity is not ASCII");
            }
        }
        String stored = new String(identityBytes, StandardCharsets.US_ASCII);
        if (!stored.equals(identity)) {
            throw new IOException("Theme metadata cache identity does not match the request");
        }
        byte[] packageSha = new byte[DIGEST_BYTES];
        byte[] themeSha = new byte[DIGEST_BYTES];
        in.readFully(packageSha);
        in.readFully(themeSha);
        int packageLength = in.readInt();
        int themeLength = in.readInt();
        if (1 > packageLength || packageLength >= MAX_IMPORTER_BYTES + 1
                || 1 > themeLength || themeLength >= MAX_IMPORTER_BYTES + 1) {
            throw new IOException("Theme metadata cache JSON length is invalid");
        }
        if (size != ((long) identityLength) + FIXED_HEADER_BYTES + packageLength + themeLength) {
            throw new IOException("Theme metadata cache entry is truncated or has trailing data");
        }
        byte[] packageJson = new byte[packageLength];
        byte[] themeJson = new byte[themeLength];
        in.readFully(packageJson);
        in.readFully(themeJson);
        if (in.read() != -1) {
            throw new IOException("Theme metadata cache has trailing data");
        }
        Entry entry = new Entry(stored, digestToHex(packageSha), digestToHex(themeSha), packageJson, themeJson);
        if (validator != null) {
            try {
                validator.validate(stored, entry.packageSha256, entry.themeSha256, packageJson, themeJson);
            } catch (IllegalArgumentException e) {
                throw new IOException("Theme metadata cache identity is malformed", e);
            }
        }
        return entry;
    }

    /**
     * 参照实现 r7.s（r7.java:939-986）：解析 manifest（e40.h）→ 导入上限 → 完整校验（e40.d）→ 临时文件写入 →
     * {@code force(true)} → 关通道 → 原子改名。校验失败抛 {@link ThemeMetadata.ValidationException}，
     * 此时既不建临时文件也不动旧条目；写入或改名阶段失败会删掉临时文件再抛，旧条目保持原样。
     */
    public ThemeMetadata.Metadata write(byte[] manifest, byte[] packageJson, byte[] themeJson) throws IOException {
        ThemeMetadata.Manifest parsed = ThemeMetadata.parseManifest(manifest);
        synchronized (this) {
            checkImporterLimit("package.json", packageJson);
            checkImporterLimit("theme.json", themeJson);
            byte[] pkg = packageJson.clone();
            byte[] theme = themeJson.clone();
            ThemeMetadata.Metadata metadata = ThemeMetadata.validate(parsed.identity, parsed, pkg, theme);
            ensureRealDirectory();
            String identity = parsed.identity.toString();
            Path target = entryPath(identity);
            if (Files.isSymbolicLink(target)) {
                throw new IOException("Theme cache entries must not be symbolic links");
            }
            TempEntry temp = allocateTemp(target);
            try (FileChannel channel = temp.channel) {
                DataOutputStream out = new DataOutputStream(
                        new BufferedOutputStream(Channels.newOutputStream(channel)));
                writeEntry(out, identity, parsed.packageSha256, parsed.themeSha256, pkg, theme);
                out.flush();
                channel.force(true);
                channel.close();
                moveAtomically(temp.path, target);
            } catch (IOException | RuntimeException | Error e) {
                Files.deleteIfExists(temp.path);
                throw e;
            }
            return metadata;
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(source);
        } catch (AtomicMoveNotSupportedException e) {
            throw new IOException("Theme cache filesystem does not support atomic replacement", e);
        }
    }

    /** 参照实现 cp3.b0：全部字符都是空白（含空串）。 */
    public static boolean isBlank(String text) {
        if (text == null) return true;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) return false;
        }
        return true;
    }

    static String sha256Hex(byte[] data) {
        try {
            return digestToHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256", e);
        }
    }

    /** 参照实现 im0.r1：字节 → 小写 hex。 */
    static String digestToHex(byte[] digest) {
        char[] out = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int v = digest[i] & 255;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 15];
        }
        return new String(out);
    }

    /** 参照实现 im0.i0：64 位 hex → 32 字节；不是 64 个十六进制字符时参照实现返回 null 后在 write 处空指针，这里抛 IOException。 */
    static byte[] hexToDigest(String hex) throws IOException {
        if (hex == null || hex.length() != DIGEST_BYTES * 2) {
            throw new IOException("Theme metadata cache digest is malformed");
        }
        byte[] out = new byte[DIGEST_BYTES];
        for (int i = 0; i < DIGEST_BYTES; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IOException("Theme metadata cache digest is malformed");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
