package com.carup.car.wireless;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.carup.car.media.SpeexAec;
import com.carup.car.panel.Hs5FirmwareCheck;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Selects the car microphone input, acquires HS5 OEM record arbitration when present,
 * and handles 4-channel (ch2+ch3 mic / ch0+ch1 far-end reference) + 2-channel
 * (indexMask=0x0C) Speex AEC downmix aligned with 22hs5play real-car behavior.
 */
public final class MicInputRouter {
    private static final String TAG = "CarUpMicRoute";

    private static final int INDEX_MASK_4CH = 0x0F; // ch0..3
    private static final int INDEX_MASK_2CH_MIC = 0x0C; // ch2+ch3 directly

    private static final int MODE_MONO = 1;
    private static final int MODE_2CH_DIRECT = 2;
    private static final int MODE_4CH_MIC23_REF01 = 4;
    private static final int PEAK_THRESHOLD = 64;
    private static int aecProgressFrames;
    private static int aecBypassedFrames;
    private static int aecMicPeak;
    private static int aecRefPeak;
    private static Integer routedDeviceType;
    private static final int RECORD_BUFFER_BYTES = 8192;
    private static final int READ_BUFFER_MIN_BYTES = 2048;

    private static volatile Context app;
    private static volatile int activeChannels = 1;
    private static volatile int activeMode = MODE_MONO;
    private static volatile int activeSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION;
    private static volatile boolean capture4ch = false;

    /**
     * 每次 MicrophoneUplink 启动分配一个单调递增的归属令牌，避免旧采集线程收尾慢于新通话线程时
     * 错误调用 onCaptureReleased()/resetAec()/setFocusCallbacks() 夺走新通话的 OEM source=7 焦点
     * 或把 4ch 降混状态重置为单声道（微信来电响铃切接听高频触发）。
     */
    private static final java.util.concurrent.atomic.AtomicLong CAPTURE_OWNER_GEN =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile long activeCaptureOwner = 0L;

    // ---- OEM HS5 语音焦点仲裁（CarAudioAttribute，防原车「嗨，红旗」抢麦）----
    private static final Object FOCUS_LOCK = new Object();
    private static volatile boolean carAttrChecked = false;
    private static volatile boolean micFocusPaused = false;
    private static volatile boolean micFocusPermanentlyLost = false;
    /** 录音焦点纪元（参照实现 c33.f）：每次非 GAIN 的焦点变化自增，采集循环据此判断本轮是否被打断。 */
    private static volatile int micFocusEpoch = 0;
    private static volatile java.util.concurrent.CountDownLatch focusGainLatch;
    private static volatile Runnable onFocusPausedListener;
    private static volatile Runnable onFocusResumedListener;
    private static Method mCreateRecordAttr;
    private static Method mGetSourceFromBundle;
    private static AudioFocusRequest activeFocusRequest;
    /** 上一次已验证有真实信号的采集路由缓存，缩短连续微信语音/通话二次开麦的首字延迟。 */
    private static volatile int[] cachedWorkingCandidate;
    private static volatile int cachedWorkingSampleRate = 0;

    // ---- Speex AEC（ch2/3=主麦，ch0/1=远端参考，跨读取连续 160 样本成帧，仅 refPeak > 32 处理）----
    private static AecEngine aec;
    private static volatile AecFactory aecFactory = SpeexFactory.INSTANCE;
    private static int aecSampleRate = 16000;
    private static int aecFrameSamples = 160;
    private static byte[] aecAccBytes = new byte[0];
    private static short[] aecAccRef = new short[0];
    private static int aecAccPos = 0;
    private static byte[] downmixOutScratch = new byte[0];

    private MicInputRouter() { }

    public static void init(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 23) return;
        app = context.getApplicationContext();
    }

    public static boolean is4chMode() {
        return activeMode == MODE_4CH_MIC23_REF01 && activeChannels == 4;
    }

    public static synchronized void resetStateForTest(int mode, int channels) {
        activeMode = mode;
        activeChannels = channels;
        capture4ch = (mode == MODE_4CH_MIC23_REF01 && channels == 4);
        aecAccPos = 0;
    }

    private static boolean isHs5Car() {
        try {
            return app != null && Hs5FirmwareCheck.detect(app).isHs5SosCapable;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void ensureCarAudioMethods() {
        if (carAttrChecked) return;
        synchronized (FOCUS_LOCK) {
            if (carAttrChecked) return;
            try {
                Class<?> cls = Class.forName("android.car.media.CarAudioAttribute");
                Method cr = cls.getMethod("createRecordAudioAttributes", int.class);
                Method gs = cls.getMethod("getSourceFromBundle", AudioAttributes.class);
                mCreateRecordAttr = cr;
                mGetSourceFromBundle = gs;
            } catch (ClassNotFoundException absent) {
                // 参照实现 wf2.java:31-37：类不存在按标准安卓录音。
                Log.i(TAG, "OEM record factory absent; standard Android recording");
                mCreateRecordAttr = null;
                mGetSourceFromBundle = null;
            } catch (LinkageError | NoSuchMethodException broken) {
                // 参照实现 wf2.java:38-40：类在但加载不了（LinkageError）抛 IllegalStateException，不静默降级；
                // 方法缺失（NoSuchMethodException，受检异常）参照实现同样不吞，这里一并包成同一异常上抛。
                mCreateRecordAttr = null;
                mGetSourceFromBundle = null;
                throw new IllegalStateException("OEM record factory cannot be loaded", broken);
            }
            // 失败路径不置位：与参照实现惰性加载一致，下次调用重新尝试并再次抛出。
            carAttrChecked = true;
        }
    }

    public static boolean isMicFocusPaused() {
        return micFocusPaused;
    }

    public static boolean isMicFocusPermanentlyLost() {
        return micFocusPermanentlyLost;
    }

    /** 当前录音焦点纪元（参照实现 c33.f）。 */
    public static int recordFocusEpoch() {
        return micFocusEpoch;
    }

    /**
     * 参照实现 a.a()（media/a.java:92-94）= e0.get() && c33.c(h0)：纪元未变、已授予、未被永久收回。
     * 没有 CarAudioAttribute 的车机不发焦点回调，纪元不变，恒为 true。
     */
    public static boolean isRecordFocusCurrent(int epoch) {
        return !micFocusPaused && !micFocusPermanentlyLost && micFocusEpoch == epoch;
    }

    /**
     * 参照实现 t61.java:163-177 + c33.a()（c33.java:16-34）：一轮采集被焦点变化打断后，最多等 timeoutMs 让焦点恢复。
     * 已恢复或限时内恢复返回 true；被永久收回或超时返回 false（参照实现放弃采集）。
     */
    public static boolean awaitRecordFocusRegain(long timeoutMs) {
        if (micFocusPermanentlyLost) {
            return false;
        }
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        focusGainLatch = latch;
        if (!micFocusPaused) {
            focusGainLatch = null;
            return true;
        }
        if (timeoutMs > 0L) {
            try {
                latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                focusGainLatch = null;
                return false;
            }
        }
        focusGainLatch = null;
        return !micFocusPaused && !micFocusPermanentlyLost;
    }

    /** 参照实现 k8.java:64 → c33.e(false, i == -1)：除 GAIN(1) 外的丢失类回调都走未授予分支。 */
    static boolean isRecordFocusLoss(int focusChange) {
        return focusChange == AudioManager.AUDIOFOCUS_LOSS
                || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
    }

    public static void setFocusCallbacks(Runnable onPaused, Runnable onResumed) {
        onFocusPausedListener = onPaused;
        onFocusResumedListener = onResumed;
    }

    public static long beginCaptureOwner() {
        long token = CAPTURE_OWNER_GEN.incrementAndGet();
        activeCaptureOwner = token;
        return token;
    }

    public static boolean isCaptureOwner(long token) {
        return token > 0L && token == activeCaptureOwner;
    }

    public static void setFocusCallbacks(long ownerToken, Runnable onPaused, Runnable onResumed) {
        if (!isCaptureOwner(ownerToken)) {
            return;
        }
        onFocusPausedListener = onPaused;
        onFocusResumedListener = onResumed;
    }

    public static int activeSource() {
        return activeSource;
    }

    public static void dispatchAudioFocusChangeForTest(int focusChange) {
        handleAudioFocusChange(focusChange);
    }

    private static void handleAudioFocusChange(int focusChange) {
        if (isRecordFocusLoss(focusChange)) {
            // 参照实现 k8.java:64 → c33.e(false, i == -1)（c33.java:63-82）：瞬时丢失(-2)、可压低(-3)、丢失(-1) 一律
            // 纪元自增、置未授予并停掉录音器，采集循环随 a() 为假退出；只有重新获得(1) 才恢复。
            micFocusEpoch++;
            micFocusPaused = true;
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                micFocusPermanentlyLost = true;
            }
            Log.i(TAG, "OEM record focus lost (" + focusChange + "), stopping mic capture");
            Runnable cb = onFocusPausedListener;
            if (cb != null) {
                try { cb.run(); } catch (Throwable ignored) {}
            }
        } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
            // 参照实现 c33.e(true, false)（c33）是 c = 非永久丢失、e = e || 永久；
            // 永久丢失不会被 GAIN 清掉，这次采集不再恢复。标志只在新一次请求（acquireRecordFocus）或释放时复位。
            micFocusPaused = micFocusPermanentlyLost;
            java.util.concurrent.CountDownLatch latch = focusGainLatch;
            if (latch != null) {
                latch.countDown();
            }
            if (micFocusPermanentlyLost) {
                Log.i(TAG, "OEM record focus GAIN ignored; permanently lost for this capture");
                return;
            }
            Log.i(TAG, "OEM record focus regained, resuming mic uplink");
            Runnable cb = onFocusResumedListener;
            if (cb != null) {
                try { cb.run(); } catch (Throwable ignored) {}
            }
        }
    }

    /** 22hs5play 同构：带最多 timeoutMs 门禁等待 OEM 录音焦点（避免焦点延迟导致首段误拒）。 */
    public static boolean acquireRecordFocusWithGate(long timeoutMs) {
        return acquireRecordFocusWithGate(timeoutMs, MicInputRouter::acquireRecordFocus);
    }

    /**
     * 请求本身抛出时（参照实现 {@code al2.a()} 的 {@code xk2.a()}：OEM record source marker mismatch 等）原样上抛、
     * 不等待：参照实现麦克风工作线程在 {@code t61.java:140} 就此结束、不采集。
     */
    static boolean acquireRecordFocusWithGate(long timeoutMs, Runnable acquire) {
        micFocusPermanentlyLost = false;
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        focusGainLatch = latch;
        try {
            acquire.run();
        } catch (RuntimeException | Error failure) {
            focusGainLatch = null;
            throw failure;
        }
        if (!micFocusPaused) {
            focusGainLatch = null;
            return true;
        }
        if (timeoutMs > 0L) {
            try {
                latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        focusGainLatch = null;
        return !micFocusPaused && !micFocusPermanentlyLost;
    }

    /** 22hs5play 同构：车机具备 CarAudioAttribute 时抢占 source=7 瞬态录音焦点。 */
    public static void acquireRecordFocus() {
        micFocusPaused = false;
        micFocusPermanentlyLost = false;
        if (app == null || Build.VERSION.SDK_INT < 26) return;
        ensureCarAudioMethods();
        if (mCreateRecordAttr == null || mGetSourceFromBundle == null) return;
        synchronized (FOCUS_LOCK) {
            if (activeFocusRequest != null) {
                // 连续发微信语音 / 通话刚结束立即开麦时，上一工作线程收尾可能比新线程晚几毫秒；
                // 先安全释放残留的旧静态焦点请求，避免抛 Check failed 直接杀死新录音线程导致语音录空。
                AudioFocusRequest stale = activeFocusRequest;
                activeFocusRequest = null;
                try {
                    AudioManager staleAm = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                    if (staleAm != null) {
                        int abandonRes = staleAm.abandonAudioFocusRequest(stale);
                        Log.w(TAG, "OEM record focus replaced stale request abandonResult=" + abandonRes);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "OEM record focus stale abandon failed: " + t.getClass().getSimpleName());
                }
            }
            final Object attrObj;
            final Object srcObj;
            try {
                attrObj = mCreateRecordAttr.invoke(null, Integer.valueOf(7));
                srcObj = attrObj instanceof AudioAttributes
                        ? mGetSourceFromBundle.invoke(null, attrObj) : null;
            } catch (Throwable t) {
                Log.w(TAG, "OEM record focus acquire failed: " + t.getClass().getSimpleName());
                return;
            }
            // （参照实现 xk2.a()，xk2.java:16-21）造不出属性、或 source 标记不是 7，当场抛出，
            // 麦克风工作线程结束、不采集。改前这里只告警后返回，采集照常进行（等于没有 OEM 仲裁）。
            final AudioAttributes attrs = checkRecordAttributes(AudioAttributes.class, attrObj, srcObj);
            try {
                AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                if (am == null) return;
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(true)
                        .setOnAudioFocusChangeListener(new AudioManager.OnAudioFocusChangeListener() {
                            @Override
                            public void onAudioFocusChange(int focusChange) {
                                handleAudioFocusChange(focusChange);
                            }
                        }, new Handler(Looper.getMainLooper()))
                        .build();
                int res = am.requestAudioFocus(req);
                if (!handleRecordFocusRequestResult(res)) {
                    return;
                }
                activeFocusRequest = req;
                Log.i(TAG, "OEM record focus acquired source=7 gain=2 result=" + res);
            } catch (Throwable t) {
                Log.w(TAG, "OEM record focus acquire failed: " + t.getClass().getSimpleName());
            }
        }
    }

    /**
     * 参照实现 xk2.a()：录音属性不是预期类型时抛（参照实现是 {@code objInvoke.getClass()} 的 NullPointerException），
     * source 标记不是 7 时抛 {@code IllegalStateException("OEM record source marker mismatch")}。
     *
     * @param attributesClass 线上是 {@code AudioAttributes.class}
     */
    static <T> T checkRecordAttributes(Class<T> attributesClass, Object attrObj, Object srcObj) {
        if (!attributesClass.isInstance(attrObj)) {
            throw new IllegalStateException("OEM record attributes unavailable");
        }
        if (!(srcObj instanceof Integer) || ((Integer) srcObj).intValue() != 7) {
            throw new IllegalStateException("OEM record source marker mismatch");
        }
        return attributesClass.cast(attrObj);
    }

    /**
     * Aligns with 22hs5play al2.java:
     * GRANTED -> unpause & retain request;
     * DELAYED -> pause uplink until AUDIOFOCUS_GAIN, retain request;
     * FAILED (or other non-granted) -> pause uplink & do not retain request.
     */
    public static boolean handleRecordFocusRequestResult(int res) {
        if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            micFocusPaused = false;
            return true;
        }
        if (res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
            micFocusPaused = true;
            Log.i(TAG, "OEM record focus delayed; pausing mic uplink until focus gain");
            Runnable cb = onFocusPausedListener;
            if (cb != null) {
                try { cb.run(); } catch (Throwable ignored) {}
            }
            return true;
        }
        micFocusPaused = true;
        Log.w(TAG, "OEM record focus request failed result=" + res);
        Runnable cb = onFocusPausedListener;
        if (cb != null) {
            try { cb.run(); } catch (Throwable ignored) {}
        }
        return false;
    }

    /** 释放 OEM 录音焦点（挂断电话/Siri 结束后归还原车语音）。 */
    public static void releaseRecordFocus() {
        micFocusPaused = false;
        micFocusPermanentlyLost = false;
        java.util.concurrent.CountDownLatch latch = focusGainLatch;
        focusGainLatch = null;
        if (latch != null) {
            latch.countDown();
        }
        if (app == null || Build.VERSION.SDK_INT < 26) return;
        synchronized (FOCUS_LOCK) {
            AudioFocusRequest req = activeFocusRequest;
            activeFocusRequest = null;
            if (req == null) return;
            try {
                AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int res = am.abandonAudioFocusRequest(req);
                    Log.i(TAG, "OEM record focus abandoned result=" + res);
                }
            } catch (Throwable t) {
                Log.w(TAG, "OEM record focus abandon failed: " + t.getClass().getSimpleName());
            }
        }
    }

    /**
     * Replaces MicrophoneUplink API 23+ AudioRecord construction.
     * On HS5 vehicles, probes 22hs5play candidate order with real PCM peak verification (peak >= 64):
     * Group 1 VOICE_COMMUNICATION(7): 0x0F (4ch) -> 0x0C (2ch) -> mono;
     * Group 2 fallback MIC(1): 0x0F (4ch) -> 0x0C (2ch) -> mono.
     */
    public static AudioRecord buildBestAudioRecord(
            int requestedSource, int sampleRate, int requestedMask, int bufferBytes) {
        return buildBestAudioRecord(requestedSource, sampleRate, requestedMask, bufferBytes, null);
    }

    /**
     * Replaces MicrophoneUplink API 23+ AudioRecord construction.
     * On HS5 vehicles, probes 22hs5play candidate order with real PCM peak verification (peak >= 64):
     * Group 1 VOICE_COMMUNICATION(7): 0x0F (4ch) -> 0x0C (2ch) -> mono;
     * Group 2 fallback MIC(1): 0x0F (4ch) -> 0x0C (2ch) -> mono.
     * Supports early cancellation via {@code shouldContinue} so stop/teardown never stalls behind a 1.8s probe.
     */
    public static AudioRecord buildBestAudioRecord(
            int requestedSource,
            int sampleRate,
            int requestedMask,
            int bufferBytes,
            java.util.function.BooleanSupplier shouldContinue) {
        // 焦点由麦克风工作线程在建录音器之前请求一次（参照实现 t61.b → al2.a()）；a.i 建录音器不再重复请求。
        bufferBytes = recordBufferBytes();
        boolean preferHs5Multi = (requestedMask == AudioFormat.CHANNEL_IN_MONO) && sampleRate > 0;
        if (preferHs5Multi) {
            if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
                return null;
            }
            int[] cached = getCachedWorkingCandidate(sampleRate);
            if (cached != null) {
                AudioRecord fastRec = cached[1] != 0
                        ? tryBuildIndexMask(cached[0], sampleRate, cached[1], cached[2], cached[3], bufferBytes)
                        : openMonoRecord(cached[0], sampleRate, bufferBytes);
                if (fastRec != null) {
                    Log.i(TAG, "microphone fast-reused cached source=" + cached[0]
                            + " mask=0x" + Integer.toHexString(cached[1])
                            + " ch=" + cached[2]);
                    return fastRec;
                }
                Log.w(TAG, "microphone cached source open failed; falling back to full probe");
                invalidateCachedCandidate();
            }
            int[][] group1 = {
                    {MediaRecorder.AudioSource.VOICE_COMMUNICATION, INDEX_MASK_4CH, 4, MODE_4CH_MIC23_REF01},
                    {MediaRecorder.AudioSource.VOICE_COMMUNICATION, INDEX_MASK_2CH_MIC, 2, MODE_2CH_DIRECT},
                    {MediaRecorder.AudioSource.VOICE_COMMUNICATION, 0, 1, MODE_MONO},
            };
            int[][] group2 = {
                    {MediaRecorder.AudioSource.MIC, INDEX_MASK_4CH, 4, MODE_4CH_MIC23_REF01},
                    {MediaRecorder.AudioSource.MIC, INDEX_MASK_2CH_MIC, 2, MODE_2CH_DIRECT},
                    {MediaRecorder.AudioSource.MIC, 0, 1, MODE_MONO},
            };
            int[] bestStep1 = null;
            int bestPeak1 = -1;
            for (int[] step : group1) {
                if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
                    return null;
                }
                int peak = probeCandidatePeak(step[0], sampleRate, step[1], step[2], bufferBytes, shouldContinue);
                // 参照实现 a.h()（a.java:325-345）：峰值严格更大才换，首个探测成功的候选在全员静音时就是「最佳」。
                if (peak > bestPeak1) {
                    bestPeak1 = peak;
                    bestStep1 = step;
                }
            }
            int[] bestStep2 = null;
            int bestPeak2 = -1;
            if (bestPeak1 < PEAK_THRESHOLD) {
                for (int[] step : group2) {
                    if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
                        return null;
                    }
                    int peak = probeCandidatePeak(step[0], sampleRate, step[1], step[2], bufferBytes, shouldContinue);
                    if (peak > bestPeak2) {
                        bestPeak2 = peak;
                        bestStep2 = step;
                    }
                }
            }
            for (int[] step : captureCandidateOpenOrder(bestStep1, bestPeak1, bestStep2, bestPeak2)) {
                if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
                    return null;
                }
                AudioRecord rec = step[1] != 0
                        ? tryBuildIndexMask(step[0], sampleRate, step[1], step[2], step[3], bufferBytes)
                        : openMonoRecord(step[0], sampleRate, bufferBytes);
                if (rec != null) {
                    // 峰值跟随实际采用的候选——两组都低于阈值、重开的是第二组时，
                    // 改前打印的是第一组的峰值。
                    int peak = step == bestStep2 ? bestPeak2 : bestPeak1;
                    if (shouldCacheProbedCandidate(peak)) {
                        cacheWorkingCandidate(sampleRate, step);
                    }
                    Log.i(TAG, "microphone selected source=" + step[0]
                            + " mask=0x" + Integer.toHexString(step[1])
                            + " ch=" + step[2] + " peak=" + peak);
                    return rec;
                }
            }
            // 参照实现 a.i（a，字节码 1598-1650）：重开都失败就放弃采集，不再退到普通单声道构造器。
            Log.w(TAG, "microphone capture: no candidate initialized at 16000 Hz");
            return null;
        }

        // Standard single-channel / caller-requested AudioFormat build
        AudioRecord rec = tryBuildChannelMask(requestedSource, sampleRate, requestedMask, bufferBytes);
        if (rec == null && requestedSource != MediaRecorder.AudioSource.MIC) {
            rec = tryBuildChannelMask(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, bufferBytes);
        }
        if (rec == null) {
            rec = new AudioRecord.Builder()
                    .setAudioSource(requestedSource)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(requestedMask)
                            .build())
                    .setBufferSizeInBytes(bufferBytes)
                    .build();
        }
        int ch = Math.max(1, rec.getChannelCount());
        activeChannels = ch;
        activeMode = MODE_MONO;
        activeSource = requestedSource;
        capture4ch = false;
        route(rec);
        return rec;
    }

    /**
     * 通话中若当前采集源持续输出全零静音（例如 3090 某路 VOICE_COMMUNICATION 被 DSP 静音），
     * 自动切换到另一组音频源（VOICE_COMMUNICATION <-> MIC），按实录峰值挑选最佳可用候选。
     */
    public static AudioRecord openFallbackAudioRecord(
            int sampleRate, int excludedSource, java.util.function.BooleanSupplier shouldContinue) {
        invalidateCachedCandidate();
        int fallbackSource = excludedSource == MediaRecorder.AudioSource.MIC
                ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
                : MediaRecorder.AudioSource.MIC;
        int bufferBytes = recordBufferBytes();
        int[][] candidates = {
                {fallbackSource, INDEX_MASK_4CH, 4, MODE_4CH_MIC23_REF01},
                {fallbackSource, INDEX_MASK_2CH_MIC, 2, MODE_2CH_DIRECT},
                {fallbackSource, 0, 1, MODE_MONO},
        };
        int[] bestStep = null;
        int bestPeak = -1;
        for (int[] step : candidates) {
            if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
                return null;
            }
            int peak = probeCandidatePeak(step[0], sampleRate, step[1], step[2], bufferBytes, shouldContinue);
            if (peak > bestPeak) {
                bestPeak = peak;
                bestStep = step;
            }
        }
        if (bestStep == null) {
            return null;
        }
        AudioRecord rec = bestStep[1] != 0
                ? tryBuildIndexMask(bestStep[0], sampleRate, bestStep[1], bestStep[2], bestStep[3], bufferBytes)
                : openMonoRecord(bestStep[0], sampleRate, bufferBytes);
        if (rec != null) {
            if (shouldCacheProbedCandidate(bestPeak)) {
                cacheWorkingCandidate(sampleRate, bestStep);
            }
            Log.i(TAG, "microphone fallback selected source=" + bestStep[0]
                    + " mask=0x" + Integer.toHexString(bestStep[1])
                    + " ch=" + bestStep[2] + " peak=" + bestPeak);
        }
        return rec;
    }

    static boolean shouldCacheProbedCandidate(int peak) {
        // 仅缓存实测达到有效门限(>=64)的路由，杜绝把静音/底噪死通道锁进缓存导致后续通话无声。
        return peak >= PEAK_THRESHOLD;
    }

    public static void invalidateCachedCandidate() {
        cachedWorkingCandidate = null;
        cachedWorkingSampleRate = 0;
    }

    static void cacheWorkingCandidate(int sampleRate, int[] step) {
        if (sampleRate > 0 && step != null && step.length >= 4) {
            cachedWorkingCandidate = step.clone();
            cachedWorkingSampleRate = sampleRate;
        }
    }

    static int[] getCachedWorkingCandidate(int sampleRate) {
        int[] cached = cachedWorkingCandidate;
        if (cached != null && sampleRate > 0 && cachedWorkingSampleRate == sampleRate) {
            return cached.clone();
        }
        return null;
    }

    public static void resetCachedCandidateForTest() {
        cachedWorkingCandidate = null;
        cachedWorkingSampleRate = 0;
    }

    /**
     * 参照实现 a.i（a，字节码 1354-1650）的选源与兜底顺序，返回应依次尝试打开的候选（首个打开成功的即采用）：
     * 1) 第一组最佳峰值 >= 64 → 只开第一组最佳；
     * 2) 否则第二组最佳峰值 >= 64 → 只开第二组最佳（raw fallback）；
     * 3) 否则先重开第一组最佳，第一组没有探测成功或重开失败再重开第二组最佳；
     * 4) 两组都没有探测成功 → 空表（放弃采集）。
     */
    static java.util.List<int[]> captureCandidateOpenOrder(
            int[] bestStep1, int bestPeak1, int[] bestStep2, int bestPeak2) {
        java.util.List<int[]> order = new java.util.ArrayList<>(2);
        if (bestStep1 != null && bestPeak1 >= PEAK_THRESHOLD) {
            order.add(bestStep1);
        } else if (bestStep2 != null && bestPeak2 >= PEAK_THRESHOLD) {
            order.add(bestStep2);
        } else if (bestStep1 != null && bestPeak1 == 0 && bestStep2 != null && bestPeak2 > 0) {
            // 第一组（VOICE_COMMUNICATION）实录为绝对全零，而第二组（MIC）有真实环境底噪/人声时，
            // 绝不优先打开全零死通道，先试第二组再兜底第一组。
            order.add(bestStep2);
            order.add(bestStep1);
        } else {
            if (bestStep1 != null) {
                order.add(bestStep1);
            }
            if (bestStep2 != null) {
                order.add(bestStep2);
            }
        }
        return order;
    }

    private static AudioRecord tryBuildIndexMask(
            int source, int sampleRate, int indexMask, int expectedCh, int mode, int baseBufferBytes) {
        AudioRecord rec = null;
        try {
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelIndexMask(indexMask)
                    .build();
            rec = new AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(baseBufferBytes)
                    .build();
            if (rec.getState() == AudioRecord.STATE_INITIALIZED && rec.getChannelCount() == expectedCh) {
                activeChannels = expectedCh;
                activeMode = mode;
                activeSource = source;
                capture4ch = (mode == MODE_4CH_MIC23_REF01);
                if (sampleRate != aecSampleRate) {
                    resetAec();
                    aecSampleRate = sampleRate;
                    aecFrameSamples = Math.max(80, sampleRate / 100);
                }
                route(rec);
                Log.i(TAG, "capture enabled source=" + source + " indexMask=0x"
                        + Integer.toHexString(indexMask) + " ch=" + expectedCh + " rate=" + sampleRate);
                return rec;
            }
            rec.release();
        } catch (Throwable t) {
            Log.i(TAG, "indexMask probe failed source=" + source + " mask=0x"
                    + Integer.toHexString(indexMask) + ": " + t.getClass().getSimpleName());
            if (rec != null) {
                try { rec.release(); } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    private static AudioRecord tryBuildChannelMask(
            int source, int sampleRate, int channelMask, int bufferBytes) {
        AudioRecord rec = null;
        try {
            rec = new AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(channelMask)
                            .build())
                    .setBufferSizeInBytes(bufferBytes)
                    .build();
            if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                return rec;
            }
            rec.release();
        } catch (Throwable t) {
            Log.i(TAG, "channelMask build failed source=" + source + ": " + t.getClass().getSimpleName());
            if (rec != null) {
                try { rec.release(); } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    private static AudioRecord openMonoRecord(int source, int sampleRate, int bufferBytes) {
        AudioRecord rec = tryBuildChannelMask(source, sampleRate, AudioFormat.CHANNEL_IN_MONO, bufferBytes);
        if (rec == null) {
            return null;
        }
        activeChannels = Math.max(1, rec.getChannelCount());
        activeMode = MODE_MONO;
        activeSource = source;
        capture4ch = false;
        route(rec);
        return rec;
    }

    /** 22hs5play 同款短暂实录峰值探测：丢弃第 1 帧，测 2 帧最大振幅，避免初始化成功但吐全零静音。 */
    private static int probeCandidatePeak(
            int source,
            int sampleRate,
            int indexMask,
            int expectedCh,
            int baseBufferBytes,
            java.util.function.BooleanSupplier shouldContinue) {
        if (Build.VERSION.SDK_INT < 23 || expectedCh <= 0) {
            return -1;
        }
        if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
            return -1;
        }
        AudioRecord rec = null;
        try {
            AudioFormat.Builder fb = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate);
            if (indexMask != 0) {
                fb.setChannelIndexMask(indexMask);
            } else {
                fb.setChannelMask(AudioFormat.CHANNEL_IN_MONO);
            }
            rec = new AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(fb.build())
                    .setBufferSizeInBytes(baseBufferBytes)
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED || rec.getChannelCount() != expectedCh) {
                return -1;
            }
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                return -1;
            }
            byte[] block = new byte[expectedCh * 640];
            readProbeBlock(rec, block, shouldContinue); // discard first warmup frame
            int totalBytes = 0;
            int maxPeak = 0;
            for (int r = 0; r < 2; r++) {
                if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
                    return -1;
                }
                int n = readProbeBlock(rec, block, shouldContinue);
                if (n > 0) {
                    totalBytes += n;
                    int p = measureMicPeak(block, n, expectedCh);
                    if (p > maxPeak) {
                        maxPeak = p;
                    }
                }
            }
            if (totalBytes <= 0) {
                Log.i(TAG, "mic probe no PCM source=" + source + " mask=0x" + Integer.toHexString(indexMask));
                return -1;
            }
            Log.i(TAG, "mic probe source=" + source + " mask=0x" + Integer.toHexString(indexMask)
                    + " ch=" + expectedCh + " bytes=" + totalBytes + " selectedPeak=" + maxPeak);
            return maxPeak;
        } catch (Throwable t) {
            Log.i(TAG, "mic probe failed source=" + source + " mask=0x"
                    + Integer.toHexString(indexMask) + ": " + t.getClass().getSimpleName());
            return -1;
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (Throwable ignored) { }
                try { rec.release(); } catch (Throwable ignored) { }
            }
        }
    }

    private static int readProbeBlock(
            AudioRecord rec, byte[] dst, java.util.function.BooleanSupplier shouldContinue)
            throws InterruptedException {
        long deadline = android.os.SystemClock.elapsedRealtime() + 100L;
        int off = 0;
        while (off < dst.length && android.os.SystemClock.elapsedRealtime() < deadline) {
            if (shouldContinue != null && !shouldContinue.getAsBoolean()) {
                return 0;
            }
            int n = Build.VERSION.SDK_INT >= 23
                    ? rec.read(dst, off, dst.length - off, AudioRecord.READ_NON_BLOCKING)
                    : rec.read(dst, off, dst.length - off);
            if (n < 0) {
                // 参照实现 a.d()（media/a.java:241-244）：读返回负值即抛，该候选按「probe failed to start」判失败，
                // 不再因为之前已读到数据而容忍。
                throw new IllegalStateException("microphone probe read failed code=" + n);
            }
            off += n;
            if (n == 0) {
                Thread.sleep(5L);
            }
        }
        return off;
    }

    public static int measureMicPeak(byte[] buf, int len, int channels) {
        int frameBytes = channels * 2;
        if (buf == null || frameBytes <= 0 || len < frameBytes) {
            return 0;
        }
        int frames = len / frameBytes;
        int peak = 0;
        for (int f = 0; f < frames; f++) {
            int base = f * frameBytes;
            int abs;
            if (channels == 4) {
                int s2 = (short) ((buf[base + 4] & 0xFF) | (buf[base + 5] << 8));
                int s3 = (short) ((buf[base + 6] & 0xFF) | (buf[base + 7] << 8));
                abs = Math.max(Math.abs(s2), Math.abs(s3));
            } else if (channels == 2) {
                int s0 = (short) ((buf[base] & 0xFF) | (buf[base + 1] << 8));
                int s1 = (short) ((buf[base + 2] & 0xFF) | (buf[base + 3] << 8));
                abs = Math.max(Math.abs(s0), Math.abs(s1));
            } else {
                int s0 = (short) ((buf[base] & 0xFF) | (buf[base + 1] << 8));
                abs = Math.abs(s0);
            }
            if (abs > peak) {
                peak = abs;
            }
        }
        return peak;
    }

    /** Called after MicrophoneUplink releases the AudioRecord cleanly. */
    public static void onCaptureReleased() {
        releaseRecordFocus();
        resetAec();
        activeChannels = 1;
        activeMode = MODE_MONO;
        activeSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION;
        capture4ch = false;
    }

    /**
     * 仅当前归属令牌对应的 MicrophoneUplink 允许释放全局静态焦点与通道状态，
     * 防止旧线程收尾晚于新通话线程时误释放新通话的 source=7 焦点或破坏 4ch 降混状态。
     */
    public static void onCaptureReleased(long ownerToken) {
        if (!isCaptureOwner(ownerToken)) {
            Log.i(TAG, "ignoring stale mic release token=" + ownerToken + " active=" + activeCaptureOwner);
            return;
        }
        onCaptureReleased();
    }

    public static void resetAec(long ownerToken) {
        if (!isCaptureOwner(ownerToken)) {
            return;
        }
        resetAec();
    }

    /**
     * 对齐商家 bf.java:243：不再强制调用 AudioRecord.setPreferredDevice() 干扰车机 AudioPolicy 选路，
     * 仅读取并记录实际 getRoutedDevice() 用于诊断统计。
     */
    public static void route(AudioRecord record) {
        if (record == null || app == null || Build.VERSION.SDK_INT < 24) return;
        try {
            AudioDeviceInfo actual = record.getRoutedDevice();
            routedDeviceType = actual == null ? null : Integer.valueOf(actual.getType());
            String routed = actual == null ? "null" : actual.getType() + "/"
                    + actual.getAddress() + "/" + actual.getProductName();
            Log.i(TAG, "input routed=" + routed);
        } catch (Throwable failure) {
            Log.w(TAG, "input routed inspect failed", failure);
        }
    }

    /** Keeps base channelMask; HS5 multi-channel selection uses setChannelIndexMask in buildBestAudioRecord. */
    public static int adjustMask(int mask, int sampleRate) {
        return mask;
    }

    /** 参照实现 gx.d0/e0/f0/g0：本轮采集以来喂过 AEC 的帧数、旁路帧数、最近一块的麦克风峰值与参考峰值。 */
    public static final class AecProgress {
        public final int frames;
        public final int bypassed;
        public final int micPeak;
        public final int refPeak;

        private AecProgress(int frames, int bypassed, int micPeak, int refPeak) {
            this.frames = frames;
            this.bypassed = bypassed;
            this.micPeak = micPeak;
            this.refPeak = refPeak;
        }
    }

    /** 回声消除执行体（线上包一层 {@link SpeexAec}），单测换成假实现。 */
    interface AecEngine {
        /** @return true=已消除并写回 micPcm；false=旁路未处理 */
        boolean processFrame(byte[] micPcm, short[] refPcm);

        void close();
    }

    /** 回声消除执行体的来源：库可用才建得出实例（参照实现 {@code jw}）。 */
    interface AecFactory {
        boolean isAvailable();

        /** @return 实例；建不出返回 null */
        AecEngine create(int frameSamples, int sampleRate);
    }

    /** 线上实现：Speex。 */
    private static final class SpeexFactory implements AecFactory {
        static final SpeexFactory INSTANCE = new SpeexFactory();

        @Override
        public boolean isAvailable() {
            return SpeexAec.isAvailable();
        }

        @Override
        public AecEngine create(int frameSamples, int sampleRate) {
            final SpeexAec speex = SpeexAec.create(frameSamples, sampleRate);
            if (speex == null) {
                return null;
            }
            return new AecEngine() {
                @Override
                public boolean processFrame(byte[] micPcm, short[] refPcm) {
                    return speex.processFrame(micPcm, refPcm);
                }

                @Override
                public void close() {
                    speex.closeQuietly();
                }
            };
        }
    }

    /** 单测用：替换回声消除执行体的来源；传 null 恢复线上的 Speex。 */
    static void installAecFactoryForTest(AecFactory factory) {
        aecFactory = factory == null ? SpeexFactory.INSTANCE : factory;
    }

    /** 录音器（含探测候选）的缓冲字节数：参照实现固定 8192（bf.java:243，td case 13 探测与正式录音器共用）。 */
    static int recordBufferBytes() {
        return RECORD_BUFFER_BYTES;
    }

    /** 读缓冲字节数：参照实现 media/a.java:662 `max(2048, 帧字节 × 设备声道)`。 */
    public static int readBufferBytes(int monoBytes) {
        return Math.max(READ_BUFFER_MIN_BYTES, monoBytes * Math.max(1, activeChannels));
    }

    /**
     * In-place downmixes HS5 4-channel (ch2+ch3 mic, ch0+ch1 reference) with stateful
     * continuous 160-sample Speex AEC accumulation, or 2-channel direct mic (indexMask=0x0C)
     * into data[0..outBytes), keeping MicrophoneUplink's read buffer length intact.
     */
    public static synchronized int downmixInPlace(byte[] data, int length) {
        if (data == null || length <= 0) {
            return 0;
        }
        int validLen = Math.min(length, data.length);
        if (activeMode == MODE_MONO || activeChannels <= 1) {
            return validLen;
        }
        if (activeMode == MODE_2CH_DIRECT && activeChannels == 2) {
            if (validLen < 4) {
                return 0;
            }
            int frames = validLen / 4;
            for (int f = 0; f < frames; f++) {
                int base = f * 4;
                int s0 = (short) ((data[base] & 0xFF) | (data[base + 1] << 8));
                int s1 = (short) ((data[base + 2] & 0xFF) | (data[base + 3] << 8));
                int mono = (s0 + s1) / 2;
                data[f * 2] = (byte) (mono & 0xFF);
                data[f * 2 + 1] = (byte) ((mono >> 8) & 0xFF);
            }
            return frames * 2;
        }
        if (activeMode != MODE_4CH_MIC23_REF01) {
            return validLen;
        }
        if (validLen < 8) {
            return 0;
        }
        int frames = validLen / 8;
        final AecFactory factory = aecFactory;
        final int frameSamples = aecFrameSamples > 0 ? aecFrameSamples : 160;
        if (!factory.isAvailable()) {
            return micOnlyDownmixInPlace(data, frames, frameSamples);
        }
        if (aec == null) {
            AecEngine engine = factory.create(frameSamples, aecSampleRate);
            if (engine == null) {
                Log.i(TAG, "AEC create failed, fallback to mic ch2+ch3");
                return micOnlyDownmixInPlace(data, frames, frameSamples);
            }
            aec = engine;
        }
        if (aecAccBytes.length != frameSamples * 2 || aecAccRef.length != frameSamples) {
            aecAccBytes = new byte[frameSamples * 2];
            aecAccRef = new short[frameSamples];
            aecAccPos = 0;
        }
        int maxComplete = (aecAccPos + frames) / frameSamples;
        int maxOutBytes = maxComplete * frameSamples * 2;
        if (downmixOutScratch.length < maxOutBytes) {
            downmixOutScratch = new byte[maxOutBytes];
        }
        int outBytes = 0;
        for (int f = 0; f < frames; f++) {
            int base = f * 8;
            int s0 = (short) ((data[base] & 0xFF) | (data[base + 1] << 8));
            int s1 = (short) ((data[base + 2] & 0xFF) | (data[base + 3] << 8));
            int s2 = (short) ((data[base + 4] & 0xFF) | (data[base + 5] << 8));
            int s3 = (short) ((data[base + 6] & 0xFF) | (data[base + 7] << 8));
            short micSample = (short) ((s2 + s3) / 2);
            short refSample = (short) ((s0 + s1) / 2);
            int accByteIdx = aecAccPos * 2;
            aecAccBytes[accByteIdx] = (byte) (micSample & 0xFF);
            aecAccBytes[accByteIdx + 1] = (byte) ((micSample >> 8) & 0xFF);
            aecAccRef[aecAccPos] = refSample;
            aecAccPos++;
            if (aecAccPos == frameSamples) {
                int micPeak = measureMicPeak(aecAccBytes, frameSamples * 2, 1); // 参照实现 gx.java:79：AEC 前的麦克风峰值
                int refPeak = 0;
                for (int i = 0; i < frameSamples; i++) {
                    int absR = Math.abs((int) aecAccRef[i]);
                    if (absR > refPeak) {
                        refPeak = absR;
                    }
                }
                aecMicPeak = micPeak;                                          // 参照实现 gx.f0
                aecRefPeak = refPeak;                                          // 参照实现 gx.g0
                // 仅当远端参考声活跃（refPeak > 32）时喂 Speex AEC，避免静音期误消人声。
                // （参照实现 gx.java:101-120）process 返回 false（含 native 异常后实例已关）算未处理，
                // 记旁路而不是已处理；改前这里不看返回值一律记已处理。
                if (refPeak > 32 && aec.processFrame(aecAccBytes, aecAccRef)) {
                    aecProgressFrames++;      // 参照实现 gx.d0
                } else {
                    aecBypassedFrames++;      // 参照实现 gx.e0
                }
                int blockBytes = frameSamples * 2;
                System.arraycopy(aecAccBytes, 0, downmixOutScratch, outBytes, blockBytes);
                outBytes += blockBytes;
                aecAccPos = 0;
            }
        }
        int copyLen = Math.min(outBytes, data.length);
        if (copyLen > 0) {
            System.arraycopy(downmixOutScratch, 0, data, 0, copyLen);
        }
        return copyLen;
    }

    /** Backwards-compatible wrapper if any caller asks for a trimmed byte[]. */
    public static synchronized byte[] downmixIfNeeded(byte[] data, int length) {
        int outBytes = downmixInPlace(data, length);
        if (data == null || outBytes == length) {
            return data;
        }
        return java.util.Arrays.copyOf(data, outBytes);
    }

    /** 无 AEC 时就地提取 ch2+ch3 主麦通道，不混入 ch0+ch1 远端参考声；完整的帧按旁路计数（参照实现 gx：实例为 null 时 e0++）。 */
    private static int micOnlyDownmixInPlace(byte[] data, int frames, int frameSamples) {
        aecBypassedFrames += frameSamples > 0 ? frames / frameSamples : 0;
        if (downmixOutScratch.length < frames * 2) {
            downmixOutScratch = new byte[frames * 2];
        }
        byte[] out = micOnlyDownmix(data, frames, downmixOutScratch);
        int outBytes = Math.min(frames * 2, data.length);
        System.arraycopy(out, 0, data, 0, outBytes);
        return outBytes;
    }

    /** 无 AEC 时提取 ch2+ch3 主麦通道，不混入 ch0+ch1 远端参考声。 */
    private static byte[] micOnlyDownmix(byte[] data, int frames, byte[] out) {
        for (int frame = 0; frame < frames; frame++) {
            int base = frame * 8;
            int s2 = (short) ((data[base + 4] & 0xFF) | (data[base + 5] << 8));
            int s3 = (short) ((data[base + 6] & 0xFF) | (data[base + 7] << 8));
            int mono = (s2 + s3) / 2;
            out[frame * 2] = (byte) (mono & 0xFF);
            out[frame * 2 + 1] = (byte) ((mono >> 8) & 0xFF);
        }
        return out;
    }

    /** 参照实现 a.java:735 的 microphone progress 行用：AEC 帧数与峰值（参照实现每轮新建 gx，这里随 resetAec 清零）。 */
    public static synchronized AecProgress aecProgress() {
        return new AecProgress(aecProgressFrames, aecBypassedFrames, aecMicPeak, aecRefPeak);
    }

    /** 参照实现 yc2.u：实际路由到的输入设备类型；没取到时为 null（stats 行打 unknown）。 */
    public static synchronized Integer routedDeviceType() {
        return routedDeviceType;
    }

    /** 当前录音器的设备声道数（参照实现 dd2.c）。 */
    public static synchronized int activeChannelCount() {
        return Math.max(1, activeChannels);
    }

    /** 切麦/4ch 关闭时释放 AEC 实例，避免跨会话脏状态。 */
    public static synchronized void resetAec() {
        aecAccPos = 0;
        aecProgressFrames = 0;
        aecBypassedFrames = 0;
        aecMicPeak = 0;
        aecRefPeak = 0;
        if (aec != null) {
            aec.close();
            aec = null;
        }
    }

    private static AudioDeviceInfo pick(AudioManager manager) {
        AudioDeviceInfo builtIn = null;
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device == null) continue;
            String address = safeAddress(device);
            String product = safeProduct(device);
            String text = (address + " " + product).toUpperCase(Locale.US);
            if (device.getType() == AudioDeviceInfo.TYPE_BUS
                    && (text.contains("MIC") || text.contains("CARPLAY")
                    || text.contains("SIRI") || text.contains("VOICE"))) {
                return device;
            }
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC && builtIn == null) {
                builtIn = device;
            }
        }
        return builtIn;
    }

    private static String safeAddress(AudioDeviceInfo device) {
        try { return String.valueOf(device.getAddress()); } catch (Throwable t) { return ""; }
    }

    private static String safeProduct(AudioDeviceInfo device) {
        try { return String.valueOf(device.getProductName()); } catch (Throwable t) { return ""; }
    }

    private static String describe(AudioDeviceInfo device) {
        return device.getType() + "/" + safeAddress(device) + "/" + safeProduct(device);
    }
}
