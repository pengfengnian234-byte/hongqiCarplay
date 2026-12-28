package com.carup.car.ultra;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;

import com.carup.car.cluster.Hs5PowerApController;

import java.util.concurrent.ExecutorService;
import com.carup.car.ultra.merchant.MerchantAmbientFrame;
import com.carup.car.ultra.merchant.MerchantAmbientFrameSource;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Real-time PCM beat analyzer and HQVehicleService ambient-light rhythm controller.
 *
 * Aligns 1:1 with reference implementation s44 / u44 / g54 / me1:
 *  - Exact 32-color OEM palette from me1.a[7]
 *  - Reads real OEM ambient light via TX 170(0) color (1..253) & TX 166(0) brightness (0..7 -> 1..8)
 *    and persists to ultra_ambient_restore BEFORE any write (never writes if readback unavailable)
 *  - Polls exterior lamps TX 89 every 500ms (1500ms TTL) so exteriorLightRhythm works while driving
 *  - Verifies readback when restoring original OEM color & brightness on disable/parked-exit/power-off
 */
public final class AmbientRhythmController {
    private static final String SERVICE_PKG = "com.faw.hqzl3.hqvehicleservice";
    private static final String SERVICE_CLS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    private static final String DESCRIPTOR = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
/** 参照实现 z03.java:309：s44.r = 10000 + now —— 绑定失败后 10s 才允许重试。 */
private static final long VEHICLE_BIND_RETRY_MS = 10_000L;
/** 参照实现 s44.java:73：源 tick（q44）距今 < 501ms 才算音源在拍。 */
static final long SOURCE_TICK_FRESH_MS = 501L;
/** 参照实现 s44.java:464：回放头 351ms 内有前进才算在播。 */
static final long SOURCE_PLAYING_HEAD_MS = 351L;
/** 参照实现 z03.java:351：氛围灯诊断行距上一条 >= 5000ms 才再记一条。 */
static final long DIAGNOSTICS_INTERVAL_MS = 5_000L;
/** 参照实现 z03.java:314：tk 节流 j10 = active ? 200 : 1000，非活跃时恢复每 1000ms 一拍。 */
static final long RESTORE_TICK_MS = 1000L;
/** 参照实现 u44.java:301 / :282：恢复成功的提示。 */
static final String RESTORE_VERIFIED_STATUS = "original color and brightness restoration verified";
static final String RESTORE_VERIFIED_EVENT = "ambient original color and brightness restoration verified";

    public static final int TX_EXTERIOR_LIGHTS = 89;
    public static final int TX_AMBIENT_WRITE_BRIGHTNESS = 165;
    public static final int TX_AMBIENT_READ_BRIGHTNESS = 166;
    public static final int TX_AMBIENT_WRITE_COLOR = 167;
    public static final int TX_AMBIENT_READ_COLOR = 170;

    private static final String RESTORE_PREFS = "ultra_ambient_restore";
    private static final String KEY_SAVED = "saved";
    private static final String KEY_SAVED_BRIGHTNESS = "brightness";
    private static final String KEY_SAVED_COLOR = "color";
    /** 参照实现 m02.w：encoding=2 为当前持久化格式；p() 读到 encoding<2 时 brightness+1（clamp 8）。 */
    private static final String KEY_SAVED_ENCODING = "encoding";
    private static final int ENCODING_CURRENT = 2;

    /** 参照实现 me1.a[7] 32 色 OEM 氛围表（与 MerchantAmbientFrameSource.PALETTE_32 同源，供 analyzeForTest 返回）。 */
    public static final int[] OEM_PALETTE_32_RGB = MerchantAmbientFrameSource.PALETTE_32;
    /** 参照实现 o44.c 单一 10 色序号表（不分模式）。 */
    private static final int[] MERCHANT_COLOR_IDS = MerchantAmbientFrameSource.COLOR_IDS;
    /** 参照实现 o44 颜色序号（onset 步进窗口 201ms）；车机下发用，视觉帧由 {@link #frames} 产出。 */
    private long colorSeq = 0L;
    private long colorSeqBeats = -1L;
    private static final int INACTIVE_EDGE_COLOR = 0xFF0000FF;
    /** 参照实现 s44.d（p44）：a=主帧槽（s44.g 写），b=联动帧槽（p44.b 写，r64.a 消费）。 */
    private final MerchantAmbientFrameSource.Frames frames = new MerchantAmbientFrameSource.Frames();
    /** 参照实现 s44.h（o44）：颜色序号/onset 窗口/travel 积分状态机。 */
    private MerchantAmbientFrameSource.Rhythm rhythm;
    /** 参照实现 j44.b：分析纪元；变化时重建 o44。 */
    private volatile long analysisEpoch = -1L;
    /** o44.b：本 o44 首次积分时刻（帧 e=elapsed 字段）。 */
    private long rhythmStartedAtMs = -1L;
    /** 参照实现 dg2.a（分析器源 id）：每个 MerchantBeatAnalyzer 实例一个。 */
    private static long analyzerSourceIds = 0L;
    private volatile long analyzerSourceId = -1L;

    public static final class AmbientSnapshot implements MerchantAmbientFrameSource.AmbientSnapshotLike {
        public final int color;
        public final int brightness;

        public AmbientSnapshot(int color, int brightness) {
            this.color = color;
            this.brightness = brightness;
        }

        @Override public int color() { return color; }
        @Override public int brightness() { return brightness; }

        public boolean isValid() {
            return color >= 1 && color < 254 && brightness >= 1 && brightness < 9;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof AmbientSnapshot)) return false;
            AmbientSnapshot other = (AmbientSnapshot) o;
            return color == other.color && brightness == other.brightness;
        }

        @Override
        public int hashCode() {
            return color * 31 + brightness;
        }
    }

    /** Pure-JVM testable state machine matching reference implementation u44 + g54 safety gates. */
    public static final class AmbientRestoreStateMachine {
        private AmbientSnapshot savedSnapshot;
        private boolean hasSavedSnapshot;
        private int lastExteriorRaw = -1;
        private long lastExteriorSampleMs = -1L;

        public void recordExteriorSample(int rawValue, long elapsedMs) {
            this.lastExteriorRaw = rawValue;
            this.lastExteriorSampleMs = elapsedMs;
        }

        public boolean isExteriorLightsOn(long nowMs) {
            return lastExteriorSampleMs >= 0L
                    && (nowMs - lastExteriorSampleMs) < 1501L
                    && lastExteriorRaw == 1;
        }

        public static boolean shouldDriveVehicle(
                UltraEntertainmentConfig cfg,
                boolean parkedImmersiveActive,
                boolean exteriorLightsOn,
                boolean powerSuspended) {
            if (cfg == null || !cfg.enabled || powerSuspended) {
                return false;
            }
            boolean byParked = cfg.ambientRhythm && parkedImmersiveActive
                    && cfg.parkedMusic && (cfg.parkedLyrics || cfg.foliaLyrics);
            boolean byExterior = cfg.exteriorLightRhythm && exteriorLightsOn;
            return byParked || byExterior;
        }

        public boolean captureOriginalIfNeeded(AmbientSnapshot currentRead) {
            if (hasSavedSnapshot && savedSnapshot != null && savedSnapshot.isValid()) {
                return true;
            }
            if (currentRead == null || !currentRead.isValid()) {
                return false;
            }
            savedSnapshot = currentRead;
            hasSavedSnapshot = true;
            return true;
        }

        public AmbientSnapshot getSavedSnapshot() {
            return hasSavedSnapshot ? savedSnapshot : null;
        }

        public boolean markRestoredIfVerified(AmbientSnapshot readback) {
            if (!hasSavedSnapshot || savedSnapshot == null || readback == null) {
                return false;
            }
            if (savedSnapshot.equals(readback)) {
                savedSnapshot = null;
                hasSavedSnapshot = false;
                return true;
            }
            return false;
        }
    }

    /**
     * 兼容桥：common 模块 Compose 沉浸面板（ImmersiveEntertainmentOverlay）仍读 EdgeState。
     * 数据源改为参照实现 m44 真帧（p44.b 新鲜帧）：active=有新鲜帧，intensity=strength，colorArgb=color；无帧时为非活跃。
     * 注意：r64.a() 仪表导航卡不读此桥，直接走 {@link #getFrames()}。
     */
    public static final class EdgeState {
        public final boolean active;
        public final float intensity;
        public final int colorArgb;
        public final long beatSeq;
        public final int mode;
        public final long onsetAtMs;

        EdgeState(boolean active, float intensity, int colorArgb, long beatSeq, int mode, long onsetAtMs) {
            this.active = active;
            this.intensity = intensity;
            this.colorArgb = colorArgb;
            this.beatSeq = beatSeq;
            this.mode = mode;
            this.onsetAtMs = onsetAtMs;
        }
    }

    public static final class StepResult {
        public final float rms;
        public final float bassEnergy;
        public final boolean beatTriggered;
        public final float intensity;
        public final int brightnessLevel;
        public final int vehicleColorId;
        public final int edgeColorArgb;

        public StepResult(
                float rms,
                float bassEnergy,
                boolean beatTriggered,
                float intensity,
                int brightnessLevel,
                int vehicleColorId,
                int edgeColorArgb) {
            this.rms = rms;
            this.bassEnergy = bassEnergy;
            this.beatTriggered = beatTriggered;
            this.intensity = intensity;
            this.brightnessLevel = brightnessLevel;
            this.vehicleColorId = vehicleColorId;
            this.edgeColorArgb = edgeColorArgb;
        }
    }

    private static final AmbientRhythmController INSTANCE = new AmbientRhythmController();

    public static AmbientRhythmController get() {
        return INSTANCE;
    }

    private final Object analyzerLock = new Object();
    private final AmbientRestoreStateMachine stateMachine = new AmbientRestoreStateMachine();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "carup-ambient-rhythm");
        t.setDaemon(true);
        return t;
    });
    private ScheduledExecutorService tx89Scheduler;
    /** 参照实现 s44.d：50ms 主 tick（驱动写入）/ 500ms 源 tick（TX89 外部灯）/ 100ms 恢复 tick（两阶段读回校验）。 */
    private ScheduledExecutorService masterScheduler;
    private ScheduledExecutorService restoreScheduler;
    private final AtomicBoolean restorePending = new AtomicBoolean(false);
    /** 参照实现 z03 的 tk（s44.s）：上次节流放行的时刻与当时的活跃态（tk.b / tk.c）。 */
    private volatile long lastRestoreTickAtMs = -1L;
    private volatile boolean lastRestoreTickActive;
    /** 退出时的同步恢复（v2 自有）绕过 mayRestore 门控。 */
    private volatile boolean restoreGateBypass;
    /** 参照实现 s44.m：最近一次 500ms 源 tick 记下的音源状态（q44）。 */
    private volatile SourceTick sourceTick;
    private volatile long sourceHead = -1L;
    private volatile long sourceHeadMoveAtMs = -1L;
    /**
     * 媒体通道的回放头（参照实现 vf2.a）：{@link #feedPcm16} 在媒体写入线程上取。:shared 的 sink 里媒体、导航等
     * 几个通道交替写 SpeakerRefBuffer，主 tick 直接读那个槽会串到别的轨道上，所以只认媒体自己这一份。
     */
    private volatile long mediaHead = -1L;
    /** 参照实现 s44.v：上一条氛围灯诊断行的时刻（每 5000ms 一条）。 */
    private volatile long lastDiagnosticsAtMs = -1L;
    private volatile int pendingBrightness = -1;
    private volatile int pendingColor = -1;
    private volatile int currentPcmRate = 0;
    private volatile long lastBeatAtMs = -1L;
    /** 恢复状态机：0=提交颜色 1=等颜色读回 2=已提交亮度等读回；每步 200ms deadline。 */
    private int restoreStage = 0;
    private long restoreDeadlineMs = 0L;
    private volatile String restoreStatus = "idle";
    /** 参照实现 u44.s（已提交写待回读）：阶段 0 写色成功后置位；阶段 1 首次读回时强制重写一次（u44 `s && !t`）。 */
    private boolean colorWritePending = false;

    private volatile Context appContext;
    private volatile UltraEntertainmentConfig cachedConfig = UltraEntertainmentConfig.defaults();
    private volatile boolean parkedImmersiveActive = false;

    // 参照实现 dg2 分析器（el.v 为每个 media AudioTrack 建一个；此处按采样率/声道惰性重建）
    private MerchantBeatAnalyzer beatAnalyzer;
    private float emaEnergy = 0.04f;
    private float emaBass = 0.04f;
    private float lowPassState = 0f;
    private int analyzerRate;
    private int analyzerChannels;
    private long beatCounter = 0L;
    private long lastTxAtMs = 0L;
    private int lastSentBrightness = -1;
    private int lastSentColorId = -1;
    /** 参照实现 s44.q（u44）：活跃写入状态机（pending 队列 t44/fi、u44.e 回溯、u44.d 兼容帧、x71 deadline）。 */
    private final MerchantAmbientFrameSource.ActiveWriteState activeWrite = new MerchantAmbientFrameSource.ActiveWriteState();
    /** 参照实现 u44.o / u44.p：published / missingRhythm 计数（u44.f() 调试串用）。 */
    private long publishedCount = 0L;
    private long missingRhythmCount = 0L;
    /** 参照实现 r64.s0（t54）：r64.v0 的挡位门控状态机。 */
    private final MerchantAmbientFrameSource.GearGate gearGate = new MerchantAmbientFrameSource.GearGate();
    /** 参照实现 r64.d0.a（r54）：最近一次挡位读数（valid 1000ms / retained 3000ms，q54.java:160）。 */
    private volatile MerchantAmbientFrameSource.GearReading gearReading;
    /** 参照实现 r64.f0 != null（hasRoute）：导航活跃时 v0=false。 */
    private volatile boolean routeActive;
    private VehicleDataHub.Listener vehicleListener;

    private volatile IBinder remoteBinder;
    private volatile boolean bindAttempted = false;
    /** 参照实现 s44.r：下个绑定窗口开启时刻（ensureVehicleBinder 失败/无回调后 +10s）。 */
    private volatile long nextBindAllowedMs = 0L;
    private ServiceConnection serviceConnection;

    private AmbientRhythmController() {
    }

    public void attach(Context ctx) {
        if (ctx == null) {
            return;
        }
        appContext = ctx.getApplicationContext();
        restoreSavedSnapshotFromPrefs(appContext);
        reloadConfig();
        startTx89Watcher();
        startMasterAndRestoreWatchers();
        startVehicleGearFeed();
        UltraEntertainmentConfig.addListener(cfg -> {
            UltraEntertainmentConfig prev = this.cachedConfig;
            this.cachedConfig = cfg;
            boolean prevVehicle = prev.enabled && (prev.ambientRhythm || prev.exteriorLightRhythm);
            boolean nextVehicle = cfg.enabled && (cfg.ambientRhythm || cfg.exteriorLightRhythm);
            if (prevVehicle && !nextVehicle) {
                scheduleRestore();
            }
            if (!cfg.enabled || (!cfg.ambientRhythm && !cfg.ambientEdge && !cfg.exteriorLightRhythm)) {
                frames.clear();
                ambientMusicActive = false;
            }
        });
    }

    /**
     * 参照实现 q54.java:160 / r64.d0.a：从 VehicleDataHub 快照生成 r54（valid 1000ms、retained 3000ms）。
     * 只在挡位变化时写入（参照实现也是收到新值才 new r54）。
     */
    private void startVehicleGearFeed() {
        if (vehicleListener != null || appContext == null) {
            return;
        }
        vehicleListener = snap -> {
            if (snap == null) return;
            MerchantAmbientFrameSource.GearReading prev = gearReading;
            if (prev == null || prev.raw != snap.gear) {
                gearReading = new MerchantAmbientFrameSource.GearReading(snap.gear, snap.ts, 1000L, 3000L);
            } else {
                gearReading = new MerchantAmbientFrameSource.GearReading(prev.raw, snap.ts, 1000L, 3000L);
            }
        };
        try {
            VehicleDataHub.get().subscribe(vehicleListener);
        } catch (Throwable ignored) {
            vehicleListener = null;
        }
    }

    /** 参照实现 r64.f0（ze1 route）：非 null 即 hasRoute；由 UltraMerchantPresentation.tickOverlay 在 push 导航卡时同步。 */
    public void setRouteActive(boolean active) {
        routeActive = active;
    }

    /** 单测/调试入口：直接注入 r54 挡位读数。 */
    void setGearReadingForTest(MerchantAmbientFrameSource.GearReading reading) {
        gearReading = reading;
    }

    void setRouteActiveForTest(boolean active) {
        routeActive = active;
    }

    MerchantAmbientFrameSource.GearGate gearGateForTest() {
        return gearGate;
    }

    private synchronized void startMasterAndRestoreWatchers() {
        if (appContext == null) {
            return;
        }
        if (masterScheduler == null) {
            masterScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "carup-ambient-master");
                t.setDaemon(true);
                return t;
            });
            // 参照实现 s44.d：50ms 主 tick
            masterScheduler.scheduleWithFixedDelay(this::tickMaster50ms, 0L, 50L, TimeUnit.MILLISECONDS);
        }
        if (restoreScheduler == null) {
            restoreScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "carup-ambient-restore");
                t.setDaemon(true);
                return t;
            });
            // 参照实现 s44.d：100ms 恢复 tick
            restoreScheduler.scheduleWithFixedDelay(this::tickRestore100ms, 0L, 100L, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * 参照实现 s44.g 的 50ms 主 tick：z2 = j44.c(active) && z(token 新鲜) 时，
     * ① 用最新节拍脉冲驱动 o44 状态机产出 m44 氛围帧写 p44.a（s44.java:343-356），
     * ② 刷新 r64.v0（ambientMusicActive，d7.e z2 语义），
     * ③ 节流后把 p44.a 帧下发到车机（参照实现 z03 case10 → u44.a：读回校验通过后 ack o44 + 写 p44.b）。
     */
    private void tickMaster50ms() {
        try {
            long now = SystemClock.elapsedRealtime();
            // 参照实现 s44.h() 在 50ms 主 tick 里无条件刷新音源 tick（j20 case 4 → s44.h()），
            // 早于下面任何提前 return；原先放在 TX89 的 500ms 任务里，周期末尾会出一段 sourceFresh=false 的窗口。
            // 回放头也改成每个 tick 都读。改前只在活跃期读，停拍超过 2 秒后在播判定就再也回不来。
            noteSourceHead(mediaHead, now);
            recordSourceTick(now);
            UltraEntertainmentConfig cfg = cachedConfig;
            if (cfg == null || !cfg.enabled || appContext == null) {
                return;
            }
            long recent = lastBeatAtMs < 0L ? -1L : (now - lastBeatAtMs);
            boolean recentlyActive = recent >= 0L && recent < 2001L;
            // 参照实现 vf2.b 的在播（i0&&j1&&!k1&&O0&&playState==3）要看 AudioTrack 的 playState，hs5 里拿不到；
            // 改前第三个参数写死 true。这里用参照实现 s44.h 的口径代：回放头 351ms 内有前进才算在播
            // 首次读数只建基线，回放头回退（换轨、pause+flush）要重新等它前进。
            boolean sourcePlaying = headMoving(sourceHeadMoveAtMs, now);
            boolean extOn = stateMachine.isExteriorLightsOn(now);
            boolean powerOff = Hs5PowerApController.isPowerSuspended();
            boolean drive = AmbientRestoreStateMachine.shouldDriveVehicle(cfg, parkedImmersiveActive, extOn, powerOff);
            // 参照实现 s44.g：z2=false → d.a() 清帧后返回
            if (!drive) {
                frames.clear();
                ambientMusicActive = false;
                // 参照实现 r64.e 每 tick 都走 t54.b：z10=y0 关 → t54.a() reset（滞后状态不保留）
                gearGate.reset();
                if (stateMachine.getSavedSnapshot() != null) {
                    scheduleRestore();
                }
                return;
            }
            logDiagnostics(now, sourcePlaying, recentlyActive);
            if (!sourcePlaying && !recentlyActive) {
                // 参照实现 s44.g:127-137 的 z = j44.d（节奏开着 ∧ 音源在播且 tick 新鲜）|| 2000ms 内出过节拍。
                // 改前只看后一项：出不了拍的 2 秒之后不再查询分析器。都不成立时按参照实现 r64.e：
                // media(E0.d)=false → t54.b 第三参 z3=false → reset+false（仍走 t54 以复位滞后状态）
                ambientMusicActive = computeAmbientMusicActive(cfg, parkedImmersiveActive, routeActive, false,
                        gearReading, now, gearGate);
                return;
            }
            // 参照实现 s44.g：节拍结果来自 dg2.b（回放头推进 + 未停滞）
            MerchantBeatAnalyzer.Beat beat = null;
            MerchantBeatAnalyzer analyzer = beatAnalyzer;
            if (analyzer != null) {
                beat = analyzer.beat(now, mediaHead, sourcePlaying);
                if (beat != null) {
                    if (beat.beatIndex != beatCounter) {
                        beatCounter = beat.beatIndex;
                    }
                    lastBeatAtMs = now;
                }
            }
            // 参照实现 s44.g：g != j44.b → h = new o44()
            long epoch = beat != null ? beat.epoch : analysisEpoch;
            if (rhythm == null || epoch != analysisEpoch) {
                rhythm = new MerchantAmbientFrameSource.Rhythm();
                analysisEpoch = epoch;
                rhythmStartedAtMs = now;
            }
            // r64.v0（r64.java:255-266）：t54.b(z10, hasRoute, media, gear, now, allowP, allowN, false, 256)
            //   z10 = enabled && b() && y0(parkedImmersiveActive) ；hasRoute = routeActive ；media ≈ recentlyActive(k44/E0.d)
            // 这一支现在也会在「音源在播但还没出拍」时进来：media 仍按 recentlyActive 传，驻车音乐面板的门控不变
            ambientMusicActive = computeAmbientMusicActive(cfg, parkedImmersiveActive, routeActive, recentlyActive,
                    gearReading, now, gearGate);
            // 参照实现 s44.g：bg2 = dg2.b(now)；synchronized(o44){...} 产出 m44
            //   bg2.d = uf2.o（原始节拍数，o44.i 比较用）、bg2.b = uf2.o/beatsPerColor（colorStep，此处未消费）
            MerchantAmbientFrameSource.Pulse pulse = beat != null
                    ? new MerchantAmbientFrameSource.Pulse(analyzerSourceId, beat.colorStep, beat.intensity,
                            beat.beatIndex, beat.epoch, beat.onsetAgeMs)
                    : null;
            // 参照实现 s44.g:343：m44.a(frame, 0,0, j44.b, 0, j74.q, 65471) → 覆盖 g=epoch、q=rhythmMode
            MerchantAmbientFrame produced = rhythm.step(pulse, now, 1000L, analysisEpoch, rhythmStartedAtMs,
                    cfg.ambientRhythmMode);
            // 参照实现 s44.g 末尾（字节码 :cond_2xx）：p44.a.a = frame；
            // if (frame == null || (b.fresh(frame.epoch, frame.at) != null && !b.sameRhythm(frame))) p44.b.a = null
            frames.a.frame = produced;
            MerchantAmbientFrame linkedFrame = produced == null ? null : frames.b.fresh(produced.epoch, produced.atMs);
            if (produced == null || (linkedFrame != null && !linkedFrame.sameRhythm(produced))) {
                frames.b.frame = null;
            }
            // 车机下发：参照实现 s44.g 用帧的 nativeColor（o44.c[seq % 10]）与 level
            if (produced != null) {
                pendingBrightness = produced.level;
                pendingColor = produced.nativeColor;
                colorSeq = produced.rhythmSequenceStep != null ? produced.rhythmSequenceStep : colorSeq;
                colorSeqBeats = beatCounter;
            }
            int targetBrightness = pendingBrightness;
            int targetColor = pendingColor;
            if (targetBrightness < 0 || targetColor < 0) {
                return;
            }
            if (now - lastTxAtMs < 200L) {
                return;
            }
            // 参照实现 z03.java:314-317：tk 节流 j10 = active ? 200 : 1000；活跃时每 200ms 必调 u44.a
            // （无论目标是否变化；读回==目标则走 verified 路径并写 p44.b）
            lastTxAtMs = now;
            worker.execute(() -> applyAmbientToVehicle(targetBrightness, targetColor));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 参照实现 s44.d(100ms) + u44.a() 两阶段恢复状态机：
     *  阶段0 提交颜色 → 阶段1 读回颜色相符后提交亮度 → 阶段2 读回亮度相符才视为恢复完成；
     *  每步 200ms deadline，门控/读回失败或超时 → 保留原值（日志 "... original retained"）。
     */
    private void tickRestore100ms() {
        try {
            if (!restorePending.get()) {
                return;
            }
            Context ctx = appContext;
            if (ctx == null) {
                return;
            }
            restoreSavedSnapshotFromPrefs(ctx);
            AmbientSnapshot target = stateMachine.getSavedSnapshot();
            if (target == null) {
                restorePending.set(false);
                restoreStage = 0;
                restoreDeadlineMs = 0L;
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (!restoreGateBypass) {
                // 参照实现 r44 mayRestore（r44.java:25-41）：协调器在跑 ∧ 代际一致 ∧ 决策不活跃；否则原值保留、下个节拍重试
                UltraEntertainmentConfig gateCfg = cachedConfig;
                boolean decisionActive = AmbientRestoreStateMachine.shouldDriveVehicle(gateCfg, parkedImmersiveActive,
                        stateMachine.isExteriorLightsOn(now), Hs5PowerApController.isPowerSuspended());
                if (!mayRestore(appContext != null, true, decisionActive)) {
                    retainOriginal("restoration gate invalidated");
                    return;
                }
            }
            IBinder binder = ensureVehicleBinder();
            if (binder == null) {
                if (restoreDeadlineMs == 0L) {
                    restoreDeadlineMs = now + 200L;
                } else if (now >= restoreDeadlineMs) {
                    retainOriginal("restoration read unavailable");
                }
                return;
            }
            AmbientSnapshot cur = readCurrentAmbientSnapshot(binder);
            if (cur == null) {
                if (restoreDeadlineMs == 0L) {
                    restoreDeadlineMs = now + 200L;
                } else if (now >= restoreDeadlineMs) {
                    retainOriginal("restoration read unavailable");
                }
                return;
            }
            if (restoreStage == 0) {
                if (cur.equals(target)) {
                    finishRestoreVerified(ctx, target);
                    return;
                }
                if (!transactAmbientColor(binder, target.color)) {
                    if (restoreDeadlineMs == 0L) {
                        restoreDeadlineMs = now + 200L;
                    } else if (now >= restoreDeadlineMs) {
                        retainOriginal("restoration submission failed");
                    }
                    return;
                }
                restoreStage = 1;
                restoreDeadlineMs = now + 200L;
                colorWritePending = true;
                return;
            }
            if (restoreStage == 1) {
                // 参照实现 u44.a(false) L160-217：z8=s（上拍已提交写）、z9=t（已确认）；
                // `s && !t` → 颜色/亮度与目标不等 OR 强制重写位成立 → 重写一次，t=false。
                if (colorWritePending) {
                    colorWritePending = false;
                    if (!transactAmbientColor(binder, target.color)) {
                        if (now >= restoreDeadlineMs) {
                            retainOriginal("restoration submission failed");
                        }
                        return;
                    }
                    return;
                }
                if (cur.color != target.color) {
                    if (now >= restoreDeadlineMs) {
                        retainOriginal("restoration readback mismatch");
                    }
                    return;
                }
                if (cur.brightness != target.brightness) {
                    if (!transactAmbientBrightness(binder, target.brightness)) {
                        if (now >= restoreDeadlineMs) {
                            retainOriginal("restoration submission failed");
                        }
                        return;
                    }
                }
                restoreStage = 2;
                restoreDeadlineMs = now + 200L;
                // 立即复查一次，已相符则下一 tick 完成
                return;
            }
            if (restoreStage == 2) {
                if (cur.equals(target)) {
                    finishRestoreVerified(ctx, target);
                } else if (now >= restoreDeadlineMs) {
                    retainOriginal("restoration readback mismatch");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void finishRestoreVerified(Context ctx, AmbientSnapshot target) {
        if (!stateMachine.markRestoredIfVerified(target)) {
            return;
        }
        restorePending.set(false);
        restoreStage = 0;
        restoreDeadlineMs = 0L;
        colorWritePending = false;
        // 参照实现 u44.java:301 / :282：成功提示
        restoreStatus = RESTORE_VERIFIED_STATUS;
        lastSentBrightness = -1;
        lastSentColorId = -1;
        com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                com.carup.car.cluster.IncidentArchiveManager.CAT_LIGHTS,
                RESTORE_VERIFIED_EVENT + " color=" + target.color + " bright=" + target.brightness);
        try {
            SharedPreferences sp = ctx.getSharedPreferences(RESTORE_PREFS, Context.MODE_PRIVATE);
            if (sp != null) {
                sp.edit().clear().commit();
            }
        } catch (Throwable ignored) {
        }
    }

    private void retainOriginal(String reason) {
        restorePending.set(false);
        restoreStage = 0;
        restoreDeadlineMs = 0L;
        colorWritePending = false;
        restoreStatus = restoreRetainedStatus(reason);
        com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                com.carup.car.cluster.IncidentArchiveManager.CAT_LIGHTS,
                "ambient restore " + restoreStatus);
    }

    /** 诊断：最近一次恢复状态（参照实现 s44.c 状态文案）。 */
    public String getRestoreStatus() {
        return restoreStatus;
    }

    private synchronized void startTx89Watcher() {
        if (tx89Scheduler != null || appContext == null) {
            return;
        }
        tx89Scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "carup-tx89-poll");
            t.setDaemon(true);
            return t;
        });
        tx89Scheduler.scheduleWithFixedDelay(() -> {
            try {
                // 音源 tick（参照实现 s44.h）已挪到 tickMaster50ms() 开头：参照实现在 50ms 主 tick 里刷新，TX89 这条 500ms 线只读车灯。
                UltraEntertainmentConfig cfg = cachedConfig;
                if (cfg == null || !cfg.enabled || !cfg.exteriorLightRhythm) {
                    return;
                }
                IBinder binder = ensureVehicleBinder();
                if (binder == null) {
                    return;
                }
                Integer raw89 = queryInt0Arg(binder, TX_EXTERIOR_LIGHTS);
                if (raw89 != null) {
                    long now = SystemClock.elapsedRealtime();
                    stateMachine.recordExteriorSample(raw89, now);
                    if (raw89 != 1 && !parkedImmersiveActive && stateMachine.getSavedSnapshot() != null) {
                        scheduleRestore();
                    }
                }
            } catch (Throwable ignored) {
            }
        }, 0L, 500L, TimeUnit.MILLISECONDS);
    }

    /**
     * 参照实现 s44.h()（s44.java:375-645，由 50ms 主 tick 的 j20 case 4 调用，j20，字节码 866-873）：记下该音源此刻是否在播（q44.c）。
     * 在播判据取 s44.java:464：回放头 351ms 内有前进（主 tick 每 50ms 读一次回放头，头有前进才记时刻）。
     */
    private void recordSourceTick(long nowMs) {
        boolean playing = headMoving(sourceHeadMoveAtMs, nowMs);
        sourceTick = new SourceTick(analysisEpoch, analyzerSourceId, nowMs, playing);
    }

    private void noteSourceHead(long head, long nowMs) {
        sourceHeadMoveAtMs = headMoveAt(sourceHead, sourceHeadMoveAtMs, head, nowMs);
        sourceHead = head;
    }

    /**
     * 回放头比上次读数有前进才把「最近前进时刻」记为 now；首次读数只建基线。
     * 回退不算前进（参照实现 dg2.b 的 head_reset 分支：换轨、pause+flush、32 位回绕），返回 -1，等新值再前进才算在播。
     *
     * @return 新的最近前进时刻
     */
    static long headMoveAt(long prevHead, long prevMoveAtMs, long head, long nowMs) {
        if (prevHead < 0L || head < 0L) {
            return prevMoveAtMs;
        }
        if (head < prevHead) {
            return -1L;
        }
        return head != prevHead ? nowMs : prevMoveAtMs;
    }

    /** 参照实现 z03.java:351-385：连接期间每 5000ms 记一行氛围灯诊断（cs1.a "ambient diagnostics active=… playing=… epoch=… desired=… visible=…" + 计数 + yf2.b(owner)）。 */
    private void logDiagnostics(long nowMs, boolean sourcePlaying, boolean recentlyActive) {
        long last = lastDiagnosticsAtMs;
        if (last >= 0L && nowMs >= last && nowMs - last < DIAGNOSTICS_INTERVAL_MS) {
            return;
        }
        lastDiagnosticsAtMs = nowMs;
        MerchantBeatAnalyzer analyzer = beatAnalyzer;
        MerchantAmbientFrame desired = frames.a.fresh(analysisEpoch, nowMs);
        boolean active = (sourcePlaying || recentlyActive) && !routeActive;
        com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                com.carup.car.cluster.IncidentArchiveManager.CAT_LIGHTS, buildDiagnostics(
                        active, sourceBeatFresh(sourceTick, analysisEpoch, analyzerSourceId, nowMs), analysisEpoch,
                        desired != null, frames.b.fresh(analysisEpoch, nowMs) != null,
                        desired != null ? desired.nativeColor : -1, desired != null ? desired.level : -1,
                        publishedCount, missingRhythmCount,
                        analysisSegment(sourcePlaying || recentlyActive, analyzer, analyzerSourceId)));
    }

    /** 氛围灯诊断行。参照实现还有 samplerFailures（s44.w）与读回/候选等计数，v2 没有对应的量，不列。 */
    static String buildDiagnostics(boolean active, boolean playing, long epoch, boolean desired, boolean visible,
                                   int targetColor, int targetLevel, long published, long missingRhythm,
                                   String analysis) {
        return "ambient diagnostics active=" + active + " playing=" + playing + " epoch=" + epoch
                + " desired=" + desired + " visible=" + visible
                + " targetColor=" + targetColor + " targetLevel=" + targetLevel
                + " published=" + published + " missingRhythm=" + missingRhythm
                + " " + analysis;
    }

    /** 参照实现 yf2.b(owner)：需求窗口关着 → analysis=demand_off；没有登记的分析器 → analysis=no_source；否则 source=… analysis=<dg2.y>。 */
    static String analysisSegment(boolean demandOn, MerchantBeatAnalyzer analyzer, long sourceId) {
        if (!demandOn) {
            return "analysis=demand_off";
        }
        if (analyzer == null) {
            return "analysis=no_source";
        }
        return "source=" + sourceId + " analysis=" + analyzer.state();
    }

    /** 参照实现 s44.java:464：回放头 351ms 内有前进才算音源在播。 */
    static boolean headMoving(long headMoveAtMs, long nowMs) {
        return headMoveAtMs >= 0L && nowMs >= headMoveAtMs && nowMs - headMoveAtMs < SOURCE_PLAYING_HEAD_MS;
    }

    public void setParkedImmersiveActive(boolean active) {
        boolean prev = this.parkedImmersiveActive;
        this.parkedImmersiveActive = active;
        if (!active) {
            // 参照实现 r64.onDetachedFromWindow / s44.g z2=false → d.a() 清帧
            frames.clear();
            ambientMusicActive = false;
            // （参照实现 s44.a()，s44.java:58-65）撤销活跃登记时 m = null 清音源 tick，
            // 不留最后一次的值去多写一帧。
            sourceTick = null;
        }
        if (prev && !active) {
            UltraEntertainmentConfig cfg = cachedConfig;
            boolean keepForExterior = cfg != null && cfg.enabled && cfg.exteriorLightRhythm
                    && stateMachine.isExteriorLightsOn(SystemClock.elapsedRealtime());
            if (!keepForExterior && stateMachine.getSavedSnapshot() != null) {
                scheduleRestore();
            }
        }
    }

    public void reloadConfig() {
        Context ctx = appContext;
        if (ctx != null) {
            cachedConfig = UltraEntertainmentConfig.load(ctx);
        }
    }

    /** 参照实现 s44.d（p44）：r64.b/r64.a 通过 s44.c.b() 取 l44 再 n44.a(epoch, now) 取帧。v2 直接暴露帧槽。 */
    public MerchantAmbientFrameSource.Frames getFrames() {
        return frames;
    }

    /** 参照实现 j44.b：当前分析纪元（帧 g 字段必须相等才算新鲜）。 */
    public long getAnalysisEpoch() {
        return analysisEpoch;
    }

    /**
     * 参照实现 r64.v0 = getAmbientMusicActive（r64.java:255-266,342 由 r64.e 每 tick 计算；r64.b 闸门首项）。
     * 严格按参照实现 t54.b（Phase B-1 替换 Phase A 的 d7.e z2 近似）：
     *   z10 = j74.a(enabled) && j74.b()[parkedMusic && (parkedLyrics || foliaLyrics)] && y0(output active) && !immersiveDismissed
     *   v0  = t54.b(z10, hasRoute(f0!=null), mediaPlaying(E0.d), r54(d0.a), now, allowP(j74.k), allowN(j74.l), false, 256)
     *  - hasRoute：导航活跃 → false（r64.java:256 z11 = this.f0 != null）
     *  - 挡位：P(0) 只认 immersiveP，N(2) 只认 immersiveN；读数需在 valid(1000ms) 窗口内；状态需稳定 >= 1000ms 才翻转
     *  - v2 映射：y0 ≈ parkedImmersiveActive（ImmersiveEntertainmentOverlay 已含 !dismissed）；E0.d ≈ 近期有节拍（k44）
     * 每帧由 tickMaster50ms 刷新（volatile）；非驻车沉浸/关闭时为 false。
     */
    private volatile boolean ambientMusicActive = false;

    public boolean ambientMusicActive() {
        return ambientMusicActive;
    }

    /**
     * 参照实现 r64.e 的 v0 行（r64.java:253-266）：纯函数形式（t54 实例由调用方持有），供单测。
     * z10 = enabled && b() && outputActive；v0 = t54.b(z10, hasRoute, media, gear, now, allowP, allowN, false, 256)。
     */
    static boolean computeAmbientMusicActive(UltraEntertainmentConfig cfg, boolean outputActive,
                                             boolean hasRoute, boolean mediaPresent,
                                             MerchantAmbientFrameSource.GearReading gear, long now,
                                             MerchantAmbientFrameSource.GearGate t54) {
        if (cfg == null || !cfg.enabled) {
            if (t54 != null) t54.reset();
            return false;
        }
        // j74.b()：parkedMusic && (parkedLyrics || foliaLyrics)；y0 = outputActive
        boolean z10 = cfg.parkedMusic && (cfg.parkedLyrics || cfg.foliaLyrics) && outputActive;
        return t54.update(z10, hasRoute, mediaPresent, gear, now, cfg.immersiveP, cfg.immersiveN, false, 256);
    }

    /**
     * 参照实现 o44.a(m44)：回写已消费序号（参照实现由 u44.h.a → uv3(7) → s44.h.a 调用；v2 由 applyAmbientToVehicle 的 publishVerifiedFrame 调用）。
     * 保留公开入口供测试/Phase B 其它消费侧使用。
     */
    public void ackAmbientFrame(MerchantAmbientFrame frame) {
        MerchantAmbientFrameSource.Rhythm r = rhythm;
        if (r != null) r.ack(frame);
    }

    /**
     * 兼容桥（见 {@link EdgeState}）：按参照实现 n44.a(epoch, now) 新鲜度派生；无新鲜帧 → active=false, intensity=0。
     */
    public EdgeState getEdgeState() {
        MerchantAmbientFrame f = frames.b.fresh(analysisEpoch, SystemClock.elapsedRealtime());
        if (f == null) {
            return new EdgeState(false, 0f, INACTIVE_EDGE_COLOR, beatCounter,
                    cachedConfig != null ? cachedConfig.ambientRhythmMode : 0, -1L);
        }
        int mode = cachedConfig != null ? cachedConfig.ambientRhythmMode : 0;
        return new EdgeState(true, f.strength, f.color, beatCounter, mode,
                f.rhythmOnsetAt == null ? -1L : f.rhythmOnsetAt);
    }

    public void feedPcm16(byte[] pcm, int offset, int length, int channels) {
        UltraEntertainmentConfig cfg = cachedConfig;
        if (cfg == null || !cfg.enabled
                || (!cfg.ambientRhythm && !cfg.ambientEdge && !cfg.exteriorLightRhythm)) {
            return;
        }
        if (pcm == null || length < 4 || offset < 0 || offset + length > pcm.length) {
            return;
        }
        // 媒体 PCM 原始采样率未知时由写入方通知（SpeakerRefBuffer tap 前设置）
        currentPcmRate = com.carup.car.media.SpeakerRefBuffer.currentMediaRate();
        // :shared 的 sink 刚在同一线程上把本次写入前的 AudioTrack 播放头写进 SpeakerRefBuffer（参照实现 vf2.a）
        mediaHead = com.carup.car.media.SpeakerRefBuffer.playbackHeadFramesSetHere();
        long now = SystemClock.elapsedRealtime();
        // 参照实现 dg2.a 的 playing：不在播的 PCM 只推进帧计数、不进分析窗口
        boolean playing = headMoving(sourceHeadMoveAtMs, now);
        synchronized (analyzerLock) {
            int ch = Math.max(1, channels);
            MerchantBeatAnalyzer.Options beatOpts = new MerchantBeatAnalyzer.Options(
                    100, 2, 350, cfg.ambientRhythmMode == UltraEntertainmentConfig.RHYTHM_MODE_SMART);
            if (beatAnalyzer == null || analyzerRate != currentPcmRate || analyzerChannels != ch) {
                beatAnalyzer = new MerchantBeatAnalyzer(
                        currentPcmRate > 0 ? currentPcmRate : 48000, ch, beatOpts);
                analyzerRate = currentPcmRate;
                analyzerChannels = ch;
                // 参照实现 dg2.a：每个分析器实例一个源 id
                synchronized (AmbientRhythmController.class) {
                    analyzerSourceId = ++analyzerSourceIds;
                }
            } else {
                beatAnalyzer.setOptions(beatOpts);
            }
            beatAnalyzer.pcm(pcm, offset, length, playing);
        }
        if (lastBeatAtMs < 0L) {
            lastBeatAtMs = now;
        }
    }

    public StepResult analyzeForTest(byte[] pcm, int offset, int length, int channels, int mode) {
        synchronized (analyzerLock) {
            return analyzePcm16Locked(pcm, offset, length, Math.max(1, channels), mode);
        }
    }

    /** 仅供 analyzeForTest 的本地包络估算（非参照实现路径）；参照实现帧由 {@link MerchantBeatAnalyzer} 驱动。 */
    private StepResult analyzePcm16Locked(byte[] pcm, int offset, int length, int channels, int mode) {
        int stepBytes = Math.max(2, channels * 2);
        double sumSq = 0.0;
        double bassSq = 0.0;
        int samples = 0;
        for (int i = offset; i + 1 < offset + length; i += stepBytes) {
            int lo = pcm[i] & 0xFF;
            int hi = pcm[i + 1];
            short s = (short) ((hi << 8) | lo);
            float norm = s / 32768f;
            sumSq += norm * norm;
            lowPassState = lowPassState * 0.85f + norm * 0.15f;
            bassSq += lowPassState * lowPassState;
            samples++;
        }
        float rms = samples > 0 ? (float) Math.sqrt(sumSq / samples) : 0f;
        float bass = samples > 0 ? (float) Math.sqrt(bassSq / samples) : 0f;
        emaEnergy = emaEnergy * 0.88f + Math.max(rms, 0.005f) * 0.12f;
        emaBass = emaBass * 0.86f + Math.max(bass, 0.005f) * 0.14f;

        boolean isBassMode = (mode == UltraEntertainmentConfig.RHYTHM_MODE_BASS);
        boolean beat = isBassMode
                ? (bass > emaBass * 1.28f && bass > 0.035f)
                : (rms > emaEnergy * 1.25f && rms > 0.030f);
        if (beat) {
            beatCounter++;
        }

        float rawMetric = isBassMode ? Math.min(1f, bass * 3.2f) : Math.min(1f, rms * 2.8f);
        float intensity = Math.max(0.12f, Math.min(1f, rawMetric + (beat ? 0.25f : 0f)));
        // Exact reference implementation u44 brightness window: 5..8 scaled by intensity
        int brightness = Math.max(5, Math.min(8, Math.round(5 + intensity * 3f)));

        int[] colorIds = MERCHANT_COLOR_IDS;
        int slot = (int) (Math.abs(beatCounter) % colorIds.length);
        int colorId = colorIds[slot];
        int argb = OEM_PALETTE_32_RGB[(colorId - 1) % OEM_PALETTE_32_RGB.length] | 0xFF000000;
        return new StepResult(rms, bass, beat, intensity, brightness, colorId, argb);
    }

    public void scheduleRestore() {
        if (appContext == null || restorePending.get()) {
            return;
        }
        // 参照实现 z03.java:314-317：tk 节流 j10 = active ? 200 : 1000 —— 非活跃时恢复每 1000ms 一拍
        long now = SystemClock.elapsedRealtime();
        if (!restoreTickAllowed(now, lastRestoreTickAtMs, lastRestoreTickActive)) {
            return;
        }
        if (!restorePending.compareAndSet(false, true)) {
            return;
        }
        lastRestoreTickAtMs = now;
        lastRestoreTickActive = false;
        // 参照实现 s44.i()：只触发恢复检查（由 100ms 恢复 tick 推进 u44 两阶段状态机）
        restoreStage = 0;
        restoreDeadlineMs = now + 200L;
    }

    public void shutdown() {
        ambientMusicActive = false;
        // 参照实现 r64 销毁时 t54 不保留状态：复位挡位门控
        gearGate.reset();
        VehicleDataHub.Listener vl = vehicleListener;
        vehicleListener = null;
        if (vl != null) {
            try {
                VehicleDataHub.get().unsubscribe(vl);
            } catch (Throwable ignored) {
            }
        }
        ScheduledExecutorService s = tx89Scheduler;
        tx89Scheduler = null;
        if (s != null) {
            try {
                s.shutdownNow();
            } catch (Throwable ignored) {
            }
        }
        ScheduledExecutorService ms = masterScheduler;
        masterScheduler = null;
        if (ms != null) {
            try {
                ms.shutdownNow();
            } catch (Throwable ignored) {
            }
        }

        // 退出时的尽力恢复是 v2 自有路径：不经参照实现的 1000ms 节流与 mayRestore 门控
        restorePending.set(true);
        restoreStage = 0;
        restoreDeadlineMs = SystemClock.elapsedRealtime() + 200L;
        restoreGateBypass = true;
        ScheduledExecutorService rs = restoreScheduler;
        long deadline = SystemClock.elapsedRealtime() + 2_000L;
        if (rs == null) {
            while (restorePending.get() && SystemClock.elapsedRealtime() < deadline) {
                tickRestore100ms();
                if (restorePending.get()) {
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } else {
            while (restorePending.get() && SystemClock.elapsedRealtime() < deadline) {
                try {
                    Thread.sleep(25L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        restoreScheduler = null;
        if (rs != null) {
            try {
                rs.shutdownNow();
                rs.awaitTermination(Math.max(0L, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) {
            }
        }
        unbindVehicle();
        restoreGateBypass = false;
    }

    /**
     * 参照实现 x71（u44.java:52-63 c(...)）：门控 + 200ms deadline。
     *  gate 失效 → g() + "<tag> gate invalidated; original retained"；超时 → g() + "<tag> deadline exceeded; original retained"。
     * v2 的 gate = fu3(5)（token epoch 有效性）；deadline = 进入 u44.a 时的 clock + 200。
     */
    private boolean gateAndDeadline(long deadlineMs, long nowMs, boolean gate, String tag) {
        if (!gate) {
            activeWrite.reset();
            setStatus(tag + " gate invalidated; original retained");
            return false;
        }
        if (nowMs <= deadlineMs) {
            return true;
        }
        activeWrite.reset();
        setStatus(tag + " deadline exceeded; original retained");
        return false;
    }

    /**
     * 参照实现 z03 case10（z03.java:470-478）→ u44.a(z7, p44.a.a(epoch, now), wr, r44)（u44.java:159-545 / u44，字节码 365-1506）逐段移植：
     *  0) n=m44; h(null)（清 p44.b）；deadline=now+200；
     *  1) m44==null → p++; g(); "waiting for real music analysis"；target 非法 → g(); "invalid animation target"；
     *  2) i/j 节奏身份变了 → g()；c(deadline, gate, "animation")；
     *  3) 读当前 OEM 快照（u44.i），未保存则先保存（m02.w），失败 → "snapshot save failed"；
     *  4) 队列头过期 → e(readback) 回溯 → pending-i 处理 → onset 过期检查（任一命中：发布 publish 帧 + 兼容帧后 return）；
     *  5) 颜色不同 → wx2.v；亮度不同 → wx2.u；z4=有变化 → 入 pending（≤8）；submitted → h.a+d.b；
     *  6) 读回 == 目标 → i=null; j=m44; h.a+d.b; "active vehicle color and brightness verified"; h(m44)；
     *     否则 → "active readback mismatch; original retained"; e(readback); d(...)。
     */
    private void applyAmbientToVehicle(int brightness, int colorId) {
        if (appContext == null) {
            return;
        }
        IBinder binder = ensureVehicleBinder();
        if (binder == null) {
            return;
        }
        // 参照实现 z03:474 m44VarA = p44.a.a(j9, now)：目标帧取主槽新鲜帧
        long now = SystemClock.elapsedRealtime();
        MerchantAmbientFrame frame = frames.a.fresh(analysisEpoch, now);
        // 参照实现 u44.a:199-203：n=m44; h(null)（e.b(null) → p44.b 清槽）; deadline=clock+200
        publishVerifiedFrame(null, now);
        long deadline = now + 200L;
        if (frame == null) {
            // 参照实现 u44.java:318-332：p++; g(); "waiting for real music analysis"
            missingRhythmCount++;
            activeWrite.reset();
            setStatus("waiting for real music analysis");
            return;
        }
        // 参照实现 u44.java:394-396：v44Var2 = new v44(m44.k, m44.b)：目标取自帧本身（k=nativeColor, b=level）
        brightness = frame.level;
        colorId = frame.nativeColor;
        boolean targetValid = colorId >= 1 && colorId < 254 && brightness >= 2 && brightness < 9;
        if (!targetValid) {
            activeWrite.reset();
            setStatus("invalid animation target; original retained");
            return;
        }
        // 参照实现 u44（字节码 839-885）：pending-i / j 的节奏身份与新帧不同 → g()
        MerchantAmbientFrameSource.Pending pi = activeWrite.i;
        if (pi != null && pi.frame != null && (pi.frame.epoch != frame.epoch || !pi.frame.sameRhythm(frame))) {
            activeWrite.reset();
        } else if (activeWrite.j != null
                && (activeWrite.j.epoch != frame.epoch || !activeWrite.j.sameRhythm(frame))) {
            activeWrite.reset();
        }
        // 参照实现 wr.mayAnimate（wr.java:33-49）：token 一致 ∧ 协调器在跑 ∧ 源 tick 501ms 内刷新过 ∧ 主槽有同代际新鲜帧
        //   ∧ 节奏身份相同 ∧ 决策为真。v2 的 token 用分析纪元 + 分析器源 id 代指，主槽新鲜帧即 frame。
        UltraEntertainmentConfig gateCfg = cachedConfig;
        boolean gate = mayAnimate(
                analysisEpoch == frame.epoch,
                gateCfg != null && gateCfg.enabled && appContext != null,
                sourceBeatFresh(sourceTick, analysisEpoch, analyzerSourceId, now),
                frame != null,
                frame.rhythmMode == null || gateCfg == null || frame.rhythmMode == gateCfg.ambientRhythmMode,
                AmbientRestoreStateMachine.shouldDriveVehicle(gateCfg, parkedImmersiveActive,
                        stateMachine.isExteriorLightsOn(now), Hs5PowerApController.isPowerSuspended()));
        if (!gateAndDeadline(deadline, now, gate, "animation")) {
            return;
        }
        // Reference implementation u44.i / u44.java:429-434: read real OEM ambient snapshot FIRST; never write if readback unavailable
        AmbientSnapshot current = readCurrentAmbientSnapshot(binder);
        if (current == null || !current.isValid()) {
            setStatus("original/current read unavailable; no lighting writes");
            return;
        }
        // （参照实现 u44.a()，u44.java:349-367）还没有持久化快照时先 m02.w(cur) 落盘；
        // 失败 → "snapshot save failed; no lighting writes"，颜色与亮度都不写，内存里也不留快照。
        if (stateMachine.getSavedSnapshot() == null && !persistSavedSnapshotToPrefs(appContext, current)) {
            setStatus("snapshot save failed; no lighting writes");
            return;
        }
        if (!stateMachine.captureOriginalIfNeeded(current)) {
            setStatus("snapshot save failed; no lighting writes");
            return;
        }
        now = SystemClock.elapsedRealtime();
        if (!gateAndDeadline(deadline, now, gate, "animation")) {
            return;
        }
        // 参照实现 u44（字节码 2009-1224）：队列头过期 → e(readback) → pending-i → onset 过期
        int pre = activeWrite.beforeWrite(frame, current, now);
        publishAll(activeWrite.publish, now);
        if (pre == MerchantAmbientFrameSource.ActiveWriteState.WAITING_FOR_SUBMITTED) {
            setStatus("active readback mismatch; waiting for submitted target; original retained");
            MerchantAmbientFrame compat = activeWrite.compatFrame(frame, current, activeWrite.j);
            publishVerifiedFrame(compat, now); // u44.h(d(...))
            return;
        }
        if (pre == MerchantAmbientFrameSource.ActiveWriteState.ONSET_EXPIRED) {
            setStatus("onset expired; waiting for newest beat; original retained");
            MerchantAmbientFrame compat = activeWrite.compatFrame(frame, current, activeWrite.j);
            publishVerifiedFrame(compat, now); // u44.h(d(...))
            return;
        }
        // 参照实现 u44（字节码 1226-1286）：颜色不同 → s=true,t=false, wx2.v(i8)；zColorOk
        boolean sBefore = activeWrite.s;
        boolean colorOk = true;
        boolean colorChanged = false;
        if (current.color != colorId) {
            activeWrite.s = true;
            activeWrite.t = false;
            colorOk = transactAmbientColor(binder, colorId);
            colorChanged = true;
            if (colorOk) {
                lastSentColorId = colorId;
            }
        }
        now = SystemClock.elapsedRealtime();
        if (!gateAndDeadline(deadline, now, gate, "animation")) {
            return;
        }
        // 参照实现 u44（字节码 1297-1359）：亮度不同 → wx2.u(i3)；z4=colorChanged；zBooleanValue = colorOk && brightOk
        boolean brightOk = true;
        boolean z4 = colorChanged;
        if (current.brightness != brightness) {
            activeWrite.s = true;
            activeWrite.t = false;
            brightOk = transactAmbientBrightness(binder, brightness);
            z4 = true;
            if (brightOk) {
                lastSentBrightness = brightness;
            }
        }
        boolean submitted = colorOk && brightOk;
        now = SystemClock.elapsedRealtime();
        if (!gateAndDeadline(deadline, now, gate, "animation")) {
            return;
        }
        // 参照实现 u44（字节码 1374-1416）：z4 → i=new t44(m44, now, submitted); addLast; while>8 removeFirst；submitted → h.a+d.b
        activeWrite.afterWrite(frame, z4, submitted, now);
        if (submitted) {
            publishVerifiedFrame(frame, now);
        }
        // 参照实现 u44（字节码 1422-1485）：读回校验（!cur.equals(target) 时再读一次）
        AmbientSnapshot readback = current;
        if (readback.color != colorId || readback.brightness != brightness) {
            readback = readCurrentAmbientSnapshot(binder);
        }
        now = SystemClock.elapsedRealtime();
        if (!gateAndDeadline(deadline, now, gate, "animation")) {
            return;
        }
        if (readback == null || readback.color != colorId || readback.brightness != brightness) {
            // 参照实现 u44.java:568-571 / 字节码 1476-1485："active readback mismatch; original retained"; e(readback); d(...)
            setStatus("active readback mismatch; original retained");
            MerchantAmbientFrame hit = activeWrite.retrace(readback);
            if (hit != null) {
                publishVerifiedFrame(hit, now);
            }
            MerchantAmbientFrame compat = activeWrite.compatFrame(frame, readback, activeWrite.j);
            publishVerifiedFrame(compat, now);
            return;
        }
        // 参照实现 u44（字节码 1445-1472）：verified → i=null; j=m44; h.a(m44); d.b(m44); if z4 s=z2; "...verified"; h(m44)
        activeWrite.verified(frame, z4, sBefore);
        publishVerifiedFrame(frame, now);
        setStatus("active vehicle color and brightness verified");
        publishVerifiedFrame(frame, now); // u44.h(m44) → e.b(m44) 再写一次 p44.b
    }

    private void publishAll(java.util.List<MerchantAmbientFrame> list, long nowMs) {
        for (int idx = 0; idx < list.size(); idx++) {
            publishVerifiedFrame(list.get(idx), nowMs);
        }
    }

    /** 参照实现 s44.c(ctx, str)（s44.java:76-83）：文案相同不重复记；不同才写 cs1.a("ambient state: " + str)。 */
    private String lastAmbientStatus;

    private void setStatus(String status) {
        if (status == null) return;
        restoreStatus = status;
        if (status.equals(lastAmbientStatus)) {
            return;
        }
        lastAmbientStatus = status;
        com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                com.carup.car.cluster.IncidentArchiveManager.CAT_LIGHTS, "ambient state: " + status);
    }

    /** 参照实现 u44.h.a(m44)（ack o44）+ u44.d.b(m44)（uv3(8)→s44.d.b(m44, now, fu3(5))）。m44==null 时仅清 p44.b 槽（u44.a 开头的 h(null)）。 */
    private void publishVerifiedFrame(MerchantAmbientFrame frame, long nowMs) {
        MerchantAmbientFrameSource.Rhythm r = rhythm;
        if (r != null && frame != null) {
            r.ack(frame);
        }
        // 参照实现 u44.h(m44)：m44 != null → o++（published 计数）
        if (frame != null) {
            publishedCount++;
        }
        // 参照实现 fu3(5)：gate = no1.c(s44.c.b()?.a, m44.g) = token epoch == frame.epoch
        frames.link(frame, nowMs, frame != null && analysisEpoch == frame.epoch);
    }

    /** 单测入口：复现 applyAmbientToVehicle 的 verified 路径（ack + link），不走 Binder。 */
    void publishVerifiedFrameForTest(MerchantAmbientFrame frame, long nowMs) {
        publishVerifiedFrame(frame, nowMs);
    }

    /** 单测入口：设置参照实现 s44.h（o44）与 j44.b（分析纪元）。 */
    void setRhythmForTest(MerchantAmbientFrameSource.Rhythm r, long epoch) {
        this.rhythm = r;
        this.analysisEpoch = epoch;
    }

    private void restoreSavedSnapshotFromPrefs(Context ctx) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(RESTORE_PREFS, Context.MODE_PRIVATE);
            if (sp != null && sp.getBoolean(KEY_SAVED, false)) {
                int b = sp.getInt(KEY_SAVED_BRIGHTNESS, -1);
                int c = sp.getInt(KEY_SAVED_COLOR, -1);
                int enc = sp.getInt(KEY_SAVED_ENCODING, 1);
                // 参照实现 m02.p()：encoding<2 → bright+1（> 8 则 clamp 8）；encoding>=2 时 brightness==0 拒绝。
                if (enc < ENCODING_CURRENT) {
                    b = Math.min(8, b + 1);
                } else if (b == 0) {
                    return;
                }
                AmbientSnapshot snap = new AmbientSnapshot(c, b);
                if (snap.isValid()) {
                    stateMachine.captureOriginalIfNeeded(snap);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * @return 快照是否已在偏好里（本次 commit 成功，或此前已保存）；落盘失败、参数无效回 false。
     * captured ambient snapshot 事件只在真正新保存时记一次（参照实现 u44 没有逐帧事件）。
     */
    static boolean persistSavedSnapshotToPrefs(Context ctx, AmbientSnapshot snap) {
        if (ctx == null || snap == null || !snap.isValid()) {
            return false;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(RESTORE_PREFS, Context.MODE_PRIVATE);
            if (sp == null) {
                return false;
            }
            if (sp.getBoolean(KEY_SAVED, false)) {
                return true;
            }
            // 参照实现 m02.w(v44)：color/brightness/encoding=2 commit。
            boolean committed = sp.edit()
                    .putBoolean(KEY_SAVED, true)
                    .putInt(KEY_SAVED_BRIGHTNESS, snap.brightness)
                    .putInt(KEY_SAVED_COLOR, snap.color)
                    .putInt(KEY_SAVED_ENCODING, ENCODING_CURRENT)
                    .commit();
            if (committed) {
                com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                        com.carup.car.cluster.IncidentArchiveManager.CAT_LIGHTS,
                        "captured ambient snapshot color=" + snap.color + " bright=" + snap.brightness);
            }
            return committed;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void restoreAmbientDefaultsLocked() {
        restorePending.set(false);
        Context ctx = appContext;
        if (ctx == null) {
            return;
        }
        restoreSavedSnapshotFromPrefs(ctx);
        AmbientSnapshot target = stateMachine.getSavedSnapshot();
        if (target == null) {
            return;
        }
        IBinder binder = ensureVehicleBinder();
        if (binder == null) {
            return;
        }
        AmbientSnapshot cur = readCurrentAmbientSnapshot(binder);
        if (cur != null && !cur.equals(target)) {
            transactAmbientBrightness(binder, target.brightness);
            transactAmbientColor(binder, target.color);
            cur = readCurrentAmbientSnapshot(binder);
        }
        lastSentBrightness = -1;
        lastSentColorId = -1;
        if (stateMachine.markRestoredIfVerified(cur)) {
            com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                    com.carup.car.cluster.IncidentArchiveManager.CAT_LIGHTS,
                    "restored ambient snapshot color=" + target.color + " bright=" + target.brightness);
            try {
                SharedPreferences sp = ctx.getSharedPreferences(RESTORE_PREFS, Context.MODE_PRIVATE);
                if (sp != null) {
                    sp.edit().clear().commit();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 参照实现 s44.m（q44：token、源 tick 时刻、playing）：最近一次 50ms 主 tick（s44.h）记下的音源状态。 */
    static final class SourceTick {
        final long epoch;
        final long sourceId;
        final long atMs;
        final boolean playing;

        SourceTick(long epoch, long sourceId, long atMs, boolean playing) {
            this.epoch = epoch;
            this.sourceId = sourceId;
            this.atMs = atMs;
            this.playing = playing;
        }
    }

    /**
     * 参照实现 s44.java:67-73 s44.b(l44, now)：源非空 ∧ 记录的是同一音源 ∧ 在播 ∧ 0 <= now - 源 tick < 501。
     * v2 的音源 token 用分析纪元 + 分析器源 id 代指。
     */
    static boolean sourceBeatFresh(SourceTick tick, long epoch, long sourceId, long nowMs) {
        if (tick == null || !tick.playing || tick.epoch != epoch || tick.sourceId != sourceId) {
            return false;
        }
        long ageMs = nowMs - tick.atMs;
        return ageMs >= 0L && ageMs < SOURCE_TICK_FRESH_MS;
    }

    /** 参照实现 wr.java:33-49 mayAnimate：六个条件全部成立才允许向车辆写灯。 */
    static boolean mayAnimate(boolean tokenMatches, boolean coordinatorActive, boolean sourceFresh,
                              boolean hasFreshFrame, boolean sameRhythm, boolean decisionActive) {
        return tokenMatches && coordinatorActive && sourceFresh && hasFreshFrame && sameRhythm && decisionActive;
    }

    /** 参照实现 r44.java:25-41 mayRestore（已回查 r44 a()）：协调器在跑 ∧ 代际一致 ∧ 决策不活跃。 */
    static boolean mayRestore(boolean coordinatorActive, boolean epochMatches, boolean decisionActive) {
        return coordinatorActive && epochMatches && !decisionActive;
    }

    /** 参照实现 z03.java:314-317 tk 节流：从未放行过、活跃态变了、时钟回退，或距上次 >= 1000ms（非活跃）才放行。 */
    static boolean restoreTickAllowed(long nowMs, long lastAtMs, boolean lastActive) {
        if (lastAtMs < 0L) {
            return true;
        }
        return lastActive || nowMs < lastAtMs || nowMs - lastAtMs >= RESTORE_TICK_MS;
    }

    /** 参照实现 u44.c（:63 / :70）与 u44.a：失败原因后接 "; original retained"。 */
    static String restoreRetainedStatus(String merchantReason) {
        return merchantReason + "; original retained";
    }

    public static AmbientSnapshot readCurrentAmbientSnapshot(IBinder binder) {
        if (binder == null || !binder.isBinderAlive()) {
            return null;
        }
        Integer color = queryInt1Arg(binder, TX_AMBIENT_READ_COLOR, 0);
        Integer rawBright = queryInt1Arg(binder, TX_AMBIENT_READ_BRIGHTNESS, 0);
        if (color == null || rawBright == null) {
            return null;
        }
        if (rawBright < 0 || rawBright >= 8) {
            return null;
        }
        AmbientSnapshot snap = new AmbientSnapshot(color, rawBright + 1);
        return snap.isValid() ? snap : null;
    }

    /**
     * 参照实现 z03.java:302-309：s44.p == null && now >= s44.r → new s54 + c()（bindService 并等 5s），
     * 无论成败 s44.r = now + 10000；失败 p=null，下个 10s 窗口再试。
     * z03.java:387-401：binder 不 alive → p.b()(unbind) + p=null。
     * v2 异步 bindService（既有形态，登记保留）：bind 后 10s 内不再重试（nextBindAllowedMs 门），
     * 期间若 onServiceConnected 回调到达则 remoteBinder 非空直接可用；到期后仍未连上 → 解绑重试。
     * bindService 回 false 或抛异常不再「永久放弃」，同样 10 秒后重试（参照实现 s44.r = now + 10000）。
     */
    private IBinder ensureVehicleBinder() {
        IBinder current = remoteBinder;
        if (current != null && current.isBinderAlive()) {
            return current;
        }
        if (current != null) {
            unbindVehicle();
        }
        Context ctx = appContext;
        if (ctx == null) {
            return remoteBinder;
        }
        long now = SystemClock.elapsedRealtime();
        if (bindAttempted) {
            if (now < nextBindAllowedMs) {
                return remoteBinder;
            }
            unbindVehicle();
        }
        bindAttempted = true;
        nextBindAllowedMs = now + VEHICLE_BIND_RETRY_MS;
        try {
            serviceConnection = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    remoteBinder = service;
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    remoteBinder = null;
                }

                @Override
                public void onBindingDied(ComponentName name) {
                    remoteBinder = null;
                }
            };
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(SERVICE_PKG, SERVICE_CLS));
            boolean bound = ctx.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE);
            if (!bound) {
                unbindVehicle();
                // 解绑会把 bindAttempted 清掉；失败后窗口照算，10 秒内不再重试
                bindAttempted = true;
            }
        } catch (Throwable ignored) {
            unbindVehicle();
            bindAttempted = true;
        }
        return remoteBinder;
    }

    private void unbindVehicle() {
        Context ctx = appContext;
        ServiceConnection conn = serviceConnection;
        serviceConnection = null;
        remoteBinder = null;
        bindAttempted = false;
        if (ctx != null && conn != null) {
            try {
                ctx.unbindService(conn);
            } catch (Throwable ignored) {
            }
        }
    }

    private static Integer queryInt0Arg(IBinder binder, int txCode) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (binder.transact(txCode, data, reply, 0)) {
                reply.readException();
                if (reply.dataAvail() >= 4) {
                    return reply.readInt();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            reply.recycle();
            data.recycle();
        }
        return null;
    }

    private static Integer queryInt1Arg(IBinder binder, int txCode, int arg0) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(arg0);
            if (binder.transact(txCode, data, reply, 0)) {
                reply.readException();
                if (reply.dataAvail() >= 4) {
                    return reply.readInt();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            reply.recycle();
            data.recycle();
        }
        return null;
    }

    private static boolean transactAmbientBrightness(IBinder binder, int level) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(0);
            data.writeInt(Math.max(1, Math.min(8, level)));
            binder.transact(TX_AMBIENT_WRITE_BRIGHTNESS, data, reply, 0);
            reply.readException();
            return reply.readInt() == 1;
        } catch (Throwable ignored) {
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static boolean transactAmbientColor(IBinder binder, int colorId) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(Math.max(1, Math.min(253, colorId)));
            binder.transact(TX_AMBIENT_WRITE_COLOR, data, reply, 0);
            reply.readException();
            return reply.readInt() == 1;
        } catch (Throwable ignored) {
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
