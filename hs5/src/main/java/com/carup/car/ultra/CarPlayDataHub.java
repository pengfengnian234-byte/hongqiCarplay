package com.carup.car.ultra;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * CarPlay 数据全局单例——一份原始信号，一处解析，多处渲染。
 *
 * 数据流（单向）：
 *   Iap2Session.recv 0x5201/0x5202 → FawNavigationBridge → submit() → 解析 → Snapshot → 渲染
 *   Iap2Session.recv 0x5001 → QisiMediaBridge → submitMedia() → Snapshot → 渲染
 *
 * 渲染消费者：P2/P3 导航页 / P5 娱乐页 / 皮肤页导航区
 */
public final class CarPlayDataHub {
    private static final String TAG = "CARUP-CPHUB";
    private static final long MAX_AGE_MS = 30000; // 导航数据容忍 30s 无更新

    private static volatile CarPlayDataHub sInstance;
    private static final Object LOCK = new Object();

    public static CarPlayDataHub get() {
        if (sInstance == null) {
            synchronized (LOCK) {
                if (sInstance == null) sInstance = new CarPlayDataHub();
            }
        }
        return sInstance;
    }

    private CarPlayDataHub() { }

    // ================= 不可变快照 =================

    /** 导航快照。 */
    public static final class NavSnapshot {
        public final long ts;
        public final boolean active;
        public final String road;          // 当前路名（0x5201 参数 3，参照实现 o20.d）
        public final String nextRoad;      // 下一路名（0x5202 afterRoadName||description，参照实现 n20.c/d）
        public final int maneuverType;    // Apple maneuver type（渲染层映射）
        public final int distanceMeters;  // 距下一动作
        public final long remainingMeters;
        public final long remainingSeconds;
        public final long arrivalEpoch;

        NavSnapshot(long ts, boolean active, String road, String nextRoad, int maneuver,
                    int dist, long remM, long remS, long arrival) {
            this.ts = ts; this.active = active;
            this.road = road != null ? road : "";
            this.nextRoad = nextRoad != null ? nextRoad : "";
            this.maneuverType = maneuver;
            this.distanceMeters = dist;
            this.remainingMeters = remM;
            this.remainingSeconds = remS;
            this.arrivalEpoch = arrival;
        }

        public boolean fresh() { return SystemClock.elapsedRealtime() - ts < MAX_AGE_MS; }

        public String distanceText() {
            if (distanceMeters < 0) return "";
            return distanceMeters >= 1000
                    ? String.format(java.util.Locale.US, "%.1f公里", distanceMeters / 1000f)
                    : distanceMeters + "米";
        }

        public String timeText() {
            if (remainingSeconds <= 0) return "";
            long sec = remainingSeconds;
            return sec >= 3600
                    ? String.format(java.util.Locale.US, "%d小时%d分", sec / 3600, (sec % 3600) / 60)
                    : String.format(java.util.Locale.US, "%d分钟", sec / 60);
        }

        public String remainingText() {
            if (remainingMeters <= 0) return "";
            return String.format(java.util.Locale.US, "%.1fkm", remainingMeters / 1000f);
        }
    }

    /** 媒体快照。 */
    public static final class MediaSnapshot {
        public final long ts;
        public final String title;
        public final String artist;
        public final String appName;
        public final boolean playing;

        MediaSnapshot(long ts, String title, String artist, String app, boolean playing) {
            this.ts = ts;
            this.title = title != null ? title : "";
            this.artist = artist != null ? artist : "";
            this.appName = app != null ? app : "";
            this.playing = playing;
        }
    }

    // ================= 监听器 =================

    public interface NavListener { void onNavUpdate(NavSnapshot s); }
    public interface MediaListener { void onMediaUpdate(MediaSnapshot s); }

    private final List<NavListener> navListeners = new CopyOnWriteArrayList<>();
    private final List<MediaListener> mediaListeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile NavSnapshot navSnapshot;
    private volatile MediaSnapshot mediaSnapshot;

    // ================= 唯一写入入口（导航） =================

    /**
     * FawNavigationBridge.processFrame 解析完 0x5201/0x5202 后调用。
     * 传入 BydHudRouteState 实例，本方法做反射读取+构建快照+分发。
     */
    public void submitNav(Object routeState) {
        if (routeState == null) return;
        try {
            Class<?> rc = routeState.getClass();
            boolean active = rc.getField("routeActive").getBoolean(routeState);
            if (!active) {
                NavSnapshot snap = new NavSnapshot(
                        SystemClock.elapsedRealtime(), false, "", "", -1, -1, -1, -1, -1);
                navSnapshot = snap;
                dispatchNav(snap);
                return;
            }

            Object road = rc.getField("currentRoad").get(routeState);
            Object nextRoadObj = null;
            try {
                nextRoadObj = rc.getField("navNextRoad").get(routeState);
            } catch (Throwable ignored) {
            }
            int dist = rc.getField("distanceMeters").getInt(routeState);
            Object remM = rc.getField("remainingMeters").get(routeState);
            Object remS = rc.getField("remainingSeconds").get(routeState);
            Object arrival = rc.getField("arrivalEpochSeconds").get(routeState);

            // 转向（从 current() 的 BydHudGuidance 读取 maneuver type）
            // 参照实现 o20.b() 用的是 0x5202 第 3 号参数（Apple 原始类型），
            // BydHudGuidance.maneuver 是再映射后的 BYD 码，不能用。
            int maneuver = -1;
            try {
                Object guidance = rc.getMethod("current").invoke(routeState);
                if (guidance != null) {
                    try {
                        maneuver = guidance.getClass().getField("rawAppleType").getInt(guidance);
                    } catch (NoSuchFieldException ignored) {
                    }
                    if (maneuver < 0) {
                        maneuver = guidance.getClass().getField("maneuver").getInt(guidance);
                    }
                }
            } catch (Throwable ignored) { }

            NavSnapshot snap = new NavSnapshot(
                    SystemClock.elapsedRealtime(), true,
                    road instanceof String ? (String) road : "",
                    nextRoadObj instanceof String ? (String) nextRoadObj : "",
                    maneuver, dist,
                    remM instanceof Number ? ((Number) remM).longValue() : -1,
                    remS instanceof Number ? ((Number) remS).longValue() : -1,
                    arrival instanceof Number ? ((Number) arrival).longValue() : -1);
            navSnapshot = snap;
            dispatchNav(snap);
        } catch (Throwable t) {
            Log.w(TAG, "submitNav fail: " + t.getClass().getSimpleName());
        }
    }

    // ================= 唯一写入入口（媒体） =================

    /** QisiMediaBridge.processNowPlaying 解析完 0x5001 后调用。 */
    public void submitMedia(String title, String artist, String appName,
                            boolean playing) {
        MediaSnapshot snap = new MediaSnapshot(
                SystemClock.elapsedRealtime(), title, artist, appName, playing);
        mediaSnapshot = snap;
        main.post(() -> {
            for (MediaListener l : mediaListeners) {
                try { l.onMediaUpdate(snap); } catch (Throwable ignored) { }
            }
        });
    }

    // ================= 渲染层读取 =================

    public NavSnapshot nav() { return navSnapshot; }
    public MediaSnapshot media() { return mediaSnapshot; }

    // ================= 订阅 =================

    public void subscribeNav(NavListener l) {
        if (l != null && !navListeners.contains(l)) navListeners.add(l);
    }
    public void unsubscribeNav(NavListener l) { navListeners.remove(l); }
    public void subscribeMedia(MediaListener l) {
        if (l != null && !mediaListeners.contains(l)) mediaListeners.add(l);
    }
    public void unsubscribeMedia(MediaListener l) { mediaListeners.remove(l); }

    private void dispatchNav(NavSnapshot snap) {
        main.post(() -> {
            for (NavListener l : navListeners) {
                try { l.onNavUpdate(snap); } catch (Throwable ignored) { }
            }
        });
    }
}
