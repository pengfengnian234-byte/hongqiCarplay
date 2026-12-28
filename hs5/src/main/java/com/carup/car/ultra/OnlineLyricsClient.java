package com.carup.car.ultra;

import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Pure-Java 4-provider word-timed lyrics engine matching reference implementation a84/l00/y54/wo:
 *   Kugou KRC/LRC -> QQ Music -> NetEase YRC/LRC -> LRCLIB
 */
public final class OnlineLyricsClient {
    public static final class LyricWord {
        public final long startMs;
        public final long endMs;
        public final String text;

        public LyricWord(long startMs, long endMs, String text) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.text = text == null ? "" : text;
        }
    }

    public static final class LyricLine {
        public final long timeMs;
        public final long endMs;
        public final String text;
        public final List<LyricWord> words;

        public LyricLine(long timeMs, String text) {
            this(timeMs, -1L, text, Collections.emptyList());
        }

        public LyricLine(long timeMs, long endMs, String text, List<LyricWord> words) {
            this.timeMs = timeMs;
            this.endMs = endMs;
            this.text = text == null ? "" : text;
            this.words = words == null ? Collections.emptyList() : Collections.unmodifiableList(words);
        }
    }

    public static final class WordRenderToken {
        public final int index;
        public final String text;
        public final float progress;

        public WordRenderToken(int index, String text, float progress) {
            this.index = index;
            this.text = text;
            this.progress = progress;
        }
    }

    private static final Pattern TIMESTAMP_PATTERN =
            Pattern.compile("\\[(\\d+):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET_PATTERN =
            Pattern.compile("^\\[offset:([+-]?\\d+)\\]$");
    private static final Pattern WORD_LINE_HEADER =
            Pattern.compile("^\\[(\\d+),(\\d+)\\]");
    private static final Pattern YRC_WORD_PATTERN =
            Pattern.compile("\\((\\d+),(\\d+),0\\)");
    private static final Pattern KRC_WORD_PATTERN =
            Pattern.compile("<(\\d+),(\\d+),0>");
    private static final Pattern YRC_BAD_TOKEN =
            Pattern.compile("\\([+-]?\\d+,");
    private static final Pattern KRC_BAD_TOKEN =
            Pattern.compile("<[+-]?\\d+,");
    private static final Pattern HTML_TAG_PATTERN =
            Pattern.compile("</?(?:em|b|i|span|strong|font|mark|br|p|div)\\b[^>]*>");

    // Reference implementation a84.h 16-byte KRC XOR key
    private static final byte[] KRC_XOR_KEY = {
            64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, -50, -46, 110, 105
    };
    private static final int MAX_KRC_UNCOMPRESSED = 524_288;
    private static final int MAX_TEXT_LEN = 131_072;
    private static final int MAX_LINES = 512;

    /** 参照实现 a64：单线程执行器、队列容量 1（同一时刻最多一个取词任务）。 */
    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1), r -> {
                Thread t = new Thread(r, "carup-lyrics-fetch");
                t.setDaemon(true);
                return t;
            });

    /** 单测钩子：时间源与取词函数（生产路径固定为 SystemClock / fetchAll）。 */
    interface Clock { long now(); }
    interface Fetcher { List<LyricLine> fetch(MerchantLyrics.Query key, MerchantLyrics.Budget budget) throws IOException; }
    static volatile Clock clock = SystemClock::elapsedRealtime;
    static volatile Fetcher fetcher = OnlineLyricsClient::fetchAll;

    private OnlineLyricsClient() {
    }

    public static long parseOffsetMs(String rawText) {
        if (rawText == null || rawText.isEmpty()) {
            return 0L;
        }
        long offset = 0L;
        String[] lines = rawText.split("\\r?\\n");
        for (String raw : lines) {
            if (raw == null) continue;
            String trimmed = stripBom(raw.trim());
            Matcher m = OFFSET_PATTERN.matcher(trimmed);
            if (m.matches()) {
                offset = parseLongSafe(m.group(1), 0L);
            }
        }
        return offset;
    }

    /** Exact reference implementation a84.b() KRC decoder: krc1 header + 16-byte XOR + zlib Inflater + KRC word timing. */
    public static List<LyricLine> parseKrcBytes(byte[] raw) {
        if (raw == null || raw.length < 5 || raw.length >= 525_313) {
            return Collections.emptyList();
        }
        if (raw[0] != 'k' || raw[1] != 'r' || raw[2] != 'c' || raw[3] != '1') {
            return Collections.emptyList();
        }
        int len = raw.length - 4;
        byte[] xored = new byte[len];
        for (int i = 0; i < len; i++) {
            xored[i] = (byte) (raw[i + 4] ^ KRC_XOR_KEY[i % KRC_XOR_KEY.length]);
        }
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(xored);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            while (!inflater.finished()) {
                int count = inflater.inflate(buf);
                if (count == 0 && !inflater.finished()) {
                    return Collections.emptyList();
                }
                if (baos.size() + count > MAX_KRC_UNCOMPRESSED) {
                    return Collections.emptyList();
                }
                baos.write(buf, 0, count);
            }
            if (inflater.getRemaining() != 0) {
                return Collections.emptyList();
            }
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            String decoded = decoder.decode(ByteBuffer.wrap(baos.toByteArray())).toString();
            return parseTimedWords(decoded, true);
        } catch (DataFormatException | CharacterCodingException ignored) {
            return Collections.emptyList();
        } finally {
            inflater.end();
        }
    }

    /** Exact reference implementation a84.c(str, false) NetEase YRC parser: [lineStart,dur](wStart,wDur,0)word */
    public static List<LyricLine> parseYrc(String text) {
        return parseTimedWords(text, false);
    }

    /**
     * Exact reference implementation a84.c(str, isKrc):
     *   - isKrc=true:  <wordOffsetMs,wordDurMs,0>word (wordStart = lineStart + wordOffset)
     *   - isKrc=false: (wordStartMs,wordDurMs,0)word
     */
    public static List<LyricLine> parseTimedWords(String rawText, boolean isKrc) {
        if (rawText == null || rawText.trim().isEmpty() || rawText.length() > MAX_TEXT_LEN) {
            return Collections.emptyList();
        }
        long offsetMs = parseOffsetMs(rawText);
        List<LyricLine> out = new ArrayList<>();
        String[] rawLines = rawText.split("\\r?\\n");
        Pattern wordPattern = isKrc ? KRC_WORD_PATTERN : YRC_WORD_PATTERN;
        Pattern badToken = isKrc ? KRC_BAD_TOKEN : YRC_BAD_TOKEN;

        for (String raw : rawLines) {
            if (raw == null) continue;
            String line = stripBom(raw.trim());
            Matcher header = WORD_LINE_HEADER.matcher(line);
            if (!header.find()) {
                continue;
            }
            long lineStart = parseLongSafe(header.group(1), -1L);
            long lineDur = parseLongSafe(header.group(2), -1L);
            if (lineStart < 0L || lineDur < 0L) {
                continue;
            }
            long lineEnd = lineStart + lineDur;
            String body = line.substring(header.end());

            Matcher wm = wordPattern.matcher(body);
            List<int[]> spans = new ArrayList<>();
            List<long[]> times = new ArrayList<>();
            while (wm.find()) {
                long t0 = parseLongSafe(wm.group(1), -1L);
                long dur = parseLongSafe(wm.group(2), -1L);
                if (t0 < 0L || dur < 0L) {
                    continue;
                }
                long wStart = isKrc ? (lineStart + t0) : t0;
                long wEnd = wStart + dur;
                spans.add(new int[]{wm.start(), wm.end()});
                times.add(new long[]{wStart, wEnd});
            }

            List<LyricWord> words = new ArrayList<>();
            StringBuilder lineText = new StringBuilder();
            if (!spans.isEmpty() && spans.get(0)[0] == 0) {
                boolean valid = true;
                long prevStart = lineStart;
                for (int i = 0; i < spans.size(); i++) {
                    long wStart = times.get(i)[0];
                    long wEnd = times.get(i)[1];
                    if (wStart < prevStart || wStart < lineStart || wEnd > lineEnd + 50L) {
                        valid = false;
                        break;
                    }
                    int textStart = spans.get(i)[1];
                    int textEnd = (i + 1 < spans.size()) ? spans.get(i + 1)[0] : body.length();
                    String seg = body.substring(textStart, textEnd);
                    if (badToken.matcher(seg).find()) {
                        valid = false;
                        break;
                    }
                    long adjStart = applyOffset(wStart, offsetMs);
                    long adjEnd = Math.max(adjStart, applyOffset(wEnd, offsetMs));
                    String normSeg = normalizeNfc(seg);
                    words.add(new LyricWord(adjStart, adjEnd, normSeg));
                    lineText.append(normSeg);
                    prevStart = wStart;
                }
                if (!valid) {
                    words.clear();
                    lineText.setLength(0);
                }
            }

            String finalText = normalizeNfc((words.isEmpty() ? body : lineText.toString()).trim());
            if (words.isEmpty() && badToken.matcher(finalText).find()) {
                continue;
            }
            if (!finalText.isEmpty()) {
                long adjLineStart = applyOffset(lineStart, offsetMs);
                long adjLineEnd = Math.max(adjLineStart, applyOffset(lineEnd, offsetMs));
                out.add(new LyricLine(adjLineStart, adjLineEnd, finalText, words));
                if (out.size() >= MAX_LINES) {
                    break;
                }
            }
        }
        return finalizeParsedLines(out);
    }

    public static List<LyricLine> parseLrc(String lrcText) {
        if (lrcText == null || lrcText.length() > 131_072 || lrcText.trim().isEmpty()) {
            return Collections.emptyList();
        }
        long offsetMs = parseOffsetMs(lrcText);
        List<LyricLine> out = new ArrayList<>();
        String[] rawLines = lrcText.split("\\r?\\n");
        for (String raw : rawLines) {
            if (raw == null) continue;
            String cleaned = stripBom(raw.trim());
            Matcher m = TIMESTAMP_PATTERN.matcher(cleaned);
            List<Long> timestamps = new ArrayList<>();
            int lastEnd = 0;
            while (m.find() && m.start() == lastEnd) {
                long mins = parseLongSafe(m.group(1), -1L);
                long secs = parseLongSafe(m.group(2), 0L);
                // a84: leave room for seconds and milliseconds before applying the offset.
                if (mins < 0 || mins > 153_722_867_280_911L || secs >= 60L) {
                    timestamps.clear();
                    break;
                }
                String fracStr = m.group(3);
                long fracMs = 0L;
                if (fracStr != null && !fracStr.isEmpty()) {
                    long val = parseLongSafe(fracStr, 0L);
                    if (fracStr.length() == 1) {
                        fracMs = val * 100L;
                    } else if (fracStr.length() == 2) {
                        fracMs = val * 10L;
                    } else {
                        fracMs = val;
                    }
                }
                long rawMs = mins * 60_000L + secs * 1_000L + fracMs;
                if (offsetMs < 0 && rawMs > Long.MAX_VALUE + offsetMs) {
                    timestamps.clear();
                    break;
                }
                if (timestamps.size() < MAX_LINES) {
                    timestamps.add(applyOffset(rawMs, offsetMs));
                }
                lastEnd = m.end();
            }
            if (timestamps.isEmpty() || (lastEnd < cleaned.length() && cleaned.charAt(lastEnd) == '[')) {
                continue;
            }
            String rawBody = cleaned.substring(lastEnd).trim();
            if (rawBody.isEmpty()) {
                continue;
            }
            // 参照实现 a84 没有 <mm:ss.xx> 逐行字时间标签：行内没有词级时间，标签按普通文本留在歌词里。
            String text = normalizeNfc(rawBody).trim();
            if (text.isEmpty()) {
                continue;
            }
            for (Long ts : timestamps) {
                long lineEnd = -1L;
                List<LyricWord> words = Collections.emptyList();
                out.add(new LyricLine(ts, lineEnd, text, words));
                if (out.size() >= MAX_LINES) {
                    break;
                }
            }
            if (out.size() >= MAX_LINES) {
                break;
            }
        }
        return finalizeParsedLines(out);
    }

    private static List<LyricLine> finalizeParsedLines(List<LyricLine> raw) {
        if (raw.size() < 2) {
            return Collections.emptyList();
        }
        Collections.sort(raw, Comparator.comparingLong(a -> a.timeMs));
        List<LyricLine> enriched = new ArrayList<>(raw.size());
        int validCount = 0;
        for (int i = 0; i < raw.size(); i++) {
            LyricLine cur = raw.get(i);
            long endMs = cur.endMs;
            if (endMs <= cur.timeMs) {
                long nextStart = (i + 1 < raw.size()) ? raw.get(i + 1).timeMs : Math.min(cur.timeMs, Long.MAX_VALUE - 4000L) + 4000L;
                endMs = Math.max(Math.min(cur.timeMs, Long.MAX_VALUE - 800L) + 800L, nextStart);
            }
            if (cur.timeMs >= 0L && !cur.text.trim().isEmpty()) {
                validCount++;
            }
            enriched.add(new LyricLine(cur.timeMs, endMs, cur.text, cur.words));
        }
        return validCount >= 2 ? Collections.unmodifiableList(enriched) : Collections.emptyList();
    }

    public static int activeLineIndex(List<LyricLine> lines, long elapsedMs) {
        if (lines == null || lines.isEmpty() || elapsedMs < 0L) {
            return -1;
        }
        int lo = 0;
        int hi = lines.size() - 1;
        int best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= elapsedMs) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /**
     * Exact reference implementation wo.v() per-word karaoke progress (0f..1f).
     * Uses exact LyricWord timings when present; otherwise interpolates smoothly across [line.timeMs, line.endMs].
     */
    public static float wordProgress(LyricLine line, int wordIdx, long elapsedMs) {
        if (line == null || wordIdx < 0) {
            return 0f;
        }
        if (!line.words.isEmpty() && wordIdx < line.words.size()) {
            LyricWord w = line.words.get(wordIdx);
            if (elapsedMs <= w.startMs) return 0f;
            if (elapsedMs >= w.endMs) return 1f;
            long dur = Math.max(1L, w.endMs - w.startMs);
            return Math.max(0f, Math.min(1f, (elapsedMs - w.startMs) / (float) dur));
        }
        List<String> tokens = splitVisualTokens(line.text);
        if (tokens.isEmpty() || wordIdx >= tokens.size()) {
            return 0f;
        }
        long start = Math.max(0L, line.timeMs);
        long end = line.endMs > start ? line.endMs : (start + Math.max(1800L, tokens.size() * 320L));
        long span = Math.max(400L, end - start);
        long slotStart = start + (span * wordIdx) / tokens.size();
        long slotEnd = start + (span * (wordIdx + 1)) / tokens.size();
        if (elapsedMs <= slotStart) return 0f;
        if (elapsedMs >= slotEnd) return 1f;
        return Math.max(0f, Math.min(1f, (elapsedMs - slotStart) / (float) Math.max(1L, slotEnd - slotStart)));
    }

    public static List<WordRenderToken> tokenizeLine(LyricLine line, long elapsedMs) {
        if (line == null || line.text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        if (!line.words.isEmpty()) {
            List<WordRenderToken> out = new ArrayList<>(line.words.size());
            for (int i = 0; i < line.words.size(); i++) {
                out.add(new WordRenderToken(i, line.words.get(i).text, wordProgress(line, i, elapsedMs)));
            }
            return out;
        }
        List<String> tokens = splitVisualTokens(line.text);
        List<WordRenderToken> out = new ArrayList<>(tokens.size());
        for (int i = 0; i < tokens.size(); i++) {
            out.add(new WordRenderToken(i, tokens.get(i), wordProgress(line, i, elapsedMs)));
        }
        return out;
    }

    private static List<String> splitVisualTokens(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder latinWord = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                if (latinWord.length() > 0) {
                    tokens.add(latinWord.toString());
                    latinWord.setLength(0);
                }
                if (!tokens.isEmpty()) {
                    int last = tokens.size() - 1;
                    tokens.set(last, tokens.get(last) + " ");
                }
            } else if (c >= 0x4E00 && c <= 0x9FFF) {
                if (latinWord.length() > 0) {
                    tokens.add(latinWord.toString());
                    latinWord.setLength(0);
                }
                tokens.add(String.valueOf(c));
            } else {
                latinWord.append(c);
            }
        }
        if (latinWord.length() > 0) {
            tokens.add(latinWord.toString());
        }
        return tokens;
    }

    // ======================================================================
    // 取词管线：参照实现 a64（状态机/重试）+ uy（完成回调）+ l00（四个提供者）
    // 每次媒体状态更新调一次 request()；歌词行用 currentLines() 读。
    // ======================================================================

    private static final String TAG = "CARUP-LYRICS";
    private static final Object STATE = new Object();
    private static final long RESET_AFTER_PAUSED_MS = 300000L;   // a64.f：暂停满 5 分钟
    private static final long FAILURE_BACKOFF_MS = 30000L;       // uy：异常失败 30s
    private static final long EMPTY_BACKOFF_STEP_MS = 5000L;     // uy：正常结束按 次数×5s
    private static final int MAX_ATTEMPTS = 3;                   // a64.f：次数 ≥ 3 不再试

    /** a64.c0：当前这首歌（标题/歌手/时长/专辑任一变化都算换歌）。 */
    private static MerchantLyrics.Query currentKey;
    /** a64.d0：请求代号，用来丢弃已过期请求的结果。 */
    private static int generation;
    /** a64.e0 / f0：在途请求的预算句柄与任务。 */
    private static MerchantLyrics.Budget inFlightBudget;
    private static Future<?> inFlight;
    /** a64.g0：当前这首歌的歌词（空 = 还没取到）。 */
    private static List<LyricLine> currentLines = Collections.emptyList();
    /** a64.h0：已尝试次数。 */
    private static int attempts;
    /** a64.i0：下一次允许发起的时刻（elapsedRealtime 毫秒）。 */
    private static long nextAllowedMs;
    /** a64.j0：开始"不要歌词"的时刻。 */
    private static Long pausedSinceMs;
    /** a64.k0：已关闭。 */
    private static boolean closed;

    /**
     * 参照实现 a64.f(key, z, z2, j)，每次媒体状态更新调用一次：
     * <pre>
     * 换歌 或 不活跃        → 取消在途；清结果；次数=0；下次时间=0
     * 不活跃                 → 到此为止
     * 活跃但不要歌词         → 记下此刻并取消在途；满 5 分钟 → 清结果；到此为止
     * 要歌词                 → 若从"不要"恢复且已满 5 分钟 → 清结果、次数=0、下次时间=0
     * 在途 / 已有结果 / 次数≥3 / 未到下次时间 → 不发
     * 否则 次数++ 并发起
     * </pre>
     *
     * @param active  歌曲活跃且在线歌词开关已开
     * @param wanted  此刻要显示歌词
     */
    public static void request(
            String title,
            String artist,
            long durationMs,
            String album,
            boolean active,
            boolean wanted) {
        MerchantLyrics.Query key = new MerchantLyrics.Query(title, artist, durationMs, album);
        long now = clock.now();
        synchronized (STATE) {
            if (closed) return;
            if (active) {
                if (!key.equals(currentKey)) {
                    cancelLocked();
                    currentKey = key;
                    currentLines = Collections.emptyList();
                    attempts = 0;
                    nextAllowedMs = 0L;
                    pausedSinceMs = null;
                }
            } else {
                cancelLocked();
                currentKey = key;
                currentLines = Collections.emptyList();
                attempts = 0;
                nextAllowedMs = 0L;
                pausedSinceMs = null;
            }
            if (!active || currentKey == null) {
                return;
            }
            Long since = pausedSinceMs;
            if (!wanted) {
                if (since == null) {
                    pausedSinceMs = Long.valueOf(now);
                    cancelLocked();
                }
                if (now - pausedSinceMs.longValue() >= RESET_AFTER_PAUSED_MS) {
                    currentLines = Collections.emptyList();
                }
                return;
            }
            if (since != null) {
                if (now - since.longValue() >= RESET_AFTER_PAUSED_MS) {
                    currentLines = Collections.emptyList();
                    attempts = 0;
                    nextAllowedMs = 0L;
                }
                pausedSinceMs = null;
            }
            if (inFlight != null || !currentLines.isEmpty()
                    || attempts >= MAX_ATTEMPTS || now < nextAllowedMs) {
                return;
            }
            MerchantLyrics.Query target = currentKey;
            int gen = generation + 1;
            generation = gen;
            MerchantLyrics.Budget budget = new MerchantLyrics.Budget();
            try {
                budget.beginRequest();
            } catch (InterruptedIOException e) {
                // 刚建的预算只会因为调用线程带着中断标志而拒绝（j64.b）：这次不发起，也不计尝试次数
                return;
            }
            inFlightBudget = budget;
            attempts++;
            inFlight = EXECUTOR.submit(new FetchTask(target, gen, budget));
        }
    }

    /** 当前这首歌的歌词；不是当前这首歌则返回空。 */
    public static List<LyricLine> currentLines(String title, String artist, long durationMs, String album) {
        MerchantLyrics.Query key = new MerchantLyrics.Query(title, artist, durationMs, album);
        synchronized (STATE) {
            return key.equals(currentKey) ? currentLines : Collections.<LyricLine>emptyList();
        }
    }

    /** a64.b()：全部复位（歌词功能被关掉时调用）。 */
    public static void reset() {
        synchronized (STATE) {
            cancelLocked();
            currentKey = null;
            currentLines = Collections.emptyList();
            attempts = 0;
            nextAllowedMs = 0L;
            pausedSinceMs = null;
        }
    }

    /** 单测钩子：是否有在途取词任务。 */
    static boolean hasInFlightForTest() {
        synchronized (STATE) {
            return inFlight != null;
        }
    }

    /** a64.a()：取消在途；若取消时还没有结果，把这次尝试退回去。 */
    private static void cancelLocked() {
        generation++;
        MerchantLyrics.Budget budget = inFlightBudget;
        inFlightBudget = null;
        if (budget != null) {
            budget.cancel();
        }
        Future<?> future = inFlight;
        inFlight = null;
        if (future != null) {
            future.cancel(true);
        }
        EXECUTOR.getQueue().clear();
        if (budget != null && currentLines.isEmpty()) {
            int left = attempts - 1;
            attempts = left >= 0 ? left : 0;
        }
    }

    /** uy 默认分支：取词 → 无论成功失败都回到状态机。 */
    private static final class FetchTask implements Runnable {
        private final MerchantLyrics.Query key;
        private final int gen;
        private final MerchantLyrics.Budget budget;

        FetchTask(MerchantLyrics.Query key, int gen, MerchantLyrics.Budget budget) {
            this.key = key;
            this.gen = gen;
            this.budget = budget;
        }

        @Override
        public void run() {
            List<LyricLine> lines;
            boolean completed;
            try {
                lines = fetcher.fetch(key, budget);
                completed = true;
            } catch (IOException e) {
                lines = Collections.emptyList();
                completed = false;
                Log.w(TAG, "lyrics request failed: " + e.getMessage());
            } catch (RuntimeException e) {
                lines = Collections.emptyList();
                completed = false;
                Log.w(TAG, "lyrics request failed: " + e);
            } finally {
                budget.finish();
            }
            synchronized (STATE) {
                if (closed || generation != gen || !key.equals(currentKey)) {
                    return;
                }
                inFlight = null;
                inFlightBudget = null;
                currentLines = lines;
                // uy：正常结束 → 次数×5s；异常失败 → 30s，且已是第 2 次起就直接封顶到 3 次
                nextAllowedMs = clock.now()
                        + (completed ? attempts * EMPTY_BACKOFF_STEP_MS : FAILURE_BACKOFF_MS);
                if (!completed && lines.isEmpty() && attempts >= 2) {
                    attempts = MAX_ATTEMPTS;
                }
            }
        }
    }

    /**
     * l00 默认分支：查询无效 → 直接空；否则 kugou → qq → netease → lrclib 依次试，
     * 谁先给出非空结果就用谁；全部没给且有异常 → 抛"providers temporarily failed"。
     */
    private static List<LyricLine> fetchAll(MerchantLyrics.Query key, MerchantLyrics.Budget budget)
            throws IOException {
        if (!MerchantLyrics.queryValid(key.title, key.artist, key.durationMs)) {
            return Collections.emptyList();
        }
        ArrayList<IOException> failures = new ArrayList<>();
        for (int provider = 0; provider < 4; provider++) {
            budget.checkCancelled();
            budget.enterProvider();
            try {
                List<LyricLine> lines;
                switch (provider) {
                    case 0: lines = kugou(key, budget); break;
                    case 1: lines = qq(key, budget); break;
                    case 2: lines = netease(key, budget); break;
                    default: lines = lrclib(key, budget); break;
                }
                budget.check();
                if (!lines.isEmpty()) {
                    return lines;
                }
            } catch (IOException e) {
                budget.checkCancelled();
                failures.add(e);
            } catch (JSONException e) {
                failures.add(new IOException("Malformed lyrics provider response", e));
            }
        }
        budget.checkCancelled();
        if (!failures.isEmpty()) {
            IOException out = new IOException("Lyrics providers temporarily failed", failures.get(0));
            for (int i = 1; i < failures.size(); i++) {
                out.addSuppressed(failures.get(i));
            }
            throw out;
        }
        return Collections.emptyList();
    }

    private static List<LyricLine> none() {
        return Collections.emptyList();
    }

    /** l00 case 3：搜歌取 FileHash → 搜词取 id/accesskey → 下载（krc 优先，其次 lrc）。 */
    private static List<LyricLine> kugou(MerchantLyrics.Query key, MerchantLyrics.Budget budget)
            throws IOException, JSONException {
        JSONObject search = MerchantLyrics.httpJson(budget,
                "https://songsearch.kugou.com/song_search_v2",
                "keyword", key.artistQuery(), "page", "1", "pagesize", "10");
        if (search == null) {
            return none();
        }
        if (search.has("status") && search.optInt("status") != 1) {
            throw new IOException("Kugou search failed");
        }
        JSONObject data = search.optJSONObject("data");
        ArrayList<MerchantLyrics.Candidate> songs = new ArrayList<>();
        for (JSONObject item : MerchantLyrics.objects(data != null ? data.optJSONArray("lists") : null)) {
            songs.add(new MerchantLyrics.Candidate(
                    item.optString("FileHash"),
                    MerchantLyrics.r(item.optString("SongName")),
                    Collections.singletonList(MerchantLyrics.r(item.optString("SingerName"))),
                    MerchantLyrics.duration(item, "Duration", 1000),
                    MerchantLyrics.r(item.optString("AlbumName")),
                    null));
        }
        MerchantLyrics.Candidate song = MerchantLyrics.pick(key, songs);
        if (song == null) {
            return none();
        }
        JSONObject lyricSearch = MerchantLyrics.httpJson(budget,
                "https://lyrics.kugou.com/search",
                "ver", "1", "man", "yes", "client", "pc",
                "keyword", key.artistQuery(), "hash", song.id,
                "duration", String.valueOf(key.durationMs));
        if (lyricSearch == null) {
            return none();
        }
        ArrayList<MerchantLyrics.Candidate> lyrics = new ArrayList<>();
        for (JSONObject item : MerchantLyrics.objects(lyricSearch.optJSONArray("candidates"))) {
            lyrics.add(new MerchantLyrics.Candidate(
                    item.optString("id"),
                    MerchantLyrics.r(item.optString("song")),
                    Collections.singletonList(MerchantLyrics.r(item.optString("singer"))),
                    MerchantLyrics.duration(item, "duration", 1),
                    null,
                    item.optString("accesskey")));
        }
        MerchantLyrics.Candidate lyric = MerchantLyrics.pick(key, lyrics);
        if (lyric == null) {
            return none();
        }
        String accesskey = lyric.second;
        if (MerchantLyrics.isBlank(accesskey)) {
            return none();
        }
        IOException pending = null;
        for (String fmt : new String[]{"krc", "lrc"}) {
            budget.checkCancelled();
            try {
                JSONObject download = MerchantLyrics.httpJson(budget,
                        "https://lyrics.kugou.com/download",
                        "ver", "1", "client", "pc", "id", lyric.id,
                        "accesskey", accesskey, "fmt", fmt, "charset", "utf8");
                if (download != null) {
                    String content = download.optString("content");
                    if (!MerchantLyrics.isBlank(content)) {
                        if (content.length() > 350000) {
                            throw new IOException("Lyrics base64 too large");
                        }
                        byte[] decoded = Base64.decode(content, 0);
                        List<LyricLine> lines = "krc".equals(fmt)
                                ? parseKrcBytes(decoded)
                                : parseLrc(MerchantLyrics.r(new String(decoded, StandardCharsets.UTF_8)));
                        if (!lines.isEmpty()) {
                            return lines;
                        }
                    }
                }
            } catch (IOException e) {
                pending = e;
            } catch (IllegalArgumentException e) {
                pending = new IOException("Invalid Kugou lyric encoding", e);
            } catch (JSONException e) {
                pending = new IOException("Invalid Kugou lyric response", e);
            }
        }
        if (pending != null) {
            throw pending;
        }
        return none();
    }

    /** l00：QQ 搜歌（interval 秒 ×1000）→ 歌词（nobase64；仍是 base64 时再解一次）。 */
    private static List<LyricLine> qq(MerchantLyrics.Query key, MerchantLyrics.Budget budget)
            throws IOException, JSONException {
        JSONObject search = MerchantLyrics.httpJson(budget,
                "https://c.y.qq.com/soso/fcgi-bin/client_search_cp",
                "w", key.artistQuery(), "p", "1", "n", "10", "format", "json", "new_json", "0");
        if (search == null) {
            return none();
        }
        MerchantLyrics.checkCode(search, 0);
        JSONObject data = search.optJSONObject("data");
        JSONObject song = data != null ? data.optJSONObject("song") : null;
        ArrayList<MerchantLyrics.Candidate> songs = new ArrayList<>();
        for (JSONObject item : MerchantLyrics.objects(song != null ? song.optJSONArray("list") : null)) {
            ArrayList<String> singers = new ArrayList<>();
            for (JSONObject singer : MerchantLyrics.objects(item.optJSONArray("singer"))) {
                singers.add(MerchantLyrics.r(singer.optString("name")));
            }
            songs.add(new MerchantLyrics.Candidate(
                    item.optString("songmid"),
                    MerchantLyrics.r(item.optString("songname")),
                    singers,
                    MerchantLyrics.duration(item, "interval", 1000),
                    MerchantLyrics.r(item.optString("albumname")),
                    null));
        }
        MerchantLyrics.Candidate match = MerchantLyrics.pick(key, songs);
        if (match == null) {
            return none();
        }
        JSONObject lyric = MerchantLyrics.httpJson(budget,
                "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg",
                "songmid", match.id, "format", "json", "nobase64", "1", "g_tk", "5381");
        if (lyric == null) {
            return none();
        }
        MerchantLyrics.checkCode(lyric, 0);
        if (lyric.has("retcode") && lyric.optInt("retcode") != 0) {
            throw new IOException("QQ lyric request failed");
        }
        String text = MerchantLyrics.r(lyric.optString("lyric"));
        List<LyricLine> lines = parseLrc(text);
        if (!lines.isEmpty() || MerchantLyrics.isBlank(text)) {
            return lines;
        }
        if (text.length() > 350000) {
            throw new IOException("Lyrics base64 too large");
        }
        try {
            byte[] decoded = Base64.decode(text, 0);
            return parseLrc(MerchantLyrics.r(new String(decoded, StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException ignored) {
            return none();
        }
    }

    /** l00.j：NetEase 搜歌（artists|ar、duration|dt 回退）→ 歌词（yrc 优先，其次 lrc；无纯文本兜底）。 */
    private static List<LyricLine> netease(MerchantLyrics.Query key, MerchantLyrics.Budget budget)
            throws IOException, JSONException {
        JSONObject search = MerchantLyrics.httpJson(budget,
                "https://music.163.com/api/search/get/web",
                "s", key.artistQuery(), "type", "1", "limit", "10", "offset", "0");
        if (search == null) {
            return none();
        }
        MerchantLyrics.checkCode(search, 200);
        JSONObject result = search.optJSONObject("result");
        ArrayList<MerchantLyrics.Candidate> songs = new ArrayList<>();
        for (JSONObject item : MerchantLyrics.objects(result != null ? result.optJSONArray("songs") : null)) {
            JSONArray artists = item.optJSONArray("artists");
            if (artists == null) {
                artists = item.optJSONArray("ar");
            }
            ArrayList<String> names = new ArrayList<>();
            for (JSONObject a : MerchantLyrics.objects(artists)) {
                names.add(MerchantLyrics.r(a.optString("name")));
            }
            JSONObject album = item.optJSONObject("album");
            if (album == null) {
                album = item.optJSONObject("al");
            }
            String albumName = album != null ? album.optString("name") : "";
            songs.add(new MerchantLyrics.Candidate(
                    item.optString("id"),
                    MerchantLyrics.r(item.optString("name")),
                    names,
                    MerchantLyrics.duration(item, item.has("duration") ? "duration" : "dt", 1),
                    MerchantLyrics.r(albumName),
                    null));
        }
        MerchantLyrics.Candidate match = MerchantLyrics.pick(key, songs);
        if (match == null) {
            return none();
        }
        IOException pending = null;
        for (String path : new String[]{"/api/song/lyric/v1", "/api/song/lyric"}) {
            budget.checkCancelled();
            try {
                JSONObject lyric = MerchantLyrics.httpJson(budget,
                        "https://music.163.com" + path,
                        "id", match.id, "lv", "-1", "kv", "-1", "tv", "-1",
                        "rv", "-1", "yv", "-1", "ytv", "-1", "yrv", "-1");
                if (lyric != null) {
                    MerchantLyrics.checkCode(lyric, 200);
                    JSONObject yrc = lyric.optJSONObject("yrc");
                    String yrcText = yrc != null ? yrc.optString("lyric") : "";
                    if (yrcText == null) {
                        yrcText = "";
                    }
                    if (!MerchantLyrics.isBlank(yrcText)) {
                        List<LyricLine> lines;
                        try {
                            lines = parseYrc(yrcText);
                        } catch (IllegalArgumentException ignored) {
                            lines = none();
                        }
                        if (!lines.isEmpty()) {
                            return lines;
                        }
                    }
                    JSONObject lrc = lyric.optJSONObject("lrc");
                    String lrcText = lrc != null ? lrc.optString("lyric") : "";
                    if (lrcText == null) {
                        lrcText = "";
                    }
                    List<LyricLine> lines = parseLrc(lrcText);
                    if (!lines.isEmpty()) {
                        return lines;
                    }
                }
            } catch (IOException e) {
                pending = e;
            } catch (JSONException e) {
                pending = new IOException("Invalid Netease lyric response", e);
            }
        }
        if (pending != null) {
            throw pending;
        }
        return none();
    }

    /** l00：LRCLIB 只调 /api/get（没有 search 回退），单结果同样要过匹配器；纯音乐则视为没有。 */
    private static List<LyricLine> lrclib(MerchantLyrics.Query key, MerchantLyrics.Budget budget)
            throws IOException, JSONException {
        JSONObject obj = MerchantLyrics.httpJson(budget,
                "https://lrclib.net/api/get",
                "track_name", key.title, "artist_name", key.artist, "album_name", key.album,
                "duration", String.valueOf(key.durationMs / 1000.0d));
        if (obj == null) {
            return none();
        }
        MerchantLyrics.Candidate only = new MerchantLyrics.Candidate(
                obj.optString("id"),
                obj.optString("trackName"),
                Collections.singletonList(obj.optString("artistName")),
                MerchantLyrics.duration(obj, "duration", 1000),
                obj.optString("albumName"),
                null);
        if (MerchantLyrics.pick(key, Collections.singletonList(only)) == null
                || obj.optBoolean("instrumental")) {
            return none();
        }
        return parseLrc(obj.optString("syncedLyrics"));
    }

    private static String normalizeNfc(String s) {
        if (s == null || s.isEmpty()) return "";
        return Normalizer.isNormalized(s, Normalizer.Form.NFC) ? s : Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    private static String stripBom(String s) {
        return s.startsWith("\ufeff") ? s.substring(1) : s;
    }

    private static long applyOffset(long rawMs, long offsetMs) {
        long v = rawMs - offsetMs;
        return Math.max(0L, v);
    }

    private static long parseLongSafe(String s, long fallback) {
        try {
            return Long.parseLong(s);
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
