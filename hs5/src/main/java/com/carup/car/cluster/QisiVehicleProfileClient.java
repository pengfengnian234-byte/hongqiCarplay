package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Read-only Qisi system-info client (module 14 ICarSystemInfoManager, ported from
 * reference implementation o22.java:1324-1332 + a13.java + gf.java:488-557).
 */
public final class QisiVehicleProfileClient {

    private static final String TAG = "CARUP-QISI-PROFILE";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String SYS_INFO_DESC = "ltd.qisi.adapterproxy.ICarSystemInfoManager";
    private static final int MODULE_SYSTEM_INFO = 14;
    static final long CACHE_TTL_MS = 30_000L;

    static final int[] SYSTEM_INFO_TXS = {2, 3, 4, 7, 5, 6, 8, 9, 10, 11, 12};
    private static final Set<String> SENTINEL_VALUES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("-0xffff", "-65535", "null", "NULL")));

    public static final class VehicleProfile {
        public final String vin;
        public final String brand;
        public final String model;
        public final String partNumber;
        public final String hardwareVersion;
        public final String softwareVersion;
        public final Map<Integer, String> rawFields;
        public final long timestampMs;

        public VehicleProfile(
                String vin,
                String brand,
                String model,
                String partNumber,
                String hardwareVersion,
                String softwareVersion,
                Map<Integer, String> rawFields,
                long timestampMs) {
            this.vin = vin;
            this.brand = brand;
            this.model = model;
            this.partNumber = partNumber;
            this.hardwareVersion = hardwareVersion;
            this.softwareVersion = softwareVersion;
            this.rawFields = rawFields == null
                    ? Collections.<Integer, String>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(rawFields));
            this.timestampMs = timestampMs;
        }

        public boolean hasAnyValue() {
            return (vin != null && !vin.isEmpty())
                    || (brand != null && !brand.isEmpty())
                    || (model != null && !model.isEmpty())
                    || (partNumber != null && !partNumber.isEmpty())
                    || (hardwareVersion != null && !hardwareVersion.isEmpty())
                    || (softwareVersion != null && !softwareVersion.isEmpty())
                    || !rawFields.isEmpty();
        }
    }

    private static final QisiVehicleProfileClient INSTANCE = new QisiVehicleProfileClient();

    public static QisiVehicleProfileClient get() {
        return INSTANCE;
    }

    private final Object lock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Context app;
    private boolean binding;
    private volatile IBinder sysInfoBinder;
    private IBinder lastBinder;
    private long nextRefreshAtMs;
    private VehicleProfile cachedProfile;
    private String lastError;
    private ExecutorService executor;

    QisiVehicleProfileClient() {
    }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder root) {
            ExecutorService exec;
            synchronized (lock) {
                exec = executor;
            }
            if (exec != null && !exec.isShutdown()) {
                exec.execute(() -> {
                    IBinder module = fetchModuleBinder(root);
                    synchronized (lock) {
                        sysInfoBinder = module;
                    }
                    if (module != null) {
                        refreshFromBinder(module, true, SystemClock.elapsedRealtime());
                    }
                });
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (lock) {
                sysInfoBinder = null;
            }
        }
    };

    public void start(Context context) {
        if (context == null) return;
        Context application = context.getApplicationContext();
        if (application == null) return;
        boolean needBind = false;
        synchronized (lock) {
            app = application;
            if (executor == null || executor.isShutdown()) {
                executor = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "carup-qisi-profile");
                    t.setDaemon(true);
                    return t;
                });
            }
            if (!binding) {
                binding = true;
                needBind = true;
            }
        }
        if (needBind) {
            try {
                boolean ok = application.bindService(
                        new Intent().setComponent(SERVICE), connection, Context.BIND_AUTO_CREATE);
                if (!ok) {
                    synchronized (lock) {
                        binding = false;
                    }
                }
            } catch (Throwable t) {
                synchronized (lock) {
                    binding = false;
                }
                Log.i(TAG, "Qisi profile bind skipped: " + t.getClass().getSimpleName());
            }
        }
    }

    public void stop() {
        final Context context;
        final ExecutorService exec;
        synchronized (lock) {
            context = app;
            app = null;
            binding = false;
            sysInfoBinder = null;
            lastBinder = null;
            nextRefreshAtMs = 0L;
            cachedProfile = null;
            lastError = null;
            exec = executor;
            executor = null;
        }
        if (exec != null) {
            exec.shutdownNow();
        }
        if (context != null) {
            mainHandler.post(() -> {
                try {
                    context.unbindService(connection);
                } catch (RuntimeException ignored) {
                }
            });
        }
    }

    public VehicleProfile cachedProfile() {
        synchronized (lock) {
            return cachedProfile;
        }
    }

    public String lastError() {
        synchronized (lock) {
            return lastError;
        }
    }

    public VehicleProfile refresh(boolean force) {
        return refreshFromBinder(sysInfoBinder, force, SystemClock.elapsedRealtime());
    }

    public VehicleProfile refreshFromBinder(IBinder binder, boolean force, long nowMs) {
        synchronized (lock) {
            if (lastBinder != binder) {
                lastBinder = binder;
                nextRefreshAtMs = 0L;
                cachedProfile = null;
                lastError = null;
            }
            if (!force && nowMs < nextRefreshAtMs) {
                return cachedProfile;
            }
            nextRefreshAtMs = nowMs + CACHE_TTL_MS;
            if (binder == null) {
                lastError = "vehicle.error.no_modules";
                return null;
            }
            try {
                Map<Integer, String> fields = new LinkedHashMap<>();
                for (int tx : SYSTEM_INFO_TXS) {
                    String val = readStringTx(binder, tx);
                    if (val != null) {
                        fields.put(tx, val);
                    }
                }
                String vin = fields.get(2);
                String brand = fields.get(3);
                String pdsn = fields.get(4);
                String vsn = fields.get(7);
                String hw = fields.get(5);
                String sw = fields.get(6);
                String carType = fields.get(8);
                String vehicleType = fields.get(9);
                String vehicleModel = fields.get(10);
                String model = vehicleModel != null ? vehicleModel
                        : (vehicleType != null ? vehicleType : carType);
                String partNumber = vsn != null ? vsn : pdsn;
                VehicleProfile profile = new VehicleProfile(
                        vin, brand, model, partNumber, hw, sw, fields, System.currentTimeMillis());
                if (profile.hasAnyValue()) {
                    cachedProfile = profile;
                    lastError = null;
                    return profile;
                }
                lastError = "vehicle.error.empty";
                return null;
            } catch (Throwable t) {
                Log.w(TAG, "OEM vehicle profile read failed: " + t.getClass().getSimpleName());
                lastError = "vehicle.error.read_failed:" + t.getClass().getSimpleName();
                return null;
            }
        }
    }

    static String sanitizeField(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || SENTINEL_VALUES.contains(trimmed)) {
            return null;
        }
        return trimmed;
    }

    private static IBinder fetchModuleBinder(IBinder root) {
        if (root == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESC);
            data.writeInt(MODULE_SYSTEM_INFO);
            if (!root.transact(1, data, reply, 0)) {
                return null;
            }
            reply.readException();
            IBinder binder = reply.readStrongBinder();
            if (binder != null && SYS_INFO_DESC.equals(binder.getInterfaceDescriptor())) {
                return binder;
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String readStringTx(IBinder binder, int tx) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_INFO_DESC);
            if (!binder.transact(tx, data, reply, 0)) {
                return null;
            }
            reply.readException();
            return sanitizeField(reply.readString());
        } catch (Throwable ignored) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
