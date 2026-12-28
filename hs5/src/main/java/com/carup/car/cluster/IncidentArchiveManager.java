package com.carup.car.cluster;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Process;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Structured ring-buffer incident recorder & atomic GZIP archive writer (.tmp -> fsync -> rename).
 * Keeps the categorized runtime events of the last 120 seconds in memory, at most 4096 entries and 512 KiB
 * (reference implementation {@code zq3.a}), and prunes archived bundles to max 20 files (<=4MB each).
 */
public final class IncidentArchiveManager {
    private static final String TAG = "CARUP-INCIDENT";
    /** 参照实现 zq3.a：事件环条数上限（改前 v2 是 500）。 */
    public static final int MAX_EVENTS = 4096;
    /** 参照实现 zq3.a：事件环计费字节上限，每条按「整行 UTF-8 字节数 + {@link #EVENT_ENTRY_OVERHEAD_BYTES}」计。 */
    public static final long MAX_EVENT_BYTES = 524288L;
    /** 参照实现 zq3.a / cr3.e：事件只保留最近 120 秒。 */
    public static final long EVENT_RETENTION_MS = 120_000L;
    /** 参照实现 kx.AUDIO_CONTENT_BUFFER_SIZE：每条事件的固定计费开销。 */
    static final int EVENT_ENTRY_OVERHEAD_BYTES = 512;
    /** 参照实现 cp3.r0(700, msg)：单条消息上限（{@link #scrubDiagnosticLine} 已截到这里，不再二次截到 512）。 */
    public static final int MAX_EVENT_MESSAGE_CHARS = 700;
    public static final int MAX_ARCHIVES = 20;
    public static final long MAX_ARCHIVE_BYTES = 4L * 1024L * 1024L;

    public static final String CAT_MUSIC = "music";
    public static final String CAT_CALL = "call";
    public static final String CAT_KEYS = "keys";
    public static final String CAT_CONNECTION = "connection";
    public static final String CAT_DISPLAY = "display";
    public static final String CAT_IMMERSIVE = "immersive";
    public static final String CAT_LIGHTS = "lights";
    public static final String CAT_NAVIGATION = "navigation";
    public static final String CAT_SYSTEM = "system";

    private static final Set<String> VALID_CATEGORIES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            CAT_MUSIC, CAT_CALL, CAT_KEYS, CAT_CONNECTION, CAT_DISPLAY,
            CAT_IMMERSIVE, CAT_LIGHTS, CAT_NAVIGATION, CAT_SYSTEM
    )));

    /** 事件环里的一条：整行、写入时刻（单调毫秒）、占用的计费字节。 */
    private static final class RingEvent {
        final String line;
        final long atMs;
        final int bytes;

        RingEvent(String line, long atMs, int bytes) {
            this.line = line;
            this.atMs = atMs;
            this.bytes = bytes;
        }
    }

    private static final Deque<RingEvent> EVENT_RING = new ArrayDeque<>();
    /** 参照实现 zq3.e：环内计费字节合计（受 {@link #EVENT_RING} 的锁保护）。 */
    private static long eventBytes = 0L;
    /** 参照实现 zq3.h：被淘汰的条数（受 {@link #EVENT_RING} 的锁保护）。 */
    private static long evictedEvents = 0L;
    /** 参照实现 zq3 的时钟是 {@code System.nanoTime() / 1000000}；单测可替换。 */
    private static volatile LongSupplier eventClock = IncidentArchiveManager::monotonicMs;
    private static final AtomicInteger SEQ = new AtomicInteger(0);
    private static final AtomicBoolean SNAPSHOT_BUSY = new AtomicBoolean(false);

    public static final int DEFAULT_SNAPSHOT_MAX_BYTES = 64 * 1024;
    public static final int DEFAULT_SNAPSHOT_MAX_LINES = 600;
    public static final long SNAPSHOT_TARGET_TIMEOUT_MS = 3_000L;
    public static final long SNAPSHOT_GLOBAL_DEADLINE_MS = 6_000L;

    private static final Pattern SENSITIVE_LINE_PATTERN = Pattern.compile(
            "(?i)ssh|adbd?|rsa|socket|\\bhost\\b|\\bport\\b|\\baddress\\b|[\\w.$]*(?:Exception|Error)\\b|^\\s*at [\\w.$]+\\("
    );
    private static final Pattern IP_LINE_PATTERN = Pattern.compile(
            "(?:[0-9]{1,3}\\.){3}[0-9]{1,3}|(?:[a-fA-F0-9]{0,4}:){2,}[a-fA-F0-9:]+"
    );
    private static final Pattern SECRET_DROP_PATTERN = Pattern.compile(
            "(?i)payload(?:Head|Hex)?=|bodyHex=|wire(?:Hex)?=|private.?key|authorization|bearer|pass(?:word|phrase)|certificate|first packet|title=|lyric=|phone(?:number)?="
    );
    private static final Pattern IPv4_REDACT_PATTERN = Pattern.compile("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
    private static final Pattern ADDR_KV_REDACT_PATTERN = Pattern.compile("(?i)(src|dst|peer|address)=[^\\s]+");
    private static final Pattern MAC_REDACT_PATTERN = Pattern.compile("(?i)(?:[a-f0-9]{2}:){5}[a-f0-9]{2}");
    private static final Pattern TOKEN_KV_REDACT_PATTERN = Pattern.compile("(?i)(token|secret|key)=[^\\s]+");
    private static final Pattern LONG_DIGITS_REDACT_PATTERN = Pattern.compile("(?<![0-9])[0-9]{11,}(?![0-9])");

    private static final ScheduledThreadPoolExecutor SNAPSHOT_WATCHDOG;
    static {
        ScheduledThreadPoolExecutor stpe = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "carup-snapshot-watchdog");
            t.setDaemon(true);
            return t;
        });
        stpe.setRemoveOnCancelPolicy(true);
        SNAPSHOT_WATCHDOG = stpe;
    }

    private static final ThreadPoolExecutor SNAPSHOT_POOL = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8),
            r -> {
                Thread t = new Thread(r, "carup-snapshot");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy()
    );

    /** 起 dumpsys 的入口：单测可以换成任意长跑进程。 */
    interface ProcessStarter {
        java.lang.Process start(List<String> command) throws IOException;
    }

    private static final ProcessStarter REAL_PROCESS_STARTER =
            command -> new ProcessBuilder(command).redirectErrorStream(true).start();
    private static volatile ProcessStarter processStarter = REAL_PROCESS_STARTER;
    /** 正在跑的 dumpsys（按目标索引）：连接翻转时由等待方统一强杀（参照实现 vk1.b(o33)）。 */
    private static final ConcurrentHashMap<SnapshotTarget, java.lang.Process> IN_FLIGHT =
            new ConcurrentHashMap<>();
    /** 等待方看取消源的间隔。 */
    private static final long CANCEL_POLL_MS = 50L;

    static void installProcessStarterForTest(ProcessStarter starter) {
        processStarter = (starter == null) ? REAL_PROCESS_STARTER : starter;
    }

    public enum SnapshotTarget {
        AUDIO("audio", "audio", 32_768, false),
        AUDIO_FLINGER("audio_flinger", "media.audio_flinger", 65_536, false),
        MEMORY("memory", "meminfo", 16_384, true),
        UI_FRAMES("ui_frames_not_video_fps", "gfxinfo", 16_384, true);

        public final String key;
        public final String serviceName;
        public final int maxBytes;
        public final boolean appendPackageName;

        SnapshotTarget(String key, String serviceName, int maxBytes, boolean appendPackageName) {
            this.key = key;
            this.serviceName = serviceName;
            this.maxBytes = maxBytes;
            this.appendPackageName = appendPackageName;
        }
    }

    public static final class SnapshotResult {
        public final List<String> lines;
        public final boolean truncated;
        public final int byteCount;

        public SnapshotResult(List<String> lines, boolean truncated, int byteCount) {
            this.lines = lines == null ? Collections.emptyList() : Collections.unmodifiableList(lines);
            this.truncated = truncated;
            this.byteCount = byteCount;
        }
    }

    public static final class SnapshotEntry {
        public final String key;
        public final boolean available;
        public final String source;
        public final String reason;
        public final boolean permissionDenied;
        public final boolean truncated;
        public final long capturedAtMs;
        public final long durationMs;
        public final List<String> lines;

        public SnapshotEntry(
                String key,
                boolean available,
                String source,
                String reason,
                boolean permissionDenied,
                boolean truncated,
                long capturedAtMs,
                long durationMs,
                List<String> lines) {
            this.key = key;
            this.available = available;
            this.source = source;
            this.reason = reason;
            this.permissionDenied = permissionDenied;
            this.truncated = truncated;
            this.capturedAtMs = capturedAtMs;
            this.durationMs = durationMs;
            this.lines = lines == null ? Collections.emptyList() : Collections.unmodifiableList(lines);
        }
    }

    private IncidentArchiveManager() {
    }

    public static String normalizeCategory(String category) {
        if (category == null) return CAT_SYSTEM;
        String lower = category.trim().toLowerCase(Locale.ROOT);
        return VALID_CATEGORIES.contains(lower) ? lower : CAT_SYSTEM;
    }

    public static String scrubDiagnosticLine(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.contains("head=") && !lower.startsWith("audio progress") && !lower.startsWith("audio health")) {
            return null;
        }
        if (SECRET_DROP_PATTERN.matcher(s).find()) {
            return null;
        }
        if (s.length() > 1400) {
            s = s.substring(0, 1400);
        }
        s = IPv4_REDACT_PATTERN.matcher(s).replaceAll("[address]");
        s = ADDR_KV_REDACT_PATTERN.matcher(s).replaceAll("$1=[address]");
        s = MAC_REDACT_PATTERN.matcher(s).replaceAll("[hardware]");
        s = TOKEN_KV_REDACT_PATTERN.matcher(s).replaceAll("$1=[redacted]");
        s = LONG_DIGITS_REDACT_PATTERN.matcher(s).replaceAll("[number]");
        s = s.replace('\r', ' ').replace('\n', ' ').replace('\u0000', ' ').trim();
        if (s.length() > 700) {
            s = s.substring(0, 700);
        }
        return s.isEmpty() ? null : s;
    }

    public static void recordEvent(String category, String message) {
        String cat = normalizeCategory(category);
        String msg = scrubDiagnosticLine(message == null ? "" : message);
        if (msg == null) {
            msg = "[redacted]";
        }
        // scrubDiagnosticLine 已按参照实现截到 700 字符；改前这里还会再截到 512。
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(new Date());
        addEvent(ts + " [" + cat + "] " + msg, eventClock.getAsLong());
    }

    /** 参照实现 zq3.a 的入环部分：先从最旧的开始淘汰，再追加。三个淘汰条件任一成立就淘汰一条，直到都不成立。 */
    private static void addEvent(String line, long nowMs) {
        int bytes = line.getBytes(StandardCharsets.UTF_8).length + EVENT_ENTRY_OVERHEAD_BYTES;
        synchronized (EVENT_RING) {
            while (!EVENT_RING.isEmpty()
                    && (EVENT_RING.size() >= MAX_EVENTS
                    || eventBytes + bytes > MAX_EVENT_BYTES
                    || EVENT_RING.getFirst().atMs < nowMs - EVENT_RETENTION_MS)) {
                RingEvent removed = EVENT_RING.removeFirst();
                eventBytes -= removed.bytes;
                evictedEvents++;
            }
            EVENT_RING.addLast(new RingEvent(line, nowMs, bytes));
            eventBytes += bytes;
        }
    }

    /** 参照实现 cr3.e：只回最近 {@link #EVENT_RETENTION_MS} 内的事件。 */
    public static List<String> snapshotEvents() {
        long cutoff = eventClock.getAsLong() - EVENT_RETENTION_MS;
        synchronized (EVENT_RING) {
            List<String> out = new ArrayList<>(EVENT_RING.size());
            for (RingEvent event : EVENT_RING) {
                if (event.atMs >= cutoff) {
                    out.add(event.line);
                }
            }
            return out;
        }
    }

    /** 单测用：替换事件环时钟；传 null 恢复单调时钟。 */
    static void installEventClockForTest(LongSupplier clock) {
        eventClock = clock == null ? IncidentArchiveManager::monotonicMs : clock;
    }

    /** 单测用：环内计费字节合计（参照实现 zq3.e）。 */
    static long eventBytesForTest() {
        synchronized (EVENT_RING) {
            return eventBytes;
        }
    }

    /** 单测用：累计被淘汰的条数（参照实现 zq3.h）。 */
    static long evictedEventsForTest() {
        synchronized (EVENT_RING) {
            return evictedEvents;
        }
    }

    public static void clearEventsForTest() {
        clearEvents();
    }

    /** Empties the in-memory event ring (reference implementation `vr0.java:19-25`, when the diagnostic switch is turned off). */
    public static void clearEvents() {
        synchronized (EVENT_RING) {
            EVENT_RING.clear();
            eventBytes = 0L;
        }
    }

    public static File captureNow(Context ctx, String reason) {
        return captureNow(ctx, reason, sessionStateUnchanged());
    }

    /**
     * @param stillConnected 见 {@link #collectSystemSnapshots(String, BooleanSupplier)}
     */
    public static File captureNow(Context ctx, String reason, BooleanSupplier stillConnected) {
        if (ctx == null) return null;
        String safeReason = (reason == null || reason.trim().isEmpty()) ? "MANUAL_EXPORT" : reason.trim();
        recordEvent(CAT_SYSTEM, "Incident capture requested: " + safeReason);
        String pkg = null;
        try {
            pkg = ctx.getPackageName();
        } catch (Throwable ignored) {
        }
        String snapshotsJson = serializeSnapshotsJson(collectSystemSnapshots(pkg, stillConnected));
        return writeWithContext(ctx, safeReason, null, snapshotsJson);
    }

    public static File exportArchiveZip(Context ctx, String reason) {
        return exportArchiveZip(ctx, reason, sessionStateUnchanged());
    }

    public static File exportArchiveZip(Context ctx, String reason, BooleanSupplier stillConnected) {
        if (ctx == null) return null;
        String safeReason = (reason == null || reason.trim().isEmpty()) ? "MANUAL_EXPORT" : reason.trim();
        recordEvent(CAT_SYSTEM, "Incident ZIP export requested: " + safeReason);
        String pkg = null;
        try {
            pkg = ctx.getPackageName();
        } catch (Throwable ignored) {
        }
        String snapshotsJson = serializeSnapshotsJson(collectSystemSnapshots(pkg, stillConnected));
        File dir = resolveArchiveDir(ctx);
        long totalMb = -1L;
        long availMb = -1L;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                totalMb = mi.totalMem / (1024L * 1024L);
                availMb = mi.availMem / (1024L * 1024L);
            }
        } catch (Throwable ignored) {
        }
        return writeZipArchiveToDir(dir, safeReason, null, totalMb, availMb, buildRuntimeSummary(true), snapshotsJson);
    }

    public static File recordCrash(Context ctx, Thread thread, Throwable throwable) {
        if (ctx == null) return null;
        String tName = thread != null ? thread.getName() : "unknown";
        String summary = throwable != null ? throwable.getClass().getSimpleName() : "unknown";
        recordEvent(CAT_SYSTEM, "Uncaught crash thread=" + tName + " err=" + summary);
        return writeWithContext(ctx, "CRASH:" + tName, throwable, null);
    }

    private static String buildRuntimeSummary(boolean includePid) {
        Runtime rt = Runtime.getRuntime();
        if (includePid) {
            return String.format(
                    Locale.ROOT,
                    "pid=%d heapUsedMB=%d heapMaxMB=%d cpus=%d",
                    Process.myPid(),
                    (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L),
                    rt.maxMemory() / (1024L * 1024L),
                    rt.availableProcessors()
            );
        }
        return String.format(
                Locale.ROOT,
                "heapUsedMB=%d heapMaxMB=%d cpus=%d",
                (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L),
                rt.maxMemory() / (1024L * 1024L),
                rt.availableProcessors()
        );
    }

    private static File writeWithContext(Context ctx, String trigger, Throwable throwable, String systemSnapshotsJson) {
        File dir = resolveArchiveDir(ctx);
        long totalMb = -1L;
        long availMb = -1L;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                totalMb = mi.totalMem / (1024L * 1024L);
                availMb = mi.availMem / (1024L * 1024L);
            }
        } catch (Throwable ignored) {
        }
        return writeArchiveToDir(dir, trigger, throwable, totalMb, availMb, buildRuntimeSummary(true), systemSnapshotsJson);
    }

    public static File resolveArchiveDir(Context ctx) {
        File dir = ctx.getExternalFilesDir("incidents");
        if (dir == null) {
            dir = new File(ctx.getFilesDir(), "incidents");
        }
        return dir;
    }

    public static File writeArchiveToDir(File dir, String trigger, Throwable error) {
        Runtime rt = Runtime.getRuntime();
        String runtimeSummary = String.format(
                Locale.ROOT,
                "heapUsedMB=%d heapMaxMB=%d cpus=%d",
                (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L),
                rt.maxMemory() / (1024L * 1024L),
                rt.availableProcessors()
        );
        return writeArchiveToDir(dir, trigger, error, -1L, -1L, runtimeSummary);
    }

    public static File writeArchiveToDir(
            File dir,
            String trigger,
            Throwable error,
            long sysTotalRamMb,
            long sysAvailRamMb,
            String memCpuSummary) {
        return writeArchiveToDir(dir, trigger, error, sysTotalRamMb, sysAvailRamMb, memCpuSummary, null);
    }

    private static String buildArchiveText(
            String trigger,
            Throwable error,
            long sysTotalRamMb,
            long sysAvailRamMb,
            String memCpuSummary,
            String systemSnapshotsJson) {
        StringBuilder sb = new StringBuilder(16_384);
        sb.append("=== CARUP STRUCTURED INCIDENT ARCHIVE ===\n");
        sb.append("time=").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(new Date())).append('\n');
        sb.append("trigger=").append(trigger == null ? "UNKNOWN" : trigger).append('\n');
        sb.append("sysRamTotalMB=").append(sysTotalRamMb).append(" sysRamAvailMB=").append(sysAvailRamMb).append('\n');
        sb.append("runtime=").append(memCpuSummary == null ? "" : memCpuSummary).append('\n');

        if (error != null) {
            sb.append("\n--- EXCEPTION ---\n");
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            error.printStackTrace(pw);
            pw.flush();
            sb.append(sw.toString()).append('\n');
        }

        List<String> events = snapshotEvents();
        sb.append("\n--- RING BUFFER EVENTS (").append(events.size()).append(") ---\n");
        int approxUtf8Bytes = sb.toString().getBytes(StandardCharsets.UTF_8).length;
        for (String ev : events) {
            int evBytes = ev.getBytes(StandardCharsets.UTF_8).length + 1;
            if (approxUtf8Bytes + evBytes + 64 > (int) MAX_ARCHIVE_BYTES) {
                sb.append("[TRUNCATED AT 4MB PAYLOAD LIMIT]\n");
                approxUtf8Bytes += 34;
                break;
            }
            sb.append(ev).append('\n');
            approxUtf8Bytes += evBytes;
        }

        if (systemSnapshotsJson != null && !systemSnapshotsJson.isEmpty()) {
            String header = "\n--- SYSTEM SNAPSHOTS (system-snapshots.json) ---\n";
            int headerBytes = header.getBytes(StandardCharsets.UTF_8).length;
            int budgetBytes = (int) MAX_ARCHIVE_BYTES - approxUtf8Bytes - headerBytes - 64;
            if (budgetBytes > 256) {
                sb.append(header);
                byte[] jsonBytes = systemSnapshotsJson.getBytes(StandardCharsets.UTF_8);
                if (jsonBytes.length > budgetBytes) {
                    sb.append(new String(jsonBytes, 0, budgetBytes, StandardCharsets.UTF_8)).append("\n[TRUNCATED]\n");
                } else {
                    sb.append(systemSnapshotsJson).append('\n');
                }
            }
        }
        return sb.toString();
    }

    public static File writeArchiveToDir(
            File dir,
            String trigger,
            Throwable error,
            long sysTotalRamMb,
            long sysAvailRamMb,
            String memCpuSummary,
            String systemSnapshotsJson) {
        if (dir == null) return null;
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        byte[] payload = buildArchiveText(trigger, error, sysTotalRamMb, sysAvailRamMb, memCpuSummary, systemSnapshotsJson)
                .getBytes(StandardCharsets.UTF_8);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        int seq = SEQ.incrementAndGet();
        File tmp = new File(dir, "incident-" + stamp + "-" + seq + ".log.gz.tmp");
        File out = new File(dir, "incident-" + stamp + "-" + seq + ".log.gz");

        try {
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 GZIPOutputStream gzos = new GZIPOutputStream(new BufferedOutputStream(fos))) {
                gzos.write(payload);
                gzos.finish();
                gzos.flush();
                try {
                    fos.getFD().sync();
                } catch (Throwable ignored) {
                }
            }
            if (tmp.length() > MAX_ARCHIVE_BYTES) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            if (!tmp.renameTo(out)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            pruneArchives(dir, MAX_ARCHIVES, MAX_ARCHIVE_BYTES);
            return out;
        } catch (Throwable t) {
            try {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            } catch (Throwable ignored) {
            }
            try {
                Log.w(TAG, "writeArchiveToDir failed: " + t.getClass().getSimpleName());
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    public static File writeZipArchiveToDir(
            File dir,
            String trigger,
            Throwable error,
            long sysTotalRamMb,
            long sysAvailRamMb,
            String memCpuSummary,
            String systemSnapshotsJson) {
        if (dir == null) return null;
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        byte[] logPayload = buildArchiveText(trigger, error, sysTotalRamMb, sysAvailRamMb, memCpuSummary, null)
                .getBytes(StandardCharsets.UTF_8);
        String jsonPayloadStr = (systemSnapshotsJson == null || systemSnapshotsJson.isEmpty()) ? "{}" : systemSnapshotsJson;
        byte[] jsonPayload = jsonPayloadStr.getBytes(StandardCharsets.UTF_8);

        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        int seq = SEQ.incrementAndGet();
        File tmp = new File(dir, "incident-" + stamp + "-" + seq + ".zip.tmp");
        File out = new File(dir, "incident-" + stamp + "-" + seq + ".zip");

        try {
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(fos))) {
                zos.putNextEntry(new ZipEntry("incident.log"));
                zos.write(logPayload);
                zos.closeEntry();

                zos.putNextEntry(new ZipEntry("system-snapshots.json"));
                zos.write(jsonPayload);
                zos.closeEntry();

                zos.finish();
                zos.flush();
                try {
                    fos.getFD().sync();
                } catch (Throwable ignored) {
                }
            }
            if (tmp.length() > MAX_ARCHIVE_BYTES) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            if (!tmp.renameTo(out)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            pruneArchives(dir, MAX_ARCHIVES, MAX_ARCHIVE_BYTES);
            return out;
        } catch (Throwable t) {
            try {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            } catch (Throwable ignored) {
            }
            try {
                Log.w(TAG, "writeZipArchiveToDir failed: " + t.getClass().getSimpleName());
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    static AtomicBoolean snapshotBusyLockForTest() {
        return SNAPSHOT_BUSY;
    }

    public static boolean detectPermissionDenied(String text) {
        if (text == null || text.isEmpty()) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("permission denial")
                || lower.contains("permission denied")
                || lower.contains("permission-denied")
                || lower.contains("requires android.permission.dump")
                || lower.contains("not allowed to dump")
                || lower.contains("securityexception")
                || lower.contains("selinux")
                || lower.contains("not allowed")
                || lower.contains("avc: denied");
    }

    static String classifyDumpsysFailure(String rawOutput, int exitCode, boolean overflow) {
        if (detectPermissionDenied(rawOutput)) {
            return "permission-denied";
        }
        String lower = rawOutput == null ? "" : rawOutput.toLowerCase(Locale.ROOT);
        if (lower.contains("can't find service") || lower.contains("service not found")) {
            return "service-unavailable";
        }
        if (lower.contains("dump timeout") || lower.contains("dump timed out")) {
            return "timeout";
        }
        if (lower.contains("exception occurred while dumping")
                || lower.contains("error dumping service")
                || lower.contains("dumpsys: not found")
                || (!overflow && exitCode != 0)) {
            return "command-failed";
        }
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return "empty-output";
        }
        return null;
    }

    public static SnapshotResult truncateSnapshot(String rawOutput, int maxBytes, int maxLines) {
        if (rawOutput == null || rawOutput.isEmpty()) {
            return new SnapshotResult(Collections.emptyList(), false, 0);
        }
        int safeMaxBytes = maxBytes <= 0 ? DEFAULT_SNAPSHOT_MAX_BYTES : maxBytes;
        int safeMaxLines = maxLines <= 0 ? DEFAULT_SNAPSHOT_MAX_LINES : maxLines;

        byte[] rawBytes = rawOutput.getBytes(StandardCharsets.UTF_8);
        boolean byteTruncated = rawBytes.length > safeMaxBytes;
        String bounded = byteTruncated
                ? new String(rawBytes, 0, safeMaxBytes, StandardCharsets.UTF_8)
                : rawOutput;

        String[] split = bounded.split("\\r?\\n");
        List<String> outLines = new ArrayList<>(Math.min(split.length, safeMaxLines));
        boolean lineTruncated = false;
        int usedBytes = 0;

        for (String line : split) {
            if (line == null) continue;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (SENSITIVE_LINE_PATTERN.matcher(trimmed).find()) continue;
            if (IP_LINE_PATTERN.matcher(trimmed).find()) continue;
            String scrubbed = scrubDiagnosticLine(trimmed);
            if (scrubbed == null) continue;
            if (outLines.size() >= safeMaxLines) {
                lineTruncated = true;
                break;
            }
            int lineBytes = scrubbed.getBytes(StandardCharsets.UTF_8).length;
            if (usedBytes + lineBytes > safeMaxBytes && !outLines.isEmpty()) {
                byteTruncated = true;
                break;
            }
            outLines.add(scrubbed);
            usedBytes += lineBytes;
        }
        return new SnapshotResult(outLines, byteTruncated || lineTruncated, usedBytes);
    }

    private static long monotonicMs() {
        return System.nanoTime() / 1_000_000L;
    }

    private static void destroyProcessTree(java.lang.Process process) {
        if (process == null) return;
        try { process.destroyForcibly(); } catch (Throwable ignored) {}
        try { process.getInputStream().close(); } catch (Throwable ignored) {}
        try { process.getErrorStream().close(); } catch (Throwable ignored) {}
        try { process.getOutputStream().close(); } catch (Throwable ignored) {}
    }

    public static Map<String, SnapshotEntry> collectSystemSnapshots() {
        return collectSystemSnapshots(null, null);
    }

    public static Map<String, SnapshotEntry> collectSystemSnapshots(String packageName) {
        return collectSystemSnapshots(packageName, null);
    }

    /**
     * v2 没有连接代际计数：取建任务那一刻的会话态，之后翻转即视为代际变化（参照实现 qz 比的是 vr0.c）。
     * 归档入口默认带这个取消源。
     */
    static BooleanSupplier sessionStateUnchanged() {
        final boolean sessionActiveAtStart = com.carup.car.hs5.Hs5SessionState.isSessionActive();
        return () -> com.carup.car.hs5.Hs5SessionState.isSessionActive() == sessionActiveAtStart;
    }

    /**
     * @param stillConnected 取消源：返回 false 表示这次归档对应的连接已经翻转——没开始的目标不再起 dumpsys，
     *                       进行中的按 {@code reason="cancelled"} 收尾（参照实现 zk1 / vk1 的
     *                       {@code vr0.b && vr0.c == 代际}）。传 null 表示没有这个取消源。
     */
    public static Map<String, SnapshotEntry> collectSystemSnapshots(
            String packageName, BooleanSupplier stillConnected) {
        Map<String, SnapshotEntry> results = new ConcurrentHashMap<>();
        long startAllMs = System.currentTimeMillis();
        if (!SNAPSHOT_BUSY.compareAndSet(false, true)) {
            for (SnapshotTarget target : SnapshotTarget.values()) {
                results.put(target.key, new SnapshotEntry(
                        target.key, false, "none", "snapshot-workers-busy",
                        false, false, startAllMs, 0L, Collections.emptyList()
                ));
            }
            return new LinkedHashMap<>(results);
        }

        try {
            long globalDeadlineMonoMs = monotonicMs() + SNAPSHOT_GLOBAL_DEADLINE_MS;
            String safePkg = (packageName == null || packageName.trim().isEmpty())
                    ? ""
                    : packageName.trim();
            CountDownLatch latch = new CountDownLatch(SnapshotTarget.values().length);

            for (SnapshotTarget target : SnapshotTarget.values()) {
                results.put(target.key, new SnapshotEntry(
                        target.key, false, "none", "pending",
                        false, false, startAllMs, 0L, Collections.emptyList()
                ));
                try {
                    SNAPSHOT_POOL.execute(() -> {
                        try {
                            results.put(target.key, captureTargetSnapshot(
                                    target, safePkg, globalDeadlineMonoMs, stillConnected));
                        } finally {
                            latch.countDown();
                        }
                    });
                } catch (RejectedExecutionException rejected) {
                    results.put(target.key, new SnapshotEntry(
                            target.key, false, "none", "snapshot-workers-busy",
                            false, false, System.currentTimeMillis(), 0L, Collections.emptyList()
                    ));
                    latch.countDown();
                }
            }

            long waitMs = Math.max(100L, globalDeadlineMonoMs - monotonicMs() + 250L);
            boolean cancelTripped = false;
            try {
                cancelTripped = awaitSnapshots(latch, waitMs, stillConnected);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }

            Map<String, SnapshotEntry> ordered = new LinkedHashMap<>();
            for (SnapshotTarget target : SnapshotTarget.values()) {
                SnapshotEntry entry = results.get(target.key);
                if (entry == null) {
                    continue;
                }
                if (cancelTripped && "pending".equals(entry.reason)) {
                    // 被杀的 worker 还没来得及回写：按参照实现的取消出口补记，不留 pending
                    entry = new SnapshotEntry(
                            target.key, false, "app-process", "cancelled",
                            false, false, entry.capturedAtMs, entry.durationMs, Collections.emptyList()
                    );
                }
                ordered.put(target.key, entry);
            }
            return ordered;
        } finally {
            SNAPSHOT_BUSY.set(false);
        }
    }

    /**
     * 等所有目标收工。带取消源时每 {@link #CANCEL_POLL_MS} 看一眼：连接翻转就强杀在跑的 dumpsys，
     * 让阻塞在 read 上的 worker 立刻按 cancelled 收尾，不必等各自的 3 秒看门狗。
     *
     * @return 取消源是否已翻转
     */
    private static boolean awaitSnapshots(
            CountDownLatch latch, long waitMs, BooleanSupplier stillConnected)
            throws InterruptedException {
        if (stillConnected == null) {
            latch.await(waitMs, TimeUnit.MILLISECONDS);
            return false;
        }
        long deadlineMonoMs = monotonicMs() + waitMs;
        while (true) {
            long left = deadlineMonoMs - monotonicMs();
            if (left <= 0L) {
                return false;
            }
            if (latch.await(Math.min(left, CANCEL_POLL_MS), TimeUnit.MILLISECONDS)) {
                return false;
            }
            if (!cancelSourceTripped(stillConnected)) {
                continue;
            }
            killInFlight();
            // 给被杀的 worker 一点时间回写结果；没回写的由调用方按 cancelled 补记
            try {
                latch.await(Math.max(100L, Math.min(deadlineMonoMs - monotonicMs(), 500L)),
                        TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return true;
        }
    }

    /** 只发强杀，不在这里关读流：读流正被 worker 持有，留给它自己的 finally 关，等待方不会被 read 挡住。 */
    private static void killInFlight() {
        for (java.lang.Process process : IN_FLIGHT.values()) {
            try {
                process.destroyForcibly();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 取消源是否已翻转（取消源自己抛异常也按翻转处理）。 */
    private static boolean cancelSourceTripped(BooleanSupplier stillConnected) {
        if (stillConnected == null) {
            return false;
        }
        try {
            return !stillConnected.getAsBoolean();
        } catch (Throwable broken) {
            return true;
        }
    }

    /** 这次抓拍是否该取消：线程被中断，或调用方给的取消源已翻转。 */
    private static boolean snapshotCancelled(BooleanSupplier stillConnected) {
        return Thread.currentThread().isInterrupted() || cancelSourceTripped(stillConnected);
    }

    private static SnapshotEntry cancelledSnapshot(
            SnapshotTarget target, long capturedAtMs, long startNano) {
        return new SnapshotEntry(
                target.key, false, "app-process", "cancelled",
                false, false, capturedAtMs,
                (System.nanoTime() - startNano) / 1_000_000L, Collections.emptyList()
        );
    }

    private static SnapshotEntry captureTargetSnapshot(
            SnapshotTarget target,
            String packageName,
            long globalDeadlineMonoMs,
            BooleanSupplier stillConnected) {
        long capturedAtMs = System.currentTimeMillis();
        long startNano = System.nanoTime();
        if (snapshotCancelled(stillConnected)) {
            // 参照实现 zk1 启动前的复核：连接已翻转就不起 dumpsys
            return cancelledSnapshot(target, capturedAtMs, startNano);
        }
        long nowMono = monotonicMs();
        long remainingGlobal = globalDeadlineMonoMs - nowMono;
        if (remainingGlobal <= 0L) {
            return new SnapshotEntry(
                    target.key, false, "app-process", "timeout",
                    false, false, capturedAtMs, 0L, Collections.emptyList()
            );
        }
        if (target.appendPackageName && (packageName == null || packageName.isEmpty())) {
            return new SnapshotEntry(
                    target.key, false, "app-process", "package-unavailable",
                    false, false, capturedAtMs, 0L, Collections.emptyList()
            );
        }
        long timeoutMs = Math.min(SNAPSHOT_TARGET_TIMEOUT_MS, remainingGlobal);
        long deadlineMonoMs = nowMono + timeoutMs;

        List<String> cmd = new ArrayList<>(3);
        cmd.add("/system/bin/dumpsys");
        cmd.add(target.serviceName);
        if (target.appendPackageName) {
            cmd.add(packageName);
        }

        java.lang.Process process = null;
        ScheduledFuture<?> watchdog = null;
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        try {
            process = processStarter.start(cmd);
            IN_FLIGHT.put(target, process);
            final java.lang.Process procRef = process;
            if (snapshotCancelled(stillConnected)) {
                // 登记之后再看一眼：赶上等待方刚扫过一遍的空档（进程由 finally 销毁）
                return cancelledSnapshot(target, capturedAtMs, startNano);
            }
            long wdDelay = Math.max(1L, deadlineMonoMs - monotonicMs());
            watchdog = SNAPSHOT_WATCHDOG.schedule(() -> {
                timedOut.set(true);
                destroyProcessTree(procRef);
            }, wdDelay, TimeUnit.MILLISECONDS);

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            InputStream is = process.getInputStream();
            int readCap = Math.min(target.maxBytes, DEFAULT_SNAPSHOT_MAX_BYTES) + 1;
            boolean overflow = false;

            while (monotonicMs() < deadlineMonoMs) {
                if (snapshotCancelled(stillConnected)) {
                    return cancelledSnapshot(target, capturedAtMs, startNano);
                }
                int maxToRead = Math.min(buf.length, readCap - baos.size());
                if (maxToRead <= 0) {
                    overflow = true;
                    break;
                }
                int n = is.read(buf, 0, maxToRead);
                if (n < 0) {
                    break;
                }
                baos.write(buf, 0, n);
                if (baos.size() >= readCap) {
                    overflow = true;
                    break;
                }
            }

            if (snapshotCancelled(stillConnected)) {
                return cancelledSnapshot(target, capturedAtMs, startNano);
            }
            if (timedOut.get() || monotonicMs() >= deadlineMonoMs) {
                return new SnapshotEntry(
                        target.key, false, "app-process", "timeout",
                        false, false, capturedAtMs,
                        (System.nanoTime() - startNano) / 1_000_000L, Collections.emptyList()
                );
            }

            int exitCode = 0;
            if (!overflow) {
                long waitLeft = Math.max(1L, deadlineMonoMs - monotonicMs());
                if (!process.waitFor(waitLeft, TimeUnit.MILLISECONDS)) {
                    return new SnapshotEntry(
                            target.key, false, "app-process", "timeout",
                            false, false, capturedAtMs,
                            (System.nanoTime() - startNano) / 1_000_000L, Collections.emptyList()
                    );
                }
                if (snapshotCancelled(stillConnected)) {
                    // 参照实现 zk1 进程结束后的复核：连接已翻转，这一份结果不要了
                    return cancelledSnapshot(target, capturedAtMs, startNano);
                }
                exitCode = process.exitValue();
            }

            String raw = baos.toString(StandardCharsets.UTF_8.name());
            String failure = classifyDumpsysFailure(raw, exitCode, overflow);
            if (failure != null) {
                return new SnapshotEntry(
                        target.key, false, "app-process", failure,
                        "permission-denied".equals(failure), false, capturedAtMs,
                        (System.nanoTime() - startNano) / 1_000_000L, Collections.emptyList()
                );
            }

            int effectiveMaxBytes = Math.min(target.maxBytes, DEFAULT_SNAPSHOT_MAX_BYTES);
            SnapshotResult res = truncateSnapshot(raw, effectiveMaxBytes, DEFAULT_SNAPSHOT_MAX_LINES);
            if (res.lines.isEmpty()) {
                return new SnapshotEntry(
                        target.key, false, "app-process", "no-safe-output",
                        false, false, capturedAtMs,
                        (System.nanoTime() - startNano) / 1_000_000L, Collections.emptyList()
                );
            }

            return new SnapshotEntry(
                    target.key, true, "app-process", null,
                    false, overflow || res.truncated, capturedAtMs,
                    (System.nanoTime() - startNano) / 1_000_000L, res.lines
            );
        } catch (Throwable t) {
            if (timedOut.get()) {
                return new SnapshotEntry(
                        target.key, false, "app-process", "timeout",
                        false, false, capturedAtMs,
                        (System.nanoTime() - startNano) / 1_000_000L, Collections.emptyList()
                );
            }
            if (snapshotCancelled(stillConnected)) {
                // 参照实现 zk1 的异常出口同样复核连接代际
                return cancelledSnapshot(target, capturedAtMs, startNano);
            }
            String msg = t.getMessage();
            boolean perm = detectPermissionDenied(msg);
            String reason = perm ? "permission-denied" : t.getClass().getSimpleName();
            return new SnapshotEntry(
                    target.key, false, "app-process", reason,
                    perm, false, capturedAtMs,
                    (System.nanoTime() - startNano) / 1_000_000L, Collections.emptyList()
            );
        } finally {
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            if (process != null) {
                IN_FLIGHT.remove(target, process);
            }
            destroyProcessTree(process);
        }
    }

    public static String serializeSnapshotsJson(Map<String, SnapshotEntry> entries) {
        if (entries == null || entries.isEmpty()) return "{}";
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        boolean firstEntry = true;
        for (Map.Entry<String, SnapshotEntry> e : entries.entrySet()) {
            if (!firstEntry) sb.append(',');
            firstEntry = false;
            SnapshotEntry v = e.getValue();
            sb.append('"').append(escapeJson(e.getKey())).append("\":{");
            sb.append("\"available\":").append(v.available);
            sb.append(",\"source\":\"").append(escapeJson(v.source == null ? "none" : v.source)).append('"');
            sb.append(",\"capturedAtMs\":").append(v.capturedAtMs);
            sb.append(",\"durationMs\":").append(v.durationMs);
            sb.append(",\"permissionDenied\":").append(v.permissionDenied);
            sb.append(",\"truncated\":").append(v.truncated);
            if (v.reason != null) {
                sb.append(",\"reason\":\"").append(escapeJson(v.reason)).append('"');
            }
            sb.append(",\"lines\":[");
            for (int i = 0; i < v.lines.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(escapeJson(v.lines.get(i))).append('"');
            }
            sb.append("]}");
        }
        sb.append('}');
        return sb.toString();
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    public static int pruneArchives(File dir, int maxFiles, long maxBytes) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] files = dir.listFiles((d, name) ->
                name.startsWith("incident-") && (name.endsWith(".gz") || name.endsWith(".zip")));
        if (files == null || files.length == 0) return 0;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int deleted = 0;
        int remaining = 0;
        for (File f : files) {
            if (maxBytes > 0 && f.length() > maxBytes) {
                if (f.delete()) {
                    deleted++;
                }
            } else {
                remaining++;
            }
        }
        int keep = Math.max(1, maxFiles);
        for (File f : files) {
            if (remaining <= keep) break;
            if (f.exists() && f.delete()) {
                deleted++;
                remaining--;
            }
        }
        return deleted;
    }
}
