package com.carup.car.cluster;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Background `logcat -v threadtime *:D` capture into `<external files>/logs/logcat.txt`
 * (reference implementation `cs1.c` writes `logs/xcp-keepalive.log` the same way). The file is rotated to
 * `logcat.1.txt` once it exceeds {@link #MAX_FILE_BYTES}; one previous copy is kept.
 *
 * Only runs while the diagnostic logging switch is on. Errors are logged and swallowed:
 * diagnostics must never crash the CarPlay host.
 */
public final class LogcatCaptureService {
    private static final String TAG = "CARUP-LOGCAT";
    public static final long MAX_FILE_BYTES = 512L * 1024L;
    public static final String LOG_FILE = "logcat.txt";
    public static final String ROTATED_FILE = "logcat.1.txt";

    private static final AtomicReference<Session> ACTIVE = new AtomicReference<>(null);

    private LogcatCaptureService() {
    }

    private static final class Session {
        final java.lang.Process process;
        final Thread reader;
        final Object writeLock = new Object();
        volatile boolean stopped;

        Session(java.lang.Process process, Thread reader) {
            this.process = process;
            this.reader = reader;
        }
    }

    public static File logsDir(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) {
            base = ctx.getFilesDir();
        }
        return new File(base, "logs");
    }

    public static File logFile(Context ctx) {
        return new File(logsDir(ctx), LOG_FILE);
    }

    public static boolean isRunning() {
        Session s = ACTIVE.get();
        return s != null && !s.stopped;
    }

    /** Starts capture if it is not already running; idempotent and safe from any thread. */
    public static synchronized void start(Context ctx) {
        Session current = ACTIVE.get();
        if (current != null && !current.stopped) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final File file = logFile(app);
        final File dir = file.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "cannot create " + dir.getAbsolutePath());
            return;
        }
        try {
            // reference implementation cs1.c: `logcat -v threadtime *:D`, read continuously on a background thread
            java.lang.Process process = new ProcessBuilder("logcat", "-v", "threadtime", "*:D")
                    .redirectErrorStream(false)
                    .start();
            Thread reader = new Thread(() -> runReader(app, file, process), "carup-logcat");
            reader.setDaemon(true);
            Session session = new Session(process, reader);
            ACTIVE.set(session);
            reader.start();
            Log.i(TAG, "logcat capture started -> " + file.getAbsolutePath());
        } catch (Throwable t) {
            Log.w(TAG, "logcat capture failed to start: " + t.getClass().getSimpleName());
        }
    }

    /** Stops capture, kills the logcat process and closes its streams; idempotent. */
    public static synchronized void stop() {
        Session session = ACTIVE.getAndSet(null);
        if (session == null) {
            return;
        }
        session.stopped = true;
        destroyProcessTree(session.process);
        try {
            session.reader.interrupt();
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "logcat capture stopped");
    }

    private static void runReader(Context app, File file, java.lang.Process process) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            BufferedWriter writer = openWriter(file);
            String line;
            while ((line = reader.readLine()) != null) {
                Session session = ACTIVE.get();
                if (session == null || session.stopped) {
                    break;
                }
                synchronized (session.writeLock) {
                    rotateIfNeeded(file, MAX_FILE_BYTES);
                    if (file.length() == 0L) {
                        writer.close();
                        writer = openWriter(file);
                    }
                    writer.write(line);
                    writer.write('\n');
                    writer.flush();
                }
            }
            writer.close();
        } catch (Throwable t) {
            Log.w(TAG, "logcat reader ended: " + t.getClass().getSimpleName());
        } finally {
            destroyProcessTree(process);
        }
    }

    private static BufferedWriter openWriter(File file) throws IOException {
        return new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(file, true), StandardCharsets.UTF_8));
    }

    /**
     * Reference implementation `cs1.c` rotation: when the live file exceeds [maxBytes], the previous rotated copy is
     * deleted, the live file is renamed to {@link #ROTATED_FILE} and a fresh live file is created
     * by the next write. Keeps exactly one previous copy.
     */
    public static boolean rotateIfNeeded(File liveFile, long maxBytes) {
        if (liveFile == null || !liveFile.isFile() || liveFile.length() <= maxBytes) {
            return false;
        }
        File rotated = new File(liveFile.getParentFile(), ROTATED_FILE);
        try {
            if (rotated.exists() && !rotated.delete()) {
                return false;
            }
            return liveFile.renameTo(rotated);
        } catch (Throwable t) {
            Log.w(TAG, "rotation failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Reads up to [maxLines] whole lines from the end of [file] (UTF-8), decoding only the needed
     * tail bytes. Returns an empty list when the file is missing or unreadable.
     */
    public static List<String> readTailLines(File file, int maxLines) {
        List<String> out = new ArrayList<>();
        if (file == null || !file.isFile() || maxLines <= 0) {
            return out;
        }
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file, "r")) {
            long length = raf.length();
            // logcat threadtime lines are ~100-200 bytes; read a generous window then trim
            long window = Math.min(length, Math.max(64L * 1024L, (long) maxLines * 512L));
            byte[] buffer = new byte[(int) window];
            raf.seek(length - window);
            raf.readFully(buffer);
            String chunk = new String(buffer, StandardCharsets.UTF_8);
            // Drop a partial first line unless we started at the beginning of the file
            if (window < length) {
                int nl = chunk.indexOf('\n');
                if (nl >= 0) {
                    chunk = chunk.substring(nl + 1);
                }
            }
            String[] lines = chunk.split("\n");
            int first = Math.max(0, lines.length - maxLines);
            for (int i = first; i < lines.length; i++) {
                String line = lines[i];
                if (line.isEmpty() && i == lines.length - 1) {
                    continue;
                }
                out.add(line);
            }
        } catch (Throwable t) {
            Log.w(TAG, "readTailLines failed: " + t.getClass().getSimpleName());
        }
        return out;
    }

    private static void destroyProcessTree(java.lang.Process process) {
        if (process == null) return;
        try { process.destroyForcibly(); } catch (Throwable ignored) {}
        try { process.getInputStream().close(); } catch (Throwable ignored) {}
        try { process.getErrorStream().close(); } catch (Throwable ignored) {}
        try { process.getOutputStream().close(); } catch (Throwable ignored) {}
    }
}
