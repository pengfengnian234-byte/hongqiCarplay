package com.carup.car.ultra;

import com.carup.car.ultra.merchant.MerchantNavRoute;
import com.shilapi.xcertplay.hud.HudLaneGuidance;

/** CarPlayDataHub 导航快照到源码版参照实现导航模型的映射。 */
public final class MerchantRouteBridge {
    private MerchantRouteBridge() { }

    /** Apple maneuver 类型 → 参照实现 maneuverClass，映射按 22hs5 o20.b() 保留。 */
    static int maneuverClass(int type) {
        switch (type) {
            case 0: return 9;
            case 1: case 20: case 22: case 52: return 2;
            case 2: case 21: case 23: case 53: return 3;
            case 3: case 5: case 8: case 9: case 15: case 16: case 17: case 51: return 9;
            case 11: return 0;
            case 4: case 18: case 19: case 26: return 8;
            case 6: return 11;
            case 7: return 12;
            case 13: return 4;
            case 14: return 5;
            case 10: case 12: case 24: case 25: case 27: return 10;
            case 49: return 13;
            case 50: return 14;
            case 47: return 2;
            case 48: return 3;
            default: return type >= 28 && type < 47 ? 12 : 0;
        }
    }

    public static MerchantNavRoute buildRoute(CarPlayDataHub.NavSnapshot nav,
                                               HudLaneGuidance lane, int roundaboutExit) {
        if (nav == null || !nav.active) return null;
        String currentRoad = nav.road == null ? "" : nav.road;
        String nextRoad = nav.nextRoad == null || nav.nextRoad.isEmpty() ? null : nav.nextRoad;
        Integer remainingMeters = nav.remainingMeters >= 0
                ? Integer.valueOf((int) Math.min(nav.remainingMeters, Integer.MAX_VALUE)) : null;
        Long remainingSeconds = nav.remainingSeconds >= 0 ? Long.valueOf(nav.remainingSeconds) : null;
        return new MerchantNavRoute(true, maneuverClass(nav.maneuverType),
                Math.max(0, nav.distanceMeters), nextRoad, currentRoad,
                remainingMeters, remainingSeconds, currentRoad, roundaboutExit, lane,
                com.carup.car.cluster.FawNavigationBridge.currentTrafficLight());
    }

    public static void push(com.carup.car.ultra.merchant.MerchantNavOverlayView view,
                            MerchantNavRoute route, boolean mapVideoActive) {
        if (view == null) return;
        view.setRoute(route);
        view.setMapVideoActive(mapVideoActive);
    }
}
