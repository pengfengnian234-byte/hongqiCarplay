package com.carup.car.ultra;

import android.content.Context;
import android.graphics.Color;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 可编辑仪表主题。
 *
 * 默认=参照实现 DigiRing 风格（双圆表盘+深色底+品牌色）。
 * 用户可编辑 /sdcard/Android/data/com.carup.car/files/ultra_theme.json 覆盖任意项，
 * 下次连接生效——改 UI 不需要重新编译安装。
 *
 * 可配置项（全部可选，缺省回落内置默认）：
 *   background, gaugeBackground, tick, trail, needle, text, accent  —— 颜色
 *   speedMax, rpmMax, rpmRedline                                   —— 量程
 *   showRpm, showLabels                                            —— 开关
 */
public final class UltraClusterTheme {
    private static final String TAG = "CARUP-ULTRA";
    static final String OVERRIDE_FILE = "ultra_theme.json";

    public int background = Color.rgb(8, 12, 18);
    public int gaugeBackground = Color.rgb(13, 18, 26);
    public int tick = Color.rgb(118, 131, 148);
    public int trail = Color.rgb(64, 199, 255);
    public int needle = Color.rgb(255, 205, 82);
    public int text = Color.rgb(233, 239, 245);
    public int accent = Color.rgb(255, 96, 96);
    public int speedMax = 240;
    public int rpmMax = 8000;
    public int rpmRedline = 6500;
    public boolean showRpm = true;
    public boolean showLabels = true;

    private UltraClusterTheme() {
    }

    /** 内部默认实例（构造器私有）。 */
    public static UltraClusterTheme defaults() {
        return new UltraClusterTheme();
    }

    /** 默认主题 + 用户覆盖文件合并。任何异常回落默认。 */
    public static UltraClusterTheme load(Context context) {
        UltraClusterTheme t = new UltraClusterTheme();
        try {
            Context app = context.getApplicationContext();
            File file = app.getExternalFilesDir(null) == null
                    ? null : new File(app.getExternalFilesDir(null), OVERRIDE_FILE);
            if (file == null || !file.isFile()) {
                return t;
            }
            try (InputStream in = new FileInputStream(file)) {
                byte[] buf = new byte[(int) file.length()];
                int read = in.read(buf);
                JSONObject json = new JSONObject(new String(buf, 0, Math.max(read, 0),
                        StandardCharsets.UTF_8));
                t.apply(json);
                Log.i(TAG, "cluster theme override loaded from " + file.getPath());
            }
        } catch (Throwable e) {
            Log.w(TAG, "cluster theme override failed: " + e.getClass().getSimpleName());
        }
        return t;
    }

    private void apply(JSONObject json) {
        background = color(json, "background", background);
        gaugeBackground = color(json, "gaugeBackground", gaugeBackground);
        tick = color(json, "tick", tick);
        trail = color(json, "trail", trail);
        needle = color(json, "needle", needle);
        text = color(json, "text", text);
        accent = color(json, "accent", accent);
        speedMax = json.optInt("speedMax", speedMax);
        rpmMax = json.optInt("rpmMax", rpmMax);
        rpmRedline = json.optInt("rpmRedline", rpmRedline);
        showRpm = json.optBoolean("showRpm", showRpm);
        showLabels = json.optBoolean("showLabels", showLabels);
    }

    private static int color(JSONObject json, String key, int fallback) {
        try {
            String v = json.optString(key, null);
            if (v == null || v.isEmpty()) {
                return fallback;
            }
            return Color.parseColor(v.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    /** 生成默认覆盖文件模板（首次调用时落盘，方便用户直接改）。 */
    public static void ensureTemplate(Context context) {
        try {
            Context app = context.getApplicationContext();
            if (app.getExternalFilesDir(null) == null) {
                return;
            }
            File file = new File(app.getExternalFilesDir(null), OVERRIDE_FILE);
            if (file.exists()) {
                return;
            }
            JSONObject json = new JSONObject();
            json.put("background", "#080C12");
            json.put("gaugeBackground", "#0D121A");
            json.put("tick", "#768394");
            json.put("trail", "#40C7FF");
            json.put("needle", "#FFCD52");
            json.put("text", "#E9EFF5");
            json.put("accent", "#FF6060");
            json.put("speedMax", 240);
            json.put("rpmMax", 8000);
            json.put("rpmRedline", 6500);
            json.put("showRpm", true);
            json.put("showLabels", true);
            writeTextCompat(file, json);
            Log.i(TAG, "cluster theme template written to " + file.getPath());
        } catch (Throwable t) {
            Log.w(TAG, "theme template write failed: " + t.getClass().getSimpleName());
        }
    }

    /** 写文件的兼容实现。 */
    private static void writeTextCompat(File file, JSONObject json) throws Exception {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
            out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }
}
