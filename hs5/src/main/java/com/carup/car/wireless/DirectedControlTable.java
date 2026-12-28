package com.carup.car.wireless;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * 定向 DNS 一个站点的实例表，纯 Java、不依赖 Android。对应参照实现的主机包
 * {@code mt3}（{@code mt3.java}）：三张 {@code LinkedHashMap}（PTR / SRV / TXT），键都是实例全名的小写形式。
 *
 * <ul>
 *   <li>{@link #apply} 是 {@code mt3.a(data, len, txId)}：解析 → 清掉到期项 → 写表 → 列出端点。
 *       TTL 按 {@code min(ttl, 120)} 秒计到期时刻，TTL 为 0 视为离场直接删；新键且表已 32 项时先删最早的一项。
 *       畸形应答整包丢弃，三张表一条都不改。</li>
 *   <li>{@link #buildQuestions} 是 {@code mt3.c(id)}：PTR 问题 + 对每个已知实例「缺 SRV 才问 SRV、缺 TXT 才问 TXT」。</li>
 * </ul>
 */
final class DirectedControlTable {

    /** 参照实现 mt3.a：TTL 上限 120 秒。 */
    static final long MAX_TTL_SECONDS = 120L;
    /** 参照实现 mt3.d：每张表上限 32 项，满了删最早的一项。 */
    static final int TABLE_CAPACITY = 32;

    private static final class Entry {
        /** PTR：目标名（{@link DirectedControlDns.Name}）；SRV：端口；TXT：id（可为 null）。 */
        final Object value;
        final long expires;

        Entry(Object value, long expires) {
            this.value = value;
            this.expires = expires;
        }
    }

    private final LongSupplier clock;
    private final LinkedHashMap<String, Entry> pointers = new LinkedHashMap<>();
    private final LinkedHashMap<String, Entry> servers = new LinkedHashMap<>();
    private final LinkedHashMap<String, Entry> texts = new LinkedHashMap<>();

    DirectedControlTable(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * 参照实现 mt3.a：解析一包应答并入表。
     *
     * @return 建表后的端点列表（含本次之前仍在有效期内的实例）；应答畸形或事务号非法时为空表，且不改动任何一张表。
     */
    synchronized List<DirectedBonjour.ControlEndpoint> apply(
            byte[] data, int length, int txId, Inet4Address station) {
        if (txId < 1 || txId >= 65536) {
            return Collections.emptyList();
        }
        List<DirectedControlDns.Record> records;
        try {
            records = DirectedControlDns.parse(data, length, txId);
        } catch (DirectedControlDns.MalformedResponse e) {
            return Collections.emptyList();
        }
        long now = purgeExpired();
        for (DirectedControlDns.Record r : records) {
            long expires = Math.min(r.ttl, MAX_TTL_SECONDS) * 1_000L + now;
            boolean goodbye = r.ttl == 0L;
            if (r.type == DirectedControlDns.SERVICE_TYPE_PTR) {
                put(pointers, r.name.key, r.name, expires, goodbye);
            } else if (r.type == DirectedControlDns.SERVICE_TYPE_SRV) {
                if (!r.alive) {
                    servers.remove(r.name.key);
                } else {
                    put(servers, r.name.key, r.port, expires, goodbye);
                }
            } else {
                put(texts, r.name.key, r.id, expires, goodbye);
            }
        }
        return endpoints(station);
    }

    /** 参照实现 mt3.c(id)：查询要发的问题，先清掉到期项。第一问固定是服务名的 PTR。 */
    synchronized List<DirectedControlDns.Question> buildQuestions() {
        purgeExpired();
        List<DirectedControlDns.Question> questions = new ArrayList<>();
        questions.add(new DirectedControlDns.Question(DirectedControlDns.SERVICE_LABELS,
                DirectedControlDns.SERVICE_TYPE_PTR));
        for (Map.Entry<String, Entry> e : pointers.entrySet()) {
            DirectedControlDns.Name target = (DirectedControlDns.Name) e.getValue().value;
            if (!servers.containsKey(e.getKey())) {
                questions.add(new DirectedControlDns.Question(target.labels, DirectedControlDns.SERVICE_TYPE_SRV));
            }
            if (!texts.containsKey(e.getKey())) {
                questions.add(new DirectedControlDns.Question(target.labels, DirectedControlDns.SERVICE_TYPE_TXT));
            }
        }
        return questions;
    }

    /** 三张表各自的条目数，依次是 PTR / SRV / TXT（诊断与测试用）。 */
    synchronized int[] sizes() {
        return new int[]{pointers.size(), servers.size(), texts.size()};
    }

    /** 参照实现 mt3.b()：删掉三张表里 {@code expires <= now} 的项，返回当前时刻。 */
    private long purgeExpired() {
        long now = clock.getAsLong();
        purge(pointers, now);
        purge(servers, now);
        purge(texts, now);
        return now;
    }

    private static void purge(LinkedHashMap<String, Entry> table, long now) {
        table.values().removeIf(entry -> entry.expires <= now);
    }

    /** 参照实现 mt3.d(map, key, value, expires, ttlZero)。 */
    private static void put(
            LinkedHashMap<String, Entry> table, String key, Object value, long expires, boolean ttlZero) {
        if (ttlZero) {
            table.remove(key);
            return;
        }
        if (!table.containsKey(key) && table.size() == TABLE_CAPACITY) {
            table.remove(table.keySet().iterator().next());
        }
        table.put(key, new Entry(value, expires));
    }

    /** 遍历 PTR 表，取同键的 SRV；SRV 缺失（含已离场）则跳过。主机地址用站点地址（参照实现 mt3.java:64-69）。 */
    private List<DirectedBonjour.ControlEndpoint> endpoints(Inet4Address station) {
        List<DirectedBonjour.ControlEndpoint> result = new ArrayList<>();
        for (Map.Entry<String, Entry> e : pointers.entrySet()) {
            Entry srv = servers.get(e.getKey());
            if (srv == null) {
                continue;
            }
            Entry txt = texts.get(e.getKey());
            DirectedControlDns.Name target = (DirectedControlDns.Name) e.getValue().value;
            result.add(new DirectedBonjour.ControlEndpoint(
                    target.labels.get(0), station, (Integer) srv.value, txt == null ? null : (String) txt.value));
        }
        return result;
    }
}
