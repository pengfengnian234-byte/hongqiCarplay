package com.carup.car.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Pure-source Hongqi brand default icon & OEM label initializer.
 * Generates a square 120x120 ARGB_8888 PNG at filesDir/airplay-icon.png so
 * CarPlayHostActivity's square decodeAirPlayIcon check always succeeds.
 */
public final class HongqiBrandDefault {

    private static final String TAG = "CARUP-HQLOGO";
    private static final String ASSET_HONGQI_LOGO = "car-logos/hongqi.png";
    private static final String ICON_FILE_NAME = "airplay-icon.png";
    private static final String PREF_AIRPLAY = "xcertplay_airplay";
    private static final String KEY_OEM_LABEL = "oem_label";
    private static final String PREF_DIPLAY = "diplay";
    private static final String KEY_APPLIED = "hongqi_default_logo_v1";
    private static final String KEY_USER_CLEARED = "hongqi_icon_user_cleared";
    private static final String DEFAULT_BRAND_LABEL = "红旗";
    private static final int TARGET_SIZE_PX = 120;

    private static volatile boolean checkedInProcess;

    private HongqiBrandDefault() {
    }

    public static void ensureApplied(Context ctx) {
        if (checkedInProcess || ctx == null) {
            return;
        }
        checkedInProcess = true;
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) {
                app = ctx;
            }
            SharedPreferences diplayPrefs = app.getSharedPreferences(PREF_DIPLAY, Context.MODE_PRIVATE);
            File iconFile = new File(app.getFilesDir(), ICON_FILE_NAME);
            SharedPreferences airplayPrefs = app.getSharedPreferences(PREF_AIRPLAY, Context.MODE_PRIVATE);
            String existingLabel = airplayPrefs.getString(KEY_OEM_LABEL, null);

            boolean hasCustomIcon = iconFile.isFile() && iconFile.length() > 0;
            boolean hasCustomLabel = existingLabel != null && !existingLabel.trim().isEmpty();
            boolean userClearedIcon = diplayPrefs.getBoolean(KEY_USER_CLEARED, false);
            if (!hasCustomIcon && !userClearedIcon) {
                writeSquareHongqiIcon(app, iconFile);
            }
            if (!hasCustomLabel) {
                airplayPrefs.edit().putString(KEY_OEM_LABEL, DEFAULT_BRAND_LABEL).apply();
            }
            if (!diplayPrefs.getBoolean(KEY_APPLIED, false)) {
                diplayPrefs.edit().putBoolean(KEY_APPLIED, true).apply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensureApplied failed: " + t);
        }
    }

    public static void markIconClearedByUser(Context ctx) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) app = ctx;
            app.getSharedPreferences(PREF_DIPLAY, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_USER_CLEARED, true)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** Explicitly restore the built-in Hongqi icon and "红旗" label. */
    public static boolean applyHongqiLogoNow(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) {
                app = ctx;
            }
            File iconFile = new File(app.getFilesDir(), ICON_FILE_NAME);
            if (!writeSquareHongqiIcon(app, iconFile)) {
                return false;
            }
            app.getSharedPreferences(PREF_AIRPLAY, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_OEM_LABEL, DEFAULT_BRAND_LABEL)
                    .apply();
            app.getSharedPreferences(PREF_DIPLAY, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_APPLIED, true)
                    .putBoolean(KEY_USER_CLEARED, false)
                    .apply();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "applyHongqiLogoNow failed: " + t);
            return false;
        }
    }

    private static boolean writeSquareHongqiIcon(Context app, File outFile) {
        byte[] pngBytes = loadSquareHongqiBytes(app);
        if (pngBytes == null || pngBytes.length == 0) {
            Log.w(TAG, "Failed to render square hongqi logo asset");
            return false;
        }
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(pngBytes);
            fos.flush();
            Log.i(TAG, "Applied default square Hongqi car logo (" + pngBytes.length + " bytes)");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Failed writing airplay-icon.png: " + t);
            return false;
        }
    }

    public static byte[] loadSquareHongqiBytes(Context app) {
        Bitmap src = null;
        try (InputStream is = app.getAssets().open(ASSET_HONGQI_LOGO)) {
            src = BitmapFactory.decodeStream(is);
        } catch (Throwable t) {
            Log.w(TAG, "decodeStream failed: " + t);
        }
        if (src == null) {
            return null;
        }
        Bitmap square = null;
        try {
            square = Bitmap.createBitmap(TARGET_SIZE_PX, TARGET_SIZE_PX, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(square);
            int pad = 10;
            int avail = TARGET_SIZE_PX - pad * 2;
            float scale = Math.min(
                    avail / (float) Math.max(1, src.getWidth()),
                    avail / (float) Math.max(1, src.getHeight()));
            int drawW = Math.max(1, Math.round(src.getWidth() * scale));
            int drawH = Math.max(1, Math.round(src.getHeight() * scale));
            int left = (TARGET_SIZE_PX - drawW) / 2;
            int top = (TARGET_SIZE_PX - drawH) / 2;
            Rect dst = new Rect(left, top, left + drawW, top + drawH);
            android.graphics.Paint p = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(src, null, dst, p);

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            square.compress(Bitmap.CompressFormat.PNG, 100, baos);
            return baos.toByteArray();
        } catch (Throwable t) {
            Log.w(TAG, "Square icon render failed: " + t);
            return null;
        } finally {
            try {
                if (!src.isRecycled()) {
                    src.recycle();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (square != null && !square.isRecycled()) {
                    square.recycle();
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
