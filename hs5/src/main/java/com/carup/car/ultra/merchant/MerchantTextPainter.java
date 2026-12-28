package com.carup.car.ultra.merchant;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.TextPaint;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** wo.w 的单行文字布局：单位缩小、fit、裁剪与溢出滚动。 */
public final class MerchantTextPainter {
    private static final Pattern NUMBER_AND_UNIT = Pattern.compile("^([0-9.]+)\\s*(.*)$");
    private final TextPaint mainPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint unitPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect bounds = new Rect();
    private boolean overflow;

    public float drawLine(Canvas canvas, String text, float x, float baseline, float maxWidth,
                          float textSize, int color, Paint.Align align) {
        return drawMerchantLine(canvas, text, x, baseline, maxWidth, textSize, color,
                0L, true, false, align);
    }

    /**
     * 按 wo.w 的参数语义绘制。fit=true 时整体缩到宽度内；否则按时间滚动。
     * numeric=true 时将开头数字与单位分开，单位字号为主文字的 0.68。
     */
    public float drawMerchantLine(Canvas canvas, String source, float x, float top, float maxWidth,
                                  float textSize, int color, long timeMillis, boolean fit,
                                  boolean numeric, Paint.Align align) {
        if (source == null || source.isEmpty() || maxWidth <= 0f) return 0f;
        String number = source;
        String unit = "";
        if (numeric) {
            Matcher matcher = NUMBER_AND_UNIT.matcher(source);
            if (matcher.matches()) {
                number = matcher.group(1);
                unit = matcher.group(2) == null ? "" : matcher.group(2);
            }
        }

        mainPaint.setColor(color);
        mainPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        mainPaint.setTextAlign(align == null ? Paint.Align.LEFT : align);
        mainPaint.setTextSize(textSize);
        adjustTextHeight(mainPaint, number, textSize);
        unitPaint.set(mainPaint);
        unitPaint.setTextSize(textSize * 0.68f);
        String unitForHeight = unit.isEmpty() ? "米" : unit;
        adjustTextHeight(unitPaint, unitForHeight, textSize * 0.68f);

        float gap = unit.isEmpty() ? 0f : 2f;
        float fullWidth = mainPaint.measureText(number)
                + (unit.isEmpty() ? 0f : unitPaint.measureText(unit) + gap);
        if (fit && fullWidth > maxWidth && fullWidth > 0f) {
            float ratio = maxWidth / fullWidth;
            mainPaint.setTextSize(mainPaint.getTextSize() * ratio);
            unitPaint.setTextSize(unitPaint.getTextSize() * ratio);
            fullWidth = maxWidth;
        }
        float extra = Math.max(0f, fullWidth - maxWidth);
        if (!fit && extra > 0f) overflow = true;
        long duration = marqueeDuration(extra);
        float offset = fit ? 0f : marqueeOffset(timeMillis, duration, extra);

        mainPaint.getTextBounds(number, 0, number.length(), bounds);
        float base = top + (textSize - bounds.height()) * 0.5f - bounds.top;
        int save = canvas.save();
        canvas.clipRect(x, top, x + maxWidth, top + textSize);
        float drawX = x - offset;
        canvas.drawText(number, drawX, base, mainPaint);
        if (!unit.isEmpty()) {
            float unitX = drawX + mainPaint.measureText(number) + gap;
            canvas.drawText(unit, unitX, base, unitPaint);
        }
        canvas.restoreToCount(save);
        return fit ? fullWidth : Math.min(fullWidth, maxWidth);
    }

    public boolean consumeOverflow() {
        boolean value = overflow;
        overflow = false;
        return value;
    }

    /** 参照实现 wo.w：j2 = max(1, (long)((extra/30)*1000 + 3000))。 */
    public static long marqueeDuration(float extra) {
        long d = (long) ((extra / 30.0f) * 1000.0f + 3000.0f);
        return d < 1L ? 1L : d;
    }

    /** 参照实现 wo.w：!fit 时 offset = min(extra, max(0, (max(0,t) % duration - 1500) / 1000 * 30))。 */
    public static float marqueeOffset(long timeMillis, long duration, float extra) {
        long j3 = (Math.max(0L, timeMillis) % duration) - 1500L;
        float f5 = (j3 < 0L ? 0L : j3) / 1000.0f * 30.0f;
        return f5 > extra ? extra : f5;
    }

    /** 参照实现 wo.w：fit && full > max 时整体缩小比例（否则 1）。 */
    public static float fitScale(float fullWidth, float maxWidth, boolean fit) {
        return fit && fullWidth > maxWidth ? maxWidth / fullWidth : 1f;
    }

    /** 参照实现 wo.w：单位字号 = 0.68 * size。 */
    public static float unitSize(float textSize) {
        return 0.68f * textSize;
    }

    /** 参照实现 wo.w 基线：(top + (size - bounds.height)/2) - bounds.top。 */
    public static float baseline(float top, float textSize, int boundsHeight, int boundsTop) {
        return top + (textSize - boundsHeight) / 2.0f - boundsTop;
    }

    private static void adjustTextHeight(TextPaint paint, String text, float targetHeight) {
        if (text == null || text.isEmpty()) return;
        Rect rect = new Rect();
        paint.getTextBounds(text, 0, text.length(), rect);
        if (rect.height() > 0) paint.setTextSize(paint.getTextSize() * targetHeight / rect.height());
    }
}
