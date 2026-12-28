package com.shilapi.xcertplay.hud;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Single lane geometry entry from iAP2 `0x5204` LaneGuidanceUpdate (aligned with 22hs5play `xe1.java`).
 */
public final class HudLane {
    public final int position;
    public final int status;
    public final List<Integer> angles;
    public final Integer highlightedAngle;

    public HudLane(int position, int status, List<Integer> angles, Integer highlightedAngle) {
        this.position = position;
        this.status = status;
        this.angles = angles == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(angles));
        this.highlightedAngle = highlightedAngle;
    }

    public boolean isHighlighted(int angle) {
        return status == 2
                && highlightedAngle != null
                && highlightedAngle.intValue() == angle
                && angle >= -180
                && angle <= 180;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof HudLane)) return false;
        HudLane other = (HudLane) obj;
        return position == other.position
                && status == other.status
                && Objects.equals(angles, other.angles)
                && Objects.equals(highlightedAngle, other.highlightedAngle);
    }

    @Override
    public int hashCode() {
        return Objects.hash(position, status, angles, highlightedAngle);
    }

    @Override
    public String toString() {
        return "HudLane(position=" + position + ", status=" + status
                + ", angles=" + angles + ", highlightedAngle=" + highlightedAngle + ")";
    }
}
