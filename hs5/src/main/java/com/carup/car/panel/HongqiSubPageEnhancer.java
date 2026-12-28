package com.carup.car.panel;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.widget.Switch;

/**
 * Shared switch styling helper for {@link ClusterToolsActivity}.
 */
public final class HongqiSubPageEnhancer {

    private static final int HONGQI_RED = 0xFFC81E32;
    private static final int HONGQI_RED_DARK = 0xFFE5394E;

    private HongqiSubPageEnhancer() {
    }

    public static void styleCrispSwitch(Context ctx, Switch sw, boolean dark) {
        if (ctx == null || sw == null) {
            return;
        }
        try {
            int accent = dark ? HONGQI_RED_DARK : HONGQI_RED;
            int trackW = HongqiHomePage.dp(ctx, 54f);
            int trackH = HongqiHomePage.dp(ctx, 30f);
            int inset = HongqiHomePage.dp(ctx, 3f);
            int rTrack = trackH / 2;
            int stroke1 = Math.max(1, HongqiHomePage.dp(ctx, 1f));

            GradientDrawable trackOn = new GradientDrawable();
            trackOn.setShape(GradientDrawable.RECTANGLE);
            trackOn.setCornerRadius(rTrack);
            trackOn.setColor(accent);
            trackOn.setSize(trackW, trackH);

            GradientDrawable trackOff = new GradientDrawable();
            trackOff.setShape(GradientDrawable.RECTANGLE);
            trackOff.setCornerRadius(rTrack);
            trackOff.setColor(dark ? 0xFF2C3240 : 0xFFD5D9E2);
            trackOff.setSize(trackW, trackH);

            StateListDrawable track = new StateListDrawable();
            track.addState(new int[]{android.R.attr.state_checked}, trackOn);
            track.addState(new int[]{}, trackOff);

            GradientDrawable spacer = new GradientDrawable();
            spacer.setColor(Color.TRANSPARENT);
            spacer.setSize(trackH, trackH);

            GradientDrawable thumbOnCore = new GradientDrawable();
            thumbOnCore.setShape(GradientDrawable.OVAL);
            thumbOnCore.setColor(0xFFFFFFFF);
            LayerDrawable thumbOn = new LayerDrawable(new Drawable[]{spacer, thumbOnCore});
            thumbOn.setLayerInset(1, inset, inset, inset, inset);

            GradientDrawable spacerOff = new GradientDrawable();
            spacerOff.setColor(Color.TRANSPARENT);
            spacerOff.setSize(trackH, trackH);

            GradientDrawable thumbOffCore = new GradientDrawable();
            thumbOffCore.setShape(GradientDrawable.OVAL);
            thumbOffCore.setColor(dark ? 0xFFF3F5F8 : 0xFFFFFFFF);
            thumbOffCore.setStroke(stroke1, dark ? 0xFF475063 : 0xFFC5CBD6);
            LayerDrawable thumbOff = new LayerDrawable(new Drawable[]{spacerOff, thumbOffCore});
            thumbOff.setLayerInset(1, inset, inset, inset, inset);

            StateListDrawable thumb = new StateListDrawable();
            thumb.addState(new int[]{android.R.attr.state_checked}, thumbOn);
            thumb.addState(new int[]{}, thumbOff);

            if (Build.VERSION.SDK_INT >= 21) {
                sw.setShowText(false);
            }
            sw.setTextOn("");
            sw.setTextOff("");
            if (Build.VERSION.SDK_INT >= 23) {
                sw.setTrackTintList(null);
                sw.setThumbTintList(null);
                sw.setForeground(null);
            }
            sw.setBackground(null);
            sw.setTrackDrawable(track);
            sw.setThumbDrawable(thumb);
            sw.setSwitchMinWidth(trackW);
        } catch (Throwable ignored) {
        }
    }
}
