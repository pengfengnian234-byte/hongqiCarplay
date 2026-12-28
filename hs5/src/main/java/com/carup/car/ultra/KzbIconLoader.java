package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 原厂做法的 kzb 资源加载器。
 *
 * 原厂仪表的工作方式：
 *   收到信号 → 查映射表得到图标资源名 → 从 kzb 按名字加载 PNG → 显示
 *
 * 本类实现同样的流程：
 *   信号值 → LAMP_KEY → 图标资源名（官方映射表）→ 从 kzb 提取 PNG → Bitmap
 *
 * kzb 解析方式：与仪表引擎相同——按资源路径查找。
 * 在 kzb 二进制中搜索资源名字符串，然后在附近的 PNG 数据块中
 * 找到尺寸匹配的图标（60x60=故障灯，Popup 目录）。
 *
 * 加载优先级：
 *   1. 车机文件系统 kzb（与仪表同源）
 *   2. APK assets 内置 kzb
 *   3. assets/fault/ 已提取 PNG（最后兜底）
 */
public final class KzbIconLoader {
    private static final String TAG = "CARUP-KZB-ICON";
    private static final byte[] PNG_SIG = {(byte) 0x89, 0x50, 0x4E, 0x47,
            0x0D, 0x0A, 0x1A, 0x0A};

    // ================= 官方信号→图标映射表（connect-hmi 固件提取，73 对） =================

    /** lampKey → kzb 资源名（不含路径前缀）。 */
    private static final Map<String, String> RESOURCE_MAP = new HashMap<>();
    static {
        RESOURCE_MAP.put("MIL",             "img_classic_frame_Emission-system-fault.png");
        RESOURCE_MAP.put("SVS",             "img_engine_system_fault_1.png");
        RESOURCE_MAP.put("OIL_PRESS",       "img_classic_frame_Engine-oil-pressure-fault.png");
        RESOURCE_MAP.put("ENG_TEMP_HIGH",   "img_classic_frame_Cooling-system-fault-alarm.png");
        RESOURCE_MAP.put("ABS",             "img_classic_frame_ABS-fault.png");
        RESOURCE_MAP.put("ESC",             "img_classic_frame_ESP-&-TCS.png");
        RESOURCE_MAP.put("BRAKE_SYS",       "img_classic_frame_Brake-system-fault.png");
        RESOURCE_MAP.put("EPB_FAULT",       "img_classic_frame_EPB-fault.png");
        RESOURCE_MAP.put("TPMS",            "img_classic_frame_TPMS-fault.png");
        RESOURCE_MAP.put("BAT_CHARGE",      "img_classic_frame_Charging-fault.png");
        RESOURCE_MAP.put("SRS_AIRBAG",      "img_classic_frame_Air-Bag-Fault.png");
        RESOURCE_MAP.put("FCW",             "img_classic_frame_FCW_fault.png");
        RESOURCE_MAP.put("LDW",             "img_classic_frame_LDW_fault.png");
        RESOURCE_MAP.put("BSD",             "img_classic_frame_BSD-fault.png");
        RESOURCE_MAP.put("DMS_FAULT",       "img_classic_frame_driver-monitor_red.png");
        RESOURCE_MAP.put("SEAT_BELT_DRIVER","img_classic_frame_Front-seatbelt-indicator.png");
        RESOURCE_MAP.put("SEAT_BELT_PASS",  "img_classic_frame_Front-seatbelt-indicator.png");
        RESOURCE_MAP.put("TCU_FAULT",       "img_classic_frame_Transmission-fault.png");
        RESOURCE_MAP.put("LOW_FUEL",        "img_classic_frame_Low-Fuel-warning.png");
        RESOURCE_MAP.put("WASH_FLUID",      "img_classic_frame_cleaning-fluids_low.png");
        RESOURCE_MAP.put("LAMP_FAULT",      "img_classic_frame_Lamp-failure.png");
        RESOURCE_MAP.put("HDC_FAULT",       "img_classic_frame_HDC-fault.png");
        RESOURCE_MAP.put("AUTO_HOLD",       "img_classic_frame_Auto-Hold-fault.png");
        RESOURCE_MAP.put("HBB_FAULT",       "img_classic_frame_HBB-System-Fault.png");
        RESOURCE_MAP.put("EPB_NORMAL",      "img_classic_frame_EPB.png");
        RESOURCE_MAP.put("ESP_OFF",         "img_classic_frame_ESP-OFF.png");
        RESOURCE_MAP.put("AFS_FAULT",       "img_classic_frame_AFS-fault.png");
        RESOURCE_MAP.put("PEPS_FAULT",      "img_classic_frame_PEPS-system-fault.png");
        RESOURCE_MAP.put("ENGINE_THEFT",    "img_classic_frame_Engine-theft-protection-fault.png");
        RESOURCE_MAP.put("IGNITION_FAULT",  "img_classic_frame_Ignition-switch-fault.png");
        RESOURCE_MAP.put("KEY_LOW",         "img_classic_frame_Key-power-Low.png");
        RESOURCE_MAP.put("STEERING_FAULT",  "img_classic_frame_Electric-power-steering-fault.png");
        RESOURCE_MAP.put("WIPER_FAULT",     "img_classic_frame_Electronic-wiper-system-fault.png");
        RESOURCE_MAP.put("MAINTENANCE",     "img_classic_frame_maintenance.png");
        RESOURCE_MAP.put("START_STOP",      "img_classic_frame_start-stop-fault.png");
        RESOURCE_MAP.put("TSR_FAULT",      "img_classic_frame_TSR-fault.png");
        RESOURCE_MAP.put("TRANSFER_FAULT",  "img_classic_frame_Transfer-fault.png");
        RESOURCE_MAP.put("SUSPENSION",      "img_classic_frame_Air-suspension-system-fault_red.png");
        RESOURCE_MAP.put("SUSPENSION_YELLOW","img_classic_frame_Air-suspension-system-fault_yellow.png");
        RESOURCE_MAP.put("SEAT_ADJUST",     "img_classic_frame_Seat-adjustment-fault.png");
        RESOURCE_MAP.put("NIGHT_VISION",    "img_classic_frame_night-vision-fault.png");
        RESOURCE_MAP.put("PM25",            "img_classic_frame_pm2.5_fault.png");
        RESOURCE_MAP.put("OVERSPEED",       "img_classic_frame_speed-limit.png");
        RESOURCE_MAP.put("NO_KEY",          "img_classic_frame_No-key-detected.png");
        RESOURCE_MAP.put("BRAKE_WEAR",      "img_classic_frame_Brake-friction-plate-wear-over-alarm.png");
        RESOURCE_MAP.put("SACC_FAULT",      "img_classic_frame_SACC-fault.png");
    }

    /** kzb 可能的路径。 */
    private static final String[] KZB_PATHS = {
            "/usr/bin/connect-hmi/DashBoard_Main.kzb",
            "/vendor/usr/bin/connect-hmi/DashBoard_Main.kzb",
            "/data/local/tmp/DashBoard_Main.kzb",
    };

    private static volatile KzbIconLoader sInstance;
    private static final Object LOCK = new Object();

    private byte[] kzbData;
    private boolean loaded;
    private final Map<String, Bitmap> cache = new HashMap<>();

    public static KzbIconLoader get() {
        if (sInstance == null) {
            synchronized (LOCK) {
                if (sInstance == null) sInstance = new KzbIconLoader();
            }
        }
        return sInstance;
    }

    private KzbIconLoader() { }

    /** 加载 kzb（车机优先 → assets 兜底）。 */
    public boolean load(Context ctx) {
        if (loaded) return true;

        // 尝试车机文件系统
        for (String path : KZB_PATHS) {
            try {
                java.io.File f = new java.io.File(path);
                if (f.isFile() && f.canRead()) {
                    kzbData = new byte[(int) f.length()];
                    try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                        int off = 0;
                        while (off < kzbData.length) {
                            int r = in.read(kzbData, off, kzbData.length - off);
                            if (r < 0) break;
                            off += r;
                        }
                    }
                    loaded = true;
                    Log.i(TAG, "kzb loaded from " + path + " (" + kzbData.length + "B)");
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }

        // assets 兜底
        if (ctx != null) {
            try (InputStream in = ctx.getAssets().open(
                    "ultra-skin/kzb/DashBoard_Main.kzb")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                kzbData = out.toByteArray();
                loaded = true;
                Log.i(TAG, "kzb loaded from assets (" + kzbData.length + "B)");
                return true;
            } catch (Throwable t) {
                Log.i(TAG, "kzb assets load fail: " + t.getClass().getSimpleName());
            }
        }
        return false;
    }

    /**
     * 按原厂方式加载图标：lampKey → 资源名 → kzb 内查找 PNG。
     * 返回 Bitmap 或 null。
     */
    public Bitmap loadIcon(Context ctx, String lampKey) {
        if (lampKey == null) return null;
        Bitmap cached = cache.get(lampKey);
        if (cached != null) return cached;

        String resourceName = RESOURCE_MAP.get(lampKey);
        if (resourceName == null) return null;

        // 确保加载
        if (!loaded) {
            load(ctx);
        }

        Bitmap bmp = null;

        // 方法1：从 kzb 提取
        if (loaded && kzbData != null) {
            bmp = extractFromKzb(resourceName);
        }

        // 方法2：从 assets/fault/ 已提取 PNG
        if (bmp == null && ctx != null) {
            try {
                // 尝试多种文件名格式
                String[] names = {
                        "ultra-skin/fault/fault_" + lampKey + ".png",
                        "ultra-skin/fault/" + resourceName,
                };
                for (String name : names) {
                    try {
                        InputStream in = ctx.getAssets().open(name);
                        bmp = BitmapFactory.decodeStream(in);
                        in.close();
                        if (bmp != null) break;
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (bmp != null) {
            cache.put(lampKey, bmp);
        }
        return bmp;
    }

    /**
     * 从 kzb 二进制中按资源名提取 PNG。
     * 方法：在 kzb 中搜索资源名字符串，然后在其附近找 60x60 PNG。
     */
    private Bitmap extractFromKzb(String resourceName) {
        try {
            byte[] nameBytes = resourceName.getBytes(StandardCharsets.UTF_8);

            // 在 kzb 中搜索资源名（可能出现多次，取全部位置）
            int firstOccurrence = indexOf(kzbData, nameBytes, 0);
            if (firstOccurrence < 0) {
                Log.w(TAG, "resource name not found in kzb: " + resourceName);
                return null;
            }

            // 在资源名附近搜索 PNG 数据块
            // 搜索范围：资源名位置前后 50000 字节（kzb 内资源可能不紧邻字符串）
            int searchStart = Math.max(0, firstOccurrence - 50000);
            int searchEnd = Math.min(kzbData.length, firstOccurrence + 500000);

            // 找到搜索范围内所有 60x60 PNG
            int pos = searchStart;
            while (pos < searchEnd) {
                int pngStart = indexOf(kzbData, PNG_SIG, pos);
                if (pngStart < 0 || pngStart >= searchEnd) break;

                // 读 PNG 尺寸
                if (pngStart + 24 < kzbData.length) {
                    int w = readBE32(pngStart + 16);
                    int h = readBE32(pngStart + 20);
                    if (w == 60 && h == 60) {
                        // 找到 60x60 PNG，提取
                        int end = indexOf(kzbData,
                                new byte[]{'I', 'E', 'N', 'D'}, pngStart);
                        if (end > 0) {
                            end += 8; // IEND + CRC
                            byte[] pngData = new byte[end - pngStart];
                            System.arraycopy(kzbData, pngStart, pngData, 0, pngData.length);
                            Bitmap bmp = BitmapFactory.decodeByteArray(pngData, 0, pngData.length);
                            if (bmp != null && bmp.getWidth() == 60) {
                                return bmp;
                            }
                        }
                    }
                }
                pos = pngStart + 8;
            }

            // 如果精确匹配 60x60 没找到，尝试按索引
            // kzb 中资源名出现的顺序与 PNG 数据块的顺序可能有对应关系
            // 计算资源名在第二组字符串表中的索引
            return extractByIndex(resourceName);
        } catch (Throwable t) {
            Log.w(TAG, "extractFromKzb fail: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /** 按字符串表中资源名的序号提取 PNG。 */
    private Bitmap extractByIndex(String resourceName) {
        try {
            // 找全部 img_classic_frame 资源名在第二组字符串表中的顺序
            java.util.List<Integer> nameOffsets = new java.util.ArrayList<>();
            String searchPrefix = "img_classic_frame_";
            byte[] prefixBytes = searchPrefix.getBytes(StandardCharsets.UTF_8);

            int pos = 13800000; // 第二组字符串表起始区域
            int end = 14200000;
            while (pos < end && pos < kzbData.length) {
                int found = indexOf(kzbData, prefixBytes, pos);
                if (found < 0 || found >= end) break;
                nameOffsets.add(found);
                pos = found + prefixBytes.length;
            }

            // 找目标资源名的索引
            byte[] targetBytes = resourceName.getBytes(StandardCharsets.UTF_8);
            int targetIdx = -1;
            for (int i = 0; i < nameOffsets.size(); i++) {
                int off = nameOffsets.get(i);
                if (off + targetBytes.length <= kzbData.length) {
                    boolean match = true;
                    for (int j = 0; j < targetBytes.length; j++) {
                        if (kzbData[off + j] != targetBytes[j]) {
                            match = false;
                            break;
                        }
                    }
                    if (match) {
                        targetIdx = i;
                        break;
                    }
                }
            }

            if (targetIdx < 0) return null;

            // 找全部 60x60 PNG
            java.util.List<int[]> pngEntries = new java.util.ArrayList<>(); // [start, end]
            pos = 0;
            while (pos < kzbData.length) {
                int pngStart = indexOf(kzbData, PNG_SIG, pos);
                if (pngStart < 0) break;
                if (pngStart + 24 < kzbData.length) {
                    int w = readBE32(pngStart + 16);
                    int h = readBE32(pngStart + 20);
                    if (w == 60 && h == 60) {
                        int endPos = indexOf(kzbData,
                                new byte[]{'I', 'E', 'N', 'D'}, pngStart);
                        if (endPos > 0) {
                            pngEntries.add(new int[]{pngStart, endPos + 8});
                        }
                    }
                }
                pos = pngStart + 8;
            }

            // 按索引取 PNG（如果索引在范围内）
            if (targetIdx < pngEntries.size()) {
                int[] entry = pngEntries.get(targetIdx);
                byte[] pngData = new byte[entry[1] - entry[0]];
                System.arraycopy(kzbData, entry[0], pngData, 0, pngData.length);
                return BitmapFactory.decodeByteArray(pngData, 0, pngData.length);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int indexOf(byte[] data, byte[] pattern, int from) {
        if (data == null || pattern == null || pattern.length == 0) return -1;
        outer:
        for (int i = Math.max(0, from); i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private int readBE32(int offset) {
        return ((kzbData[offset] & 0xFF) << 24) | ((kzbData[offset + 1] & 0xFF) << 16)
                | ((kzbData[offset + 2] & 0xFF) << 8) | (kzbData[offset + 3] & 0xFF);
    }

    public boolean isLoaded() { return loaded; }
    public int getMappedCount() { return RESOURCE_MAP.size(); }
}
