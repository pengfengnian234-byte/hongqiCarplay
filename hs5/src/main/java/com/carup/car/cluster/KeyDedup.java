package com.carup.car.cluster;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * 原车按键跨来源去重，逐条对应参照实现的主机包 x10.a(KeyEvent, String) 与 x10.g
 * （x10.java:122-201、244-252；过期判定在 bb.java:38-57）。
 * 纯 Java、无 Android 依赖。同一个物理键会从 Activity / HVCtrlService / 广播三个来源各到一次。
 *
 * <p>规则：
 * <ul>
 *   <li>最近记录（参照实现 x10.i0）：最多 128 条，只收带可用时间戳（downTime &gt; 0 或 eventTime &gt; 0）的事件。</li>
 *   <li>判重一：从新到旧找同 keyCode + action 的一条。本事件 downTime &gt; 0 时只比 downTime；
 *       任一侧 downTime ≤ 0 时才比 eventTime。</li>
 *   <li>判重二：没找到就按 (keyCode, action) 查最近一条，0 ≤ now − at &lt; 80ms，
 *       且「本事件没有可用时间戳，或那条记录没有可用时间戳」。</li>
 *   <li>判重后回放那条记录的 handled，不再分发。</li>
 *   <li>记录 10 秒过期。</li>
 * </ul>
 */
final class KeyDedup {

    /** 参照实现 x10.g：i0 满 128 条时删最旧的一条。 */
    static final int HISTORY_CAP = 128;
    static final long DUPLICATE_WINDOW_MS = 80L;
    /** 参照实现 bb.java:42-57：0 <= now - at < 10001 才保留（时钟倒退的记录也当过期）。 */
    static final long RETENTION_MS = 10_000L;
    /** (keyCode, action) → 最近一条 的保护上限；参照实现这张表没有上限，只靠 10 秒过期。 */
    static final int LAST_CAP = 512;

    /** 参照实现 w10。 */
    static final class Record {
        final int code;
        final int action;
        final long downTime;
        final long eventTime;
        final long at;
        boolean handled;

        Record(int code, int action, long downTime, long eventTime, long at, boolean handled) {
            this.code = code;
            this.action = action;
            this.downTime = downTime;
            this.eventTime = eventTime;
            this.at = at;
            this.handled = handled;
        }
    }

    /** 参照实现 x10.i0：新的在后。 */
    private final ArrayDeque<Record> history = new ArrayDeque<>();
    /** 参照实现 x10.h0：(keyCode, action) → 最近一条。 */
    private final LinkedHashMap<Long, Record> last = new LinkedHashMap<>();
    private final Object lock = new Object();

    static long keyOf(int code, int action) {
        return (((long) code) << 32) | (action & 0xFFFFFFFFL);
    }

    /** 参照实现 x10.java:151：「有可用时间戳」= downTime > 0 或 eventTime > 0。 */
    static boolean hasTimestamp(long downTime, long eventTime) {
        return downTime > 0L || eventTime > 0L;
    }

    /** 参照实现 x10.java:166-168 的匹配条件。 */
    static boolean sameEvent(Record r, int code, int action, long downTime, long eventTime) {
        if (r.code != code || r.action != action) {
            return false;
        }
        if (downTime > 0L && r.downTime == downTime) {
            return true;
        }
        return (downTime <= 0L || r.downTime <= 0L) && eventTime > 0L && r.eventTime == eventTime;
    }

    /** 参照实现 x10.java:176：0 <= now - at < 80。 */
    static boolean inDuplicateWindow(long nowMs, long atMs) {
        long delta = nowMs - atMs;
        return delta >= 0L && delta < DUPLICATE_WINDOW_MS;
    }

    /** 参照实现 bb.java:42-57 的保留条件取反。 */
    static boolean isExpired(long nowMs, long atMs) {
        long delta = nowMs - atMs;
        return delta < 0L || delta >= RETENTION_MS + 1L;
    }

    private void appendHistory(Record r) {
        if (history.size() >= HISTORY_CAP) {
            history.removeFirst();
        }
        history.addLast(r);
    }

    private void evictExpired(long nowMs) {
        while (!history.isEmpty() && isExpired(nowMs, history.getFirst().at)) {
            history.removeFirst();
        }
        while (!history.isEmpty() && isExpired(nowMs, history.getLast().at)) {
            history.removeLast();
        }
        Iterator<Record> it = last.values().iterator();
        while (it.hasNext()) {
            if (isExpired(nowMs, it.next().at)) {
                it.remove();
            }
        }
    }

    private Record findDuplicate(int code, int action, long downTime, long eventTime, long nowMs) {
        Iterator<Record> it = history.descendingIterator();
        while (it.hasNext()) {
            Record r = it.next();
            if (sameEvent(r, code, action, downTime, eventTime)) {
                return r;
            }
        }
        Record lastRec = last.get(keyOf(code, action));
        if (lastRec == null) {
            return null;
        }
        // 「80ms 内」且「本事件没有可用时间戳，或那条记录没有可用时间戳」
        if (!inDuplicateWindow(nowMs, lastRec.at)) {
            return null;
        }
        if (hasTimestamp(downTime, eventTime) && hasTimestamp(lastRec.downTime, lastRec.eventTime)) {
            return null;
        }
        return lastRec;
    }

    /**
     * 分发之前调用（参照实现 x10.a）。
     *
     * @return null = 首次见到，已登记（handled 暂按 true，分发后用 {@link #noteHandled} 回填）；
     *         非 null = 重复事件，值是那条记录的 handled，调用方按它决定吞掉还是继续，不再分发。
     */
    Boolean accept(int code, int action, long downTime, long eventTime, long nowMs) {
        synchronized (lock) {
            evictExpired(nowMs);
            Record dup = findDuplicate(code, action, downTime, eventTime, nowMs);
            if (dup != null) {
                // 参照实现判重分支同样调 g()：本事件带时间戳时再记一条（handled 取被回放的那条）
                if (hasTimestamp(downTime, eventTime)) {
                    appendHistory(new Record(code, action, downTime, eventTime, nowMs, dup.handled));
                }
                return dup.handled;
            }
            Record rec = new Record(code, action, downTime, eventTime, nowMs, true);
            last.put(keyOf(code, action), rec);
            if (last.size() > LAST_CAP) {
                Iterator<Long> keys = last.keySet().iterator();
                keys.next();
                keys.remove();
            }
            if (hasTimestamp(downTime, eventTime)) {
                appendHistory(rec);
            }
            return null;
        }
    }

    /** 分发之后回填 handled（参照实现 x10.java:196 把分发结果一起记进 w10）。只认 accept 登记的那一条。 */
    void noteHandled(int code, int action, long downTime, long eventTime, long nowMs, boolean handled) {
        synchronized (lock) {
            Record rec = last.get(keyOf(code, action));
            if (rec != null && rec.at == nowMs && rec.downTime == downTime && rec.eventTime == eventTime) {
                rec.handled = handled;
            }
            Iterator<Record> it = history.descendingIterator();
            while (it.hasNext()) {
                Record r = it.next();
                if (r.at == nowMs && r.code == code && r.action == action
                        && r.downTime == downTime && r.eventTime == eventTime) {
                    r.handled = handled;
                    break;
                }
            }
        }
    }

    void clear() {
        synchronized (lock) {
            history.clear();
            last.clear();
        }
    }
}
