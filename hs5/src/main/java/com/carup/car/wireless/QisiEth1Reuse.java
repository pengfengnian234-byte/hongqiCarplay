package com.carup.car.wireless;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Qisi T-BOX hotspot + eth1 reuse.
 *
 * On 3092 the Guest has no wlan0. The reference-style path is:
 *   Qisi openAP/read credentials -> iPhone joins the T-BOX AP
 *   -> T-BOX bridges/reflects -> Guest uses eth1 (172.20.30.x)
 * CarUp only needs to open the AP (Qisi control plane) and keep the existing
 * eth1 address. This class does not create interfaces and does not touch
 * WifiManager; it starts the Qisi refresh in the background and records the
 * eth1/neighbour state for field diagnosis.
 */
public final class QisiEth1Reuse {
    private static final String TAG = "CarUpEth1Reuse";
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private QisiEth1Reuse() { }

    /** Called from ReadOnlyHotspotManager.startHs53110 before the network wait. */
    public static void prepare(Context context) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        if (app == null) return;
        final boolean qisi = QisiHotspotClient.isQisiServiceAvailable(app);
        Log.i(TAG, "prepare qisiService=" + qisi);
        if (qisi) {
            // Opens the T-BOX AP if it is off and refreshes SSID/passphrase prefs.
            QisiHotspotClient.ensureOpen(app);
        }
        logEth1(app);
        if (!STARTED.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                watch(app);
            }
        }, "CarUpEth1Watch").start();
    }

    private static void watch(Context context) {
        for (int i = 0; i < 12; i++) {
            try {
                logEth1(context);
                logCommand("ip neigh show dev eth1", "neigh");
                if (i == 0 || i == 5) {
                    logCommand("ip -s link show eth1", "link");
                }
            } catch (Throwable failure) {
                Log.w(TAG, "watch failed", failure);
            }
            try {
                Thread.sleep(5000L);
            } catch (InterruptedException ignored) {
                return;
            }
        }
    }

    private static void logEth1(Context context) {
        try {
            NetworkInterface eth1 = NetworkInterface.getByName("eth1");
            if (eth1 == null) {
                Log.i(TAG, "eth1 absent");
                return;
            }
            String ipv4 = null;
            for (InetAddress address : Collections.list(eth1.getInetAddresses())) {
                if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                    ipv4 = address.getHostAddress();
                    break;
                }
            }
            Log.i(TAG, "eth1 up=" + eth1.isUp() + " ipv4=" + ipv4);
        } catch (Throwable failure) {
            Log.w(TAG, "eth1 probe failed", failure);
        }
    }

    private static void logCommand(String command, String label) {
        Process process = null;
        try {
            process = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", command});
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()));
            StringBuilder out = new StringBuilder();
            String line;
            int lines = 0;
            while ((line = reader.readLine()) != null && lines < 12) {
                if (out.length() > 0) out.append(" | ");
                out.append(line.trim());
                lines++;
            }
            reader.close();
            process.waitFor();
            Log.i(TAG, label + "=" + (out.length() == 0 ? "<empty>" : out.toString()));
        } catch (Throwable failure) {
            Log.i(TAG, label + " unavailable: " + failure.getClass().getSimpleName());
        } finally {
            if (process != null) process.destroy();
        }
    }
}
