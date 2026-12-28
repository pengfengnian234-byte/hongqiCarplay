package com.shilapi.xcertplay.hud;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java iAP2 0x5201 (RouteGuidanceUpdate), 0x5202 (RouteGuidanceManeuverUpdate),
 * and 0x5204 (LaneGuidanceUpdate) parser, line-by-line port of 22hs5 o20.java / qg1.java / xe0.java.
 *
 * 参照实现模型：
 *   - o20.f(ng1) 分发 0x5201→h()、0x5202→g()、0x5204→qg1.S()；
 *   - 0x5201/0x5202 解析异常：整帧回滚（不改变任何状态）；
 *   - 0x5204 解析异常：清空车道态（Y=new y10()），随后仍走 b() 刷新 HUD（若状态条件满足）；
 *   - b() 每次无条件产出 active=true 的 ze1；inactive(false) 只在 h()/g() 的明确条件里产生。
 */
public final class BydHudRouteState {

    public static final class Maneuver {
        public final String afterRoad;
        public final String description;
        public final int type;
        public final int drivingSide;
        public final Integer distanceMeters;
        public final Integer laneGuidanceIndex;

        public Maneuver(String afterRoad, int type, int drivingSide) {
            this(afterRoad, "", type, drivingSide, null, null);
        }

        public Maneuver(String afterRoad, int type, int drivingSide, Integer laneGuidanceIndex) {
            this(afterRoad, "", type, drivingSide, null, laneGuidanceIndex);
        }

        public Maneuver(
                String afterRoad,
                String description,
                int type,
                int drivingSide,
                Integer distanceMeters,
                Integer laneGuidanceIndex) {
            this.afterRoad = afterRoad != null ? afterRoad : "";
            this.description = description != null ? description : "";
            this.type = type;
            this.drivingSide = drivingSide;
            this.distanceMeters = distanceMeters;
            this.laneGuidanceIndex = laneGuidanceIndex;
        }
    }

    private static final class ProtocolException extends Exception {
        ProtocolException(String message) {
            super(message);
        }
    }

    private static final class Param {
        final int id;
        final int off;
        final int len;

        Param(int id, int off, int len) {
            this.id = id;
            this.off = off;
            this.len = len;
        }
    }

    /** 参照实现 n20：0x5202 的 maneuver 记录。 */
    private static final class Rec {
        final Integer type;          // n20.a
        final Integer distance;      // n20.b
        final String afterRoad;      // n20.c（null 表示缺省/空白）
        final String description;    // n20.d
        final Integer laneIndex;     // n20.e

        Rec(Integer type, Integer distance, String afterRoad, String description, Integer laneIndex) {
            this.type = type;
            this.distance = distance;
            this.afterRoad = afterRoad;
            this.description = description;
            this.laneIndex = laneIndex;
        }
    }

    // ---- 参照实现 o20 内部状态 ----
    private boolean orderKnown;                 // o20.a
    private Integer fallbackIndex;              // o20.j
    private List<Integer> order = new ArrayList<>(); // o20.m
    private final LinkedHashMap<Integer, Rec> records = new LinkedHashMap<>(); // o20.f
    private Integer routeState;                 // o20.g
    private Boolean inRoute;                    // o20.k
    private String merchantRoad;                // o20.d
    private Integer param7RemainingMeters;      // o20.h
    private Long param6RemainingSeconds;        // o20.l
    private Integer param10Distance;            // o20.i

    // ---- 对外快照（参照实现 b() 产出的 ze1） ----
    private boolean navActive;
    private int navClass;
    private int navDistance;
    private String navNextRoad;
    private int navRawType = -1;
    private int navRoundaboutExit;
    private Long navRemainingMeters;
    private Long navRemainingSeconds;

    // ---- 对外字段（v2 既有 API） ----
    public int activeIndex = -1;
    /** 参照实现 0x5201 无 param 5；此字段恒为 null，仅为既有反射消费方（CarPlayDataHub/OpUltraDashboardView）保留。 */
    public Long arrivalEpochSeconds;
    public String currentRoad = "";
    public int distanceMeters;
    public int roundaboutExit;
    public final LinkedHashMap<Integer, Maneuver> maneuvers = new LinkedHashMap<>();
    public Long remainingMeters;
    public Long remainingSeconds;
    public boolean routeActive;
    public final LinkedHashMap<Integer, HudLaneGuidance> laneGuidances = new LinkedHashMap<>();
    public Integer activeLaneGuidanceIndex;
    public Boolean showingLaneGuidance;
    public HudTrafficLight trafficLight;

    public BydHudRouteState() {
    }

    /** 兼容旧构造签名；参照实现模型不含任何时间过期逻辑，时钟不再使用。 */
    public BydHudRouteState(java.util.function.LongSupplier ignoredClock) {
    }

    public static int u16(int off, byte[] b) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    public static long u32(int off, byte[] b) {
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }

    public static String utf8(int off, byte[] b, int len) {
        int end = off;
        int limit = off + len;
        while (end < limit && b[end] != 0) {
            end++;
        }
        return new String(b, off, end - off, StandardCharsets.UTF_8).trim();
    }

    private static boolean isBlank(String s) {
        // cp3.b0 / th4.N: include Unicode separators such as NBSP and U+3000.
        if (s == null) return true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) return false;
        }
        return true;
    }

    public synchronized String currentRoadForAmap() {
        return isBlank(currentRoad) ? "行驶中" : currentRoad;
    }

    private static List<Param> parseTlv(byte[] payload) throws ProtocolException {
        ArrayList<Param> out = new ArrayList<>();
        int pos = 0;
        while (pos < payload.length) {
            if (payload.length - pos < 4) {
                throw new ProtocolException("Truncated CSM parameter header");
            }
            int plen = u16(pos, payload);
            if (plen < 4 || plen > payload.length - pos) {
                throw new ProtocolException("Invalid CSM parameter length " + plen);
            }
            out.add(new Param(u16(pos + 2, payload), pos + 4, plen - 4));
            pos += plen;
        }
        return out;
    }

    private static Param first(List<Param> ps, int id) {
        for (Param p : ps) {
            if (p.id == id) return p;
        }
        return null;
    }

    private static List<Param> all(List<Param> ps, int id) {
        ArrayList<Param> out = new ArrayList<>();
        for (Param p : ps) {
            if (p.id == id) out.add(p);
        }
        return out;
    }

    private static void requireLen(Param p, int expected) throws ProtocolException {
        if (p.len != expected) {
            throw new ProtocolException("Parameter 0x" + p.id + " expected " + expected + " bytes, got " + p.len);
        }
    }

    private static Integer readU8(List<Param> ps, int id, byte[] b) throws ProtocolException {
        Param p = first(ps, id);
        if (p == null) return null;
        requireLen(p, 1);
        return b[p.off] & 0xFF;
    }

    private static Integer readU16(List<Param> ps, int id, byte[] b) throws ProtocolException {
        Param p = first(ps, id);
        if (p == null) return null;
        requireLen(p, 2);
        return u16(p.off, b);
    }

    private static Long readU32(List<Param> ps, int id, byte[] b) throws ProtocolException {
        Param p = first(ps, id);
        if (p == null) return null;
        requireLen(p, 4);
        return u32(p.off, b);
    }

    private static List<Integer> readU16Array(List<Param> ps, int id, byte[] b) throws ProtocolException {
        Param p = first(ps, id);
        if (p == null) return null;
        if (p.len % 2 != 0) {
            throw new ProtocolException("CSM u16[] payload has odd length " + p.len);
        }
        int n = p.len / 2;
        ArrayList<Integer> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(u16(p.off + i * 2, b));
        }
        return out;
    }

    private static String readString(List<Param> ps, int id, byte[] b) throws ProtocolException {
        Param p = first(ps, id);
        if (p == null) return null;
        if (p.len == 0 || b[p.off + p.len - 1] != 0) {
            throw new ProtocolException("CSM string is not NUL terminated");
        }
        return new String(b, p.off, p.len - 1, StandardCharsets.UTF_8);
    }

    public synchronized BydHudRouteChange accept(int messageId, byte[] payload) {
        if (payload == null) {
            return BydHudRouteChange.NONE;
        }
        if (messageId == 0x5201) {
            return routeUpdate(payload);
        }
        if (messageId == 0x5202) {
            return maneuverUpdate(payload);
        }
        if (messageId == 0x5204) {
            return laneGuidanceUpdate(payload);
        }
        return BydHudRouteChange.NONE;
    }

    // ================= 0x5202：参照实现 o20.g() =================
    private BydHudRouteChange maneuverUpdate(byte[] payload) {
        List<Param> ps;
        try {
            ps = parseTlv(payload);
        } catch (ProtocolException e) {
            return BydHudRouteChange.NONE;
        }
        Integer index;
        Integer type;
        Integer distance;
        String afterRoad;
        String description;
        Integer laneIdx;
        try {
            index = readU16(ps, 1, payload);
            if (index == null || index.intValue() == 65535) {
                return BydHudRouteChange.NONE;
            }
            Rec prev = records.get(index);
            type = readU8(ps, 3, payload);
            if (type == null && prev != null) {
                type = prev.type;
            }
            Long lx = readU32(ps, 5, payload);
            if (lx != null) {
                distance = (int) Math.min(lx, (long) Integer.MAX_VALUE);
            } else {
                distance = prev != null ? prev.distance : null;
            }
            if (first(ps, 4) != null) {
                String s = readString(ps, 4, payload);
                afterRoad = isBlank(s) ? null : s;
            } else {
                afterRoad = prev != null ? prev.afterRoad : null;
            }
            if (first(ps, 2) != null) {
                String s = readString(ps, 2, payload);
                description = isBlank(s) ? null : s;
            } else {
                description = prev != null ? prev.description : null;
            }
            Integer v12 = readU16(ps, 12, payload);
            laneIdx = v12 != null ? v12 : (prev != null ? prev.laneIndex : null);
        } catch (ProtocolException e) {
            // 参照实现 o20.f 的 catch：整帧回滚并丢弃
            return BydHudRouteChange.NONE;
        }
        records.put(index, new Rec(type, distance, afterRoad, description, laneIdx));
        if (!orderKnown) {
            fallbackIndex = index;
        }
        if (routeState != null && routeState.intValue() == 0) {
            routeState = 1;
        }
        if (Boolean.FALSE.equals(inRoute)) {
            boolean was = navActive;
            setInactiveSnapshot();
            return was ? BydHudRouteChange.CLEAR : BydHudRouteChange.NONE;
        }
        buildSnapshot();
        return BydHudRouteChange.GUIDANCE;
    }

    // ================= 0x5201：参照实现 o20.h() =================
    private BydHudRouteChange routeUpdate(byte[] payload) {
        List<Param> ps;
        try {
            ps = parseTlv(payload);
        } catch (ProtocolException e) {
            return BydHudRouteChange.NONE;
        }
        List<Integer> raw13;
        Integer p16;
        Integer p18;
        Integer p17;
        Integer p1;
        Integer p20;
        String p3;
        Long p6v;
        Long p7;
        Long p10;
        try {
            raw13 = readU16Array(ps, 13, payload);
            p16 = readU16(ps, 16, payload);
            p18 = readU8(ps, 18, payload);
            p17 = readU16(ps, 17, payload);
            p1 = readU8(ps, 1, payload);
            p20 = readU8(ps, 20, payload);
            p3 = readString(ps, 3, payload);
            Param p6 = first(ps, 6);
            p6v = null;
            if (p6 != null) {
                requireLen(p6, 8);
                long v = 0L;
                for (int i = 0; i < 8; i++) {
                    v = (v << 8) | (payload[p6.off + i] & 0xFFL);
                }
                p6v = v;
            }
            p7 = readU32(ps, 7, payload);
            p10 = readU32(ps, 10, payload);
            // 参照实现 o20.h()（o20.java:521-618）仅读 param 13/16/18/17/1/20/3/6/7/10；无 param 5（到达时间），
            // v2 原有 param 5 扩展解析已删除。arrivalEpochSeconds 保留为恒 null 的公开字段（反射消费方存在）。
        } catch (ProtocolException e) {
            // 参照实现 o20.f：整帧回滚并丢弃
            return BydHudRouteChange.NONE;
        }

        List<Integer> list = null;
        if (raw13 != null) {
            list = new ArrayList<>();
            for (Integer v : raw13) {
                if (v.intValue() != 65535) {
                    list.add(v);
                }
            }
        }
        if (list != null) {
            Integer firstNew = list.isEmpty() ? null : list.get(0);
            Integer cur = orderKnown ? (order.isEmpty() ? null : order.get(0)) : fallbackIndex;
            if (!Objects.equals(firstNew, cur) || list.isEmpty()) {
                activeLaneGuidanceIndex = null;
                showingLaneGuidance = null;
                param10Distance = null;
            }
            orderKnown = true;
            order = list;
            records.keySet().retainAll(new HashSet<>(list));
        }
        // y10 合并：param16/18 缺省沿用旧值
        Integer laneIdx = p16 != null ? p16 : activeLaneGuidanceIndex;
        Boolean show = p18 != null ? Boolean.valueOf(p18.intValue() != 0) : showingLaneGuidance;
        activeLaneGuidanceIndex = laneIdx;
        showingLaneGuidance = show;
        if (p17 != null && p17.intValue() == 0) {
            laneGuidances.clear();
        }
        if (p1 != null) {
            routeState = p1;
        }
        if (p20 != null) {
            inRoute = Boolean.valueOf(p20.intValue() != 0);
        }
        if (p3 != null) {
            merchantRoad = isBlank(p3) ? null : p3;
            currentRoad = merchantRoad != null ? merchantRoad : "";
        }
        if (p6v != null) {
            param6RemainingSeconds = p6v;
        }
        if (p7 != null) {
            param7RemainingMeters = (int) Math.min(p7, (long) Integer.MAX_VALUE);
        }
        if (p10 != null) {
            param10Distance = (int) Math.min(p10, (long) Integer.MAX_VALUE);
        }

        if (Boolean.FALSE.equals(inRoute) || (routeState != null && routeState.intValue() == 0)) {
            boolean was = navActive;
            resetAll();
            return was ? BydHudRouteChange.CLEAR : BydHudRouteChange.NONE;
        }
        if (routeState == null && order.isEmpty() && records.isEmpty()) {
            refreshActiveIndex();
            return BydHudRouteChange.NONE;
        }
        buildSnapshot();
        return BydHudRouteChange.GUIDANCE;
    }

    // ================= 0x5204：参照实现 qg1.S() =================
    private BydHudRouteChange laneGuidanceUpdate(byte[] payload) {
        try {
            List<Param> ps = parseTlv(payload);
            List<Integer> components = readU16Array(ps, 0, payload);
            if (components == null || components.contains(Integer.valueOf(16))) {
                Param p1 = first(ps, 1);
                Integer laneIndex = null;
                if (p1 != null) {
                    if (p1.len == 1) {
                        laneIndex = payload[p1.off] & 0xFF;
                    } else if (p1.len == 2) {
                        laneIndex = u16(p1.off, payload);
                    } else {
                        throw new ProtocolException("lane scalar length=" + p1.len);
                    }
                }
                if (laneIndex != null) {
                    List<Param> groups = all(ps, 2);
                    HudLaneGuidance existing = laneGuidances.get(laneIndex);
                    if (groups.isEmpty()) {
                        if (existing != null) {
                            String desc = readString(ps, 3, payload);
                            if (desc == null) {
                                desc = existing.description;
                            }
                            LinkedHashMap<Integer, HudLaneGuidance> map = new LinkedHashMap<>(laneGuidances);
                            map.put(laneIndex, new HudLaneGuidance(existing.index, existing.lanes, desc));
                            laneGuidances.clear();
                            laneGuidances.putAll(map);
                        }
                    } else {
                        List<HudLane> lanes = new ArrayList<>();
                        for (Param g : groups) {
                            parseLaneGroup(payload, g.off, g.len, lanes);
                        }
                        Set<Integer> unique = new HashSet<>();
                        for (HudLane lane : lanes) {
                            if (!unique.add(lane.position)) {
                                throw new ProtocolException("Duplicate lane position");
                            }
                        }
                        Collections.sort(lanes, Comparator.comparingInt(l -> l.position));
                        String desc = readString(ps, 3, payload);
                        if (desc == null) {
                            desc = existing != null ? existing.description : null;
                        }
                        LinkedHashMap<Integer, HudLaneGuidance> map = new LinkedHashMap<>(laneGuidances);
                        map.put(laneIndex, new HudLaneGuidance(laneIndex, lanes, desc));
                        while (map.size() > 8) {
                            Iterator<Integer> it = map.keySet().iterator();
                            if (it.hasNext()) {
                                it.next();
                                it.remove();
                            }
                        }
                        laneGuidances.clear();
                        laneGuidances.putAll(map);
                    }
                }
            }
        } catch (ProtocolException e) {
            // 参照实现 o20.f catch_6c：清空车道态并记日志，随后仍走 b() 刷新
            laneGuidances.clear();
            activeLaneGuidanceIndex = null;
            showingLaneGuidance = null;
        }
        // 参照实现 f() 0x5204 分支：g==1 或仍有 maneuver 数据时刷新 ze1
        if (routeState == null || routeState.intValue() != 1) {
            if (order.isEmpty() && records.isEmpty()) {
                refreshActiveIndex();
                return BydHudRouteChange.NONE;
            }
        }
        buildSnapshot();
        return BydHudRouteChange.GUIDANCE;
    }

    /** 参照实现 qg1.T()：position 未设跳过；status 未设或已达 8 条则跳过该条（不抛异常）。 */
    private static void flushLane(
            Integer pos, Integer status, List<Integer> angles, Integer highlight, List<HudLane> out) {
        if (pos == null) {
            return;
        }
        if (status == null || out.size() >= 8) {
            return;
        }
        out.add(new HudLane(pos.intValue(), status.intValue(), angles, highlight));
    }

    /** 解析一个 param 2 子组（参照实现 qg1.S 内层循环 + qg1.U/T）。 */
    private static void parseLaneGroup(byte[] buf, int groupOff, int groupLen, List<HudLane> out)
            throws ProtocolException {
        byte[] group = new byte[groupLen];
        System.arraycopy(buf, groupOff, group, 0, groupLen);
        List<Param> inner = parseTlv(group);

        Integer curPos = null;
        Integer curStatus = null;
        List<Integer> curAngles = new ArrayList<>();
        Integer curHighlight = null;

        for (Param p : inner) {
            byte[] value = new byte[p.len];
            System.arraycopy(group, p.off, value, 0, p.len);
            if (p.id == 0) {
                flushLane(curPos, curStatus, curAngles, curHighlight, out);
                curPos = laneU(value);
                curStatus = null;
                curAngles = new ArrayList<>();
                curHighlight = null;
            } else if (p.id == 1) {
                if (curPos == null || curStatus != null || value.length != 1) {
                    throw new ProtocolException("Failed requirement.");
                }
                curStatus = value[0] & 0xFF;
            } else if (p.id == 2) {
                if (curPos == null || value.length == 0) {
                    throw new ProtocolException("Failed requirement.");
                }
                int i = 0;
                while (i < value.length) {
                    if (curAngles.size() >= 16) {
                        throw new ProtocolException("Check failed.");
                    }
                    if (i + 1 < value.length) {
                        curAngles.add((int) (short) (((value[i] & 0xFF) << 8) | (value[i + 1] & 0xFF)));
                        i += 2;
                    } else {
                        curAngles.add(value[i] & 0xFF);
                        i++;
                    }
                }
            } else if (p.id == 3) {
                if (curPos == null || curHighlight != null) {
                    throw new ProtocolException("Failed requirement.");
                }
                curHighlight = (int) (short) laneU(value);
            }
        }
        flushLane(curPos, curStatus, curAngles, curHighlight, out);
    }

    /** 参照实现 qg1.U()：1 字节→u8，2 字节→u16 BE，其余抛。 */
    private static int laneU(byte[] value) throws ProtocolException {
        if (value.length == 1) {
            return value[0] & 0xFF;
        }
        if (value.length == 2) {
            return ((value[1] & 0xFF) | ((value[0] & 0xFF) << 8));
        }
        throw new ProtocolException("Failed requirement.");
    }

    // ================= 参照实现 o20.b() 快照 =================
    private void buildSnapshot() {
        refreshActiveIndex();
        Integer activeId = orderKnown
                ? (order.isEmpty() ? null : order.get(0))
                : fallbackIndex;
        Rec rec = activeId != null ? records.get(activeId) : null;
        Integer type = rec != null ? rec.type : null;
        if (rec == null || type == null) {
            type = (routeState != null && routeState.intValue() == 2) ? Integer.valueOf(12) : null;
        }
        int cls;
        if (type != null) {
            cls = maneuverClass(type.intValue());
        } else {
            cls = 0;
        }
        if (routeState != null && routeState.intValue() == 2 && rec == null) {
            cls = 10;
        }
        String nextRoad = rec != null ? (rec.afterRoad != null ? rec.afterRoad : rec.description) : null;
        int dist;
        if (param10Distance != null) {
            dist = param10Distance.intValue();
        } else if (rec != null && rec.distance != null) {
            dist = rec.distance.intValue();
        } else {
            dist = 0;
        }
        int exit = 0;
        int raw = -1;
        if (type != null) {
            raw = type.intValue();
            if (raw >= 28 && raw < 47) {
                exit = raw - 27;
            }
        }
        navActive = true;
        navClass = cls;
        navDistance = dist;
        navNextRoad = nextRoad;
        navRawType = raw;
        navRoundaboutExit = exit;
        navRemainingMeters = param7RemainingMeters != null
                ? Long.valueOf(param7RemainingMeters.intValue()) : null;
        navRemainingSeconds = param6RemainingSeconds;
        routeActive = true;
        distanceMeters = dist;
        remainingMeters = navRemainingMeters;
        remainingSeconds = navRemainingSeconds;
        roundaboutExit = exit;
        refreshManeuversProjection();
    }

    private void setInactiveSnapshot() {
        navActive = false;
        navClass = 0;
        navDistance = 0;
        navNextRoad = null;
        navRawType = -1;
        navRoundaboutExit = 0;
        routeActive = false;
        distanceMeters = 0;
        roundaboutExit = 0;
    }

    private void refreshActiveIndex() {
        if (orderKnown) {
            activeIndex = order.isEmpty() ? -1 : order.get(0).intValue();
        } else {
            activeIndex = fallbackIndex != null ? fallbackIndex.intValue() : -1;
        }
    }

    private void refreshManeuversProjection() {
        maneuvers.clear();
        for (java.util.Map.Entry<Integer, Rec> e : records.entrySet()) {
            Rec r = e.getValue();
            maneuvers.put(e.getKey(), new Maneuver(
                    r.afterRoad, r.description,
                    r.type != null ? r.type.intValue() : -1,
                    0, r.distance, r.laneIndex));
        }
    }

    /** 参照实现 o20.a()：全量重置（g 置 0 而非 null，与参照实现一致）。 */
    private void resetAll() {
        laneGuidances.clear();
        activeLaneGuidanceIndex = null;
        showingLaneGuidance = null;
        records.clear();
        order.clear();
        orderKnown = false;
        fallbackIndex = null;
        routeState = 0;
        inRoute = null;
        merchantRoad = null;
        currentRoad = "";
        param6RemainingSeconds = null;
        param7RemainingMeters = null;
        param10Distance = null;
        arrivalEpochSeconds = null;
        remainingMeters = null;
        remainingSeconds = null;
        refreshActiveIndex();
        refreshManeuversProjection();
        setInactiveSnapshot();
    }

    /** 参照实现 o20.b()：Apple maneuver 类型 → maneuverClass。 */
    static int maneuverClass(int raw) {
        if (raw == 0) return 9;
        if (raw == 1 || raw == 20 || raw == 22 || raw == 52) return 2;
        if (raw == 2 || raw == 21 || raw == 23 || raw == 53) return 3;
        if (raw == 3 || raw == 5 || raw == 8 || raw == 9
                || raw == 15 || raw == 16 || raw == 17 || raw == 51) return 9;
        if (raw == 11) return 0;
        if (raw == 4 || raw == 18 || raw == 19 || raw == 26) return 8;
        if (raw == 6) return 11;
        if (raw == 7) return 12;
        if (raw == 13) return 4;
        if (raw == 14) return 5;
        if (raw == 10 || raw == 12 || raw == 24 || raw == 25 || raw == 27) return 10;
        if (raw == 49) return 13;
        if (raw == 50) return 14;
        if (raw == 47) return 2;
        if (raw == 48) return 3;
        if (raw >= 28 && raw < 47) return 12;
        return 0;
    }

    public synchronized Maneuver activeManeuver() {
        if (!navActive) {
            return null;
        }
        Integer activeId = orderKnown
                ? (order.isEmpty() ? null : order.get(0))
                : fallbackIndex;
        return activeId != null ? maneuvers.get(activeId) : null;
    }

    public synchronized boolean clear() {
        boolean wasActive = routeActive;
        resetAll();
        return wasActive;
    }

    public synchronized HudLaneGuidance currentLaneGuidance() {
        if (Boolean.FALSE.equals(showingLaneGuidance)) {
            return null;
        }
        Integer idx = activeLaneGuidanceIndex;
        if (idx == null) {
            Integer activeId = orderKnown
                    ? (order.isEmpty() ? null : order.get(0))
                    : fallbackIndex;
            Rec rec = activeId != null ? records.get(activeId) : null;
            if (rec != null) {
                idx = rec.laneIndex;
            }
        }
        return idx != null ? laneGuidances.get(idx) : null;
    }

    public synchronized void updateTrafficLight(HudTrafficLight next) {
        this.trafficLight = next;
    }

    public synchronized HudTrafficLight currentTrafficLight(long nowMillis) {
        HudTrafficLight tl = trafficLight;
        return (tl != null && tl.isFresh(nowMillis)) ? tl : null;
    }

    public synchronized BydHudGuidance current() {
        if (!navActive) {
            return null;
        }
        int type = navRawType;
        boolean leftHand = false;
        int gaode = type >= 0 ? mapAppleToGaode(type, leftHand) : 0;
        int bydManeuver = mapGaodeToByd(gaode);
        String road = roadName();
        return new BydHudGuidance(
                navDistance, bydManeuver, gaode, road, arrivalEpochSeconds, type, navRoundaboutExit);
    }

    public synchronized BydAppleManeuver currentApple() {
        if (!navActive) {
            return null;
        }
        return new BydAppleManeuver(
                navDistance,
                navRawType,
                0,
                roadName(),
                navRemainingSeconds,
                navRemainingMeters,
                arrivalEpochSeconds);
    }

    /** 参照实现 p0.java：nextRoadName(非空白) → currentRoad(非空白) → ""。 */
    private String roadName() {
        if (!isBlank(navNextRoad)) {
            return navNextRoad;
        }
        if (!isBlank(merchantRoad)) {
            return merchantRoad;
        }
        return "";
    }

    private static int mapAppleToGaode(int type, boolean leftHandTraffic) {
        if (type >= 28 && type < 47) {
            int exitNum = type - 27;
            if (exitNum > 10) {
                return 13;
            }
            return leftHandTraffic ? (type + 7) : (type - 3);
        }
        switch (type) {
            case 1:
            case 20:
                return 1;
            case 2:
            case 21:
                return 2;
            case 3:
            case 5:
            case 8:
            case 9:
            case 11:
            case 51:
                return 11;
            case 4:
            case 18:
            case 19:
            case 26:
                return leftHandTraffic ? 10 : 9;
            case 6:
                return 13;
            case 7:
                return 24;
            case 10:
            case 12:
            case 24:
            case 25:
            case 27:
                return 48;
            case 13:
            case 22:
            case 49:
            case 52:
                return 3;
            case 14:
            case 23:
            case 50:
            case 53:
                return 4;
            case 47:
                return 7;
            case 48:
                return 8;
            default:
                return 0;
        }
    }

    private static int mapGaodeToByd(int gaode) {
        switch (gaode) {
            case 0:
                return 0;
            case 1:
            case 7:
                return 1;
            case 2:
            case 8:
                return 2;
            case 3:
                return 3;
            case 4:
                return 5;
            case 9:
                return 7;
            case 10:
                return 8;
            case 11:
                return 11;
            default:
                return 99;
        }
    }
}
