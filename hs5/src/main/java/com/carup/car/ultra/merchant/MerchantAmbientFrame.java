package com.carup.car.ultra.merchant;

/**
 * 参照实现 m44（UltraAmbientEdgeFrame）的逐字段源码版：r64.a() 唯一消费的氛围帧。
 *
 * 字段与参照实现 m44.java 同序同名（字母字段按 Kotlin 属性语义命名）：
 *  color        a   画笔颜色（me1.a[7][seq-1] | 0xFF000000）
 *  level        b   亮度档（5..8，ft2.g(5 + 3*strength, 5, 8)）
 *  strength     c   节拍强度（0..1）
 *  cycleMs      d   一个流光周期的毫秒数（ft2.h(1000, 500, 4000)）
 *  elapsedMs    e   本 epoch 内经过的毫秒数
 *  atMs         f   帧生成时刻（SystemClock.elapsedRealtime）
 *  epoch        g   分析纪元（o44 序号；epoch 不同则帧作废）
 *  beatStep     h   本次音源节拍分析的原始节拍序号（bg2.d = uf2.o，s44.java:312 Long.valueOf(bg2Var.d)）；预览帧与 m44.a() 覆盖时可空/为 0
 *  travel       i   流光当前位置（0..1，按 travelPerMs 累积）
 *  travelPerMs  j   每毫秒推进量（(0.7*strength + 0.65) / (4*cycleMs)）
 *  nativeColor  k   原生调色板序号（1..32），m44 构造时若 \&1024 会按 me1 转换；s44.g() 直接传 i3 不转换
 *  rhythmEffectId l o44.a（本 o44 实例序号）
 *  rhythmSequenceStep m  o44.e（本次 onset 对应的 colorSeq+1，仅 onsetAge<201ms 时存在）
 *  rhythmOnsetAt n  o44.f（onset 时刻 = now - bg2.f）
 *  rhythmSourceId o  bg2.a（分析器源 id）
 *  rhythmAnalysisEpoch p bg2.e（分析纪元）
 *  rhythmMode     q  j74.q（当前节奏模式；m44 构造 mask 32768 时为 null，s44.g() 经 m44.a(..., 65471) 保留 j74.q）
 */
public final class MerchantAmbientFrame {
    public final int color;
    public final int level;
    public final float strength;
    public final long cycleMs;
    public final long elapsedMs;
    public final long atMs;
    public final long epoch;
    public final long beatStep;
    public final float travel;
    public final float travelPerMs;
    public final int nativeColor;
    public final long rhythmEffectId;
    public final Long rhythmSequenceStep;
    public final Long rhythmOnsetAt;
    public final Long rhythmSourceId;
    public final Long rhythmAnalysisEpoch;
    /** 参照实现 m44.q：zf2 枚举（节奏模式）。v2 用 UltraEntertainmentConfig.RHYTHM_MODE_*（int）表示；null = 参照实现 mask 32768 默认。 */
    public final Integer rhythmMode;

    /** 参照实现 m44 构造 mask 32768（m/n/o/p/q 取默认 null）：供 demo 帧与测试使用。 */
    public MerchantAmbientFrame(int color, int level, float strength, long cycleMs, long elapsedMs,
                                long atMs, long epoch, long beatStep, float travel, float travelPerMs,
                                int nativeColor, long rhythmEffectId, Long rhythmSequenceStep,
                                Long rhythmOnsetAt, Long rhythmSourceId, Long rhythmAnalysisEpoch) {
        this(color, level, strength, cycleMs, elapsedMs, atMs, epoch, beatStep, travel, travelPerMs,
                nativeColor, rhythmEffectId, rhythmSequenceStep, rhythmOnsetAt, rhythmSourceId,
                rhythmAnalysisEpoch, null);
    }

    /** 参照实现 m44(int a, int b, float c, long d, long e, long f, long g, Long h, float i, float j, int k, long l, Long m, Long n, Long o, Long p, zf2 q)。 */
    public MerchantAmbientFrame(int color, int level, float strength, long cycleMs, long elapsedMs,
                                long atMs, long epoch, long beatStep, float travel, float travelPerMs,
                                int nativeColor, long rhythmEffectId, Long rhythmSequenceStep,
                                Long rhythmOnsetAt, Long rhythmSourceId, Long rhythmAnalysisEpoch,
                                Integer rhythmMode) {
        this.color = color;
        this.level = level;
        this.strength = strength;
        this.cycleMs = cycleMs;
        this.elapsedMs = elapsedMs;
        this.atMs = atMs;
        this.epoch = epoch;
        this.beatStep = beatStep;
        this.travel = travel;
        this.travelPerMs = travelPerMs;
        this.nativeColor = nativeColor;
        this.rhythmEffectId = rhythmEffectId;
        this.rhythmSequenceStep = rhythmSequenceStep;
        this.rhythmOnsetAt = rhythmOnsetAt;
        this.rhythmSourceId = rhythmSourceId;
        this.rhythmAnalysisEpoch = rhythmAnalysisEpoch;
        this.rhythmMode = rhythmMode;
    }

    /** 参照实现 n44.a(epoch, now)：帧存在、epoch 相同且 0 \u2264 now-at \u226c 801 才算新鲜。 */
    public boolean isFresh(long nowMs) {
        return epoch >= 0 && nowMs - atMs >= 0L && nowMs - atMs < 801L;
    }

    /** 参照实现 m44.b()：节奏身份相同（l effectId / o sourceId / p analysisEpoch / q rhythmMode 四项）。 */
    public boolean sameRhythm(MerchantAmbientFrame other) {
        return other != null
                && rhythmEffectId == other.rhythmEffectId
                && java.util.Objects.equals(rhythmSourceId, other.rhythmSourceId)
                && java.util.Objects.equals(rhythmAnalysisEpoch, other.rhythmAnalysisEpoch)
                && java.util.Objects.equals(rhythmMode, other.rhythmMode);
    }

    /**
     * 参照实现 m44.equals（m44.java:154-165）：17 个字段全比（Float 字段用 Float.compare，Long/Integer 用 no1.c=Objects.equals）。
     * u44.e 的 {@code no1.c(u44.j, t44.a)} 与 {@code delayedMatches} 计数依赖此语义。
     */
    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof MerchantAmbientFrame)) return false;
        MerchantAmbientFrame o = (MerchantAmbientFrame) obj;
        return color == o.color && level == o.level && Float.compare(strength, o.strength) == 0
                && cycleMs == o.cycleMs && elapsedMs == o.elapsedMs && atMs == o.atMs && epoch == o.epoch
                && beatStep == o.beatStep
                && Float.compare(travel, o.travel) == 0 && Float.compare(travelPerMs, o.travelPerMs) == 0
                && nativeColor == o.nativeColor && rhythmEffectId == o.rhythmEffectId
                && java.util.Objects.equals(rhythmSequenceStep, o.rhythmSequenceStep)
                && java.util.Objects.equals(rhythmOnsetAt, o.rhythmOnsetAt)
                && java.util.Objects.equals(rhythmSourceId, o.rhythmSourceId)
                && java.util.Objects.equals(rhythmAnalysisEpoch, o.rhythmAnalysisEpoch)
                && java.util.Objects.equals(rhythmMode, o.rhythmMode);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hash(color, level, strength, cycleMs, elapsedMs, atMs, epoch, beatStep,
                travel, travelPerMs, nativeColor, rhythmEffectId, rhythmSequenceStep, rhythmOnsetAt,
                rhythmSourceId, rhythmAnalysisEpoch, rhythmMode);
        return result;
    }

    /**
     * 参照实现 m44.toString（m44.java:152-181）：17 个字段同序输出，类名用 v2 的。
     * {@code MerchantAmbientFrame(color=, level=, strength=, cycleMs=, elapsed=, at=, epoch=, beatStep=,
     * travel=, travelPerMs=, nativeColor=, rhythmEffectId=, rhythmSequenceStep=, rhythmOnsetAt=,
     * rhythmSourceId=, rhythmAnalysisEpoch=, rhythmMode=)}
     */
    @Override
    public String toString() {
        return "MerchantAmbientFrame(color=" + color
                + ", level=" + level
                + ", strength=" + strength
                + ", cycleMs=" + cycleMs
                + ", elapsed=" + elapsedMs
                + ", at=" + atMs
                + ", epoch=" + epoch
                + ", beatStep=" + beatStep
                + ", travel=" + travel
                + ", travelPerMs=" + travelPerMs
                + ", nativeColor=" + nativeColor
                + ", rhythmEffectId=" + rhythmEffectId
                + ", rhythmSequenceStep=" + rhythmSequenceStep
                + ", rhythmOnsetAt=" + rhythmOnsetAt
                + ", rhythmSourceId=" + rhythmSourceId
                + ", rhythmAnalysisEpoch=" + rhythmAnalysisEpoch
                + ", rhythmMode=" + rhythmMode
                + ")";
    }
}
