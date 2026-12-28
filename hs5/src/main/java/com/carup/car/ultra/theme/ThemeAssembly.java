package com.carup.car.ultra.theme;

import android.content.Context;

import com.carup.car.ultra.UltraThemePackage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 参照实现 r7.w / r7.x（会话前主题校验与装配）的对应物，这里只做「校验」这一段：
 *  读已选主题 → 严格解析 → manifest 的两个 SHA-256 对照主题目录里 package.json / theme.json 的实际字节
 *  → 元数据规则 → Prepared / FellBack(原因)；没有已选主题 → NotRequested。
 * 与参照实现一致：会话前只读摘要绑定的 CPTCACHE 缓存（{@link ThemeMetadataCache}，参照实现 y0 case 12 → w30.d），
 * 不再重读主题目录；缓存缺失、损坏、内容不合规一律 METADATA_UNAVAILABLE（参照实现 w30.d 的 IOException 到 r7.w 落到 f40.Z）。
 * 没有已选 identity 的旧安装（旧版安装的）仍走 {@link #verify(String, File, byte[], boolean)} 的主题目录路径。
 * 失败不抛到上层，一律体现在结果里；日志由调用方按 {@link Result#toString()} 打（文案取自参照实现 s50.message）。
 */
public final class ThemeAssembly {

    private ThemeAssembly() {
    }

    /** 参照实现 f40 的 9 类回退原因（名称与顺序照抄）。 */
    public enum Reason {
        INVALID_THEME_ID,
        CLUSTER_UNAVAILABLE,
        METADATA_UNAVAILABLE,
        IDENTITY_MISMATCH,
        DIGEST_MISMATCH,
        TOO_LARGE,
        INVALID_JSON,
        INVALID_METADATA,
        PROVISIONING_FAILED
    }

    /** 参照实现 r50 / p50 / q50。 */
    public enum State {
        PREPARED,
        FELL_BACK,
        NOT_REQUESTED
    }

    public static final class Result {
        public final State state;
        /** 仅 FELL_BACK 时非空。 */
        public final Reason reason;
        /** 参照实现 s50.message：已装配 / 回退（原因）/ 未请求的原因。 */
        public final String detail;
        /** 仅 PREPARED 时非空。 */
        public final ThemeMetadata.Identity identity;
        /** 仅 {@link #verify(String, File, byte[], boolean)} 的 PREPARED 结果非空（由归一化 JSON 解析得到）。 */
        public final UltraThemePackage.Theme theme;

        private Result(State state, Reason reason, String detail,
                       ThemeMetadata.Identity identity, UltraThemePackage.Theme theme) {
            this.state = state;
            this.reason = reason;
            this.detail = detail;
            this.identity = identity;
            this.theme = theme;
        }

        public boolean isPrepared() {
            return state == State.PREPARED;
        }

        @Override
        public String toString() {
            return detail;
        }
    }

    private static final String MSG_NOT_READY = "内置主题尚未就绪";
    private static final String MSG_IDENTITY_INVALID = "已保存的主题 identity 无效";
    private static final String MSG_FALLBACK_PREFIX = "实验装配回退：";
    private static final String MSG_FALLBACK_UNEXPECTED = "实验装配失败：";

    /** 下一步接入用：在会话重建入口的后台线程调用；clusterAvailable = 本次会话是否有仪表显示配置。 */
    public static Result verify(Context context, boolean clusterAvailable) {
        return verify(UltraThemePackage.snapshotForVerify(context), clusterAvailable);
    }

    public static Result verify(UltraThemePackage.VerifyInput input, boolean clusterAvailable) {
        if (input == null) return notRequested(MSG_NOT_READY);
        if (input.cacheDir != null && !ThemeMetadataCache.isBlank(input.identity)) {
            return verifyCached(input.identity, input.cacheDir, input.themeJson, clusterAvailable);
        }
        return verify(input.themeJson, input.themeDir, input.manifestFallback, clusterAvailable);
    }

    /**
     * 参照实现 r7.x + r7.w（r7.java:1117-1159、:1049-1115）的顺序：identity 为空 → NotRequested；identity 非三段式 →
     * INVALID_THEME_ID；没有仪表显示配置 → CLUSTER_UNAVAILABLE；读缓存（y0 case 12 = w30.d，内含 e40.d 的
     * manifest 一致 / 摘要 / 元数据规则）出任何问题 → METADATA_UNAVAILABLE；通过 → Prepared。
     * 最后把 v2 的归一化主题 JSON（prefs hqplay_ultra.theme）解析成 Theme：参照实现没有这一步（它的 identity 是独立键），失败按原规则给原因。
     */
    public static Result verifyCached(String identityText, File cacheDir, String selectedJson,
                                      boolean clusterAvailable) {
        if (isBlank(identityText)) return notRequested(MSG_NOT_READY);
        final ThemeMetadata.Identity identity;
        try {
            identity = ThemeMetadata.Identity.parse(identityText);
        } catch (ThemeMetadata.ValidationException e) {
            return fellBack(Reason.INVALID_THEME_ID, e.getMessage());
        }
        if (!clusterAvailable) return fellBack(Reason.CLUSTER_UNAVAILABLE, "no cluster display configuration");
        final String text = identity.toString();
        try {
            new ThemeMetadataCache(cacheDir).read(text, ThemeMetadata::validateCached);
        } catch (IOException e) {
            return fellBack(Reason.METADATA_UNAVAILABLE, e.getMessage());
        }
        try {
            UltraThemePackage.Theme theme = UltraThemePackage.parseThemeStrict(selectedJson);
            return new Result(State.PREPARED, null, "主题 " + text + " 已装配", identity, theme);
        } catch (ThemeMetadata.ValidationException e) {
            return fellBack(Reason.valueOf(e.error.name()), e.getMessage());
        } catch (ThemeJson.ParseException e) {
            ThemeMetadata.ValidationException translated = ThemeMetadata.translate(e);
            return fellBack(Reason.valueOf(translated.error.name()), translated.getMessage());
        } catch (IllegalArgumentException e) {
            return fellBack(Reason.INVALID_METADATA, e.toString());
        } catch (Exception e) {
            return fellBack(Reason.METADATA_UNAVAILABLE, e.toString());
        }
    }

    /**
     * 输入是 v2 的归一化主题 JSON（prefs hqplay_ultra.theme）：先严格解析取 identity，再按
     * {@link #verifyIdentity(String, File, byte[], boolean)} 校验主题文件，最后把归一化 JSON 解析成 Theme。
     */
    public static Result verify(String selectedJson, File themeDir, byte[] manifestFallback,
                                boolean clusterAvailable) {
        if (isBlank(selectedJson)) return notRequested(MSG_NOT_READY);
        try {
            if (selectedJson.length() > ThemeMetadata.MAX_FILE_BYTES) {
                return fellBack(Reason.TOO_LARGE, "Theme JSON exceeds the per-file byte limit");
            }
            ThemeJson.Node root = ThemeJson.parse(selectedJson);
            if (!(root instanceof ThemeJson.Obj)) {
                return fellBack(Reason.INVALID_METADATA, "theme must be an object");
            }
            ThemeJson.Node id = ((ThemeJson.Obj) root).get("id");
            if (!(id instanceof ThemeJson.Str)) {
                return fellBack(Reason.INVALID_METADATA, "Missing theme metadata field id");
            }
            Result verified = verifyIdentity(((ThemeJson.Str) id).value(), themeDir, manifestFallback, clusterAvailable);
            if (!verified.isPrepared()) return verified;
            UltraThemePackage.Theme theme = UltraThemePackage.parseThemeStrict(selectedJson);
            return new Result(State.PREPARED, null, verified.detail, verified.identity, theme);
        } catch (ThemeMetadata.ValidationException e) {
            return fellBack(Reason.valueOf(e.error.name()), e.getMessage());
        } catch (ThemeJson.ParseException e) {
            ThemeMetadata.ValidationException translated = ThemeMetadata.translate(e);
            return fellBack(Reason.valueOf(translated.error.name()), translated.getMessage());
        } catch (IllegalArgumentException e) {
            return fellBack(Reason.INVALID_METADATA, e.toString());
        } catch (Exception e) {
            return fellBack(Reason.METADATA_UNAVAILABLE, e.toString());
        }
    }

    /**
     * 参照实现 r7.w 的顺序：identity 三段式（否则 INVALID_THEME_ID）→ 仪表显示配置（否则 CLUSTER_UNAVAILABLE）
     * → 主题文件读不到（METADATA_UNAVAILABLE）→ manifest 校验 + 摘要对照 + 元数据规则（r30 的 5 类）。
     * manifestFallback：主题目录里没有 manifest.json 时使用（内置主题安装时 manifest 只校验不落盘），
     * 且只对内置 identity 生效，避免把别的主题误判为 IDENTITY_MISMATCH。
     */
    public static Result verifyIdentity(String identityText, File themeDir, byte[] manifestFallback,
                                        boolean clusterAvailable) {
        if (isBlank(identityText)) return notRequested(MSG_NOT_READY);
        final ThemeMetadata.Identity identity;
        try {
            identity = ThemeMetadata.Identity.parse(identityText);
        } catch (ThemeMetadata.ValidationException e) {
            return fellBack(Reason.INVALID_THEME_ID, e.getMessage());
        }
        if (!clusterAvailable) return fellBack(Reason.CLUSTER_UNAVAILABLE, "no cluster display configuration");
        try {
            byte[] pkg = readFile(themeDir == null ? null : new File(themeDir, "package.json"));
            byte[] theme = readFile(themeDir == null ? null : new File(themeDir, "theme.json"));
            if (pkg == null || theme == null) {
                return fellBack(Reason.METADATA_UNAVAILABLE, "theme files missing in " + themeDir);
            }
            byte[] manifestBytes = readFile(new File(themeDir, "manifest.json"));
            if (manifestBytes == null && UltraThemePackage.BUNDLED_IDENTITY.equals(identity.toString())) {
                manifestBytes = manifestFallback;
            }
            if (manifestBytes != null) {
                ThemeMetadata.validate(identity, ThemeMetadata.parseManifest(manifestBytes), pkg, theme);
            } else {
                ThemeMetadata.parseMetadata(identity, pkg, theme);
            }
            return new Result(State.PREPARED, null, "主题 " + identity + " 已装配", identity, null);
        } catch (ThemeMetadata.ValidationException e) {
            return fellBack(Reason.valueOf(e.error.name()), e.getMessage());
        } catch (IllegalArgumentException e) {
            return fellBack(Reason.INVALID_METADATA, e.toString());
        } catch (Exception e) {
            return fellBack(Reason.METADATA_UNAVAILABLE, e.toString());
        }
    }

    private static Result fellBack(Reason reason, String detail) {
        return new Result(State.FELL_BACK, reason, MSG_FALLBACK_PREFIX + reason + "（" + detail + "）", null, null);
    }

    private static Result notRequested(String message) {
        return new Result(State.NOT_REQUESTED, null, message, null, null);
    }

    /** 参照实现 cp3.b0：全部字符都是空白（含空串）。 */
    private static boolean isBlank(String s) {
        if (s == null) return true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) return false;
        }
        return true;
    }

    /** 读不到（不存在 / 不是文件 / IO 错误）返回 null；最多读到上限 + 1 块，超限交给长度检查判 TOO_LARGE。 */
    private static byte[] readFile(File file) {
        if (file == null || !file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                bos.write(buf, 0, n);
                if (total > ThemeMetadata.MAX_FILE_BYTES) break;
            }
            return bos.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }
}
