package com.shilapi.xcertplay.hud;

import java.util.Objects;

/**
 * Traffic light observation model with bounded freshness window (aligned with 22hs5play `ef1.java`).
 */
public final class HudTrafficLight {

    public enum Color {
        RED,
        YELLOW,
        GREEN
    }

    public final Color color;
    public final Integer remainingSeconds;
    public final long observedAtMillis;
    public final long validForMillis;

    public HudTrafficLight(Color color, Integer remainingSeconds, long observedAtMillis, long validForMillis) {
        this.color = Objects.requireNonNull(color, "color");
        this.remainingSeconds = remainingSeconds;
        this.observedAtMillis = observedAtMillis;
        this.validForMillis = validForMillis;
    }

    public boolean isFresh(long nowMillis) {
        if (observedAtMillis < 0L || nowMillis < observedAtMillis) {
            return false;
        }
        long clampedValid = Math.max(0L, Math.min(5_000L, validForMillis));
        if (nowMillis - observedAtMillis > clampedValid) {
            return false;
        }
        return remainingSeconds == null
                || (remainingSeconds.intValue() >= 0 && remainingSeconds.intValue() <= 300);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof HudTrafficLight)) return false;
        HudTrafficLight other = (HudTrafficLight) obj;
        return color == other.color
                && Objects.equals(remainingSeconds, other.remainingSeconds)
                && observedAtMillis == other.observedAtMillis
                && validForMillis == other.validForMillis;
    }

    @Override
    public int hashCode() {
        return Objects.hash(color, remainingSeconds, observedAtMillis, validForMillis);
    }

    @Override
    public String toString() {
        return "HudTrafficLight(color=" + color + ", remainingSeconds=" + remainingSeconds
                + ", observedAtMillis=" + observedAtMillis + ", validForMillis=" + validForMillis + ")";
    }
}
