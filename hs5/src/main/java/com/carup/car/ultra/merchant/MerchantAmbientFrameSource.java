package com.carup.car.ultra.merchant;

import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Objects;

/**
 * 参照实现 r64 氛围边框（r64，字节码 301-708 的 a()/b()）所需的最小数据链逐段移植：
 *
 *  - {@link Slot}   = 参照实现 n44（单帧槽，a(epoch, now) 新鲜度判定）
 *  - {@link Frames} = 参照实现 p44（a=主帧槽 s44.d.a，b=联动帧槽 s44.d.b；p44.b() 联动写入校验）
 *  - {@link Palette} = 参照实现 me1.a[7]（32 色）+ o44.c（10 色序号表）
 *  - {@link Rhythm} = 参照实现 o44（颜色序号步进 / onset 201ms 窗口 / travel 积分）
 *  - {@link EdgePaths} = 参照实现 l8()（INSTRUMENT 12..1908 / MAIN 12..3828 圆角 r18 路径与 PathMeasure）
 *  - {@link #ambientGate} = 参照实现 r64.b(now)：ambientMusicActive(r64.v0) && settings.v(ambientEdge) && settings.j(linkedLyrics)
 *    && (demo || s44.d.b.a(l44.a(epoch), now) != null)
 *
 * 不含参照实现 s44 的车机 TX 写入、恢复状态机与 executor 调度（那些在 {@code AmbientRhythmController}）。
 */
public final class MerchantAmbientFrameSource {
    private MerchantAmbientFrameSource() { }

    /** 参照实现 ft2.e：Kotlin coerceIn（double）。 */
    public static double clamp(double v, double min, double max) {
        if (min <= max) return v < min ? min : (v > max ? max : v);
        throw new IllegalArgumentException("Cannot coerce value to an empty range: maximum "
                + max + " is less than minimum " + min + '.');
    }

    /** 参照实现 ft2.f / ft2.g / ft2.h：Kotlin coerceIn。 */
    public static float clamp(float v, float min, float max) {
        if (min <= max) return v < min ? min : (v > max ? max : v);
        throw new IllegalArgumentException("Cannot coerce value to an empty range: maximum "
                + max + " is less than minimum " + min + '.');
    }

    public static int clamp(int v, int min, int max) {
        if (min <= max) return v < min ? min : (v > max ? max : v);
        throw new IllegalArgumentException("Cannot coerce value to an empty range: maximum "
                + max + " is less than minimum " + min + '.');
    }

    public static long clamp(long v, long min, long max) {
        if (min <= max) return v < min ? min : (v > max ? max : v);
        throw new IllegalArgumentException("Cannot coerce value to an empty range: maximum "
                + max + " is less than minimum " + min + '.');
    }

    /** 参照实现 l22.F：四舍五入（参照实现 s44.g 用于 level 计算）。 */
    public static long round(double v) {
        return Math.round(v);
    }

    // ------------------------------------------------------------------ n44 / p44

    /** 参照实现 n44：单帧槽。 */
    public static final class Slot {
        public volatile MerchantAmbientFrame frame;

        /** n44.a(epoch, now)：frame != null && frame.epoch == epoch && 0 \u2264 now - at < 801。 */
        public MerchantAmbientFrame fresh(long epoch, long nowMs) {
            MerchantAmbientFrame f = frame;
            if (f != null && f.epoch == epoch) {
                long age = nowMs - f.atMs;
                if (age >= 0L && age < 801L) return f;
            }
            return null;
        }

        public void clear() { frame = null; }
    }

    /** 参照实现 p44：两个帧槽 + 联动写入校验。 */
    public static final class Frames {
        public final Slot a = new Slot(); // s44.d.a（主帧，s44.g 写入）
        public final Slot b = new Slot(); // s44.d.b（联动帧，p44.b 写入；r64.a 消费）

        public synchronized void clear() {
            a.clear();
            b.clear();
        }

        /**
         * 参照实现 p44.b(frame, now, gate)：gate 为参照实现 x71.a()（这里用 boolean 表达 getLinkedAmbientActive）。
         * frame 非 null 时要求 0 \u2264 now - at < 801，且主槽存在同 epoch 的帧且节奏身份相同，且 gate 为真。
         */
        public synchronized void link(MerchantAmbientFrame frame, long nowMs, boolean gate) {
            MerchantAmbientFrame next = null;
            if (frame != null) {
                long age = nowMs - frame.atMs;
                MerchantAmbientFrame main = a.fresh(frame.epoch, nowMs);
                if (age >= 0L && age < 801L && main != null && main.sameRhythm(frame) && gate) {
                    next = frame;
                }
            }
            b.frame = next;
        }
    }

    // ------------------------------------------------------------------ me1 / o44.c

    /** 参照实现 me1.a[0..7]：8×32 色 saturated OEM 氛围表（row 1..8 × col 1..32）。 */
    public static final int[][] PALETTE_8X32 = {
            {16774645, 16774647, 16777215, 16777215, 16777215, 16777215, 16643583, 16446975, 16315903, 16184831, 16119295, 16119551, 16120063, 16120831, 16121343, 16121855, 16121854, 16121852, 16121850, 16121847, 16121846, 16121845, 16187381, 16318453, 16515061, 16646135, 16777207, 16776949, 16776949, 16775925, 16775157, 16774645},
            {16767966, 16767973, 16767982, 16767991, 16767998, 16571391, 16178175, 15653887, 15129599, 14736383, 14408703, 14409983, 14411775, 14414335, 14416383, 14417663, 14417915, 14417909, 14417901, 14417893, 14417887, 14483419, 14745563, 15204315, 13827987, 16318427, 16646107, 16776411, 16774619, 16772315, 16770267, 16768475},
            {16759231, 16759245, 16759263, 16759280, 16759292, 16366079, 15579647, 14662143, 13679103, 12827135, 12237567, 12174335, 12178175, 12182527, 12186623, 12189183, 12189688, 12189676, 12189661, 12189646, 12189634, 12320698, 12910521, 13828025, 13827987, 15859641, 16580537, 16775609, 16775609, 16767929, 16763833, 16760505},
            {16749468, 16749489, 16749517, 16749543, 16749563, 16159743, 14914559, 13472767, 11965439, 10654719, 9803263, 9675775, 9681663, 9688319, 9694463, 9698558, 9699316, 9699297, 9699274, 9699260, 9699232, 9830292, 10813331, 12255123, 13827987, 10092435, 16449427, 16774803, 16769427, 16762771, 16756371, 16751251},
            {16739704, 16739733, 16739771, 16739807, 16739833, 15887871, 14249471, 12283391, 10317311, 8416767, 7303167, 7176703, 7184895, 7193855, 7202303, 7208944, 7208944, 7208918, 7208856, 7208856, 7208829, 7339886, 8650605, 10616685, 12779373, 14810989, 16383853, 16773741, 16766573, 16757613, 16748909, 16741997},
            {16729684, 16729722, 16729769, 16729814, 16729848, 15681279, 13584127, 11093759, 8472319, 6244095, 4803071, 4612607, 4622591, 4634111, 4644607, 4651774, 4653036, 4653003, 4652964, 4652925, 4652892, 4915016, 6553414, 8978246, 11730758, 14286664, 16252742, 16772934, 16763718, 16752456, 16741446, 16732742},
            {16721205, 16721250, 16721305, 16721359, 16655862, 15476223, 12985855, 10036735, 7022079, 4335103, 2631679, 2442495, 2454271, 2467839, 2480383, 2488830, 2490344, 2490305, 2490260, 2490213, 2490174, 2752295, 4652837, 7536421, 10813221, 13827877, 16121637, 16772133, 16761125, 16748069, 16735013, 16724517},
            {16711701, 16711752, 16711816, 16714441, 16515316, 15335679, 12517631, 8913151, 5308671, 2228479, 255, 9983, 23039, 39423, 53503, 63740, 65510, 65463, 65412, 65356, 65310, 327424, 2555648, 5897984, 9830144, 13434624, 15924992, 16771584, 16758528, 16743168, 16728064, 16716032}
    };
    /** 参照实现 me1.a[7]：32 色（按序号 1..32 索引）。 */
    public static final int[] PALETTE_32 = PALETTE_8X32[7];
    /** 参照实现 o44.c：10 色序号表（不分模式）。 */
    public static final int[] COLOR_IDS = {1, 16, 28, 8, 22, 4, 30, 12, 26, 7};

    /** me1.a[7][seq-1] | 0xFF000000；seq 必须在 1..32。 */
    public static int colorFor(int seq) {
        if (seq < 1 || seq >= 33) {
            throw new IllegalArgumentException("Failed requirement.");
        }
        return PALETTE_32[seq - 1] | 0xFF000000;
    }

    /**
     * 参照实现 m44 构造 mask bit 1024 的原生色匹配（只影响 k 字段 nativeColor，不改 a 字段 color）：
     *  把 argb 归一化到 V=255，在 me1.b（row 1..8 × col 1..32，按行优先）里找加权距离最小的项，
     *  nativeColor = ((8 - row) * 32) + col，再 >230 → -3，>=227 → 227，>253 → 253。
     *  （参照实现 r64.a 画线用 m44.a 即原色；nativeColor 仅用于车机下发/调试。）
     */
    public static int nativeColorOf(int argb) {
        int r = (argb >>> 16) & 255;
        int g = (argb >>> 8) & 255;
        int b = argb & 255;
        int max = Math.max(r, Math.max(g, b));
        if (max < 1) max = 1;
        int nr = (r * 255) / max;
        int ng = (g * 255) / max;
        int nb = (b * 255) / max;
        int bestRow = 1;
        int bestCol = 1;
        long best = -1L;
        for (int row = 1; row <= 8; row++) {
            for (int col = 1; col <= 32; col++) {
                int c = PALETTE_8X32[row - 1][col - 1];
                long dr = ((c >>> 16) & 255) - nr;
                long dg = ((c >>> 8) & 255) - ng;
                long db = (c & 255) - nb;
                long dist = (db * 3 * db) + (dg * 4 * dg) + (dr * 2 * dr);
                if (best < 0L || best > dist) {
                    best = dist;
                    bestRow = row;
                    bestCol = col;
                }
            }
        }
        int nativeColor = ((8 - bestRow) * 32) + bestCol;
        if (nativeColor > 230) {
            nativeColor -= 3;
        } else if (nativeColor >= 227) {
            nativeColor = 227;
        }
        return nativeColor > 253 ? 253 : nativeColor;
    }

    // ------------------------------------------------------------------ o44

    /**
     * 参照实现 o44：每个「分析纪元」(j44.b) 新建一个实例的状态。
     *  b/g/h/i = 上次 bg2 快照（sourceId/beatIndex/analysisEpoch/onset 时刻）
     *  f = 上次 onset 真实时刻；j = travel 积分；k = 上次积分时刻；d = 已消费 colorSeq；e = 当前 onset 的 colorSeq+1
     *  a = 实例序号（AtomicLong 递增）
     */
    public static final class Rhythm {
        private static long instances = 0L;

        public final long id;
        public Long sourceId;
        public Long beatIndex;
        public Long analysisEpoch;
        public Long lastOnsetAt;
        public float travel;
        public Long lastTravelAt;
        public Long sequenceStep;
        public long consumedSeq = -1L;

        public Rhythm() {
            synchronized (Rhythm.class) {
                id = ++instances;
            }
        }

        /** 参照实现 o44.a(frame)：主消费侧（s44.h）回写已消费序号；这里按 m44.m/ rhythmEffectId 校验。 */
        public synchronized void ack(MerchantAmbientFrame frame) {
            Long step = frame.rhythmSequenceStep;
            if (step != null) {
                long v = step.longValue();
                if (frame.rhythmEffectId == this.id
                        && java.util.Objects.equals(frame.rhythmSourceId, this.sourceId)
                        && java.util.Objects.equals(frame.rhythmAnalysisEpoch, this.analysisEpoch)
                        && v == consumedSeq + 1L) {
                    consumedSeq = v;
                    if (sequenceStep != null && sequenceStep.longValue() == v) {
                        sequenceStep = null;
                    }
                }
            }
        }

        /**
         * 参照实现 s44.g() 241-318 行 synchronized(o44) 段：根据本次分析脉冲 {@code pulse} 产出 m44 帧（或 null）。
         * 对应关系：
         *  o44.g = sourceId，o44.h = analysisEpoch，o44.i = beatIndex（上次），o44.d = 已消费 colorSeq，
         *  o44.e = 当前 onset 的 colorSeq+1，o44.f = onset 真实时刻，o44.j = travel，o44.k = 上次 travel 积分时刻。
         *
         * @param pulse   参照实现 bg2（MerchantBeatAnalyzer.Beat）：a=sourceId, b=colorStep, c=strength, d=beatIndex, e=analysisEpoch, f=onsetAgeMs
         * @param nowMs   SystemClock.elapsedRealtime
         * @param cycleMs 参照实现 ft2.h(1000, 500, 4000) = 1000
         * @param epoch   j44.b（帧 g 字段）
         * @param epochStartMs o44.b（本 o44 首次积分时刻；帧 e=elapsed 字段 = now - o44.b）
         * @param rhythmMode j74.q（参照实现 s44.g:343 m44.a(..., j74.q, 65471) 写入帧 q 字段）
         */
        public synchronized MerchantAmbientFrame step(Pulse pulse, long nowMs, long cycleMs, long epoch,
                                                       long epochStartMs, Integer rhythmMode) {
            if (pulse == null) {
                sourceId = null;
                beatIndex = null;
                return null;
            }
            long elapsed = nowMs - epochStartMs;
            double strength = clamp((double) pulse.strength, 0.0d, 1.0d);
            // 参照实现：iG3 = ft2.g(l22.F((iG2 - iG) * dE + iG), iG, iG2)，iG=5, iG2=8
            int level = clamp((int) round((3L * strength) + 5L), 5, 8);
            // z3：换了分析源或分析纪元 → 视为新 onset
            boolean z3;
            if (sourceId != null && sourceId.longValue() == pulse.sourceId) {
                z3 = analysisEpoch == null || analysisEpoch.longValue() != pulse.analysisEpoch;
            } else {
                z3 = true;
            }
            boolean z4;
            if (z3) {
                z4 = false;
            } else {
                long bi = pulse.beatIndex;
                z4 = bi > (beatIndex == null ? bi : beatIndex.longValue());
            }
            if (z3) {
                sequenceStep = null;
                sourceId = pulse.sourceId;
                analysisEpoch = pulse.analysisEpoch;
            }
            if (z4 || z3) {
                if (pulse.onsetAgeMs >= 0L && pulse.onsetAgeMs < 201L) {
                    sequenceStep = consumedSeq + 1L;
                    lastOnsetAt = nowMs - pulse.onsetAgeMs;
                }
            }
            beatIndex = pulse.beatIndex;
            // o44.e 失效：距 onset ≥ 201ms 则清
            Long step = sequenceStep;
            if (step != null) {
                long age = nowMs - lastOnsetAt;
                if (age < 0L || age >= 201L) {
                    sequenceStep = null;
                    step = null;
                }
            }
            if (step != null || consumedSeq >= 0L) {
                long seq = step != null ? step.longValue() : consumedSeq;
                int colorId = COLOR_IDS[(int) (seq % (long) COLOR_IDS.length)];
                if (colorId < 1 || colorId >= 33) {
                    throw new IllegalArgumentException("Failed requirement.");
                }
                int color = colorFor(colorId);
                float s = (float) strength;
                float travelPerMs = ((0.7f * s) + 0.65f) / (4L * cycleMs);
                if (lastTravelAt != null) {
                    travel = ((clamp(nowMs - lastTravelAt.longValue(), 0L, 800L) * travelPerMs) + travel) % 1.0f;
                }
                lastTravelAt = nowMs;
                // 参照实现 s44.java:312-318：第 7 个实参 beatStep = Long.valueOf(bg2.d)（本次分析的原始节拍序号）。
                // 改前这里写死 0L，帧里的 beatStep 恒为 0。
                return new MerchantAmbientFrame(color, level, s, cycleMs, elapsed, nowMs, epoch,
                        pulse.beatIndex, travel, travelPerMs, colorId, id, sequenceStep,
                        sequenceStep == null ? null : lastOnsetAt,
                        pulse.sourceId, pulse.analysisEpoch, rhythmMode);
            }
            return null;
        }
    }

    /** 参照实现 bg2（MusicRhythmPulse）：a=sourceId, b=colorStep, c=strength, d=beatIndex(uf2.o 原始), e=analysisEpoch, f=onsetAgeMs。 */
    public static final class Pulse {
        public final long sourceId;
        public final long colorStep;
        public final float strength;
        public final long beatIndex;
        public final long analysisEpoch;
        public final long onsetAgeMs;

        public Pulse(long sourceId, long colorStep, float strength, long beatIndex, long analysisEpoch,
                     long onsetAgeMs) {
            this.sourceId = sourceId;
            this.colorStep = colorStep;
            this.strength = strength;
            this.beatIndex = beatIndex;
            this.analysisEpoch = analysisEpoch;
            this.onsetAgeMs = onsetAgeMs;
        }
    }

    // ------------------------------------------------------------------ u44 (active write state machine, Phase B-1)

    /**
     * 参照实现 t44（u44.java 内 Pending）：一次已提交的目标帧 + 提交时刻 + 是否提交成功。
     */
    public static final class Pending {
        public final MerchantAmbientFrame frame;
        public final long issuedAt;
        public final boolean accepted;

        public Pending(MerchantAmbientFrame frame, long issuedAt, boolean accepted) {
            this.frame = frame;
            this.issuedAt = issuedAt;
            this.accepted = accepted;
        }
    }

    /**
     * 参照实现 u44 活跃分支（u44.java:159-545 / u44，字节码 365-1506）中除 Binder 读写之外的纯状态部分，
     * 逐段移植自字节码：
     *  <ul>
     *   <li>{@code k} = fi 环形队列（≤8，{@code addLast} 后 {@code while size>8 removeFirst}）；</li>
     *   <li>队列头过期：{@code head.a.g == m44.g && 0 <= now-head.b < 2001} 才保留，否则 {@code removeFirst; r++}
     *       （u44，字节码 2009-2075）；</li>
     *   <li>{@link #retrace} = u44.e(readback)：从队尾向前找第一个 {@code b(readback, t44.a)} 的旧帧 →
     *       {@code if !equals(j, t44.a) q++; j = t44.a; h.a(t44.a); d.b(t44.a)}（u44.java:82-104）；</li>
     *   <li>{@code i} = 当前 pending（t44）、{@code j} = 最近一次已验证帧；
     *       {@code b(readback, i.a)} → 验证通过（j=i.a, ack+link, i=null）；否则 {@code i.c && 0<=now-i.b<600} →
     *       "active readback mismatch; waiting for submitted target; original retained" + d(...)；否则 i=null；</li>
     *   <li>onset 过期：{@code m44.n != null && !(0 < now-n < 201) && readback.color != target.color} →
     *       "onset expired; waiting for newest beat; original retained" + d(...)（u44，字节码 1170-1224）；</li>
     *   <li>{@link #compatFrame} = u44.d：{@code m44.a(m44, j.a, j.b, 0, j.k, null, 130044)} —— 颜色/亮度/nativeColor
     *       取已验证的 j，其余（epoch/beatStep/effectId/m/n/o/p/q）保留 m44（mask 130044 解码：bit1/2/1024 清零 → 取 j；其余置位 → 取 m44）。</li>
     *  </ul>
     * 与参照实现一致：本类不做任何 Binder/时钟调用，全部由调用方传入 {@code now}；
     * 日志文案（u）由调用方按返回的状态码写 s44.c。
     */
    public static final class ActiveWriteState {
        /** 参照实现 u44.u = "active readback mismatch; waiting for submitted target; original retained" → 调 d(...) 返回。 */
        public static final int WAITING_FOR_SUBMITTED = 1;
        /** 参照实现 u44.u = "onset expired; waiting for newest beat; original retained" → 调 d(...) 返回。 */
        public static final int ONSET_EXPIRED = 2;
        /** 继续到颜色/亮度写入段。 */
        public static final int PROCEED = 3;

        public final ArrayDeque<Pending> k = new ArrayDeque<>();
        public Pending i;
        public MerchantAmbientFrame j;
        public long q;
        public long r;
        public boolean s;
        public boolean t;

        /** 参照实现 u44.b(v44, m44)：m44 != null && no1.c(v44, new v44(m44.k, m44.b))。 */
        public static boolean matches(AmbientSnapshotLike readback, MerchantAmbientFrame frame) {
            return frame != null && readback != null && readback.color() == frame.nativeColor
                    && readback.brightness() == frame.level;
        }

        /** 参照实现 u44.g()：i=null; j=null; k.clear()。 */
        public void reset() {
            i = null;
            j = null;
            k.clear();
        }

        /**
         * 参照实现 u44.e(readback)：listIterator(k.size()) 向前，首个 {@code b(readback, t44.a)} 命中 →
         * {@code if !no1.c(j, t44.a) q++; j=t44.a; h.a(t44.a); d.b(t44.a)}。
         * 返回命中的帧（供调用方 ack+link），未命中返回 null。
         */
        public MerchantAmbientFrame retrace(AmbientSnapshotLike readback) {
            Iterator<Pending> it = k.descendingIterator();
            while (it.hasNext()) {
                Pending p = it.next();
                if (matches(readback, p.frame)) {
                    if (!Objects.equals(j, p.frame)) {
                        q++;
                    }
                    j = p.frame;
                    return p.frame;
                }
            }
            return null;
        }

        /** 参照实现 u44.d(m44, readback, j)：j 经 b(readback,j) 校验，通过则构造兼容帧并 h(...) 发布。 */
        public MerchantAmbientFrame compatFrame(MerchantAmbientFrame m44, AmbientSnapshotLike readback,
                                                 MerchantAmbientFrame jFrame) {
            MerchantAmbientFrame verified = jFrame;
            if (verified != null && !matches(readback, verified)) {
                verified = null;
            }
            if (verified == null) {
                return null;
            }
            // m44.a(m44, j.a, j.b, 0, j.k, null, 130044)：bit1/2/1024 清 → 取 j 的 a/b/k；其余位 → 取 m44
            return new MerchantAmbientFrame(verified.color, verified.level, m44.strength, m44.cycleMs, m44.elapsedMs,
                    m44.atMs, m44.epoch, m44.beatStep, m44.travel, m44.travelPerMs, verified.nativeColor,
                    m44.rhythmEffectId, m44.rhythmSequenceStep, m44.rhythmOnsetAt, m44.rhythmSourceId,
                    m44.rhythmAnalysisEpoch, m44.rhythmMode);
        }

        /**
         * 活跃分支前半段（u44，字节码 1083-1224）：队列头过期 → e(readback) → pending-i 处理 → onset 过期检查。
         * 返回 WAITING_FOR_SUBMITTED/ONSET_EXPIRED 时调用方应：
         *  - 对 {@link #publish} 中每帧按序 ack+link（= h.a + d.b）；
         *  - 用 {@link #compatFrame}(m44, readback, j) 构造兼容帧再 ack+link 一次（= u44.h(d(...))，u44.h 内 o++）；
         *  - 更新状态文案并 return。
         * 返回 PROCEED 时调用方先对 {@link #publish} 逐帧 ack+link，再继续颜色/亮度写入段（{@link #afterWrite}）。
         */
        /** 本轮 beforeWrite 产出的待发布帧（按参照实现调用 h.a+d.b 的顺序：先 e() 回溯命中，再 pending-i 验证命中）。 */
        public final java.util.ArrayList<MerchantAmbientFrame> publish = new java.util.ArrayList<>(2);

        public int beforeWrite(MerchantAmbientFrame m44, AmbientSnapshotLike readback, long now) {
            publish.clear();
            // u44（字节码 2009-2075）队列头过期
            while (!k.isEmpty()) {
                Pending head = k.peekFirst();
                if (head != null) {
                    if (head.frame.epoch == m44.epoch) {
                        long age = now - head.issuedAt;
                        if (0L <= age && age < 2001L) {
                            break;
                        }
                    }
                }
                k.removeFirst();
                r++;
            }
            // u44.e(readback)：命中 → h.a(t44.a) + d.b(t44.a)
            MerchantAmbientFrame hit = retrace(readback);
            if (hit != null) {
                publish.add(hit);
            }
            // u44（字节码 1083-1167） pending-i：b(readback, i.a) → j=i.a; h.a; d.b; i=null
            Pending pi = i;
            if (pi != null) {
                if (matches(readback, pi.frame)) {
                    j = pi.frame;
                    publish.add(pi.frame);
                    i = null;
                } else if (pi.accepted && 0L <= now - pi.issuedAt && now - pi.issuedAt < 600L) {
                    return WAITING_FOR_SUBMITTED;
                } else {
                    i = null;
                }
            }
            // u44（字节码 1170-1224） onset 过期（v16=1：fresh = 0 < age < 201；!fresh && readback.color != target.color）
            if (m44.rhythmOnsetAt != null) {
                long age = now - m44.rhythmOnsetAt;
                boolean fresh = 0L < age && age < 201L;
                if (!fresh && readback != null && readback.color() != m44.nativeColor) {
                    return ONSET_EXPIRED;
                }
            }
            return PROCEED;
        }

        /**
         * 写入段之后（u44，字节码 1374-1403 + 1445-1485）：z4（有变化）→ i = new t44(m44, now, submitted)；addLast；
         * while size>8 removeFirst。返回 readback 与 target 不符时为 false（调用方走 "active readback mismatch" + e + d）。
         */
        public void afterWrite(MerchantAmbientFrame m44, boolean changed, boolean submitted, long now) {
            if (changed) {
                Pending p = new Pending(m44, now, submitted);
                i = p;
                k.addLast(p);
                while (k.size() > 8) {
                    k.removeFirst();
                }
            }
        }

        /** 读回相符（u44，字节码 1453-1472）：i=null; j=m44; 若 z4 则 s=z2（恢复进入前的 s）。 */
        public void verified(MerchantAmbientFrame m44, boolean changed, boolean sBefore) {
            i = null;
            j = m44;
            if (changed) {
                s = sBefore;
            }
        }
    }

    /** v44 的只读视图（color/brightness），供 u44 状态机与 {@link AmbientSnapshot} 解耦。 */
    public interface AmbientSnapshotLike {
        int color();
        int brightness();
    }

    /** {@link AmbientSnapshotLike} 的只读实现（= 参照实现 v44(color, brightness)）。 */
    public static final class Readback implements AmbientSnapshotLike {
        public final int color;
        public final int brightness;

        public Readback(int color, int brightness) {
            this.color = color;
            this.brightness = brightness;
        }

        @Override public int color() { return color; }
        @Override public int brightness() { return brightness; }
    }

    // ------------------------------------------------------------------ t54 / r54 (gear gate, Phase B-1)

    /**
     * 参照实现 r54（UltraGearReading）：raw 挡位 + 采样时刻 + validMillis + retainedMillis。
     *  a(now)：0 <= raw < 9 且 0 <= now-b <= c（valid 窗口）；b(now)：同上但用 d（retained 窗口）。
     *  参照实现 q54.java:160 构造：new r54(raw, elapsedRealtime, 1000L, 3000L)。
     */
    public static final class GearReading {
        public final int raw;
        public final long atMs;
        public final long validMs;
        public final long retainedMs;

        public GearReading(int raw, long atMs, long validMs, long retainedMs) {
            this.raw = raw;
            this.atMs = atMs;
            this.validMs = validMs;
            this.retainedMs = retainedMs;
        }

        public Integer valid(long nowMs) {
            if (raw < 0 || raw >= 9) return null;
            long age = nowMs - atMs;
            if (age < 0 || age > validMs) return null;
            return raw;
        }

        public Integer retained(long nowMs) {
            if (raw < 0 || raw >= 9) return null;
            long age = nowMs - atMs;
            if (age < 0 || age > retainedMs) return null;
            return raw;
        }
    }

    /** 参照实现 t54：P/N 允许 + 1s 稳定滞后状态机（t54.java:14-68）。 */
    public static final class GearGate {
        public Integer a;
        public boolean b;
        public Boolean c;
        public long d;

        /** 参照实现 t54.a()：b=false; c=null; d=0。 */
        public void reset() {
            b = false;
            c = null;
            d = 0L;
        }

        /**
         * 参照实现 t54.b(t54, z, z2, z3, r54, j, z4, z5, z6, i)（t54.java:14-66）：
         *  z=enabled/parkedMusic/output/!dismissed；z2=hasRoute；z3=mediaPresent；r54=gear；j=now；
         *  z4=allowP；z5=allowN；z6=false；i=mask（r64.v0 用 256：bit8 清 → 不允许时立即 false，无滞后）。
         *  gear 仅在 valid 窗口内有效（r54.a）；状态变化需稳定 >= 1000ms 才翻转 b。
         */
        public boolean update(boolean z, boolean z2, boolean z3, GearReading gear, long now,
                              boolean z4, boolean z5, boolean z6, int i) {
            boolean z8 = (i & 128) == 0;
            if ((i & 256) != 0) {
                z6 = false;
            }
            Integer numA = gear != null ? gear.valid(now) : null;
            Integer numB;
            if (numA != null) {
                numB = numA;
            } else if (gear == null || (numB = gear.retained(now)) == null || !b || !z6) {
                numB = null;
            }
            if (numA != null && a != null && !numA.equals(a)) {
                a = null;
            }
            if (a != null) {
                reset();
                return false;
            }
            if (!z || z2 || !z3 || numB == null) {
                reset();
                return false;
            }
            boolean z7 = (numB == 0 && z4) || (numB == 2 && z5);
            if (z8 && !z7) {
                reset();
                return false;
            }
            long j2;
            if (c != null && c == z7) {
                j2 = d;
                if (now < j2) {
                    c = z7;
                    d = now;
                    j2 = now;
                }
            } else {
                c = z7;
                d = now;
                j2 = now;
            }
            if (now - j2 >= 1000L) {
                b = z7;
            }
            return b;
        }
    }

    // ------------------------------------------------------------------ r64.b

    /**
     * 参照实现 r64.b(now)：氛围绘制总闸。
     *  第一参 ambientMusicActive = 参照实现 r64.v0（getAmbientMusicActive），由 AmbientRhythmController.ambientMusicActive() 提供；
     *  本闸门不含 getLinkedAmbientActive 的 (e||w)&&i 条件（那是 r64.a 中 MAIN 侧镜像分支用的）。
     *  历史误将 linkedAmbientActive 代入第一参，已改为严格等于参照实现 v0。
     *  linkedAmbientActive = r64.getLinkedAmbientActive：v0(参照实现 v0 = ambientMusicActive) && settings.j(linkedLyrics)
     *                                  && (settings.e(parkedLyrics) || settings.w(foliaLyrics)) && settings.i(ambientRhythm)
     *  settings.v = j74.ambientEdge，settings.j = j74.linkedLyrics
     *  demo || s44.d.b.a(l44.a(epoch), now) != null
     */
    public static boolean ambientGate(boolean ambientMusicActive, boolean ambientEdgeSetting,
                                      boolean linkedLyricsSetting, boolean demo,
                                      Slot linkedSlot, long epoch, long nowMs) {
        // r64.java:118-125 / r64（字节码 713-723）：v0 && c0.v && c0.j（无 (e||w)&&i 条件）
        if (!ambientMusicActive) return false;
        if (!ambientEdgeSetting || !linkedLyricsSetting) return false;
        if (demo) return true;
        return linkedSlot != null && linkedSlot.fresh(epoch, nowMs) != null;
    }

    /** 参照实现 r64.getLinkedAmbientActive$common()（r64，字节码 2088-2115）：v0 && j && (e || w) && i。 */
    public static boolean linkedAmbientActive(boolean ambientMusicActive, MerchantNavSettings s) {
        // 仅用于 r64.a 的 "linked && w54==MAIN → translate(-1920,0)" 镜像分支（r64，字节码 438），不参与 r64.b 闸门
        if (!ambientMusicActive) return false;
        if (s.linkedLyrics) {
            return (s.parkedLyrics || s.foliaLyrics) && s.ambientRhythm;
        }
        return false;
    }

    // ------------------------------------------------------------------ l8

    /** 参照实现 l8()：INSTRUMENT 路径 12..1908（单屏）与 MAIN 路径 12..3828（双屏拼接），r18 圆角。 */
    public static final class EdgePaths {
        public final Path a = new Path();
        public final Path b = new Path();
        public final Path c = new Path();
        public final PathMeasure d = new PathMeasure();
        public final PathMeasure e = new PathMeasure();
        public final Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);

        public EdgePaths() {
            f.setStyle(Paint.Style.STROKE);
            f.setStrokeCap(Paint.Cap.ROUND);
            f.setStrokeJoin(Paint.Join.ROUND);
            RectF rect = new RectF(12.0f, 12.0f, 1908.0f, 708.0f);
            a.addRoundRect(rect, 18.0f, 18.0f, Path.Direction.CW);
            d.setPath(a, true);
            rect.right = 3828.0f;
            b.addRoundRect(rect, 18.0f, 18.0f, Path.Direction.CW);
            e.setPath(b, true);
        }
    }

    // ------------------------------------------------------------------ r64.a 纯数学

    /**
     * 参照实现 r64.a() 中流光段位置（字节码 :goto_f0 循环）的纯计算：
     *  progress = ((ft2.h(now - frame.at, 0, 800) * travelPerMs + travel) % 1)
     *  head = length * progress；span = length * 0.09；segLen = span / 6
     *  end_i = (head - i*segLen) % length；start_i = (end_i - segLen - 3) % length；（负数取模按 Java rem 语义保留）
     *  循环内参照实现用 length + rem 再 rem 两次归一到 [0, length)。
     */
    public static float progress(MerchantAmbientFrame frame, long nowMs) {
        long d = clamp(nowMs - frame.atMs, 0L, 800L);
        return ((d * frame.travelPerMs) + frame.travel) % 1.0f;
    }

    public static float normalize(float v, float length) {
        float r = v % length;
        return (length + r) % length;
    }

    /** 参照实现 r64.a 基线描边 alpha：(int)(ft2.f(strength,0,1) * 36 + 44)。 */
    public static int baseAlpha(float strength) {
        return (int) (clamp(strength, 0f, 1f) * 36.0f) + 44;
    }

    /** 参照实现 r64.a 第 i 段描边 alpha：(int)((ft2.f(strength,0,1) * 0.52 + 0.48) * (190 - i*27))。 */
    public static int segmentAlpha(float strength, int i) {
        return (int) ((clamp(strength, 0f, 1f) * 0.52f + 0.48f) * (float) (190 - i * 27));
    }
}
