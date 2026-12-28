package com.carup.car.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;

import java.io.InputStream;
import java.util.Calendar;

/**
 * Shared 红旗车联 card/button visual style helpers for {@link ClusterToolsActivity}.
 * Home screen UI itself is rendered in pure Compose via HongqiHomeScreen.kt.
 */
public final class HongqiHomePage {

    public static final String KEY_AUTO_NIGHT = "carup_auto_night_mode";
    private static final String ASSET_BADGE = "hs5u/hongqi_badge.png";
    private static final Object BADGE_LOCK = new Object();
    private static volatile Bitmap cachedBadgeBitmap;

    private HongqiHomePage() {
    }

    static int dp(Context ctx, float dp) {
        if (ctx == null) {
            return Math.round(dp);
        }
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    public static void applyScheduledNightModeIfEnabled(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences("diplay", Context.MODE_PRIVATE);
            if (!sp.getBoolean(KEY_AUTO_NIGHT, false)) {
                return;
            }
            Calendar cal = Calendar.getInstance();
            int mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
            boolean nightNow = (mins >= 18 * 60 + 30) || (mins < 6 * 60 + 30);
            String target = nightNow ? "dark" : "light";
            String cur = sp.getString("appearance", "light");
            if (!target.equals(cur)) {
                sp.edit().putString("appearance", target).apply();
                ctx.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
                        .edit()
                        .putString("appearance_mode", target)
                        .apply();
            }
        } catch (Throwable ignored) {
        }
    }

    static boolean isDarkMode(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("diplay", Context.MODE_PRIVATE);
            String mode = sp.getString("appearance", "light");
            if ("dark".equals(mode)) {
                return true;
            }
            if ("light".equals(mode)) {
                return false;
            }
            int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return uiMode == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return false;
        }
    }

    public static Bitmap peekBadgeBitmap() {
        Bitmap bmp = cachedBadgeBitmap;
        return (bmp != null && !bmp.isRecycled()) ? bmp : null;
    }

    public static Bitmap getBadgeBitmap(Context ctx) {
        Bitmap existing = peekBadgeBitmap();
        if (existing != null) {
            return existing;
        }
        if (ctx == null) {
            return null;
        }
        synchronized (BADGE_LOCK) {
            existing = peekBadgeBitmap();
            if (existing != null) {
                return existing;
            }
            try (InputStream in = ctx.getAssets().open(ASSET_BADGE)) {
                cachedBadgeBitmap = BitmapFactory.decodeStream(in);
            } catch (Throwable ignored) {
            }
            return cachedBadgeBitmap;
        }
    }

    static Drawable roundedCard(int fillColor, int strokeColor, float radiusPx, int strokePx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        if (strokePx > 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    static Drawable satinCard(boolean dark, float radiusPx, int strokePx) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                dark ? new int[]{0xFF1A1E29, 0xFF141822} : new int[]{0xFFFFFFFF, 0xFFFAFBFD});
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        if (strokePx > 0) {
            gd.setStroke(strokePx, dark ? 0xFF282F40 : 0xFFE9ECF2);
        }
        return gd;
    }

    static void applySoftShadow(View v, float elevDp, boolean dark, boolean crimsonGlow) {
        if (v == null || Build.VERSION.SDK_INT < 21) {
            return;
        }
        v.setElevation(dp(v.getContext(), elevDp));
        if (Build.VERSION.SDK_INT >= 28) {
            if (crimsonGlow) {
                v.setOutlineAmbientShadowColor(0x33C82A48);
                v.setOutlineSpotShadowColor(0x66C82A48);
            } else if (dark) {
                v.setOutlineAmbientShadowColor(0x40000000);
                v.setOutlineSpotShadowColor(0x70000000);
            } else {
                v.setOutlineAmbientShadowColor(0x12171E2E);
                v.setOutlineSpotShadowColor(0x22171E2E);
            }
        }
    }

    public static void setDebouncedClick(View v, final View.OnClickListener listener) {
        setDebouncedClick(v, 650L, listener);
    }

    public static void setDebouncedClick(View v, final long intervalMs, final View.OnClickListener listener) {
        if (v == null) {
            return;
        }
        if (listener == null) {
            v.setOnClickListener(null);
            return;
        }
        v.setOnClickListener(new View.OnClickListener() {
            private long lastClickMs = 0L;

            @Override
            public void onClick(View view) {
                long now = SystemClock.uptimeMillis();
                if (now - lastClickMs < intervalMs) {
                    return;
                }
                lastClickMs = now;
                listener.onClick(view);
            }
        });
    }

    public static void attachPressBounce(final View v) {
        if (v == null) {
            return;
        }
        v.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(0.972f).scaleY(0.972f).setDuration(85L).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).setDuration(190L)
                        .setInterpolator(new OvershootInterpolator(1.5f)).start();
            }
            return false;
        });
    }

    static Drawable pressableButton(int normalColor, int pressedColor, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setColor(normalColor);
        normal.setCornerRadius(radiusPx);
        if (strokePx > 0) {
            normal.setStroke(strokePx, strokeColor);
        }
        GradientDrawable pressed = new GradientDrawable();
        pressed.setShape(GradientDrawable.RECTANGLE);
        pressed.setColor(pressedColor);
        pressed.setCornerRadius(radiusPx);
        if (strokePx > 0) {
            pressed.setStroke(strokePx, strokeColor);
        }
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    static Drawable primaryRedButton(float radiusPx) {
        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFD93252, 0xFFBC1F3E, 0xFFA81935});
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setCornerRadius(radiusPx);

        GradientDrawable pressed = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFB2203C, 0xFF961730});
        pressed.setShape(GradientDrawable.RECTANGLE);
        pressed.setCornerRadius(radiusPx);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }
}
