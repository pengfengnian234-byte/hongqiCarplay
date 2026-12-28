package com.carup.car.media;

import android.content.Context;
import android.util.Log;

import com.carup.car.cluster.HqClusterMediaBridge;
import com.carup.car.cluster.QisiClusterBridge;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * iAP2 Now Playing -> Qisi cluster media.
 *
 * CarUp already subscribes to StartNowPlayingUpdates (0x5000) in its iAP2
 * identification body, so the iPhone sends NowPlayingUpdate (0x5001). The
 * parameter wire format is [u16 length][u16 id][payload]; groups (ids 0 and 1)
 * contain nested parameter lists. MediaItemAttributes ids:
 * 1 title, 6 album, 12 artist. PlaybackAttributes id 0 is PlaybackStatus.
 */
public final class QisiMediaBridge {
    private static final String TAG = "CARUP-QISI-MEDIA";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MSG_NOW_PLAYING = 0x5001;

    private static final int ATTR_TITLE = 1;
    private static final int ATTR_ALBUM = 6;
    private static final int ATTR_ARTIST = 12;
    private static final int ATTR_PLAYBACK_STATUS = 0;
    private static final int ATTR_APP_NAME = 7;

    private static volatile Context app;
    private static volatile String cachedTitle = "";

    /** 仪表媒体页读取当前曲名。 */
    public static String mediaTitle() {
        return cachedTitle == null ? "" : cachedTitle;
    }
    private static volatile String cachedArtist = "";

    /** 仪表媒体页读取当前歌手。 */
    public static String mediaArtist() {
        return cachedArtist == null ? "" : cachedArtist;
    }

    /** 当前专辑名（0x5001 id=6；无数据空串）。 */
    public static String mediaAlbum() {
        return cachedAlbum == null ? "" : cachedAlbum;
    }

    /** 当前媒体 App 名（0x5001 id=7；无数据空串）。 */
    public static String mediaAppName() {
        return cachedAppName == null ? "" : cachedAppName;
    }
    private static volatile String cachedAlbum = "";
    private static volatile String cachedAppName = "";
    private static volatile int cachedStatus = -1;
    private static volatile String lastKey = "";
    private static volatile int dumpCount;

    // ---------------- Media Library 通道 ----------------
    private static volatile Object libSession;
    private static volatile boolean libStarted;
    private static volatile int libDumpCount;

    /** 发送 0x4c03 StartMediaLibraryUpdates（空参数，一次性）。
     * 已禁用：identification 声明 0x4c 系被 iPhone 拒绝（卡 23 步，
     *  与 UUID 实验 rejected 同类）——识别已回退，未声明消息不可发送
     *  （手机会对未声明消息断链）。onLibraryFrame 保留（若未来通道打开）。 */
    private static void startLibraryUpdates() {
        libStarted = true; // 恒置 true = 不再发送
        return;
        /*
        if (libStarted) return;
        Object session = libSession;
        if (session == null) return;
        libStarted = true;
        try {
            Class<?> frameClass = Class.forName(
                    "com.shilapi.xcertplay.iap2.wire.Iap2Frame");
            Object frame = frameClass.getConstructor(int.class, byte[].class)
                    .newInstance(0x4c03, new byte[0]);
            session.getClass().getMethod("send", frameClass, long.class)
                    .invoke(session, frame, 0L);
            Log.i(TAG, "StartMediaLibraryUpdates(0x4c03) sent");
        } catch (Throwable t) {
            Log.w(TAG, "startLibraryUpdates failed: " + t);
        }
        */
    }

    /** Iap2Session.recv 钩子：0x4c04 MediaLibraryUpdate（曲目元数据）。
     *  字段 id 语义未知（首轮 dump 定性），先启发式：非 ID 文本叶子最长=title 次长=artist。 */
    public static void onLibraryFrame(byte[] payload) {
        if (payload == null || payload.length < 4) return;
        try {
            java.util.List<Param> leaves = new ArrayList<>();
            collect(payload, 0, payload.length, 0, leaves);
            if (libDumpCount < 20) {
                libDumpCount++;
                StringBuilder sb = new StringBuilder("mediaLib[" + payload.length + "]="
                        + hex(payload, Math.min(payload.length, 96)));
                for (Param p : leaves) {
                    String text = decode(p.value);
                    sb.append(" |id=").append(p.id).append(" d=").append(p.depth)
                            .append(" len=").append(p.value.length)
                            .append(" text=").append(text == null
                                    ? "<bin " + hex(p.value, Math.min(8, p.value.length)) + "..>"
                                    : text);
                }
                Log.i(TAG, sb.toString());
            }
            String best = null;
            String second = null;
            for (Param p : leaves) {
                String text = decode(p.value);
                if (text == null || text.isEmpty() || isHexLikeId(text)) continue;
                if (text.matches("[0-9:]+")) continue;
                if (best == null || text.length() > best.length()) {
                    second = best;
                    best = text;
                } else if (second == null || text.length() > second.length()) {
                    second = text;
                }
            }
            if (best != null && !best.isEmpty()) {
                cachedTitle = best;
                cachedArtist = second == null ? "" : second;
                Log.i(TAG, "mediaLib title=" + cachedTitle + " artist=" + cachedArtist);
            }
        } catch (Throwable t) {
            Log.w(TAG, "mediaLib parse failed: " + t);
        }
    }

    private QisiMediaBridge() {
    }

    public static void start(Context context) {
        if (context == null) return;
        app = context.getApplicationContext();
        HqClusterMediaBridge.start(app);
    }

    public static void stop() {
        Context context = app;
        app = null;
        lastKey = "";
        cachedTitle = "";
        cachedArtist = "";
        cachedAlbum = "";
        cachedAppName = "";
        cachedStatus = -1;
        cachedElapsedMs = -1;
        cachedDurationMs = -1;
        libStarted = false;
        libDumpCount = 0;
        cachedCover = null;
        lastCoverDigest = null;
        libSession = null;
        if (context != null) {
            boolean ok = QisiClusterBridge.sendMusic(context, "", "", "", "", 0, 0);
            if (!ok) {
                HqClusterMediaBridge.sendMusic(context, "", "", "", 0);
            }
        }
        HqClusterMediaBridge.stop();
        CarPlayMediaSessionService.updateNowPlaying("", "", "", false, null, -1L, -1L);
    }

    /** Called from Iap2Session.recv for every control-session frame. */
    public static void onFrame(int messageId, byte[] payload) {
        onFrame(messageId, payload, null);
    }

    /** 带 session 的入口（Iap2Session.recv 钩子传入 this）。
     *  首帧到达即发起 Media Library 订阅（0x4c03 StartMediaLibraryUpdates，
     *  identification 已声明 0x4c00/0x4c03/0x4c01/0x4c04），手机回推
     *  0x4c04 MediaLibraryUpdate（含曲目元数据——NowPlayingUpdate 不带文本的补充通道）。 */
    // iAP2 recv 线程零工作——解析/推流全部下放 worker（sendMusic 的
    // ensureBind(bindService 跨进程)与 transact(同步 binder)曾直接跑在接收线程上，
    // 拖死整条 iAP2 会话 = 用户实测的"接了 Ultra 之后连接卡住"
    private static final java.util.concurrent.ExecutorService MEDIA_WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "CarUp-QisiMedia");
                t.setDaemon(true);
                return t;
            });

    public static void onFrame(int messageId, byte[] payload, Object session) {
        if (messageId != MSG_NOW_PLAYING || payload == null || payload.length < 4) return;
        if (app == null) return;
        if (session != null) {
            libSession = session; // 纯赋值，接收线程安全
        }
        final byte[] copy = payload.clone();
        try {
            MEDIA_WORKER.execute(() -> processNowPlaying(copy));
        } catch (Throwable rejected) {
            // worker 关闭后静默
        }
    }

    private static void processNowPlaying(byte[] payload) {
        Context context = app;
        if (context == null) return;
        {
        try {
            List<Param> leaves = new ArrayList<>();
            collect(payload, 0, payload.length, 0, leaves);
            String title = textLeaf(leaves, ATTR_TITLE);
            String album = textLeaf(leaves, ATTR_ALBUM);
            String artist = textLeaf(leaves, ATTR_ARTIST);
            String appName = textLeaf(leaves, ATTR_APP_NAME);
            Integer status = statusLeaf(leaves);
            // artwork（id=26）二进制叶子 → 专辑封面 Bitmap
            decodeArtwork(leaves);
            // elapsed（id=1 u32 ms）→ 播放进度
            decodeElapsed(leaves);
            // duration（id=4 u32 ms）→ 总时长
            decodeDuration(leaves);
            if (title != null) cachedTitle = title;
            else if (isHexLikeId(cachedTitle)) cachedTitle = ""; // 清历史污染
            if (album != null) cachedAlbum = album;
            if (artist != null) cachedArtist = artist;
            if (appName != null) cachedAppName = appName;
            if (status != null) cachedStatus = mapStatus(status);
            if (title == null && album == null && artist == null && status == null) {
                return;
            }
            if (cachedTitle.isEmpty()) {
                if (cachedStatus == 0 && !lastKey.isEmpty()) {
                    lastKey = "";
                    boolean cleared = QisiClusterBridge.sendMusic(context, "", "", "", "", 0, 0);
                    if (!cleared) {
                        HqClusterMediaBridge.sendMusic(context, "", "", "", 0);
                    }
                    // 提交 CarPlay 媒体单例
                    com.carup.car.ultra.CarPlayDataHub.get()
                            .submitMedia("", "", "", false);
                    CarPlayMediaSessionService.updateNowPlaying("", "", "", false, null, -1L, -1L);
                    Log.i(TAG, "media cleared");
                }
                return;
            }
            String key = cachedTitle + "|" + cachedArtist + "|" + cachedAlbum
                    + "|" + cachedStatus;
            if (key.equals(lastKey)) return;
            lastKey = key;
            // 提交 CarPlay 媒体单例（一处解析，多处渲染）
            com.carup.car.ultra.CarPlayDataHub.get()
                    .submitMedia(cachedTitle, cachedArtist, cachedAppName,
                            cachedStatus > 0);
            boolean ok = QisiClusterBridge.sendMusic(context, cachedTitle, cachedArtist,
                    cachedAlbum, "", Math.max(cachedStatus, 0), 0);
            if (!ok) {
                ok = HqClusterMediaBridge.sendMusic(context, cachedTitle, cachedArtist,
                        cachedAlbum, Math.max(cachedStatus, 0));
            }
            CarPlayMediaSessionService.updateNowPlaying(
                    cachedTitle,
                    cachedArtist,
                    cachedAlbum,
                    cachedStatus == 1,
                    cachedCover,
                    cachedDurationMs,
                    cachedElapsedMs);
            // 2026-11-29: 按参照实现 nowPlaying accessory（iid 4352/4353）把
            // title/artist/album/playbackState 推给手机（4355/4356/4357/4359）。
            boolean lane = com.carup.car.ultra.lane.VehicleStateResponder.pushNowPlaying();
            Log.i(TAG, "media update title=" + cachedTitle + " artist=" + cachedArtist
                    + " album=" + cachedAlbum + " status=" + cachedStatus
                    + " app=" + appName + " sent=" + ok + " lane=" + lane);
        } catch (Throwable failure) {
            Log.w(TAG, "now playing parse failed", failure);
        }
        }
    }

    // ---------------- 播放进度（elapsed，毫秒） ----------------
    private static volatile long cachedElapsedMs = -1;

    /** 当前已播放毫秒（无数据 -1）。0x5001 PlaybackAttributes id=1 大端 u32。 */
    public static long mediaElapsedMs() {
        return cachedElapsedMs;
    }

    /** 当前状态：0 停止 1 播放 2 暂停（-1 未知）。 */
    public static int mediaStatus() {
        return cachedStatus;
    }

    /** id=1 len=4 深度>=1 的 4 字节大端 → 毫秒（实测 88696→90414 每秒+1000）。 */
    private static void decodeElapsed(List<Param> leaves) {
        try {
            for (Param p : leaves) {
                if (p.id == 1 && p.value.length == 4 && p.depth >= 1) {
                    long ms = ((long) (p.value[0] & 0xff) << 24)
                            | ((p.value[1] & 0xff) << 16)
                            | ((p.value[2] & 0xff) << 8)
                            | (p.value[3] & 0xff);
                    if (ms >= 0 && ms < 24L * 3600 * 1000) {
                        cachedElapsedMs = ms;
                    }
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 总时长（duration，毫秒） ----------------
    private static volatile long cachedDurationMs = -1;

    /** 曲目总毫秒（无数据 -1）。0x5001 MediaItemAttributes id=4 u32（xcertplay 常量表）。 */
    public static long mediaDurationMs() {
        return cachedDurationMs;
    }

    private static void decodeDuration(List<Param> leaves) {
        try {
            for (Param p : leaves) {
                if (p.id == 4 && p.value.length == 4 && p.depth >= 1) {
                    long ms = ((long) (p.value[0] & 0xff) << 24)
                            | ((p.value[1] & 0xff) << 16)
                            | ((p.value[2] & 0xff) << 8)
                            | (p.value[3] & 0xff);
                    cachedDurationMs = (ms >= 0 && ms < 24L * 3600 * 1000) ? ms : -1;
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 专辑封面 ----------------
    private static final int ATTR_ARTWORK = 26;
    private static volatile android.graphics.Bitmap cachedCover;
    // 仅保留 32B SHA-256 去重摘要，不再常驻最高 16MB 原始封面字节数组
    private static volatile byte[] lastCoverDigest;

    /** 当前封面（可能 null）。 */
    public static android.graphics.Bitmap mediaCover() {
        return cachedCover;
    }

    /** FileTransfer 收到的封面直填（ArtworkTransferBridge 调用）。 */
    public static void setCoverBitmap(android.graphics.Bitmap bmp, byte[] sourceBytes) {
        cachedCover = bmp;
        lastCoverDigest = digestCover(sourceBytes);
        CarPlayMediaSessionService.updateNowPlaying(
                cachedTitle,
                cachedArtist,
                cachedAlbum,
                cachedStatus == 1,
                bmp,
                cachedDurationMs,
                cachedElapsedMs);
    }

    private static byte[] digestCover(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 下采样解码专辑封面（最大边不超过 maxDim），防止高清封面触发大额堆分配。 */
    public static android.graphics.Bitmap decodeDownsampledCover(byte[] bytes, int maxDim) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        while ((bounds.outWidth / sample) > maxDim || (bounds.outHeight / sample) > maxDim) {
            sample <<= 1;
        }
        android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
        opts.inSampleSize = sample;
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    /** artwork 叶子 → BitmapFactory（JPEG/PNG bytes）。内容相同不重复解码。 */
    private static void decodeArtwork(List<Param> leaves) {
        try {
            byte[] found = null;
            for (Param p : leaves) {
                if (p.id == ATTR_ARTWORK && p.value != null && p.value.length > 100) {
                    if (found == null || p.value.length > found.length) {
                        found = p.value;
                    }
                }
            }
            if (found == null) return;
            byte[] dig = digestCover(found);
            if (dig != null && java.util.Arrays.equals(dig, lastCoverDigest)) return;
            android.graphics.Bitmap bmp = decodeDownsampledCover(found, 512);
            if (bmp == null) {
                Log.i(TAG, "artwork " + found.length + "B decode failed (not JPEG/PNG?)");
                return;
            }
            lastCoverDigest = dig;
            cachedCover = bmp;
            Log.i(TAG, "artwork decoded " + found.length + "B -> "
                    + bmp.getWidth() + "x" + bmp.getHeight());
        } catch (Throwable t) {
            Log.w(TAG, "artwork failed: " + t.getClass().getSimpleName());
        }
    }

    private static final class Param {
        final int id;
        final int depth;
        final byte[] value;

        Param(int id, int depth, byte[] value) {
            this.id = id;
            this.depth = depth;
            this.value = value;
        }
    }

    private static void collect(byte[] b, int off, int end, int depth, List<Param> leaves) {
        int p = off;
        while (p + 4 <= end) {
            int length = u16(b, p);
            int id = u16(b, p + 2);
            if (length < 4 || p + length > end) return;
            byte[] value = new byte[length - 4];
            System.arraycopy(b, p + 4, value, 0, value.length);
            if (depth < 4 && isParameterList(value)) {
                collect(value, 0, value.length, depth + 1, leaves);
            } else {
                leaves.add(new Param(id, depth, value));
            }
            p += length;
        }
    }

    private static boolean isParameterList(byte[] value) {
        if (value == null || value.length < 4) return false;
        int p = 0;
        int count = 0;
        while (p + 4 <= value.length) {
            int length = u16(value, p);
            if (length < 4 || p + length > value.length) return false;
            p += length;
            count++;
        }
        return p == value.length && count >= 1;
    }

    private static String stringLeaf(List<Param> leaves, int id) {
        for (Param param : leaves) {
            if (param.id != id || param.depth < 1) continue;
            String text = decode(param.value);
            if (text != null && !text.isEmpty()) return text;
        }
        return null;
    }

    /** 歌名字段专用——过滤标识类文本（EA 序列号/持久 ID 呈纯 hex 串，
     *  实测 "00008150001A23A22688401C" 污染 title）。纯 [0-9A-Fa-f] 且长度>=16 判 ID 丢弃。 */
    private static String textLeaf(List<Param> leaves, int id) {
        String candidate = stringLeaf(leaves, id);
        if (candidate == null) return null;
        if (isHexLikeId(candidate)) {
            Log.i(TAG, "id=" + id + " hex-like ID text filtered: " + candidate);
            return null;
        }
        return candidate;
    }

    private static boolean isHexLikeId(String text) {
        if (text == null || text.length() < 16) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c < '0' || c > '9') && (c < 'A' || c > 'F') && (c < 'a' || c > 'f')) {
                return false;
            }
        }
        return true;
    }

    private static Integer statusLeaf(List<Param> leaves) {
        for (Param param : leaves) {
            if (param.id != ATTR_PLAYBACK_STATUS || param.depth < 1) continue;
            if (param.value.length < 1 || param.value.length > 4) continue;
            int value = 0;
            for (byte item : param.value) {
                value = (value << 8) | (item & 0xFF);
            }
            if (value >= 0 && value <= 15) return value;
        }
        return null;
    }

    /** iAP2 PlaybackStatus -> cluster status: 0 stopped, 1 playing, 2 paused. */
    private static int mapStatus(int value) {
        switch (value) {
            case 0:
                return 0;
            case 2:
                return 2;
            case 1:
            case 3:
            case 4:
                return 1;
            default:
                return 1;
        }
    }

    private static String decode(byte[] value) {
        int length = value.length;
        while (length > 0 && value[length - 1] == 0) length--;
        if (length <= 0 || length > 256) return null;
        String text = new String(value, 0, length, UTF8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '�') return null;
            if (c < 0x20) return null;
        }
        return text.trim();
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static String hex(byte[] b, int limit) {
        StringBuilder builder = new StringBuilder(limit * 2);
        for (int i = 0; i < limit; i++) {
            builder.append(String.format("%02x", b[i] & 0xFF));
        }
        return builder.toString();
    }
}
