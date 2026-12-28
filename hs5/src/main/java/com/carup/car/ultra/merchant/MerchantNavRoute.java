package com.carup.car.ultra.merchant;

import com.shilapi.xcertplay.hud.HudLaneGuidance;
import com.shilapi.xcertplay.hud.HudTrafficLight;

import java.util.Objects;

/** 参照实现 ze1 导航事件的强类型源码模型。 */
public final class MerchantNavRoute {
    public final boolean active;
    public final int maneuverClass;
    public final int distanceMeters;
    public final String nextRoadName;
    public final String fallbackRoadName;
    public final Integer routeRemainingMeters;
    public final Long routeRemainingSeconds;
    public final String currentRoadName;
    public final int roundaboutExit;
    public final HudLaneGuidance lanes;
    public final HudTrafficLight trafficLight;

    public MerchantNavRoute(boolean active, int maneuverClass, int distanceMeters,
                            String nextRoadName, String fallbackRoadName,
                            Integer routeRemainingMeters, Long routeRemainingSeconds,
                            String currentRoadName, int roundaboutExit,
                            HudLaneGuidance lanes, HudTrafficLight trafficLight) {
        this.active = active;
        this.maneuverClass = maneuverClass;
        this.distanceMeters = Math.max(0, distanceMeters);
        this.nextRoadName = nextRoadName;
        this.fallbackRoadName = fallbackRoadName;
        this.routeRemainingMeters = routeRemainingMeters;
        this.routeRemainingSeconds = routeRemainingSeconds;
        this.currentRoadName = currentRoadName;
        this.roundaboutExit = roundaboutExit;
        this.lanes = lanes;
        this.trafficLight = trafficLight;
    }

    public String displayRoadName() {
        if (nextRoadName != null) return nextRoadName;
        return fallbackRoadName != null ? fallbackRoadName
                : currentRoadName == null ? "" : currentRoadName;
    }

    @Override public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof MerchantNavRoute)) return false;
        MerchantNavRoute other = (MerchantNavRoute) obj;
        return active == other.active && maneuverClass == other.maneuverClass
                && distanceMeters == other.distanceMeters && roundaboutExit == other.roundaboutExit
                && Objects.equals(nextRoadName, other.nextRoadName)
                && Objects.equals(fallbackRoadName, other.fallbackRoadName)
                && Objects.equals(routeRemainingMeters, other.routeRemainingMeters)
                && Objects.equals(routeRemainingSeconds, other.routeRemainingSeconds)
                && Objects.equals(currentRoadName, other.currentRoadName)
                && Objects.equals(lanes, other.lanes) && Objects.equals(trafficLight, other.trafficLight);
    }

    @Override public int hashCode() {
        return Objects.hash(active, maneuverClass, distanceMeters, nextRoadName, fallbackRoadName,
                routeRemainingMeters, routeRemainingSeconds, currentRoadName, roundaboutExit, lanes, trafficLight);
    }
}
