package com.carup.car.ultra;

import com.carup.car.cluster.QisiRadioBridge;
import com.carup.car.cluster.QisiRadioBridge.Snapshot;
import com.carup.car.cluster.QisiRadioBridge.Station;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ultra {@code radio} 动作的状态表，照参照实现 d84.b() = l13.i()
 * （l13.java:1077-1127）组，键序同参照实现。
 *
 * 改前 UltraEapBridge 把 QisiRadioBridge.Station 对象原样放进 values：UltraBplist.encode 对不认识的类型、
 * null、空 byte[] 都写 0x40，手机端收到的电台表是 [null, null, …]；current 没有当前台时是字符串 "none"，
 * source 是 "fm" / "none"，并缺 moduleCount / title / artist / album / artwork / lastError。
 *
 * 纯函数、不碰 android 类：单测可以直接驱动，再对结果跑 UltraBplist.encode 断言字节。
 */
public final class UltraRadioValues {
    private UltraRadioValues() {
    }

    /** 参照实现 g13.c()：一个台展开成 {id, name, shortName, ensemble}。 */
    public static Map<String, Object> stationValues(Station station) {
        Map<String, Object> m = new LinkedHashMap<>();
        String name = station.displayName();
        m.put("id", station.identifier());
        m.put("name", name);
        m.put("shortName", name);
        m.put("ensemble", station.band == QisiRadioBridge.BAND_FM ? "FM" : "AM");
        return m;
    }

    /**
     * 参照实现 l13.i()。
     *
     * @param null 时回空表：参照实现 ze.d 对 d84.b() == null 用空表（ze.java:93-96）。
     */
    public static Map<String, Object> build(Snapshot snap) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (snap == null) {
            return m;
        }
        String src = (snap.source != null && !snap.source.isEmpty())
                ? snap.source : QisiRadioBridge.SOURCE_QISI;
        m.put("source", src);
        m.put("moduleCount", Integer.valueOf(snap.moduleCount));
        m.put("available", Boolean.valueOf(snap.available));
        List<Object> stations = new ArrayList<>();
        if (snap.stations != null) {
            for (Station s : snap.stations) {
                stations.add(stationValues(s));
            }
        }
        m.put("stations", stations);
        m.put("current", snap.current != null ? snap.current.identifier() : null);
        m.put("title", title(snap.current));
        m.put("artist", "");
        m.put("album", "");
        m.put("artwork", new byte[0]);
        m.put("playing", Boolean.valueOf(snap.playing));
        m.put("unavailableReason", snap.lastError);
        m.put("lastError", snap.lastError);
        return m;
    }

    /** 参照实现 l13.i() 的 title：当前台的 text；空白则用显示名（g13.b()）；没有当前台是空串。 */
    static String title(Station current) {
        if (current == null) {
            return "";
        }
        if (current.text != null && !current.text.trim().isEmpty()) {
            return current.text;
        }
        return current.displayName();
    }
}
