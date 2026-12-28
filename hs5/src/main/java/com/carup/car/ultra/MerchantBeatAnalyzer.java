package com.carup.car.ultra;

import java.util.Arrays;

/**
 * 参照实现 dg2/tf2/de2/uf2/cg2 节拍分析器逐行移植（22hs5 工具输出 + 字节码）。
 *
 * 数据流（参照实现 el.v → p8 写线程）：
 *  - 每个 media AudioTrack 建一个分析器（采样率 8000..192000、1..2 声道）；
 *  - 每次成功写入的 PCM 喂 {@link #pcm(byte[], int, int, boolean)}；
 *  - 内部：LPF@40Hz（tf2 z=true）→ HPF@180Hz（tf2 z=false）级联 = 40–180Hz 低音带通，
 *    按 l = max(1, rate/100)（10ms 窗口）累计原始能量/低音能量，写入 256 环形队列；
 *  - {@link #beat(long, boolean, long, boolean)} 消费（参照实现 dg2.b）：回放头前进且未停滞时，
 *    重放环形队列到参照实现 accept 状态机（uf2 字段 + cg2.f 判定），输出节拍结果。
 */
public final class MerchantBeatAnalyzer {

    // ---- 参照实现 tf2：双二阶（Chamberlin 型）滤波器 ----
    static final class Tf2 {
        final double a, b, c, d, e;
        final double[] f, g;

        Tf2(int rate, int freqHz, int channels, boolean lowpass) {
            double w = (freqHz * 6.283185307179586d) / rate;
            double cos = Math.cos(w);
            double sin = Math.sin(w) / Math.sqrt(2.0d);
            double k = 1.0d / (1.0d + sin);
            this.a = (lowpass ? 1.0d + cos : 1.0d - cos) * 0.5d * k;
            this.b = (lowpass ? -(1.0d + cos) : 1.0d - cos) * k;
            this.c = this.a;
            this.d = (-2.0d) * cos * k;
            this.e = (1.0d - sin) * k;
            this.f = new double[channels];
            this.g = new double[channels];
        }

        double process(double x, int ch) {
            double s1 = a * x + f[ch];
            double s2 = b * x - d * s1;
            f[ch] = s2 + g[ch];
            g[ch] = c * x - e * s1;
            return s1;
        }
    }

    /** 参照实现 ag2：灵敏度/每色拍数/衰减毫秒/模式（含边界钳制）。 */
    public static final class Options {
        public final int sensitivity;   // 50..150，默认 100
        public final int beatsPerColor; // 1..8，默认 2
        public final int decayMs;       // 150..800，默认 350
        public final boolean smartMode; // false=BASS（默认）

        public Options(int sensitivity, int beatsPerColor, int decayMs, boolean smartMode) {
            this.sensitivity = clamp(sensitivity, 50, 150);
            this.beatsPerColor = clamp(beatsPerColor, 1, 8);
            this.decayMs = clamp(decayMs, 150, 800);
            this.smartMode = smartMode;
        }
    }

    /**
     * 参照实现 bg2（MusicRhythmPulse）消费结果：
     *  a sourceId, b colorStep = uf2.o / ag2.b(beatsPerColor), c strength, d beatIndex = uf2.o（原始累计节拍数）, e analysisEpoch, f onsetAgeMs。
     */
    public static final class Beat {
        public final long beatIndex;    // bg2.d = uf2.o（原始累计节拍数，o44.i 比较用）
        public final long colorStep;    // bg2.b = uf2.o / beatsPerColor
        public final float intensity;   // bg2.c = (1 - age/decay) * uf2.p
        public final long onsetAgeMs;   // bg2.f = 头位置距最近 onset 的毫秒
        public final long epoch;        // bg2.e = uf2.u（reset 次数）

        Beat(long beatIndex, long colorStep, float intensity, long onsetAgeMs, long epoch) {
            this.beatIndex = beatIndex;
            this.colorStep = colorStep;
            this.intensity = intensity;
            this.onsetAgeMs = onsetAgeMs;
            this.epoch = epoch;
        }
    }

    private final int rate;
    private final int channels;
    private final int windowFrames; // 参照实现 l = max(1, rate/100)

    // 参照实现 de2：LPF@40 + HPF@180
    private final Tf2 lp40;
    private final Tf2 hp180;

    // 参照实现 dg2 字段
    private long writtenFrames;      // m
    private boolean windowOpen;      // r
    private double sumRaw2;          // o
    private double sumBass2;         // p
    private int windowSamples;       // n
    private long nextWindowEnd;      // q

    // 参照实现 qm case9 环形队列
    private final long[] ringTime = new long[256];
    private final double[] ringRaw = new double[256];
    private final double[] ringBass = new double[256];
    private long ringWrite;
    private long ringRead;

    // 参照实现 uf2 状态
    private final double[] c = new double[5];
    private final double[] d = new double[5];
    private final double[] e = new double[5];
    private int ring5;
    private int fill5;
    private double h, i;
    private long lastAcceptFrame = -1;
    private double k = 1.0e-8d;
    private double l;
    private double m;
    private long lastOnsetMs = -1;   // n（毫秒）
    private long beats;              // o
    private float lastIntensity;     // p
    private long pendingOnsetFrame = -1; // q（帧）
    private boolean pendingBass;     // r
    private boolean pendingRaw;      // s
    private float currentIntensity;  // t
    private long epoch;              // u

    private long lastHeadFrame = -1;
    private long lastHeadMoveMs = -1;
    /** 参照实现 dg2.y：最近一次节拍查询的状态串，给氛围灯诊断行的 analysis= 段用（yf2.b）。 */
    private String state = "";
    private Options options;
    private long optionsEpoch;

    public MerchantBeatAnalyzer(int sampleRate, int channels, Options options) {
        if (sampleRate < 8000 || sampleRate >= 192001 || channels < 1 || channels >= 3) {
            throw new IllegalArgumentException("Failed requirement.");
        }
        this.rate = sampleRate;
        this.channels = channels;
        this.windowFrames = Math.max(1, sampleRate / 100);
        this.lp40 = new Tf2(sampleRate, 40, channels, true);
        this.hp180 = new Tf2(sampleRate, 180, channels, false);
        this.options = options != null ? options : new Options(100, 2, 350, false);
    }

    public synchronized void setOptions(Options next) {
        if (next != null && !sameOptions(next, this.options)) {
            // 参照实现 dg2.b：选项变化 → resetState + 清环形队列（f.i(j2, ed0(9))）
            this.options = next;
            resetState();
            ringRead = ringWrite;
        }
    }

    private static boolean sameOptions(Options a, Options b) {
        return a.sensitivity == b.sensitivity && a.beatsPerColor == b.beatsPerColor
                && a.decayMs == b.decayMs && a.smartMode == b.smartMode;
    }

    /** 参照实现 dg2.a：喂 PCM（写入成功路径调用）。 */
    public synchronized void pcm(byte[] b, int off, int len, boolean playing) {
        if (b == null || len <= 0) {
            return;
        }
        int frames = len / (channels * 2);
        if (frames <= 0) {
            return;
        }
        if (!playing) {
            writtenFrames += frames;
            windowOpen = false;
            return;
        }
        if (!windowOpen) {
            Arrays.fill(lp40.f, 0.0d);
            Arrays.fill(lp40.g, 0.0d);
            Arrays.fill(hp180.f, 0.0d);
            Arrays.fill(hp180.g, 0.0d);
            sumRaw2 = 0.0d;
            sumBass2 = 0.0d;
            windowSamples = 0;
            nextWindowEnd = writtenFrames + windowFrames;
            windowOpen = true;
        }
        for (int fr = 0; fr < frames; fr++) {
            long frameIndex = writtenFrames + fr;
            for (int ch = 0; ch < channels; ch++) {
                int idx = ((channels * fr) + ch) * 2 + off;
                double x = ((double) ((b[idx + 1] << 8) | (b[idx] & 255))) / 32768.0d;
                double bass = hp180.process(lp40.process(x, ch), ch);
                sumRaw2 += x * x;
                sumBass2 += bass * bass;
                windowSamples++;
            }
            if (frameIndex + 1 >= nextWindowEnd) {
                if (windowSamples > 0) {
                    if (ringWrite - ringRead < 256) {
                        int slot = (int) (ringWrite % 256);
                        ringTime[slot] = nextWindowEnd;
                        ringRaw[slot] = sumRaw2 / windowSamples;
                        ringBass[slot] = sumBass2 / windowSamples;
                        ringWrite++;
                    }
                }
                sumRaw2 = 0.0d;
                sumBass2 = 0.0d;
                windowSamples = 0;
                nextWindowEnd += windowFrames;
            }
        }
        writtenFrames += frames;
    }

    /**
     * 参照实现 dg2.b：节拍查询。
     * @param nowMs 单调时钟（elapsedRealtime）
     * @param headFrames AudioTrack 播放头（帧）
     * @param playingStrict 参照实现 vf2.b（i0&&j1&&!k1&&O0&&playState==3）
     */
    public synchronized Beat beat(long nowMs, long headFrames, boolean playingStrict) {
        if (playingStrict) {
            if (headFrames >= lastHeadFrame) {
                if (headFrames != lastHeadFrame || nowMs < lastHeadMoveMs) {
                    lastHeadFrame = headFrames;
                    lastHeadMoveMs = nowMs;
                }
                replayRing();
                if (nowMs - lastHeadMoveMs > 350L) {
                    // head_stalled
                    state = "head_stalled";
                    resetState();
                    return null;
                }
                if (lastOnsetMs >= 0) {
                    long headMs = (headFrames * 1000L) / rate;
                    long age = headMs - lastOnsetMs;
                    if (age >= 0 && age < options.decayMs) {
                        float intensity = (1.0f - ((float) age / (float) options.decayMs)) * lastIntensity;
                        // 参照实现 dg2.b:165：new bg2(a, uf2.o / ag2.b, (1 - j7/i) * uf2.p, uf2.o, uf2.u, j7)
                        //   b = colorStep = uf2.o / beatsPerColor；d = beatIndex = uf2.o（原始）
                        state = "beat_valid" + progress(headFrames);
                        return new Beat(beats, beats / options.beatsPerColor, intensity, age, epoch);
                    }
                }
                state = "no_reliable_beat" + progress(headFrames);
                return null;
            }
        }
        // not_playing / head_reset：参照实现 dg2.b 该分支 f.i(j2, ed0(10)) 清环形队列
        state = playingStrict ? "head_reset" : "not_playing";
        resetState();
        ringRead = ringWrite;
        lastHeadFrame = headFrames;
        lastHeadMoveMs = nowMs;
        return null;
    }

    /** 参照实现 dg2.b 的状态串后半段：mode= epoch= beats= onsetAgeMs=（没有 onset 时 onsetAgeMs=-1）。 */
    private String progress(long headFrames) {
        long onsetAgeMs = lastOnsetMs < 0 ? -1L : ((headFrames * 1000L) / rate) - lastOnsetMs;
        return " mode=" + (options.smartMode ? "SMART" : "BASS") + " epoch=" + epoch
                + " beats=" + beats + " onsetAgeMs=" + onsetAgeMs;
    }

    /** 参照实现 dg2.y：最近一次 {@link #beat} 的状态，供氛围灯诊断行（{@code source=<id> analysis=<y>}）使用。 */
    public synchronized String state() {
        return state;
    }

    /** 参照实现 qm.i + cg2.f：重放环形队列到 accept 状态机。 */
    private void replayRing() {
        Options opts = this.options;
        while (ringRead < ringWrite) {
            int slot = (int) (ringRead % 256);
            long t = ringTime[slot];
            if (t > lastHeadFrame) {
                return;
            }
            accept(t, ringRaw[slot], ringBass[slot], opts);
            ringRead++;
        }
    }

    /** 参照实现 cg2.f(JDD) 逐行移植（uf2 状态更新 + 节拍判定）。 */
    private void accept(long t, double raw, double bass, Options opts) {
        double sens = opts.sensitivity / 100.0d;

        // 参照实现 cg2.f 0022-0037：j>=0 && (t<=j || t-j > rate/20) 都重置
        if (lastAcceptFrame >= 0 && (t <= lastAcceptFrame || t - lastAcceptFrame > rate / 20)) {
            resetState();
        }
        lastAcceptFrame = t;

        // 环形差分累计
        h += raw - c[ring5];
        i += bass - d[ring5];
        c[ring5] = raw;
        d[ring5] = bass;
        fill5 = Math.min(5, fill5 + 1);

        double rmsDelta = Math.sqrt(Math.max(0.0d, h) / fill5);
        double prevRmsDelta = e[ring5];
        e[ring5] = rmsDelta;
        ring5 = (ring5 + 1) % 5;

        long headMs = (t * 1000L) / rate;
        long onsetAge = lastOnsetMs >= 0 ? headMs - lastOnsetMs : Long.MAX_VALUE;

        // bassGate（p3）
        boolean bassGate = raw > 1.0e-8d && h > 1.0e-8d && i >= 0.25d * h && bass > 2.0e-6d / sens;
        // smartOnset（v2）：SMART 模式且窗口已满
        boolean smartOnset = false;
        if (opts.smartMode && fill5 == 5) {
            double thr = 0.04d / sens;
            smartOnset = rmsDelta >= thr && rmsDelta >= Math.max(thr, l * (1.0d + 0.12d / sens));
        }
        // bassRefine（v3）
        boolean bassRefine = bassGate
                && bass > k * (0.8d / sens + 1.0d)
                && bass > m * (0.18d / sens + 1.0d);
        // rawRefine（v23）
        boolean rawRefine = false;
        if (smartOnset) {
            double rise = rmsDelta - prevRmsDelta;
            rawRefine = rise >= Math.max(0.009d / sens, l * 0.07d / sens);
        }

        if (pendingOnsetFrame >= 0) {
            long age = t - pendingOnsetFrame;
            long minGap = Math.max(1L, rate / 100L);
            if (age <= minGap) {
                // 参照实现 cg2.f 0186-0192：confirm = (r && bassGate) || (s && smartOnset)
                // （bass 门持续成立才确认；s 臂确认用 smartOnset，v23 在 rise 复核前拷贝）
                boolean confirm = (pendingBass && bassGate) || (pendingRaw && smartOnset);
                if (confirm) {
                    long onsetMs = (pendingOnsetFrame * 1000L) / rate;
                    if (lastOnsetMs < 0 || onsetMs - lastOnsetMs >= 100L) {
                        lastOnsetMs = onsetMs;
                        beats++;
                        lastIntensity = currentIntensity;
                    }
                }
            }
            pendingOnsetFrame = -1;
        } else if (onsetAge >= 100L) {
            // 参照实现 cg2.f 01bd-01c7：fresh = (uf2.n < 0)——仅从未有过 onset 时为 true
            // （p0 在方法中被 const-wide 0 覆写后再比较，字节码级核实）
            boolean fresh = lastOnsetMs < 0;
            // 参照实现 arm：r = bassGate && (fresh || bassRefine)；s = smartOnset && (fresh || rawRefine)
            boolean armBass = bassGate && (fresh || bassRefine);
            boolean armRaw = smartOnset && (fresh || rawRefine);
            if (armBass || armRaw) {
                pendingOnsetFrame = t;
                pendingBass = armBass;
                pendingRaw = armRaw;
                if (armBass) { // 参照实现：r 臂用 bass 包络
                    double num = Math.max(0.0d, bass - k);
                    double den = Math.max(bass, 1.0e-8d);
                    currentIntensity = clampF((float) Math.sqrt(num / den), 0.5f, 1.0f);
                } else {
                    double num = rmsDelta - l;
                    double den = Math.max(rmsDelta, 1.0e-8d);
                    currentIntensity = clampF((float) (num / den), 0.5f, 1.0f);
                }
            }
        }

        k += (bass - k) * 0.025d;
        l += (rmsDelta - l) * 0.025d;
        m = bass;
    }

    /** 参照实现 uf2.a()：清空状态（epoch+1）；c/d/e[5] 环形缓存索引 f 归零（v2 ring5）。 */
    private void resetState() {
        Arrays.fill(c, 0.0d);
        Arrays.fill(d, 0.0d);
        Arrays.fill(e, 0.0d);
        ring5 = 0;
        fill5 = 0;
        h = 0.0d;
        i = 0.0d;
        lastAcceptFrame = -1;
        k = 1.0e-8d;
        l = 0.0d;
        m = 0.0d;
        lastOnsetMs = -1;
        beats = 0;
        lastIntensity = 0.0f;
        pendingOnsetFrame = -1;
        pendingBass = false;
        pendingRaw = false;
        epoch++;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float clampF(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
