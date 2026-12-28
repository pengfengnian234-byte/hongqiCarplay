package com.carup.car.wireless;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.util.Log;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * Alfus SmartAntenna TBOX 热点凭据源（反射版，参照实现 s33/rt3 同链复刻）。
 *
 * 反射链（参照实现 s33 实车在用，普通签名可达）：
 *   ServiceManager.getService("smart_antenna_service")
 *   → alfusos.smartantenna.ISmartAntennaService$Stub.asInterface(binder)
 *   → getHotspotConfig()  反射字段 ssid / pwd / encrypt（当前生效配置，改过也读到真值）
 *   → getTboxInfo()       反射字段 sn（SN 工厂算法原料）
 *
 * 凭据优先级（由 ApInfoBridge 编排，比参照实现更稳）：
 *   1. getHotspotConfig 实读（真值）
 *   2. 手动 diplay prefs（manual_hotspot_ssid，用户显式配置）
 *   3. SN 工厂算法：SSID="HONG QI"、密码=SN 后 8 位（仅出厂未改配置的车正确）
 *
 * 参照实现代码实证（ark_fixed.dex）：rt3.a() 用 ot3(2,"HONG QI",
 * cp3.s0(sn))，cp3.s0=substring(len-8)；SN 校验长度 8..64。
 *
 * 全部 Throwable 捕获：服务不存在 / SELinux 拒绝 / 字段缺失 → 返回 null 静默降级，
 * 绝不向调用方抛异常。
 */
public final class AlfusTboxCredentialSource {
    private static final String TAG = "CARUP-ALFUS-AP";
    private static final String SERVICE_NAME = "smart_antenna_service";
    private static final String STUB_CLASS = "alfusos.smartantenna.ISmartAntennaService$Stub";
    private static final String IFACE_CLASS = "alfusos.smartantenna.ISmartAntennaService";
    private static final String FACTORY_SSID = "HONG QI";

    private AlfusTboxCredentialSource() {
    }

    /** 实读结果（channel 恒 0：TBOX 无线信道号对 Android 侧不可知，参照实现同值）。 */
    public static final class Config {
        public final String ssid;
        public final String passphrase;
        public final int encrypt;

        Config(String ssid, String passphrase, int encrypt) {
            this.ssid = ssid;
            this.passphrase = passphrase;
            this.encrypt = encrypt;
        }
    }

    /**
     * 参照实现 s33 的 ut3：服务 binder 不存在。与「热点关闭」「配置未就绪」区分，
     * 由调用方显示 "OEM TBOX hotspot service is not ready"（rt3.e 的状态文案）。
     */
    public static class ServiceNotReadyException extends java.io.IOException {
        public ServiceNotReadyException(String message) { super(message); }
    }

    /** 参照实现 s33.a() 的 binder 前置检查：ServiceManager 里查不到该服务。 */
    private static boolean binderAvailable() {
        try {
            IBinder cached = cachedBinder;
            if (cached != null && cached.isBinderAlive()) {
                return true;
            }
            Class<?> sm = Class.forName("android.os.ServiceManager");
            java.lang.reflect.Method getService = sm.getMethod("getService", String.class);
            return getService.invoke(null, SERVICE_NAME) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 参照实现 s33.a()/b()/c() 语义：binder 缺失 → 抛 ServiceNotReadyException（向上传播成
     * "service is not ready" 状态）；调用异常 → 日志后返回 null（调用方按 false/null 处理）。
     */
    private static Object invokeService(String method) throws ServiceNotReadyException {
        if (!binderAvailable()) {
            throw new ServiceNotReadyException("OEM TBOX hotspot service is not ready");
        }
        try {
            Object iface = interfaceInstance();
            if (iface == null) {
                return null;
            }
            return invoke(iface, method);
        } catch (ServiceNotReadyException e) {
            throw e;
        } catch (Throwable t) {
            Log.i(TAG, method + " unavailable: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 参照实现 s33.b()：getHotspotStatus 0=false、1=true、其它→日志+false；
     * 服务未就绪抛 ServiceNotReadyException（参照实现 ut3 上抛）。
     */
    public static boolean isHotspotEnabledStrict() throws ServiceNotReadyException {
        Object status = invokeService("getHotspotStatus");
        if (Integer.valueOf(0).equals(status)) {
            return false;
        }
        if (Integer.valueOf(1).equals(status)) {
            return true;
        }
        Log.i(TAG, "OEM TBOX hotspot returned an unknown status");
        return false;
    }

    /**
     * 参照实现 s33.c()：getHotspotConfig 字段缺失/异常→日志+null（加密网络允许空密码，同参照实现）；
     * 服务未就绪抛 ServiceNotReadyException。
     */
    public static Config readConfigStrict() throws ServiceNotReadyException {
        Object cfg = invokeService("getHotspotConfig");
        if (cfg == null) {
            Log.i(TAG, "getHotspotConfig returned null");
            return null;
        }
        String ssid = stringField(cfg, "ssid");
        Integer encrypt = intField(cfg, "encrypt");
        Object pwdObj = null;
        try {
            pwdObj = cfg.getClass().getField("pwd").get(cfg);
            if (pwdObj != null && !(pwdObj instanceof String)) {
                Log.i(TAG, "OEM TBOX hotspot passphrase is unavailable");
                return null;
            }
        } catch (Throwable t) {
            Log.i(TAG, "cannot read configuration fields (" + t.getClass().getSimpleName() + ")");
            return null;
        }
        String pwd = pwdObj instanceof String ? (String) pwdObj : "";
        if (ssid == null || ssid.isEmpty() || ssid.indexOf('\0') >= 0
                || ssid.getBytes(StandardCharsets.UTF_8).length > 32) {
            Log.i(TAG, "OEM TBOX hotspot SSID is invalid");
            return null;
        }
        if (encrypt == null || (encrypt != 0 && encrypt != 1 && encrypt != 2)) {
            Log.i(TAG, "OEM TBOX hotspot encryption type is invalid");
            return null;
        }
        if (encrypt != 0 && (pwd.length() < 8 || pwd.length() > 63)) {
            Log.i(TAG, "OEM TBOX hotspot passphrase length is invalid");
            return null;
        }
        Log.i(TAG, "hotspot config read ok ssidLen=" + ssid.length()
                + " passLen=" + pwd.length() + " encrypt=" + encrypt);
        return new Config(ssid, pwd, encrypt);
    }

    /**
     * 参照实现 s33/l9（字节码 1132-1317）：读取 TBOX 已连接站点的 IPv4 地址（最多 16 个，去重清洗）。
     * 服务 binder 缺失抛 ServiceNotReadyException；其它异常记日志并返回空列表。
     */
    public static java.util.List<String> readStationAddresses() throws ServiceNotReadyException {
        Object raw = invokeService("getStationList");
        if (!(raw instanceof java.util.List)) {
            return java.util.Collections.emptyList();
        }
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (Object item : (java.util.List<?>) raw) {
            if (item == null) {
                continue;
            }
            String ip = stringField(item, "ipAddress");
            if (isValidStationIpv4(ip)) {
                out.add(ip.trim());
                if (out.size() >= 16) {
                    break;
                }
            }
        }
        return new java.util.ArrayList<>(out);
    }

    private static boolean isValidStationIpv4(String raw) {
        if (raw == null) {
            return false;
        }
        String ip = raw.trim();
        if (ip.isEmpty() || "0.0.0.0".equals(ip) || ip.startsWith("127.")) {
            return false;
        }
        String[] parts = ip.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        try {
            for (String part : parts) {
                if (part.isEmpty() || part.length() > 3) {
                    return false;
                }
                int octet = Integer.parseInt(part);
                if (octet < 0 || octet > 255) {
                    return false;
                }
            }
            return true;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    /**
     * 本机是否存在 TBOX（SmartAntenna）服务：ServiceManager 里能找到该 binder 才算存在。
     * 无 TBOX 硬件（平板/无 TBOX 车型）恒为 false —— TBOX 热点后端在这些环境必然失败。
     */
    public static boolean isTboxPresent() {
        try {
            return interfaceInstance() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Reads SmartAntenna TBOX hotspot enabled state (matching reference implementation s33.b() -> getHotspotStatus == 1).
     */
    public static boolean isHotspotEnabled() {
        try {
            Object iface = interfaceInstance();
            if (iface == null) {
                return false;
            }
            Object status = invoke(iface, "getHotspotStatus");
            return Integer.valueOf(1).equals(status);
        } catch (Throwable t) {
            Log.i(TAG, "getHotspotStatus unavailable: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * getHotspotConfig 实读（后台线程调用）。
     * @return ssid 非空且（密码合法或开放网络）的配置；不可达/不完整返回 null
     */
    public static Config readConfig() {
        try {
            Object iface = interfaceInstance();
            if (iface == null) {
                return null;
            }
            Object cfg = invoke(iface, "getHotspotConfig");
            if (cfg == null) {
                Log.i(TAG, "getHotspotConfig returned null");
                return null;
            }
            String ssid = stringField(cfg, "ssid");
            Integer encrypt = intField(cfg, "encrypt");
            String pwd = stringField(cfg, "pwd");
            if (ssid == null || ssid.trim().isEmpty() || encrypt == null) {
                Log.i(TAG, "hotspot config incomplete: ssid="
                        + (ssid == null ? "null" : "len" + ssid.length())
                        + " encrypt=" + encrypt);
                return null;
            }
            if (encrypt != 0 && (pwd == null || pwd.length() < 8 || pwd.length() > 63)) {
                // 加密网络但密码缺失/非法 → 配置不可用，交给 SN 算法/手动链
                Log.i(TAG, "hotspot config passphrase unusable (len="
                        + (pwd == null ? -1 : pwd.length()) + ")");
                return null;
            }
            Log.i(TAG, "hotspot config read ok ssidLen=" + ssid.length()
                    + " passLen=" + (pwd == null ? 0 : pwd.length())
                    + " encrypt=" + encrypt);
            return new Config(ssid, pwd == null ? "" : pwd, encrypt);
        } catch (Throwable t) {
            Log.i(TAG, "readConfig unavailable: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * SN 工厂算法凭据（后台线程调用）。
     * @return SSID="HONG QI"、密码=SN 后 8 位；SN 不可得/无效返回 null
     */
    public static Config factoryCredentials() {
        String sn = readCleanSn();
        if (sn == null) {
            return null;
        }
        String pwd = sn.substring(sn.length() - 8);
        Log.i(TAG, "factory credentials built (snLen=" + sn.length() + ")");
        return new Config(FACTORY_SSID, pwd, 2);
    }

    /** 参照实现 s33.d()：trim 后整串必须为 8..64 位 ASCII 字母数字。 */
    public static String readCleanSn() {
        try {
            Object iface = interfaceInstance();
            if (iface == null) {
                return null;
            }
            Object info = invoke(iface, "getTboxInfo");
            if (info == null) {
                Log.i(TAG, "getTboxInfo returned null");
                return null;
            }
            String rawSn = stringField(info, "sn");
            if (rawSn == null) {
                return null;
            }
            String sn = rawSn.trim();
            if (sn.length() < 8 || sn.length() > 64) {
                Log.i(TAG, "sn invalid after trim: rawLen=" + rawSn.length()
                        + " cleanLen=" + sn.length());
                return null;
            }
            for (int i = 0; i < sn.length(); i++) {
                char c = sn.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')
                        || (c >= 'a' && c <= 'z'))) {
                    Log.i(TAG, "sn contains non-alphanumeric characters");
                    return null;
                }
            }
            return sn;
        } catch (Throwable t) {
            Log.i(TAG, "readSn unavailable: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /** 手动配置是否已填写（diplay prefs，与设置 UI/AirPlayPersistence 同源）。 */
    public static boolean manualConfigured(Context context) {
        try {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences("diplay", Context.MODE_PRIVATE);
            String ssid = prefs.getString("manual_hotspot_ssid", null);
            return ssid != null && !ssid.trim().isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- 反射基础设施（参照实现 s33.a 同构） ----

    private static volatile Object cachedInterface;
    private static volatile IBinder cachedBinder;

    private static Object interfaceInstance() throws Exception {
        Object cached = cachedInterface;
        IBinder b = cachedBinder;
        if (cached != null && b != null && b.isBinderAlive()) {
            return cached;
        }
        cachedInterface = null;
        cachedBinder = null;
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Method getService = sm.getMethod("getService", String.class);
        IBinder binder = (IBinder) getService.invoke(null, SERVICE_NAME);
        if (binder == null) {
            Log.i(TAG, SERVICE_NAME + " not registered (not HS5/Alfus firmware)");
            return null;
        }
        Class<?> stub = Class.forName(STUB_CLASS);
        Method asInterface = stub.getMethod("asInterface", IBinder.class);
        Object iface = asInterface.invoke(null, binder);
        if (iface == null) {
            Log.i(TAG, "asInterface returned null");
            return null;
        }
        // 接口可达性预检：类存在即接口匹配（descriptor 由 binder 层保证）
        Class.forName(IFACE_CLASS);
        cachedBinder = binder;
        cachedInterface = iface;
        return iface;
    }

    private static Object invoke(Object iface, String method) throws Exception {
        try {
            return iface.getClass().getMethod(method).invoke(iface);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            if (ite.getCause() instanceof android.os.DeadObjectException) {
                cachedInterface = null;
                cachedBinder = null;
            }
            throw ite;
        }
    }

    private static String stringField(Object obj, String name) {
        try {
            Object v = obj.getClass().getField(name).get(obj);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Integer intField(Object obj, String name) {
        try {
            Object v = obj.getClass().getField(name).get(obj);
            return v instanceof Integer ? (Integer) v : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
