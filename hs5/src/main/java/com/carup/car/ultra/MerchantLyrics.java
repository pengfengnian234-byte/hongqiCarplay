package com.carup.car.ultra;

import android.text.Html;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 参照实现 22hs5 歌词模块的纯函数移植（逐行对照工具输出，2026-12-17）：
 * <ul>
 *   <li>文本归一化 {@code to2.r / to2.q / to2.b / to2.y}（to2.java）</li>
 *   <li>候选择一 {@code y54.a}、候选取值 {@code y54.d / y54.e}（y54.java:25-69 等）</li>
 *   <li>请求预算 {@code j64}（总 25s、每提供者 6s、单请求 ≤10 次、看门狗 min(8s, 剩余)）</li>
 *   <li>HTTP + JSONP {@code y54.b}（连接 min(3s,剩余)、读 min(5s,剩余)、不跟随重定向、
 *       固定 UA/Referer、204/404 → null、响应 ≤350000 字节、JSONP 剥壳）</li>
 * </ul>
 * 这里只放"与参照实现一一对应"的部分；歌词文本解析（LRC/KRC/YRC）仍由
 * {@link OnlineLyricsClient} 的解析器负责。
 */
final class MerchantLyrics {
    private MerchantLyrics() {
    }

    // ------------------------------------------------------------------ 正则（y54.b / y54.c / y54.d / y54.e）

    /** y54.b：JSONP 回调名前缀。 */
    private static final Pattern JSONP_HEAD =
            Pattern.compile("^[A-Za-z_$][A-Za-z0-9_.$]*\\s*\\(");

    /** y54.c：HTML 实体。 */
    private static final Pattern HTML_ENTITY =
            Pattern.compile("&(?:#[xX][0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);");

    /** y54.d：歌词字段里允许剥掉的标签。 */
    private static final Pattern HTML_TAG =
            Pattern.compile("</?(?:em|b|i|span|strong|font|mark|br|p|div)\\b[^>]*>");

    /** y54.e：歌手分隔符。 */
    private static final Pattern ARTIST_SEP = Pattern.compile(
            "\\s*(?:[/、,，;；&＆+＋]|(?i:\\b(?:feat|ft)\\b\\.?|\\bfeaturing\\b|\\bwith\\b))\\s*");

    private static final int MAX_BODY_BYTES = 350000;
    private static final int MAX_REQUESTS = 10;
    private static final long HTTP_DEADLINE_MS = 8000L;
    private static final long TOTAL_BUDGET_MS = 25000L;
    private static final long PROVIDER_BUDGET_MS = 6000L;

    // ------------------------------------------------------------------ 文本归一化（to2）

    /** Kotlin {@code String.strip()}（cp3.t0）。 */
    static String strip(String s) {
        int start = 0;
        int end = s.length();
        while (start < end) {
            char c = s.charAt(start);
            if (!Character.isWhitespace(c) && !isNonBreakingSpace(c)) break;
            start++;
        }
        while (end > start) {
            char c = s.charAt(end - 1);
            if (!Character.isWhitespace(c) && !isNonBreakingSpace(c)) break;
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isNonBreakingSpace(char c) {
        return c == '\u00A0' || c == '\u2007' || c == '\u202F';
    }

    /** Kotlin {@code String.isBlank()}（cp3.b0）。 */
    static boolean isBlank(String s) {
        if (s == null) return true;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) return false;
        }
        return true;
    }

    /** to2.r：HTML 实体解码 → 若含受支持标签则经 Html.fromHtml 去标签并 strip。 */
    static String r(String s) {
        Matcher m = HTML_ENTITY.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String decoded;
            try {
                CharSequence cs = Html.fromHtml(m.group(), 0);
                decoded = cs != null ? cs.toString() : m.group();
            } catch (Throwable t) {
                decoded = m.group();
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(decoded));
        }
        m.appendTail(sb);
        String out = sb.toString();
        if (HTML_TAG.matcher(out).find()) {
            try {
                CharSequence cs = Html.fromHtml(out, 0);
                if (cs != null) {
                    return strip(cs.toString());
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** to2.q：NFKC → 小写 → 只保留字母数字 / 组合标记(NON_SPACING_MARK=6, COMBINING_SPACING_MARK=8) / OTHER_SYMBOL(28)，
     *  其余连续字符压成一个空格（不出现在首尾）。 */
    static String q(String s) {
        String n = Normalizer.normalize(r(s), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        boolean pendingSpace = false;
        int i = 0;
        while (i < n.length()) {
            int cp = n.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (Character.isLetterOrDigit(cp) || type == 6 || type == 8 || type == 28) {
                if (pendingSpace && sb.length() > 0) {
                    sb.append(' ');
                }
                sb.appendCodePoint(cp);
                pendingSpace = false;
            } else {
                pendingSpace = true;
            }
        }
        return sb.toString();
    }

    /** to2.b：每位歌手先 {@link #r} 再 NFKC，按分隔符拆开，各段 {@link #q}，去空后成集合。 */
    static Set<String> b(List<String> artists) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String artist : artists) {
            String n = Normalizer.normalize(r(artist), Normalizer.Form.NFKC);
            for (String part : ARTIST_SEP.split(n)) {
                String key = q(part);
                if (!isBlank(key)) {
                    out.add(key);
                }
            }
        }
        return out;
    }

    /** to2.y：查询本身必须有效，否则参照实现一首都不查。 */
    static boolean queryValid(String title, String artist, long durationMs) {
        if (title == null || artist == null) return false;
        int titleLen = title.length();
        int artistLen = artist.length();
        if (1 > titleLen || titleLen >= 201 || 1 > artistLen || artistLen >= 201) return false;
        if (isBlank(q(title))) return false;
        if (b(Collections.singletonList(artist)).isEmpty()) return false;
        return 1 <= durationMs && durationMs < 86400001L;
    }

    // ------------------------------------------------------------------ 候选与择一（y54.a）

    /** 参照实现 c84（UltraTrackKey）。 */
    static final class Query {
        final String title;
        final String artist;
        final long durationMs;
        final String album;

        Query(String title, String artist, long durationMs, String album) {
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.durationMs = durationMs;
            this.album = album == null ? "" : album;
        }

        String artistQuery() {
            return artist + " " + title;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof Query)) return false;
            Query o = (Query) obj;
            return title.equals(o.title) && artist.equals(o.artist)
                    && durationMs == o.durationMs && album.equals(o.album);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(new Object[]{title, artist, durationMs, album});
        }
    }

    /** 参照实现 x54：id / 标题 / 歌手列表 / 时长(ms) / 专辑 / 第二键（如 Kugou accesskey）。 */
    static final class Candidate {
        final String id;
        final String title;
        final List<String> artists;
        final long durationMs;
        final String album;
        final String second;

        Candidate(String id, String title, List<String> artists, long durationMs, String album, String second) {
            this.id = id;
            this.title = title;
            this.artists = artists == null ? Collections.<String>emptyList() : artists;
            this.durationMs = durationMs;
            this.album = album;
            this.second = second;
        }
    }

    /**
     * y54.a：标题相等 ∧ 歌手集合相等 ∧ 候选时长 > 0 ∧ |时长差| ≤ 3000ms → 按 (id, 第二键) 去重
     * → 多于 1 个且带专辑时用专辑决胜 → 恰好 1 个才返回，否则 null。
     */
    static Candidate pick(Query query, List<Candidate> candidates) {
        ArrayList<Candidate> matched = new ArrayList<>();
        boolean valid = queryValid(query.title, query.artist, query.durationMs);
        if (valid) {
            String wantTitle = q(query.title);
            Set<String> wantArtists = b(Collections.singletonList(query.artist));
            for (Candidate c : candidates) {
                if (isBlank(c.id)) continue;
                if (wantTitle.equals(q(c.title)) && wantArtists.equals(b(c.artists)) && c.durationMs > 0) {
                    if (c.durationMs >= query.durationMs - 3000L && c.durationMs <= query.durationMs + 3000L) {
                        matched.add(c);
                    }
                }
            }
        }
        HashSet<List<String>> seen = new HashSet<>();
        ArrayList<Candidate> unique = new ArrayList<>();
        for (Candidate c : matched) {
            if (seen.add(Arrays.asList(c.id, c.second))) {
                unique.add(c);
            }
        }
        String wantAlbum = q(query.album);
        if (unique.size() > 1 && !isBlank(wantAlbum)) {
            ArrayList<Candidate> byAlbum = new ArrayList<>();
            for (Candidate c : unique) {
                if (q(c.album == null ? "" : c.album).equals(wantAlbum)) {
                    byAlbum.add(c);
                }
            }
            unique = byAlbum;
        }
        return unique.size() == 1 ? unique.get(0) : null;
    }

    /** y54.d：取数值字段 × 倍率；非正/NaN/越界 → -1。 */
    static long duration(JSONObject json, String key, int multiplier) {
        return scaledDuration(json.optDouble(key, Double.NaN), multiplier);
    }

    /** y54.d 的换算本体（与 JSON 解耦，便于单测）。 */
    static long scaledDuration(double raw, int multiplier) {
        double v = raw * (double) multiplier;
        if (Math.abs(v) > Double.MAX_VALUE || v <= 0.0d || v >= 9.223372036854776E18d) {
            return -1L;
        }
        return (long) v;
    }

    /** y54.f：响应带 code 且不等于期望值 → IOException("Lyrics provider error")。 */
    static void checkCode(JSONObject json, int expected) throws IOException {
        if (!json.has("code") || json.optInt("code", Integer.MIN_VALUE) == expected) {
            return;
        }
        throw new IOException("Lyrics provider error");
    }

    /** y54.e：数组前 50 项里的对象。 */
    static List<JSONObject> objects(org.json.JSONArray array) {
        if (array == null) return Collections.emptyList();
        ArrayList<JSONObject> out = new ArrayList<>();
        int n = Math.min(array.length(), 50);
        for (int i = 0; i < n; i++) {
            JSONObject o = array.optJSONObject(i);
            if (o != null) out.add(o);
        }
        return out;
    }

    // ------------------------------------------------------------------ 请求预算（j64）

    /** j64：一次歌词请求（跨全部提供者）的预算与取消句柄。 */
    static final class Budget {
        private final long startNanos = System.nanoTime();
        private long totalDeadlineNanos = Long.MAX_VALUE;
        private long providerDeadlineNanos = Long.MAX_VALUE;
        private int requests;
        /** j64.b：beginRequest 调过一次就置位且不复位，同一个预算对象不能二次开始。 */
        private boolean used;
        private volatile boolean cancelled;
        private HttpURLConnection current;
        private ScheduledThreadPoolExecutor watchdog;

        /**
         * 每次歌词请求创建时调用：总预算 25s，到点置取消。
         * l00.java:866-879：在本对象的锁内先查取消，再查不可重用，然后才设期限、起看门狗；
         * 检查没过时期限与看门狗都保持原样。
         *
         * @throws IllegalStateException 同一个预算对象被第二次开始
         */
        synchronized void beginRequest() throws InterruptedIOException {
            checkCancelled();
            if (used) {
                throw new IllegalStateException("UltraLyricsRequest cannot be reused");
            }
            used = true;
            totalDeadlineNanos = System.nanoTime() + TOTAL_BUDGET_MS * 1_000_000L;
            watchdog = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ultra-lyrics-watchdog");
                    t.setDaemon(true);
                    return t;
                }
            });
            watchdog.setRemoveOnCancelPolicy(true);
            watchdog.schedule(new Runnable() {
                @Override
                public void run() {
                    cancelled = true;
                }
            }, TOTAL_BUDGET_MS, TimeUnit.MILLISECONDS);
        }

        /** l00：每进入一个提供者，给它 6s。 */
        void enterProvider() {
            providerDeadlineNanos = System.nanoTime() + PROVIDER_BUDGET_MS * 1_000_000L;
        }

        /** j64.b。 */
        void checkCancelled() throws InterruptedIOException {
            if (cancelled || Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Lyrics request cancelled");
            }
            if (System.nanoTime() >= totalDeadlineNanos) {
                throw new SocketTimeoutException("Lyrics total deadline");
            }
        }

        /** j64.c。 */
        void check() throws IOException {
            checkCancelled();
            if (System.nanoTime() >= providerDeadlineNanos) {
                throw new SocketTimeoutException("Lyrics provider deadline");
            }
        }

        /** j64.a：请求计数上限 10，并登记当前连接、挂看门狗。 */
        private ScheduledFuture<?> attach(HttpURLConnection conn) throws IOException {
            synchronized (this) {
                check();
                int n = requests + 1;
                requests = n;
                if (n > MAX_REQUESTS) {
                    throw new IOException("Lyrics HTTP request limit");
                }
                current = conn;
                ScheduledThreadPoolExecutor w = watchdog;
                // j64.java:33-34：this.g.getClass()，没 beginRequest（或已 finish）就 attach 在这里抛 NullPointerException
                w.getClass();
                return w.schedule(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            conn.disconnect();
                        } catch (RuntimeException ignored) {
                        }
                    }
                }, Math.min(HTTP_DEADLINE_MS, remainingMs()), TimeUnit.MILLISECONDS);
            }
        }

        /** j64.d。 */
        private void detach(HttpURLConnection conn) {
            synchronized (this) {
                if (current == conn) {
                    current = null;
                }
            }
        }

        /** j64.e。 */
        void finish() {
            synchronized (this) {
                current = null;
                ScheduledThreadPoolExecutor w = watchdog;
                if (w != null) {
                    w.shutdownNow();
                }
                watchdog = null;
            }
        }

        /** a64.a：取消在途请求。 */
        void cancel() {
            HttpURLConnection conn;
            synchronized (this) {
                if (cancelled) return;
                cancelled = true;
                conn = current;
            }
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (RuntimeException ignored) {
                }
            }
        }

        /** j64.f。 */
        private long remainingMs() {
            long ms = (Math.min(totalDeadlineNanos, providerDeadlineNanos) - System.nanoTime()) / 1_000_000L;
            return ms < 1L ? 1L : ms;
        }
    }

    // ------------------------------------------------------------------ HTTP + JSON（y54.b）

    /** y54.b：GET 并解析 JSON；204/404 → null；其余失败抛 IOException；JSON 非法抛 JSONException。 */
    static JSONObject httpJson(Budget budget, String baseUrl, String... keyValues) throws IOException, JSONException {
        StringBuilder query = new StringBuilder();
        try {
            for (int i = 0; i + 1 < keyValues.length; i += 2) {
                if (i > 0) query.append('&');
                query.append(URLEncoder.encode(keyValues[i], "UTF-8"))
                        .append('=')
                        .append(URLEncoder.encode(keyValues[i + 1], "UTF-8"));
            }
        } catch (UnsupportedEncodingException e) {
            throw new IOException("UTF-8 unsupported", e);
        }
        URL url = new URL(baseUrl + "?" + query);
        budget.check();
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null) {
            throw new IOException("Lyrics requires HTTPS");
        }
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        long startedNanos = System.nanoTime();
        ScheduledFuture<?> guard = budget.attach(conn);
        try {
            conn.setInstanceFollowRedirects(false);
            long remaining = budget.remainingMs();
            conn.setConnectTimeout((int) Math.min(3000L, remaining));
            conn.setReadTimeout((int) Math.min(5000L, remaining));
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json,text/plain;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("User-Agent", "xcertplay-lyrics/1.0");
            String host = url.getHost();
            String referer;
            if ("c.y.qq.com".equals(host)) {
                referer = "https://y.qq.com/";
            } else if ("music.163.com".equals(host)) {
                referer = "https://music.163.com/";
            } else {
                referer = "https://" + host + "/";
            }
            conn.setRequestProperty("Referer", referer);
            int responseCode = conn.getResponseCode();
            budget.check();
            byte[] body;
            if (responseCode == 204 || responseCode == 404) {
                if (guard != null) guard.cancel(false);
                budget.detach(conn);
                try {
                    conn.disconnect();
                } catch (RuntimeException ignored) {
                }
                body = null;
            } else {
                if (responseCode != 200) {
                    throw new IOException("Lyrics HTTP " + responseCode + " from " + url.getHost());
                }
                if (conn.getContentLengthLong() > MAX_BODY_BYTES) {
                    throw new IOException("Lyrics response too large");
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                InputStream in = conn.getInputStream();
                try {
                    byte[] buf = new byte[4096];
                    while (true) {
                        budget.check();
                        if (elapsedMs(startedNanos) >= HTTP_DEADLINE_MS) {
                            throw new SocketTimeoutException("Lyrics HTTP deadline");
                        }
                        int n = in.read(buf, 0, Math.min(4096, MAX_BODY_BYTES + 1 - out.size()));
                        if (n < 0) {
                            in.close();
                            budget.check();
                            if (elapsedMs(startedNanos) >= HTTP_DEADLINE_MS) {
                                throw new SocketTimeoutException("Lyrics HTTP deadline");
                            }
                            body = out.toByteArray();
                            if (guard != null) guard.cancel(false);
                            budget.detach(conn);
                            try {
                                conn.disconnect();
                            } catch (RuntimeException ignored) {
                            }
                            break;
                        }
                        if (n != 0) {
                            out.write(buf, 0, n);
                            if (out.size() > MAX_BODY_BYTES) {
                                throw new IOException("Lyrics response too large");
                            }
                        }
                    }
                } finally {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            if (body == null) {
                return null;
            }
            String text = strip(new String(body, "UTF-8"));
            if (text.startsWith("\ufeff")) {
                text = text.substring(1);
            }
            if (!text.startsWith("{")) {
                Matcher head = JSONP_HEAD.matcher(text);
                if (!head.find()) {
                    throw new IOException("Expected lyrics JSON");
                }
                String rest = strip(text.substring(head.end()));
                if (rest.endsWith(";")) {
                    rest = strip(rest.substring(0, rest.length() - 1));
                }
                if (!rest.endsWith(")")) {
                    throw new IOException("Malformed lyrics JSONP");
                }
                text = strip(rest.substring(0, rest.length() - 1));
            }
            return new JSONObject(text);
        } finally {
            if (guard != null) {
                guard.cancel(false);
            }
            budget.detach(conn);
            try {
                conn.disconnect();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
