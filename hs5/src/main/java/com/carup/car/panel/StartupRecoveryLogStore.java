package com.carup.car.panel;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Rolling store of startup recovery attempts (capped at 50 entries).
 */
public final class StartupRecoveryLogStore {
    public static final String PREFS = "startup_recovery_logs";
    private static final String KEY_ITEMS = "entries_json";
    public static final int MAX_ENTRIES = 50;

    private StartupRecoveryLogStore() {
    }

    public static String formatEntry(long timestampMs, String stage, String detail) {
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(timestampMs));
        String s = stage == null ? "" : stage.trim();
        String d = detail == null ? "" : detail.trim();
        return ts + " [" + s + "] " + d;
    }

    public static List<String> appendToList(List<String> existing, String entry, int maxEntries) {
        List<String> next = new ArrayList<>();
        if (existing != null) {
            next.addAll(existing);
        }
        if (entry != null && !entry.trim().isEmpty()) {
            next.add(entry.trim());
        }
        int limit = Math.max(1, maxEntries);
        while (next.size() > limit) {
            next.remove(0);
        }
        return Collections.unmodifiableList(next);
    }

    public static void append(Context ctx, String stage, String detail) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp == null) return;
            List<String> current = readAll(ctx);
            List<String> updated = appendToList(
                    current,
                    formatEntry(System.currentTimeMillis(), stage, detail),
                    MAX_ENTRIES);
            JSONArray arr = new JSONArray();
            for (String item : updated) {
                arr.put(item);
            }
            sp.edit().putString(KEY_ITEMS, arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static List<String> readAll(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = sp != null ? sp.getString(KEY_ITEMS, "[]") : "[]";
            JSONArray arr = new JSONArray(raw);
            List<String> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
            return Collections.unmodifiableList(out);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static void clear(Context ctx) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp != null) {
                sp.edit().remove(KEY_ITEMS).apply();
            }
        } catch (Throwable ignored) {
        }
    }
}
