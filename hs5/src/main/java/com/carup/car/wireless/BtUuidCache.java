package com.carup.car.wireless;

import android.bluetooth.BluetoothDevice;
import android.os.ParcelUuid;
import android.os.SystemClock;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived cache for BluetoothDevice.getUuids() to avoid repeated synchronous
 * Binder IPC scans on the main thread during startup and UI rendering.
 */
public final class BtUuidCache {
    private static final long TTL_MS = 30000L;
    private static final ConcurrentHashMap<String, Entry> CACHE = new ConcurrentHashMap<String, Entry>();

    private static final class Entry {
        final ParcelUuid[] uuids;
        final long atMs;

        Entry(ParcelUuid[] uuids, long atMs) {
            this.uuids = uuids;
            this.atMs = atMs;
        }
    }

    private BtUuidCache() {
    }

    public static ParcelUuid[] getUuids(BluetoothDevice device) {
        if (device == null) {
            return null;
        }
        String addr = null;
        try {
            addr = device.getAddress();
        } catch (Throwable ignored) {
        }
        long now = SystemClock.elapsedRealtime();
        if (addr != null) {
            Entry cached = CACHE.get(addr);
            if (cached != null && (now - cached.atMs) < TTL_MS) {
                return cached.uuids;
            }
        }
        ParcelUuid[] fresh = null;
        try {
            fresh = device.getUuids();
        } catch (Throwable ignored) {
        }
        if (addr != null && fresh != null && fresh.length > 0) {
            if (CACHE.size() > 64) {
                CACHE.clear();
            }
            CACHE.put(addr, new Entry(fresh, now));
        }
        return fresh;
    }
}
