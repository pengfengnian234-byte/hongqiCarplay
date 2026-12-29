package com.carup.car.hs5;

import android.view.Surface;

import java.net.Inet4Address;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared runtime state and callbacks between :hs5 services/guards and the v2 CarPlay host.
 */
public final class Hs5SessionState {

    public interface HostCallbacks {
        void onRestartCarPlay(String reason);
        void onShutdownCarPlay(String reason);
        void onRefreshAppearance();
        void onWheelSiriRequested(boolean down);
        void onWheelMediaKey(int keyCode);
        default void onClusterSurfaceChanged(Surface surface) {}
        default void onExitToHeadUnit(String reason) {}
    }

    public interface ShutdownFallback {
        void onShutdown(String reason);
    }

    public static final class BonjourAnnouncement {
        public final String instanceName;
        public final String serviceType;
        public final String hostName;
        public final int port;
        public final Inet4Address ipv4;
        public final Map<String, String> txtRecords;

        public BonjourAnnouncement(String instanceName, String serviceType, String hostName,
                                   int port, Inet4Address ipv4, Map<String, String> txtRecords) {
            this.instanceName = instanceName;
            this.serviceType = serviceType;
            this.hostName = hostName;
            this.port = port;
            this.ipv4 = ipv4;
            this.txtRecords = txtRecords == null
                    ? Collections.<String, String>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(txtRecords));
        }
    }

    private static volatile boolean sessionStored;
    private static volatile boolean sessionActive;
    private static volatile boolean connecting;
    private static volatile boolean wiredActive;
    private static volatile boolean userStopped;
    private static volatile boolean backgroundPaused;
    private static volatile HostCallbacks callbacks;
    private static volatile ShutdownFallback backgroundShutdownFallback;
    private static volatile BonjourAnnouncement bonjourAnnouncement;
    private static volatile Surface clusterPresentationSurface;

    private Hs5SessionState() {
    }

    public static void setSessionStored(boolean stored) {
        sessionStored = stored;
    }

    public static boolean hasSession() {
        return sessionStored || sessionActive;
    }

    public static void setSessionActive(boolean active) {
        sessionActive = active;
    }

    public static boolean isSessionActive() {
        return sessionActive;
    }

    public static void setConnecting(boolean value) {
        connecting = value;
    }

    public static boolean isConnecting() {
        return connecting;
    }

    public static void setWiredActive(boolean wired) {
        wiredActive = wired;
    }

    public static boolean isWiredActive() {
        return wiredActive;
    }

    public static void setUserStopped(boolean stopped) {
        userStopped = stopped;
    }

    public static boolean isUserStopped() {
        return userStopped;
    }

    public static void setBackgroundPaused(boolean paused) {
        backgroundPaused = paused;
    }

    public static boolean isBackgroundPaused() {
        return backgroundPaused;
    }

    public static void setHostCallbacks(HostCallbacks cb) {
        callbacks = cb;
    }

    public static HostCallbacks getHostCallbacks() {
        return callbacks;
    }

    public static void setBackgroundShutdownFallback(ShutdownFallback fallback) {
        backgroundShutdownFallback = fallback;
    }

    public static void setBonjourAnnouncement(BonjourAnnouncement announcement) {
        bonjourAnnouncement = announcement;
    }

    public static BonjourAnnouncement getBonjourAnnouncement() {
        return bonjourAnnouncement;
    }

    public static void requestRestart(String reason) {
        HostCallbacks cb = callbacks;
        if (cb != null) {
            cb.onRestartCarPlay(reason);
        }
    }

    public static void requestShutdown(String reason) {
        HostCallbacks cb = callbacks;
        if (cb != null) {
            cb.onShutdownCarPlay(reason);
            return;
        }
        ShutdownFallback fallback = backgroundShutdownFallback;
        if (fallback != null) {
            fallback.onShutdown(reason);
        }
    }

    public static void requestRefreshAppearance() {
        HostCallbacks cb = callbacks;
        if (cb != null) {
            cb.onRefreshAppearance();
        }
    }

    public static void dispatchSiri(boolean down) {
        HostCallbacks cb = callbacks;
        if (cb != null) {
            cb.onWheelSiriRequested(down);
        }
    }

    public static void dispatchMediaKey(int keyCode) {
        HostCallbacks cb = callbacks;
        if (cb != null) {
            cb.onWheelMediaKey(keyCode);
        }
    }

    public static boolean requestExitToHeadUnit(String reason) {
        HostCallbacks cb = callbacks;
        if (cb != null) {
            cb.onExitToHeadUnit(reason);
            return true;
        }
        return false;
    }

    /** 111 流是否正在推（参照实现 F3.contains(111) 的等价物）。 */
    private static volatile boolean clusterStreamActive;
    private static volatile ClusterStreamListener clusterStreamListener;

    /** 111 流状态变化监听（仪表 Presentation 用它即时显隐，不等周期 tick）。 */
    public interface ClusterStreamListener {
        void onClusterStreamActiveChanged(boolean active);
    }

    public static void setClusterStreamListener(ClusterStreamListener listener) {
        clusterStreamListener = listener;
    }

    public static void setClusterStreamActive(boolean active) {
        boolean changed = clusterStreamActive != active;
        clusterStreamActive = active;
        ClusterStreamListener l = clusterStreamListener;
        if (changed && l != null) {
            l.onClusterStreamActiveChanged(active);
        }
    }

    public static boolean isClusterStreamActive() {
        return clusterStreamActive;
    }

    public static void setClusterPresentationSurface(Surface surface) {
        clusterPresentationSurface = surface;
        HostCallbacks cb = callbacks;
        if (cb != null) {
            cb.onClusterSurfaceChanged(surface);
        }
    }

    public static Surface getClusterPresentationSurface() {
        return clusterPresentationSurface;
    }
}
