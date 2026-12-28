package com.carup.car.ultra.nativecore;

import android.util.Log;

import com.carup.car.ultra.UltraRpmRange;
import com.shilapi.xcertplay.airplay.ultra.LiviUltraNative;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ultra 原生会话：对应样本 v50 的 create/call/dashboard/destroy 生命周期。
 *
 * 配置字段与样本 v50 构造器一致（bplist 交给 UltraBplist）：
 * version/buildDate/climate/vehicleGauges/rpmMax/rpmRedline/electric/images/
 * vehicleSettings/dark/panel/zone1/zone2/variant/clusterDisplay/centerDisplay/
 * centerLayout/layout。
 *
 * 仅本地自用测试与后续移植；线程安全：handle 操作加锁，与样本 v50 的
 * synchronized 语义一致。
 */
public final class UltraNativeSession implements AutoCloseable {
    private long handle;
    /** 最近一次 call/dashboard 失败原因（供探测页展示），成功后清空。 */
    public volatile String lastError;
    /** 最近一次 create 失败原因。 */
    public static volatile String lastCreateError;
    /**
     * 最近一次 create* 是否被本地校验拒绝（转速范围不变量，UltraRpmRange.rangeError）。
     * 与 {@link #lastCreateError} 同生命周期：三个 create 入口开头复位，{@link #rejectRpmRange} 置真。
     * 被本地校验拒掉时 native 根本没被调用，再回退 createMerchant / createEmpty 只是把同一份非法配置换成一份
     * 空配置，校验被架空；参照实现是中止整个会话重建（CarPlayHostActivity，字节码 9145-9150）。
     */
    public static volatile boolean lastCreateRejected;

    private static final String TAG = "CARUP-ULTRA";

    /**
     * 参照实现 Ultra 配置对象 o50 的构造不变量（o50.java:33-36）。范围不合法时记原因、打日志、
     * 不创建 native 会话；调用方（UltraEapBridge）照常继续 CarPlay 会话。返回 true 表示已拒绝。
     */
    private static boolean rejectRpmRange(Map<String, Object> config) {
        String error = UltraRpmRange.rangeError(config);
        if (error == null) {
            return false;
        }
        lastCreateError = "rpm range invalid, native session not created: " + error;
        lastCreateRejected = true;
        Log.w(TAG, lastCreateError);
        return true;
    }

    private UltraNativeSession(long handle) {
        this.handle = handle;
    }

    /** 空配置基线会话（C2.2 已验证可用路径）。 */
    public static UltraNativeSession createEmpty() {
        lastCreateError = null;
        lastCreateRejected = false;
        if (!LiviUltraNative.isNativeAvailable()) {
            lastCreateError = "native library unavailable";
            return null;
        }
        try {
            long h = LiviUltraNative.create(UltraBplist.encode(
                    new LinkedHashMap<String, Object>()));
            return h != 0L ? new UltraNativeSession(h) : null;
        } catch (Throwable failure) {
            lastCreateError = failure.getClass().getSimpleName()
                    + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
            return null;
        }
    }

    /** 任意配置直接创建（字段二分定位用）。 */
    public static UltraNativeSession createFrom(Map<String, Object> config) {
        lastCreateError = null;
        lastCreateRejected = false;
        if (rejectRpmRange(config)) {
            return null;
        }
        if (!LiviUltraNative.isNativeAvailable()) {
            lastCreateError = "native library unavailable";
            return null;
        }
        try {
            long h = LiviUltraNative.create(UltraBplist.encode(config));
            return h != 0L ? new UltraNativeSession(h) : null;
        } catch (Throwable failure) {
            lastCreateError = failure.getClass().getSimpleName()
                    + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
            return null;
        }
    }

    /**
     * 完整配置会话创建（优先使用 UltraBplist，经 MerchantUi 兼容桥兜底）。
     */
    public static UltraNativeSession createMerchant(android.content.Context context,
                                                    Map<String, Object> config) {
        lastCreateError = null;
        lastCreateRejected = false;
        if (rejectRpmRange(config)) {
            return null;
        }
        if (!LiviUltraNative.isNativeAvailable()) {
            lastCreateError = "native library unavailable";
            return null;
        }
        try {
            byte[] encoded = com.carup.car.ultra.MerchantUi.encodeBplist(context, config);
            if (encoded == null) {
                lastCreateError = "merchant encoder unavailable";
                return null;
            }
            long h = LiviUltraNative.create(encoded);
            if (h == 0L) {
                lastCreateError = "native rejected merchant-encoded config";
                return null;
            }
            return new UltraNativeSession(h);
        } catch (Throwable failure) {
            lastCreateError = failure.getClass().getSimpleName()
                    + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
            return null;
        }
    }

    /** 按样本 v50 的配置格式创建会话；失败返回 null。 */
    public static UltraNativeSession create(boolean dark,
                                            int rpmMax,
                                            int rpmRedline,
                                            boolean electric,
                                            String variant,
                                            String clusterDisplayId,
                                            String centerDisplayId,
                                            String layoutId,
                                            String paletteId) {
        lastCreateRejected = false;
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("version", 1);
        config.put("buildDate", "HS5 MI8 Ultra");
        config.put("climate", Boolean.TRUE);
        config.put("vehicleGauges", Boolean.TRUE);
        config.put("rpmMax", rpmMax);
        config.put("rpmRedline", rpmRedline);
        config.put("electric", electric);
        config.put("images", new LinkedHashMap<String, Object>());
        config.put("vehicleSettings", new LinkedHashMap<String, Object>());
        config.put("dark", dark);
        // clusterInstruments=true 分支：panel/zone 占位（样本默认 panel id 见 v50）
        config.put("panel", "b7e6c5a0-3333-4000-8000-000000000003-panel");
        config.put("zone1", "");
        config.put("zone2", "");
        config.put("variant", variant);
        config.put("clusterDisplay", clusterDisplayId);
        config.put("centerDisplay", centerDisplayId);
        Map<String, Object> centerLayout = new LinkedHashMap<>();
        centerLayout.put("id", "");
        centerLayout.put("palette", "");
        centerLayout.put("active", Boolean.FALSE);
        config.put("centerLayout", centerLayout);
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("id", layoutId);
        layout.put("palette", paletteId);
        layout.put("active", Boolean.TRUE);
        config.put("layout", layout);
        if (rejectRpmRange(config)) {
            return null;
        }
        if (!LiviUltraNative.isNativeAvailable()) {
            lastCreateError = "native library unavailable";
            return null;
        }
        try {
            long h = LiviUltraNative.create(UltraBplist.encode(config));
            return h != 0L ? new UltraNativeSession(h) : null;
        } catch (Throwable failure) {
            lastCreateError = failure.getClass().getSimpleName()
                    + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
            return null;
        }
    }

    public boolean alive() {
        return handle != 0L && LiviUltraNative.isNativeAvailable();
    }

    /** 发送请求并解析回包；会话已关闭或失败返回 null。 */
    public synchronized Map<String, Object> call(Map<String, Object> request) {
        long h = handle;
        if (h == 0L || !LiviUltraNative.isNativeAvailable()) {
            lastError = h == 0L ? "session closed" : "native library unavailable";
            return null;
        }
        try {
            byte[] reply = LiviUltraNative.call(h, UltraBplist.encode(request));
            if (reply == null) {
                lastError = "call returned null";
                return null;
            }
            Object parsed = UltraBplist.parse(reply);
            if (parsed instanceof Map) {
                lastError = null;
                return (Map<String, Object>) parsed;
            }
            lastError = "reply not a map: " + parsed.getClass().getSimpleName();
            return null;
        } catch (Throwable failure) {
            lastError = failure.getClass().getSimpleName()
                    + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
            return null;
        }
    }

    /** 仪表几何：对应样本 g32.G(max, step, rpm, redline)。 */
    public synchronized Map<String, Object> dashboard(int max, int step, boolean rpm, int redline) {
        long h = handle;
        if (h == 0L || !LiviUltraNative.isNativeAvailable()) {
            return null;
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("max", max);
        request.put("step", step);
        request.put("rpm", rpm);
        request.put("redline", redline);
        try {
            byte[] reply = LiviUltraNative.dashboard(UltraBplist.encode(request));
            if (reply == null) {
                lastError = "dashboard returned null";
                return null;
            }
            Object parsed = UltraBplist.parse(reply);
            if (parsed instanceof Map) {
                lastError = null;
                return (Map<String, Object>) parsed;
            }
            lastError = "dashboard reply not a map: " + parsed.getClass().getSimpleName();
            return null;
        } catch (Throwable failure) {
            lastError = failure.getClass().getSimpleName()
                    + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
            return null;
        }
    }

    /** 任意键值直接发 dashboard（实验输入用）。 */
    public synchronized Map<String, Object> dashboardRaw(Map<String, Object> request) {
        long h = handle;
        if (h == 0L || !LiviUltraNative.isNativeAvailable()) {
            lastError = h == 0L ? "session closed" : "native library unavailable";
            return null;
        }
        try {
            byte[] reply = LiviUltraNative.dashboard(UltraBplist.encode(request));
            if (reply == null) {
                lastError = "dashboard returned null";
                return null;
            }
            Object parsed = UltraBplist.parse(reply);
            if (parsed instanceof Map) {
                lastError = null;
                return (Map<String, Object>) parsed;
            }
            lastError = "dashboard reply not a map: " + parsed.getClass().getSimpleName();
            return null;
        } catch (Throwable failure) {
            lastError = failure.getClass().getSimpleName()
                    + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
            return null;
        }
    }

    @Override
    public synchronized void close() {
        long h = handle;
        handle = 0L;
        if (h != 0L && LiviUltraNative.isNativeAvailable()) {
            try {
                LiviUltraNative.destroy(h);
            } catch (Throwable ignored) {
            }
        }
    }
}
