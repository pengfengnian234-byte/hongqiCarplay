package com.shilapi.xcertplay.hud;

/**
 * Mapped HUD guidance snapshot consumed by FAW / Qisi cluster bridges.
 */
public final class BydHudGuidance {
    public final int distanceMeters;
    public final int maneuver;
    public final int gaode;
    public final String road;
    public final Long arrivalEpochSeconds;
    public final int rawAppleType;
    public final int roundaboutExit;

    public BydHudGuidance(
            int distanceMeters,
            int maneuver,
            int gaode,
            String road,
            Long arrivalEpochSeconds) {
        this(distanceMeters, maneuver, gaode, road, arrivalEpochSeconds, -1, 0);
    }

    public BydHudGuidance(
            int distanceMeters,
            int maneuver,
            int gaode,
            String road,
            Long arrivalEpochSeconds,
            int rawAppleType,
            int roundaboutExit) {
        this.distanceMeters = distanceMeters;
        this.maneuver = maneuver;
        this.gaode = gaode;
        this.road = road != null ? road : "";
        this.arrivalEpochSeconds = arrivalEpochSeconds;
        this.rawAppleType = rawAppleType;
        this.roundaboutExit = Math.max(0, roundaboutExit);
    }
}
