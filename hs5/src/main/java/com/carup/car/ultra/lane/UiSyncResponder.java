package com.carup.car.ultra.lane;

import android.os.SystemClock;
import android.util.Log;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * uiSync 通道应答机（ultra-lite UiSync.java + 22hs5play e50.java 安全状态机对齐）。
 *
 *  - 入站消息（信封、header、COMMAND 的格式与取值）在改动任何会话状态之前校验完，任何一处非法都让会话
 *    进入失败态，原因码 invalid_message_or_selection，不回帧（参照实现 r7.j + e50.java:380-383）；
 *  - 只消化 UiSyncProtocolException（参照实现 d50）与 IllegalArgumentException，其余异常上抛，
 *    由 VehicleLaneBridge 按 invalid_ui_wire 关闭连接（参照实现 z40.java:286-296）。
 */
final class UiSyncResponder implements VehicleLaneBridge.Handler {
    private static final String TAG = "CARUP-VS-LANE";

    static final long RESET = 0, RESET_COMPLETE = 1, COMMAND = 2, COMMAND_ACK = 3, VERSION = 2;
    static final long ALLOW_LAYOUT_CHANGE = 0x11, REQUEST_FOCUS = 0x08,
            START_LAYOUT_TRANSITION = 0x03, PALETTE_CHANGE = 0x10,
            APPEARANCE_PREFERENCE_CHANGE = 0x13;
    static final long LIGHT = 0, DARK = 1;
    static final int MAX_PENDING_ACKS = 32;
    static final long HANDSHAKE_TIMEOUT_MS = 5_000L;
    /** 参照实现 v6（字节码 290-315）：每条已写出 COMMAND 的 ack 期限为写出时刻 + 2000ms。 */
    static final long ACK_TIMEOUT_MS = 2_000L;
    static final int MAX_BODY_BYTES = 262_144;
    static final int MAX_DUPLICATE_CACHE_ENTRIES = 64;
    static final int MAX_DUPLICATE_CACHE_BYTES = 524_288;

    /** 参照实现 e50.java:36-46：单调时钟取 SystemClock.elapsedRealtime()；初值为负直接抛异常，不钳到 0。 */
    interface MonotonicClock {
        long now();
    }

    private static final MonotonicClock SYSTEM_CLOCK = new MonotonicClock() {
        @Override
        public long now() {
            return SystemClock.elapsedRealtime();
        }
    };

    private static final class CacheKey {
        final int phase;
        final long ssn;
        final long psn;

        CacheKey(int phase, long ssn, long psn) {
            this.phase = phase;
            this.ssn = ssn;
            this.psn = psn;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof CacheKey)) return false;
            CacheKey k = (CacheKey) o;
            return phase == k.phase && ssn == k.ssn && psn == k.psn;
        }

        @Override
        public int hashCode() {
            return Objects.hash(phase, ssn, psn);
        }
    }

    private static final class CachedReply {
        final byte[] sha256;
        final List<byte[]> frames;
        final int totalBytes;

        CachedReply(byte[] sha256, List<byte[]> frames, int totalBytes) {
            this.sha256 = sha256;
            this.frames = frames;
            this.totalBytes = totalBytes;
        }
    }

    static final class UiSyncProtocolException extends IllegalStateException {
        final String code;

        UiSyncProtocolException(String code) {
            super(code);
            this.code = code;
        }
    }

    /**
     * 参照实现 j50.b() 的逐条复刻：UI Sync 取值校验。任何违例都抛 IllegalArgumentException
     * （参照实现抛的是 l50 / yo0.u，同属 IllegalArgumentException，最终统一成 invalid_message_or_selection）。
     *
     * @param allowNullable  j50.a：真=信封 panel（允许 null、负整数、UUID）
     * @param rootDataIsBody j50.b：真=根字典的 data 键按包体上限 262144 算，其余 byte[] 上限 65536
     */
    static final class UiSyncValueGuard {
        private static final int MAX_DEPTH = 16;
        private static final long MAX_REFS = 16384L;
        private static final long MAX_BYTES = 4194304L;
        private static final int MAX_ITEMS = 1024;
        private static final int MAX_VALUE_BYTES = 65536;
        private static final int MAX_BODY_BYTES = 262144;

        private final boolean allowNullable;
        private final boolean rootDataIsBody;
        private final Map<Object, Boolean> active = new IdentityHashMap<Object, Boolean>();
        private long refs;
        private long bytes;

        private UiSyncValueGuard(boolean allowNullable, boolean rootDataIsBody) {
            this.allowNullable = allowNullable;
            this.rootDataIsBody = rootDataIsBody;
        }

        static void check(boolean allowNullable, boolean rootDataIsBody, Object root) {
            new UiSyncValueGuard(allowNullable, rootDataIsBody).visit(0, root, false);
        }

        /** 参照实现 j50.a()：每个值计 1 个引用，字节按展开后的占用计；先累计、后判超限。 */
        private void account(long byteCost) {
            refs = refs > MAX_REFS || 1L > MAX_REFS - refs ? MAX_REFS + 1 : refs + 1;
            bytes = bytes > MAX_BYTES || byteCost > MAX_BYTES - bytes ? MAX_BYTES + 1 : bytes + byteCost;
            if (refs > MAX_REFS) {
                throw new IllegalArgumentException("Value expanded-reference budget exceeded");
            }
            if (bytes > MAX_BYTES) {
                throw new IllegalArgumentException("Value expanded-byte budget exceeded");
            }
        }

        private void visit(int depth, Object v, boolean rootData) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("Value nesting exceeds the depth limit");
            }
            if (v == null) {
                if (!allowNullable) {
                    throw new IllegalArgumentException("Unsupported UI Sync plist null");
                }
                account(24L);
                return;
            }
            if (v instanceof Boolean || v instanceof Float || v instanceof Double) {
                account(24L);
                return;
            }
            if (v instanceof Byte || v instanceof Short || v instanceof Integer || v instanceof Long) {
                if (!allowNullable && ((Number) v).longValue() < 0L) {
                    throw new IllegalArgumentException(
                            "UI Sync plist integer must be a non-negative signed 64-bit integer");
                }
                account(24L);
                return;
            }
            if (v instanceof BigInteger) {
                BigInteger bigInteger = (BigInteger) v;
                if (bigInteger.bitLength() > 63 || (!allowNullable && bigInteger.signum() < 0)) {
                    throw new IllegalArgumentException("Value integer is out of range");
                }
                account(24L);
                return;
            }
            if (v instanceof java.util.UUID || v instanceof OpackCodec.Uuid) {
                if (!allowNullable) {
                    throw new IllegalArgumentException("Unsupported UI Sync plist UUID");
                }
                account(24L);
                return;
            }
            if (v instanceof String) {
                String s = (String) v;
                if (s.getBytes(StandardCharsets.UTF_8).length > MAX_VALUE_BYTES) {
                    throw new IllegalArgumentException("UI Sync value exceeds the byte limit");
                }
                account(((long) s.length()) * 2 + 40);
                return;
            }
            if (v instanceof byte[]) {
                byte[] arr = (byte[]) v;
                int limit = rootData ? MAX_BODY_BYTES : MAX_VALUE_BYTES;
                if (arr.length > limit) {
                    throw new IllegalArgumentException(rootData
                            ? "UI Sync body exceeds the byte limit" : "UI Sync value exceeds the byte limit");
                }
                account(arr.length + 16L);
                return;
            }
            if (v instanceof List) {
                if (active.put(v, Boolean.TRUE) != null) {
                    throw new IllegalArgumentException("Cyclic value container");
                }
                try {
                    List<?> list = (List<?>) v;
                    if (list.size() > MAX_ITEMS) {
                        throw new IllegalArgumentException("UI Sync container exceeds the item limit");
                    }
                    account(((long) list.size()) * 8 + 32);
                    for (Object item : list) {
                        visit(depth + 1, item, false);
                    }
                } finally {
                    active.remove(v);
                }
                return;
            }
            if (v instanceof Map) {
                if (active.put(v, Boolean.TRUE) != null) {
                    throw new IllegalArgumentException("Cyclic value container");
                }
                try {
                    Map<?, ?> map = (Map<?, ?>) v;
                    if (map.size() > MAX_ITEMS) {
                        throw new IllegalArgumentException("UI Sync container exceeds the item limit");
                    }
                    account(((long) map.size()) * 48 + 64);
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (!(entry.getKey() instanceof String)) {
                            throw new IllegalArgumentException("Value dictionary keys must be strings");
                        }
                        boolean isRootData = rootDataIsBody && depth == 0 && "data".equals(entry.getKey());
                        visit(depth + 1, entry.getKey(), false);
                        visit(depth + 1, entry.getValue(), isRootData);
                    }
                } finally {
                    active.remove(v);
                }
                return;
            }
            throw new IllegalArgumentException("Unsupported UI Sync value type");
        }
    }

    /** 主题布局：id/palette/zone（地图区）/component（地图组件）——MapsMedia 大块地图 */
    static final class Layout {
        final String name, id, palette, zone, component;
        final java.util.Set<String> palettes;

        Layout(String name, String id, String palette, String zone, String component) {
            this.name = name;
            this.id = id;
            this.palette = palette;
            this.zone = zone;
            this.component = component;
            java.util.Set<String> set = new java.util.LinkedHashSet<String>();
            if (palette != null && !palette.isEmpty()) set.add(palette);
            this.palettes = set;
        }

        Layout(String name, String id, String palette, java.util.Set<String> palettes,
               String zone, String component) {
            this.name = name;
            this.id = id;
            this.palette = palette;
            this.zone = zone;
            this.component = component;
            this.palettes = palettes == null ? new java.util.LinkedHashSet<String>() : palettes;
        }
    }

    /** 主题 44C9FA31EC 的仪表布局表（first=默认）；v289 默认请求 MapsMedia */
    static final Layout[] THEME_LAYOUTS = {
            new Layout("MapsMedia", "DB7C6944-5DFF-58DF-94E9-91006781FA93", "vibrant",
                    "1839387C-CF95-5D87-B686-7E8501ECE674", "2C9F5C1F-EA6C-51CA-9AAE-68DA4021DB00"),
            new Layout("Modular", "0D38B526-1271-575D-8A92-393A86B718F9", "blue",
                    "F0786093-7DEF-5F93-A171-2839E58C7EB4", "2B28C705-6563-5F11-8867-2AAEC2FC0555"),
            new Layout("DigiBand", "1B54747B-5609-52E0-A1DD-9CC8EF0B11BE", "starlight",
                    "0B64D0E5-D130-5269-A668-DBF46FEBB017", "E5F49B90-ADDE-5E2B-8995-66A7C2D0E92B"),
    };

    static Layout layout(String name) {
        if ("off".equals(name)) {
            return null;
        }
        for (Layout l : THEME_LAYOUTS) {
            if (l.name.equals(name)) {
                return l;
            }
        }
        return THEME_LAYOUTS[0];
    }

    /**
     * 协商得到的 UI Sync 布局表（参照实现 {@code b82.Y}：zb.java:62-103 在拿到主题元数据后一次性建好的不可变表，
     * 键是布局 id）。null = 当前没有可用表（没装主题、主题不合规或布局 id 重复）。
     */
    private static volatile Map<String, Layout> negotiatedLayouts;
    /** {@link #negotiatedLayouts} 对应的主题对象（按引用比较）；主题换了（重装 / 切换）就重建。 */
    private static volatile com.carup.car.ultra.UltraThemePackage.Theme negotiatedTheme;
    private static final Object LAYOUT_TABLE_LOCK = new Object();

    /**
     * 协商得到的布局表；null = 没有可用表。
     * <ul>
     *   <li>只认协商得到的表（参照实现 e50.java:148-194 只查 {@code this.a.Y}），不再回退到写死的
     *       {@link #THEME_LAYOUTS}——改前本机主题缺失或损坏时，v2 仍会接受那三个内置布局 id 及其配色；</li>
     *   <li>表按主题缓存（参照实现只建一次）：主题 JSON 没换就直接返回，不再每条布局 / 调色板命令都重新解析并校验
     *       整份主题 JSON；解析失败的「无可用表」同样缓存，不逐条命令重试。</li>
     * </ul>
     */
    static Map<String, Layout> themeLayouts() {
        Map<String, Layout> ready = negotiatedLayouts;
        if (ready != null) {
            return ready;
        }
        return layoutTableFor(com.carup.car.ultra.UltraThemePackage.loadThemeCached(
                com.carup.car.ultra.UltraEapBridge.appContext()));
    }

    /**
     * 取主题对应的布局表，按主题对象缓存（{@link #themeLayouts} 的纯值入口，供单测驱动）：同一份主题只建一次表；
     * 建不出表的「无可用表」同样记住这份主题，不逐条命令重试。包内可见供单测。
     */
    static Map<String, Layout> layoutTableFor(com.carup.car.ultra.UltraThemePackage.Theme theme) {
        if (theme == null) {
            return null;
        }
        if (negotiatedTheme == theme) {
            return negotiatedLayouts;
        }
        synchronized (LAYOUT_TABLE_LOCK) {
            if (negotiatedTheme == theme) {
                return negotiatedLayouts;
            }
            Map<String, Layout> built = buildLayoutTable(theme);
            negotiatedLayouts = built;
            negotiatedTheme = theme;
            return built;
        }
    }

    /** 从主题元数据建表（参照实现 zb.java:67-91）；布局 id 重复或表空按「无可用表」处理（参照实现这两处是抛异常）。 */
    private static Map<String, Layout> buildLayoutTable(com.carup.car.ultra.UltraThemePackage.Theme theme) {
        try {
            if (theme.clusterLayouts.isEmpty()) {
                return null;
            }
            Map<String, Layout> out = new LinkedHashMap<String, Layout>();
            for (com.carup.car.ultra.UltraThemePackage.Layout tl : theme.clusterLayouts) {
                if (tl.id == null || out.containsKey(tl.id)) {
                    return null;
                }
                String zone = "";
                String component = "";
                for (java.util.Map.Entry<String, String> e : tl.zones.entrySet()) {
                    if (zone.isEmpty()) zone = e.getKey();
                    if (e.getValue() != null && !e.getValue().isEmpty()) {
                        zone = e.getKey();
                        component = e.getValue();
                        break;
                    }
                }
                com.carup.car.ultra.UltraThemePackage.Selection sel =
                        com.carup.car.ultra.UltraThemePackage.select(theme, tl.id, null);
                String palette = sel != null ? sel.paletteId : "";
                java.util.Set<String> palettes = new java.util.LinkedHashSet<String>();
                if (tl.palettes != null) {
                    for (String p : tl.palettes) {
                        if (p != null && !p.isEmpty()) palettes.add(p);
                    }
                }
                if (palette.isEmpty() && !palettes.isEmpty()) palette = palettes.iterator().next();
                if (!palette.isEmpty()) palettes.add(palette);
                out.put(tl.id, new Layout(tl.name, tl.id, palette, palettes, zone, component));
            }
            return Collections.unmodifiableMap(out);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 单测注入协商得到的布局表（生产路径由已装主题构建）；传 null 回到按已装主题懒建。 */
    static void setNegotiatedLayoutsForTest(Layout... layouts) {
        Map<String, Layout> table = new LinkedHashMap<String, Layout>();
        if (layouts != null) {
            for (Layout l : layouts) {
                if (l != null) table.put(l.id, l);
            }
        }
        negotiatedLayouts = layouts == null ? null : Collections.unmodifiableMap(table);
        negotiatedTheme = null;
    }

    /** 参照实现 e50.java:148 / :181：在协商得到的布局表里查一次 {@code map.get(id)}。 */
    static Layout findLayoutById(String layoutId) {
        if (layoutId == null) return null;
        Map<String, Layout> table = themeLayouts();
        return table == null ? null : table.get(layoutId);
    }

    final Layout wanted;
    final String expectedDisplayUuid;
    private final MonotonicClock clock;
    long session, nextTx, lastRx, version, highestWritten, lastPeerAcked;
    long lastMonotonicMs, handshakeDeadlineMs;
    boolean ready, awaitingResetComplete, failed;
    Object phoneId;
    String activeLayoutId, activePaletteId;
    long appearancePreference = 0L;
    String failureReason;
    final List<String> diagnostics = new ArrayList<String>();
    final LinkedHashMap<Long, Long> pendingAcks = new LinkedHashMap<Long, Long>();
    final LinkedHashMap<CacheKey, CachedReply> duplicateCache = new LinkedHashMap<CacheKey, CachedReply>();
    int duplicateCacheBytes = 0;
    Map<Object, Object> panel = new LinkedHashMap<Object, Object>();

    UiSyncResponder(Layout wanted) {
        this(wanted, SYSTEM_CLOCK.now(), null, SYSTEM_CLOCK);
    }

    /** 生产路径（VehicleLaneBridge.serve）：时钟与初值都取 SystemClock.elapsedRealtime()。 */
    UiSyncResponder(Layout wanted, String expectedDisplayUuid) {
        this(wanted, SYSTEM_CLOCK.now(), expectedDisplayUuid, SYSTEM_CLOCK);
    }

    UiSyncResponder(Layout wanted, long initialMonotonicMs) {
        this(wanted, initialMonotonicMs, null, SYSTEM_CLOCK);
    }

    /** JVM 单测用：显式给时钟读数；之后用 handle(msg, t) / reopen(t) 由测试给时间。 */
    UiSyncResponder(Layout wanted, long initialMonotonicMs, String expectedDisplayUuid) {
        this(wanted, initialMonotonicMs, expectedDisplayUuid, SYSTEM_CLOCK);
    }

    /** JVM 单测注入时钟用。 */
    UiSyncResponder(Layout wanted, MonotonicClock clock, String expectedDisplayUuid) {
        this(wanted, clock.now(), expectedDisplayUuid, clock);
    }

    private UiSyncResponder(Layout wanted, long initialMonotonicMs, String expectedDisplayUuid,
                            MonotonicClock clock) {
        this.wanted = wanted;
        this.expectedDisplayUuid = expectedDisplayUuid;
        this.clock = clock;
        initClocks(initialMonotonicMs);
    }

    private void initClocks(long nowMs) {
        if (nowMs < 0L) {
            // 参照实现 e50.java:45：为负即抛，不钳到 0
            throw new IllegalArgumentException("UI Sync monotonic time must be non-negative");
        }
        this.lastMonotonicMs = nowMs;
        this.handshakeDeadlineMs = nowMs > Long.MAX_VALUE - HANDSHAKE_TIMEOUT_MS
                ? Long.MAX_VALUE : nowMs + HANDSHAKE_TIMEOUT_MS;
    }

    void reopen() {
        reopen(clock.now());
    }

    void reopen(long initialMonotonicMs) {
        session = nextTx = lastRx = version = highestWritten = lastPeerAcked = 0;
        ready = awaitingResetComplete = failed = false;
        phoneId = null;
        activeLayoutId = null;
        activePaletteId = null;
        appearancePreference = 0L;
        failureReason = null;
        diagnostics.clear();
        pendingAcks.clear();
        duplicateCache.clear();
        duplicateCacheBytes = 0;
        panel = new LinkedHashMap<Object, Object>();
        initClocks(initialMonotonicMs);
    }

    private void recordDiagnostic(String code) {
        if (code != null && !code.isEmpty()) {
            diagnostics.add(code);
        }
    }

    private void enterFailed(String code) {
        failed = true;
        ready = false;
        awaitingResetComplete = false;
        if (code != null && code.length() > 128) {
            failureReason = code.substring(0, 128);
        } else {
            failureReason = code;
        }
        recordDiagnostic(failureReason);
        phoneId = null;
        activeLayoutId = null;
        activePaletteId = null;
        appearancePreference = 0L;
        panel = new LinkedHashMap<Object, Object>();
        pendingAcks.clear();
        duplicateCache.clear();
        duplicateCacheBytes = 0;
    }

    private void acceptPeerAck(Object asnObj) {
        Long asn = OpackCodec.asLong(asnObj);
        if (asn == null) return;
        long val = asn.longValue();
        if (val < lastPeerAcked || val > highestWritten) {
            throw new UiSyncProtocolException("invalid_peer_acknowledgement");
        }
        lastPeerAcked = val;
        Iterator<Long> it = pendingAcks.keySet().iterator();
        while (it.hasNext()) {
            if (it.next().longValue() <= val) {
                it.remove();
            }
        }
    }

    /** 一条手机消息 → 0..N 条应答（完整 OPACK 帧，pack+seal 发回）。 */
    @Override
    public List<byte[]> handle(byte[] message) {
        return handle(message, clock.now());
    }

    /**
     * 参照实现 u40 case 0（u40.java:29-57）的 50ms 巡检入口（tm1 → v40 → u40 case 0）：按单调时钟做
     * monotonic_clock_reversed / handshake_timeout / acknowledgement_timeout 三项检查，命中就返回关闭原因，
     * 没命中返回 null。只读：不推进 lastMonotonicMs，也不改变会话状态；handle() 入口走同一份检查。
     */
    public final String tick(long monotonicMs) {
        return checkTimeouts(monotonicMs);
    }

    final String checkTimeouts(long monotonicMs) {
        if (monotonicMs < lastMonotonicMs) {
            return "monotonic_clock_reversed";
        }
        if (!ready && monotonicMs >= handshakeDeadlineMs) {
            return "handshake_timeout";
        }
        for (Long deadline : pendingAcks.values()) {
            if (deadline != null && monotonicMs >= deadline.longValue()) {
                return "acknowledgement_timeout";
            }
        }
        return null;
    }

    /**
     * 参照实现 e50.e：只消化协议异常（d50，这里是 UiSyncProtocolException）与 IllegalArgumentException，
     * 两者都让会话进入失败态且不回帧；其余异常原样上抛，由调用方按 invalid_ui_wire 关闭连接。
     */
    @SuppressWarnings("unchecked")
    List<byte[]> handle(byte[] message, long monotonicMs) {
        List<byte[]> out = new ArrayList<byte[]>();
        if (failed) {
            Log.i(TAG, "uiSync handle dropped: responder failed reason=" + failureReason
                    + " bodyBytes=" + (message == null ? -1 : message.length));
            return out;
        }
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "uiSync handle: bodyBytes=" + (message == null ? -1 : message.length)
                    + " ready=" + ready + " session=" + session + " lastRx=" + lastRx);
        }
        try {
            String timeoutReason = checkTimeouts(monotonicMs);
            if (timeoutReason != null) {
                throw new UiSyncProtocolException(timeoutReason);
            }
            lastMonotonicMs = monotonicMs;
            if (message == null || message.length > MAX_BODY_BYTES) {
                throw new UiSyncProtocolException(message == null ? "invalid_message_or_selection" : "body_limit");
            }
            byte[] sha256;
            try {
                sha256 = MessageDigest.getInstance("SHA-256").digest(message);
            } catch (java.security.NoSuchAlgorithmException impossible) {
                // SHA-256 是平台必备算法，这里不可达；仅用于满足受检异常声明。
                throw new IllegalStateException("SHA-256 unavailable", impossible);
            }
            Object f = OpackCodec.decode(message);
            if (!(f instanceof Map)) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            Map<Object, Object> frame = (Map<Object, Object>) f;
            // 参照实现 r7.H("OPACK envelope")：仅做 dict 结构校验（键必须 String、无重复、≤1024 项）；
            // 额外键不拒绝——r7.j 尾部 panel = envelope - {displayUUID, data}，手机带的额外键全部进 panel。
            if (frame.size() > 1024) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            for (Object key : frame.keySet()) {
                if (!(key instanceof String)) {
                    throw new UiSyncProtocolException("invalid_message_or_selection");
                }
            }
            // 参照实现 r7.java:635-642：displayUUID 必须是 String 且全等；任何不符都归入 invalid_message_or_selection
            //（r7.j 抛出后被 e50.e 的 catch (IllegalArgumentException) 统一，不是独立原因码）。
            if (expectedDisplayUuid != null && !expectedDisplayUuid.isEmpty()) {
                Object duObj = frame.get("displayUUID");
                if (!(duObj instanceof String) || !expectedDisplayUuid.equals(duObj)) {
                    throw new UiSyncProtocolException("invalid_message_or_selection");
                }
            }
            Object d = frame.get("data");
            if (!(d instanceof byte[])) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            Object h = com.carup.car.ultra.nativecore.UltraBplist.parseUiSync((byte[]) d);
            if (!(h instanceof Map)) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            Map<String, Object> header = (Map<String, Object>) h;
            // 参照实现 r7.j：header 键白名单 {type,ssn,psn,asn,id,version,noAck,data}
            for (Object hk : header.keySet()) {
                if (!(hk instanceof String)) {
                    throw new UiSyncProtocolException("invalid_message_or_selection");
                }
                String ks = (String) hk;
                if (!"type".equals(ks) && !"ssn".equals(ks) && !"psn".equals(ks)
                        && !"asn".equals(ks) && !"id".equals(ks) && !"version".equals(ks)
                        && !"noAck".equals(ks) && !"data".equals(ks)) {
                    throw new UiSyncProtocolException("invalid_message_or_selection");
                }
            }
            if (header.containsKey("id") && !isValidPhoneId(header.get("id"))) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            if (header.containsKey("noAck") && !(header.get("noAck") instanceof Boolean)) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            Long type = OpackCodec.asLong(header.get("type"));
            Long ssn = OpackCodec.asLong(header.get("ssn"));
            Long psn = OpackCodec.asLong(header.get("psn"));
            Long asn = header.containsKey("asn") ? OpackCodec.asLong(header.get("asn")) : null;
            Long ver = header.containsKey("version") ? OpackCodec.asLong(header.get("version")) : null;
            if (type == null || ssn == null || ssn.longValue() < 0L || psn == null || psn.longValue() < 0L) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            if (header.containsKey("asn") && (asn == null || asn.longValue() < 0L)) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            if (header.containsKey("version") && (ver == null || ver.longValue() < 0L || ver.longValue() > 0xFFFFFFFFL)) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            long tVal = type.longValue();
            if (tVal != RESET && tVal != RESET_COMPLETE && tVal != COMMAND && tVal != COMMAND_ACK) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            if (header.containsKey("data") && tVal != COMMAND) {
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            // 参照实现 r7.m("session header", true, …) 尾部的 new j50(false, true).b(0, header, false)
            UiSyncValueGuard.check(false, true, header);
            // 参照实现 r7.java:711-721：带 data 的 COMMAND 在解析阶段整条校验，早于过期 / 去重 / 状态更新
            Command command = parseCommand(header);

            // 参照实现 r7.j 尾部：panel = envelope 拷贝 - {"data", "displayUUID"}，再过 new j50(true, false).b(0, panel, false)
            Map<Object, Object> envelopePanel = new LinkedHashMap<Object, Object>(frame);
            envelopePanel.remove("data");
            envelopePanel.remove("displayUUID");
            UiSyncValueGuard.check(true, false, envelopePanel);

            if (tVal != RESET && ssn.longValue() != session) {
                recordDiagnostic("stale_session");
                return out;
            }
            int phaseBucket = tVal == RESET ? 0 : (tVal == RESET_COMPLETE ? 1 : 2);
            CacheKey cacheKey = new CacheKey(phaseBucket, ssn.longValue(), psn.longValue());
            CachedReply cached = duplicateCache.get(cacheKey);
            if (cached != null) {
                if (Arrays.equals(cached.sha256, sha256)) {
                    recordDiagnostic("duplicate");
                    for (byte[] fr : cached.frames) {
                        out.add(Arrays.copyOf(fr, fr.length));
                    }
                    return out;
                }
                throw new UiSyncProtocolException("sequence_conflict");
            }

            // （参照实现 e50.java:369）panel 只在被接受的消息上更新；上面 stale_session / duplicate 已经返回，
            // 过期包与重复包带的额外信封键不会进到后续出站帧里。
            panel = envelopePanel;

            if (tVal == RESET) {
                if (session == Long.MAX_VALUE || ssn.longValue() != session + 1L || psn.longValue() != 1L) {
                    throw new UiSyncProtocolException("unsupported_reset_sequence");
                }
                if (ver != null && ver.longValue() == 0L) {
                    throw new UiSyncProtocolException("unsupported_version");
                }
                session++;
                nextTx = 1;
                lastRx = 0;
                highestWritten = 0;
                lastPeerAcked = 0;
                ready = false;
                awaitingResetComplete = true;
                activeLayoutId = null;
                activePaletteId = null;
                appearancePreference = 0L;
                pendingAcks.clear();
                duplicateCache.clear();
                duplicateCacheBytes = 0;
                handshakeDeadlineMs = monotonicMs > Long.MAX_VALUE - HANDSHAKE_TIMEOUT_MS
                        ? Long.MAX_VALUE : monotonicMs + HANDSHAKE_TIMEOUT_MS;
                phoneId = header.get("id");
                // 参照实现 r7.p（r7.java:883-912）header 键序：type, ssn, psn, asn, id, version, noAck, data
                Map<String, Object> extra = new LinkedHashMap<String, Object>();
                withId(extra);
                extra.put("version", VERSION);
                out.add(message(RESET, null, extra));
            } else if (tVal == RESET_COMPLETE) {
                if (!awaitingResetComplete || psn.longValue() != 1L) {
                    throw new UiSyncProtocolException("unexpected_reset_complete");
                }
                if (ver != null && ver.longValue() <= 0L) {
                    throw new UiSyncProtocolException("unsupported_version");
                }
                acceptPeerAck(header.get("asn"));
                awaitingResetComplete = false;
                ready = true;
                version = Math.min(ver == null ? 1 : ver.longValue(), VERSION);
                lastRx = psn.longValue();
                Map<String, Object> extra = new LinkedHashMap<String, Object>();
                if (version >= 2) {
                    withId(extra);
                }
                extra.put("version", version);
                out.add(message(RESET_COMPLETE, null, extra));
                out.add(message(COMMAND, command(ALLOW_LAYOUT_CHANGE, "allow", Boolean.TRUE), null));
                // 参照实现 e50.c()（e50.java:243-262）：RESET_COMPLETE 后仅追加 COMMAND(0x11,{allow:true})，
                // 无 0x05 requestLayout；v2 原 `wanted != null` 分支（lane2 wanted=null 为死代码）已删除。
                Log.i(TAG, "uiSync ready v" + version);
            } else {
                if (!ready) {
                    throw new UiSyncProtocolException("message_before_ready");
                }
                if (psn.longValue() <= lastRx) {
                    recordDiagnostic("stale_packet");
                    return out;
                }
                if (lastRx == Long.MAX_VALUE || psn.longValue() != lastRx + 1L) {
                    throw new UiSyncProtocolException("receive_sequence_gap");
                }
                acceptPeerAck(header.get("asn"));
                lastRx = psn.longValue();
                if (tVal == COMMAND) {
                    applyCommand(command);
                    if (!Boolean.TRUE.equals(header.get("noAck"))) {
                        out.add(message(COMMAND_ACK, null, null));
                    }
                }
            }
            cacheDuplicateReply(cacheKey, sha256, out);
        } catch (UiSyncProtocolException protoErr) {
            // 参照实现 e50.java:380-381 catch (d50)
            enterFailed(protoErr.code);
            Log.w(TAG, "uiSync protocol guard tripped: " + protoErr.code);
            out.clear();
        } catch (IllegalArgumentException argErr) {
            // 参照实现 e50.java:382-383：解析器与取值校验抛出的 IllegalArgumentException 统一成这个原因码
            enterFailed("invalid_message_or_selection");
            Log.w(TAG, "uiSync handle rejected: " + argErr.getClass().getSimpleName() + " " + argErr.getMessage());
            out.clear();
        }
        return out;
    }

    private void cacheDuplicateReply(CacheKey key, byte[] sha256, List<byte[]> replies) {
        long size = 32L;
        for (byte[] fr : replies) {
            size += fr.length;
        }
        if (size > MAX_DUPLICATE_CACHE_BYTES) {
            throw new UiSyncProtocolException("duplicate_response_limit");
        }
        while (!duplicateCache.isEmpty()
                && (duplicateCache.size() >= MAX_DUPLICATE_CACHE_ENTRIES
                || duplicateCacheBytes + size > MAX_DUPLICATE_CACHE_BYTES)) {
            Iterator<Map.Entry<CacheKey, CachedReply>> it = duplicateCache.entrySet().iterator();
            if (!it.hasNext()) break;
            Map.Entry<CacheKey, CachedReply> oldest = it.next();
            duplicateCacheBytes -= oldest.getValue().totalBytes;
            it.remove();
        }
        List<byte[]> copies = new ArrayList<byte[]>(replies.size());
        for (byte[] fr : replies) {
            copies.add(Arrays.copyOf(fr, fr.length));
        }
        int entrySize = (int) size;
        duplicateCache.put(key, new CachedReply(sha256, copies, entrySize));
        duplicateCacheBytes += entrySize;
    }

    private long orLast(Object psn) {
        Long p = OpackCodec.asLong(psn);
        return p == null ? lastRx : p;
    }

    /** 已解析并通过格式与值级校验的 COMMAND（参照实现 k50）。 */
    static final class Command {
        final long type;
        /** 命令的 data 字典；命令不带 data 时为 null。 */
        final Map<String, Object> data;

        Command(long type, Map<String, Object> data) {
            this.type = type;
            this.data = data;
        }
    }

    /**
     * 参照实现 r7.java:711-721：header 带 data 时按 COMMAND 解析——data 必须是 byte[]，解出来必须是字典，
     * 键只能是 type / data 且必须有 type，type 必须是非负整数，data 若存在必须是字典；取值再过 j50。
     * 任何一处不合法都抛 invalid_message_or_selection（会话失败、不回帧）。header 不带 data 时返回 null。
     */
    private static Command parseCommand(Map<String, Object> header) {
        if (!header.containsKey("data")) {
            return null;
        }
        Object raw = header.get("data");
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof byte[])) {
            // UI Sync command data must be NSData
            throw new UiSyncProtocolException("invalid_message_or_selection");
        }
        Object c = com.carup.car.ultra.nativecore.UltraBplist.parseUiSync((byte[]) raw);
        if (!(c instanceof Map)) {
            // r7.m("command", false, …)：command must be a dictionary
            throw new UiSyncProtocolException("invalid_message_or_selection");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> cmd = (Map<String, Object>) c;
        // r7.m 尾部的 new j50(false, false).b(0, command, false)
        UiSyncValueGuard.check(false, false, cmd);
        // 参照实现 r7.java:725-728（r7.java:743-744 再包一层抛出）：键不在 {"type","data"} 内或没有 type，
        // 不是「丢弃」而是整条消息非法 → 会话失败。
        for (Object ck : cmd.keySet()) {
            if (!(ck instanceof String) || (!"type".equals(ck) && !"data".equals(ck))) {
                // UI Sync command has invalid fields
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
        }
        if (!cmd.containsKey("type")) {
            throw new UiSyncProtocolException("invalid_message_or_selection");
        }
        Long type = OpackCodec.asLong(cmd.get("type"));
        if (type == null || type.longValue() < 0L) {
            // r7.D（必须是整数）与 r7.C(…, "command type")（非负）
            throw new UiSyncProtocolException("invalid_message_or_selection");
        }
        Object d = cmd.get("data");
        Map<String, Object> data = null;
        if (d != null) {
            if (!(d instanceof Map)) {
                // r7.H("command data", …) must be a dictionary
                throw new UiSyncProtocolException("invalid_message_or_selection");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> commandData = (Map<String, Object>) d;
            // 参照实现 r7.java:733-734：new j50(false, false).b(0, commandData, false)
            UiSyncValueGuard.check(false, false, commandData);
            data = commandData;
        }
        return new Command(type.longValue(), data);
    }

    /** 参照实现 e50.java:157-162：新布局不带 paletteID 时，当前调色板属于新布局的调色板集合才保留，否则清空。 */
    static String retainedPalette(Layout matched, String requestedPaletteId, String currentPaletteId) {
        if (requestedPaletteId != null) {
            return requestedPaletteId;
        }
        if (currentPaletteId == null || !matched.palettes.contains(currentPaletteId)) {
            return null;
        }
        return currentPaletteId;
    }

    /** 记录与校验手机的选择（对齐 22hs5play e50.java b()）；选择不合法只记诊断，不影响会话。 */
    private void applyCommand(Command command) {
        if (command == null) {
            return;
        }
        Map<String, Object> data = command.data == null ? new LinkedHashMap<String, Object>() : command.data;
        long t = command.type;
        Log.i(TAG, "uiSync CMD-IN type=" + t + " data=" + data + " layoutID=" + data.get("layoutID")
                + " layout=" + data.get("layout") + " components=" + data.get("activeComponents"));
        if (t == START_LAYOUT_TRANSITION) {
            Object lidObj = data.get("layoutID");
            Object pidObj = data.get("paletteID");
            String lid = lidObj instanceof String ? (String) lidObj : null;
            String pid = pidObj instanceof String ? (String) pidObj : null;
            Layout matched = findLayoutById(lid);
            if (lid == null || matched == null
                    || (data.containsKey("paletteID") && (pid == null || !matched.palettes.contains(pid)))) {
                recordDiagnostic("invalid_layout_choice");
            } else {
                activeLayoutId = lid;
                activePaletteId = retainedPalette(matched, pid, activePaletteId);
            }
        } else if (t == PALETTE_CHANGE) {
            Object lidObj = data.get("layoutIdentifier");
            Object pidObj = data.get("paletteIdentifier");
            String lid = lidObj instanceof String ? (String) lidObj : null;
            String pid = pidObj instanceof String ? (String) pidObj : null;
            Layout matched = findLayoutById(lid);
            if (lid == null || pid == null || matched == null || !matched.palettes.contains(pid)) {
                recordDiagnostic("invalid_palette_choice");
            } else {
                activeLayoutId = lid;
                activePaletteId = pid;
            }
        } else if (t == APPEARANCE_PREFERENCE_CHANGE) {
            Long pref = OpackCodec.asLong(data.get("preference"));
            if (pref == null || pref.longValue() < 0L || pref.longValue() > 2L) {
                recordDiagnostic("invalid_appearance_preference");
            } else {
                appearancePreference = pref.longValue();
            }
        } else if (t == REQUEST_FOCUS) {
            // 参照实现 e50.java:227-236（e50，字节码 1024-1034）：tokenID 与 null 比较恒为假，REQUEST_FOCUS 恒被拒，
            // 发放焦点（GIVE_FOCUS）的分支不可达，v2 不保留该分支与常量。
            recordDiagnostic("focus_token_rejected");
        } else {
            recordDiagnostic("unknown_command");
        }
    }

    /** 参照实现 r7.K：id 为 String UTF-8 ≤65536 / byte[] ≤65536 / 非负整数 ≤63bit。 */
    private static boolean isValidPhoneId(Object id) {
        if (id == null) return false;
        if (id instanceof String) {
            return ((String) id).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 65536;
        }
        if (id instanceof byte[]) {
            return ((byte[]) id).length <= 65536;
        }
        if (id instanceof Long || id instanceof Integer || id instanceof Short || id instanceof Byte) {
            return ((Number) id).longValue() >= 0L;
        }
        if (id instanceof java.math.BigInteger) {
            java.math.BigInteger b = (java.math.BigInteger) id;
            return b.signum() >= 0 && b.bitLength() <= 63;
        }
        return false;
    }

    private void withId(Map<String, Object> fields) {
        if (phoneId != null) {
            fields.put("id", phoneId);
        }
    }

    /** LIVI request_layout：布局+调色板+外观+地图 zone 的组件。 */
    static Map<String, Object> requestLayout(Layout l, long appearance) {
        Map<String, Object> active = new LinkedHashMap<String, Object>();
        active.put(l.zone, l.component);
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("layoutID", l.id);
        data.put("paletteID", l.palette);
        data.put("appearanceMode", appearance);
        data.put("fadeInNewLayout", Boolean.TRUE);
        data.put("fadeOutOldLayout", Boolean.TRUE);
        data.put("activeComponents", active);
        Map<String, Object> c = new LinkedHashMap<String, Object>();
        c.put("type", 0x05L);
        c.put("data", data);
        return c;
    }

    static Map<String, Object> command(long type, String key, Object value) {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put(key, value);
        Map<String, Object> c = new LinkedHashMap<String, Object>();
        c.put("type", type);
        c.put("data", data);
        return c;
    }

    /**
     * 一条车机消息：头 {type, ssn, psn, asn, extra..., data} 嵌进 panel 帧。
     * 信封键序同参照实现 r7.p（r7.java:913-917）：panel 的键在前，然后 displayUUID，最后 data。
     */
    byte[] message(long kind, Map<String, Object> data, Map<String, Object> extra) {
        if (nextTx == Long.MAX_VALUE) {
            throw new UiSyncProtocolException("transmit_sequence_exhausted");
        }
        if (kind == COMMAND && pendingAcks.size() >= MAX_PENDING_ACKS) {
            throw new UiSyncProtocolException("pending_acknowledgement_limit");
        }
        long psn = nextTx;
        Map<String, Object> header = new LinkedHashMap<String, Object>();
        header.put("type", kind);
        header.put("ssn", session);
        header.put("psn", psn);
        header.put("asn", lastRx);
        if (extra != null) {
            header.putAll(extra);
        }
        if (data != null) {
            header.put("data", com.carup.car.ultra.nativecore.UltraBplist.encode(data));
        }
        if (kind == COMMAND) {
            long ackDeadline = lastMonotonicMs > Long.MAX_VALUE - ACK_TIMEOUT_MS
                    ? Long.MAX_VALUE : lastMonotonicMs + ACK_TIMEOUT_MS;
            pendingAcks.put(psn, ackDeadline);
        }
        highestWritten = Math.max(highestWritten, psn);
        nextTx++;
        Map<Object, Object> frame = new LinkedHashMap<Object, Object>(panel);
        // 参照实现 r7.java:915-916：入站时从 panel 里去掉的 displayUUID，出站时加回去
        if (expectedDisplayUuid != null && !expectedDisplayUuid.isEmpty()) {
            frame.put("displayUUID", expectedDisplayUuid);
        }
        frame.put("data", com.carup.car.ultra.nativecore.UltraBplist.encode(header));
        return OpackCodec.encode(frame);
    }

    List<String> diagnosticsSnapshot() {
        return Collections.unmodifiableList(new ArrayList<String>(diagnostics));
    }
}
