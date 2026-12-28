package com.shilapi.xcertplay.hud;

/**
 * Raw Apple CarPlay maneuver snapshot used by secondary cluster renderers.
 */
public final class BydAppleManeuver {
    public final int distanceMeters;
    public final int type;
    public final int drivingSide;
    public final String road;
    public final Long remainingSeconds;
    public final Long remainingMeters;
    public final Long arrivalEpochSeconds;

    public BydAppleManeuver(
            int distanceMeters,
            int type,
            int drivingSide,
            String road,
            Long remainingSeconds,
            Long remainingMeters,
            Long arrivalEpochSeconds) {
        this.distanceMeters = distanceMeters;
        this.type = type;
        this.drivingSide = drivingSide;
        this.road = road != null ? road : "";
        this.remainingSeconds = remainingSeconds;
        this.remainingMeters = remainingMeters;
        this.arrivalEpochSeconds = arrivalEpochSeconds;
    }
}
