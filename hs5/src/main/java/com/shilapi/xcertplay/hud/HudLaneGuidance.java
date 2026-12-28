package com.shilapi.xcertplay.hud;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Lane guidance group from iAP2 `0x5204` (aligned with 22hs5play `ye1.java`).
 */
public final class HudLaneGuidance {
    public final int index;
    public final List<HudLane> lanes;
    public final String description;

    public HudLaneGuidance(int index, List<HudLane> lanes, String description) {
        this.index = index;
        this.lanes = lanes == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(lanes));
        this.description = description;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof HudLaneGuidance)) return false;
        HudLaneGuidance other = (HudLaneGuidance) obj;
        return index == other.index
                && Objects.equals(lanes, other.lanes)
                && Objects.equals(description, other.description);
    }

    @Override
    public int hashCode() {
        return Objects.hash(index, lanes, description);
    }

    @Override
    public String toString() {
        return "HudLaneGuidance(index=" + index + ", lanes=" + lanes
                + ", description=" + description + ")";
    }
}
