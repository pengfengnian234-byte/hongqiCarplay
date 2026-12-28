package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 直接从车机 kzb 文件读取原厂图标——与仪表同源，天然 100% 一致。
 *
 * 车机上 kzb 位于 SOS 域 /usr/bin/connect-hmi/DashBoard_Main.kzb。
 * Android Guest 可能的访问路径（按优先级尝试）：
 *   1. /usr/bin/connect-hmi/DashBoard_Main.kzb（如果 SOS 域文件系统可访问）
 *   2. /vendor/etc/connect-hmi/DashBoard_Main.kzb（vendor 分区副本）
 *   3. /data/local/tmp/DashBoard_Main.kzb（ADB 推送的副本）
 *   4. assets/ultra-skin/kzb/DashBoard_Main.kzb（APK 内置副本，最后兜底）
 *
 * 读取方式：按 PNG 魔数扫描 kzb 二进制，提取全部 PNG 数据块。
 * 60x60 尺寸 = 故障灯图标。
 * 图标名→PNG 映射通过 kzb 内字符串表偏移推断（运行时动态匹配）。
 */
public final class KzbResourceReader {
    private static final String TAG = "CARUP-KZB";
    private static final byte[] PNG_SIG = {(byte) 0x89, 0x50, 0x4E, 0x47,
            0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] PNG_END = {'I', 'E', 'N', 'D'};

    /** 可能的 kzb 文件路径（按优先级）。 */
    private static final String[] KZB_PATHS = {
            "/usr/bin/connect-hmi/DashBoard_Main.kzb",
            "/vendor/usr/bin/connect-hmi/DashBoard_Main.kzb",
            "/vendor/etc/connect-hmi/DashBoard_Main.kzb",
            "/data/local/tmp/DashBoard_Main.kzb",
    };

    private static KzbResourceReader sInstance;
    private static final Object LOCK = new Object();

    private byte[] kzbData;
    private boolean loaded;
    private String loadedPath;

    /** 提取的 PNG 条目。 */
    public static final class PngEntry {
        public final int offset;
        public final byte[] data;
        public final int width;
        public final int height;

        PngEntry(int offset, byte[] data, int w, int h) {
            this.offset = offset;
            this.data = data;
            this.width = w;
            this.height = h;
        }
    }

    private PngEntry[] entries;

    public static KzbResourceReader get() {
        if (sInstance == null) {
            synchronized (LOCK) {
                if (sInstance == null) sInstance = new KzbResourceReader();
            }
        }
        return sInstance;
    }

    private KzbResourceReader() { }

    /** 尝试从车机文件系统读取 kzb。 */
    public boolean load() {
        if (loaded) return true;
        for (String path : KZB_PATHS) {
            File f = new File(path);
            if (f.isFile() && f.canRead()) {
                try {
                    kzbData = new byte[(int) f.length()];
                    try (FileInputStream in = new FileInputStream(f)) {
                        int off = 0;
                        while (off < kzbData.length) {
                            int r = in.read(kzbData, off, kzbData.length - off);
                            if (r < 0) break;
                            off += r;
                        }
                    }
                    int kzbLen = kzbData.length;
                    loadedPath = path;
                    parseEntries();
                    kzbData = null;
                    loaded = true;
                    Log.i(TAG, "kzb loaded from " + path
                            + " (" + kzbLen + "B, "
                            + (entries != null ? entries.length : 0) + " PNGs)");
                    return true;
                } catch (Throwable t) {
                    kzbData = null;
                    Log.w(TAG, "kzb read fail " + path + ": "
                            + t.getClass().getSimpleName());
                }
            }
        }
        Log.i(TAG, "kzb not accessible from Android filesystem");
        return false;
    }

    /** 从 APK assets 读取 kzb。 */
    public boolean loadFromAssets(Context ctx) {
        if (loaded) return true;
        try (InputStream in = ctx.getAssets().open(
                "ultra-skin/kzb/DashBoard_Main.kzb")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            kzbData = out.toByteArray();
            int kzbLen = kzbData.length;
            loadedPath = "assets";
            parseEntries();
            kzbData = null;
            loaded = true;
            Log.i(TAG, "kzb loaded from assets (" + kzbLen + "B, "
                    + entries.length + " PNGs)");
            return true;
        } catch (Throwable t) {
            kzbData = null;
            Log.i(TAG, "kzb not in assets: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 扫描 kzb 二进制中的全部 PNG 块。 */
    private void parseEntries() {
        java.util.List<PngEntry> list = new java.util.ArrayList<>();
        int pos = 0;
        while (pos < kzbData.length - 8) {
            int start = indexOf(kzbData, PNG_SIG, pos);
            if (start < 0) break;
            int end = indexOf(kzbData, PNG_END, start);
            if (end < 0) break;
            end += 4; // IEND
            // 加 CRC
            end += 4;
            if (end > kzbData.length) end = kzbData.length;

            byte[] png = new byte[end - start];
            System.arraycopy(kzbData, start, png, 0, png.length);

            // 读 IHDR 尺寸
            int w = 0, h = 0;
            if (png.length > 24) {
                w = ((png[16] & 0xFF) << 24) | ((png[17] & 0xFF) << 16)
                        | ((png[18] & 0xFF) << 8) | (png[19] & 0xFF);
                h = ((png[20] & 0xFF) << 24) | ((png[21] & 0xFF) << 16)
                        | ((png[22] & 0xFF) << 8) | (png[23] & 0xFF);
            }
            list.add(new PngEntry(start, png, w, h));
            pos = end;
        }
        entries = list.toArray(new PngEntry[0]);
    }

    private static int indexOf(byte[] data, byte[] pattern, int from) {
        outer:
        for (int i = from; i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** 获取全部 60x60 PNG（故障灯尺寸）。 */
    public PngEntry[] getFaultIcons() {
        if (!loaded || entries == null) return new PngEntry[0];
        java.util.List<PngEntry> list = new java.util.ArrayList<>();
        for (PngEntry e : entries) {
            if (e.width == 60 && e.height == 60) {
                list.add(e);
            }
        }
        return list.toArray(new PngEntry[0]);
    }

    /** 按偏移获取 PNG。 */
    public Bitmap getBitmap(int index60) {
        PngEntry[] icons = getFaultIcons();
        if (index60 < 0 || index60 >= icons.length) return null;
        try {
            return BitmapFactory.decodeByteArray(
                    icons[index60].data, 0, icons[index60].data.length);
        } catch (Throwable t) {
            return null;
        }
    }

    public boolean isLoaded() { return loaded; }
    public String getLoadedPath() { return loadedPath; }
    public int getTotalPngCount() { return entries != null ? entries.length : 0; }
    public int getFaultIconCount() { return getFaultIcons().length; }
}
