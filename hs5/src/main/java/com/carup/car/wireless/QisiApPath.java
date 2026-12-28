package com.carup.car.wireless;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * AP-first path for Qisi platforms.
 *
 * On 3212 the Wi-Fi driver is loaded and Qisi opens a local SoftAP on wlan0.
 * On 3092/3110 the same call finds no Wi-Fi interface and the existing eth1
 * path remains the fallback. This class only observes interfaces and reads
 * the credentials QisiHotspotClient wrote into preferences; it never creates
 * an interface and never calls WifiManager.
 */
public final class QisiApPath {
    private static final String TAG = "CarUpApPath";
    private static final String PREFS = "xcertplay_airplay";
    private static final String LEGACY_PREFS = "diplay";
    private static final String KEY_SSID = "manual_hotspot_ssid";
    private static final String KEY_PASSPHRASE = "manual_hotspot_passphrase";
    private static final long AP_WAIT_MS = 15000L;
    private static final long CREDENTIAL_WAIT_MS = 5000L;
    private static final long POLL_MS = 250L;

    private QisiApPath() { }

    public static final class Ap {
        public final String name;
        public final String ip;

        Ap(String name, String ip) {
            this.name = name;
            this.ip = ip;
        }

        @Override
        public String toString() {
            return name + "/" + ip;
        }
    }

    /**
     * Called from ReadOnlyHotspotManager.startHs53110 after QisiEth1Reuse.prepare.
     * Blocks only on Qisi platforms, and only until a Wi-Fi IPv4 appears. The
     * following NetworkReadyGate then sees wlan0 and selects it before the
     * always-up eth1. Returns null when Qisi is absent or no AP appeared.
     */
    public static Ap waitForQisiAp(Context context) {
        if (context == null) return null;
        if (!QisiHotspotClient.isQisiServiceAvailable(context)) {
            Log.i(TAG, "qisi=false; skip AP wait");
            return null;
        }
        long started = SystemClock.elapsedRealtime();
        Ap ap = null;
        while (SystemClock.elapsedRealtime() - started < AP_WAIT_MS) {
            ap = findAp();
            if (ap != null) break;
            if (!sleep(POLL_MS)) return null;
        }
        if (ap == null) {
            Log.i(TAG, "qisi=true ap=none after "
                    + (SystemClock.elapsedRealtime() - started) + "ms");
            return null;
        }
        long apAt = SystemClock.elapsedRealtime();
        while (SystemClock.elapsedRealtime() - apAt < CREDENTIAL_WAIT_MS
                && !hasCredentials(context)) {
            if (!sleep(POLL_MS)) break;
        }
        Log.i(TAG, "qisi=true ap=" + ap.name + " ip=" + ap.ip
                + " ssid=" + (hasCredentials(context) ? "set" : "missing")
                + " waitMs=" + (apAt - started));
        return ap;
    }

    /** Best up Wi-Fi interface with a usable IPv4, or null. */
    public static Ap findAp() {
        try {
            Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
            if (all == null) return null;
            List<String> names = new ArrayList<>();
            List<String> ips = new ArrayList<>();
            while (all.hasMoreElements()) {
                NetworkInterface ni = all.nextElement();
                if (ni == null || !ni.isUp()) continue;
                String ipv4 = null;
                for (InetAddress address : Collections.list(ni.getInetAddresses())) {
                    if (address instanceof Inet4Address) {
                        String candidate = address.getHostAddress();
                        if (isUsableIpv4(candidate)) {
                            ipv4 = candidate;
                            break;
                        }
                    }
                }
                if (ipv4 == null) continue;
                names.add(ni.getName());
                ips.add(ipv4);
            }
            int index = selectBest(names.toArray(new String[0]), ips.toArray(new String[0]));
            if (index < 0) return null;
            return new Ap(names.get(index), ips.get(index));
        } catch (Throwable failure) {
            Log.w(TAG, "AP scan failed", failure);
            return null;
        }
    }

    /** Pure selection used by findAp and the JVM test. */
    public static int selectBest(String[] names, String[] ips) {
        if (names == null || ips == null) return -1;
        int best = -1;
        int bestScore = 0;
        int count = Math.min(names.length, ips.length);
        for (int i = 0; i < count; i++) {
            int score = scoreInterface(names[i]);
            if (score <= 0 || !isUsableIpv4(ips[i])) continue;
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    /**
     * AP names first: ap* 100, uap/swlan/mlan 90, wlan0 95, other wlan* 60.
     * wlan1 is the managed virtual STA created by iface_config.sh on 3212, so
     * it is not a hotspot candidate. eth/rmnet/tun/p2p/lo score 0.
     */
    public static int scoreInterface(String name) {
        if (name == null) return 0;
        String n = name.toLowerCase(Locale.US);
        if (n.startsWith("ap")) return 100;
        if (n.startsWith("uap") || n.startsWith("swlan") || n.startsWith("mlan")) return 90;
        if (n.equals("wlan0")) return 95;
        if (n.equals("wlan1")) return 0;
        if (n.startsWith("wlan")) return 60;
        return 0;
    }

    public static boolean isUsableIpv4(String ip) {
        if (ip == null || ip.isEmpty()) return false;
        try {
            InetAddress address = InetAddress.getByName(ip);
            return address instanceof Inet4Address
                    && !address.isLoopbackAddress()
                    && !address.isLinkLocalAddress()
                    && !address.isMulticastAddress()
                    && !address.isAnyLocalAddress();
        } catch (Throwable failure) {
            return false;
        }
    }

    public static String ssid(Context context) {
        SharedPreferences prefs = prefs(context, PREFS);
        String v = prefs == null ? null : prefs.getString(KEY_SSID, null);
        if (v == null || v.isEmpty()) {
            SharedPreferences legacy = prefs(context, LEGACY_PREFS);
            v = legacy == null ? null : legacy.getString(KEY_SSID, null);
        }
        return v;
    }

    public static String passphrase(Context context) {
        SharedPreferences prefs = prefs(context, PREFS);
        String v = prefs == null ? null : prefs.getString(KEY_PASSPHRASE, null);
        if (v == null || v.isEmpty()) {
            SharedPreferences legacy = prefs(context, LEGACY_PREFS);
            v = legacy == null ? null : legacy.getString(KEY_PASSPHRASE, null);
        }
        return v;
    }

    public static boolean hasCredentials(Context context) {
        String value = ssid(context);
        return value != null && !value.isEmpty();
    }

    private static SharedPreferences prefs(Context context, String name) {
        if (context == null) return null;
        try {
            Context app = context.getApplicationContext();
            return (app == null ? context : app).getSharedPreferences(name, 0);
        } catch (Throwable failure) {
            return null;
        }
    }

    private static boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
