package com.carup.car.wireless;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * read the Qisi (PATEO) hotspot configuration on Qisi platforms.
 *
 * Chain (from AutPlay 1.0.6):
 *   bind ltd.qisi.adapterservice/.QISIAdapterService   -> IVehicleRemoteClienter
 *   IVehicleRemoteClienter  transact(1, moduleId)      -> module binder
 *   ICarEOLManager          transact(4)                -> part number (String)
 *   ICarNetWorkManager      transact(23)               -> SSID (String)
 *   ICarNetWorkManager      transact(25)               -> passphrase (String)
 *   ICarNetWorkManager      transact(18)               -> AP ready (int 0/1)
 *
 * closeAP (tx7) 路径已整体移除——closeHotspot() 全库零调用者，
 * 正常 CarUp Ultra 流程不存在任何关闭原车热点的入口。
 *
 * Only the existing hotspot is read/updated; no WifiManager, no root, no new permissions.
 */
public final class QisiHotspotClient {
    private static final String TAG = "CarUpQisi";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESCRIPTOR = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String EOL_DESCRIPTOR = "ltd.qisi.adapterproxy.ICarEOLManager";
    private static final String NET_DESCRIPTOR = "ltd.qisi.adapterproxy.ICarNetWorkManager";
    private static final int MODULE_EOL = 31;
    private static final int MODULE_NET = 9;
    private static final String PREFS = "xcertplay_airplay"; // 原版 AirPlayPersistence 读这个文件（旧值 diplay 是 v134 bug）
    private static final String KEY_SSID = "manual_hotspot_ssid";
    private static final String KEY_PASSPHRASE = "manual_hotspot_passphrase";
    /** ICarNetWorkManager transaction codes confirmed from QisiAdapterService Stub.Proxy disassembly. */
    private static final int TRANSACTION_OPEN_AP = 6;

    private static boolean checked;

    private QisiHotspotClient() {
    }

    /** Called once per process, from DiPlayActivity.onResume. */
    public static void refreshOnce(final Context context) {
        if (context == null) return;
        synchronized (QisiHotspotClient.class) {
            if (checked) return;
            checked = true;
        }
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    refresh(app);
                } catch (Throwable t) {
                    Log.w(TAG, "Qisi refresh failed", t);
                }
            }
        }, "CarUpQisi").start();
    }

    /** Fast package-level probe; does not bind or touch the hotspot. */
    public static boolean isQisiServiceAvailable(Context context) {
        if (context == null) return false;
        try {
            return context.getPackageManager().resolveService(
                    new Intent().setComponent(SERVICE), 0) != null;
        } catch (Throwable failure) {
            return false;
        }
    }

    /** Opens the Qisi T-BOX AP if needed and refreshes saved credentials. */
    public static void ensureOpen(final Context context) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        if (app == null) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    refresh(app);
                } catch (Throwable t) {
                    Log.w(TAG, "Qisi ensureOpen failed", t);
                }
            }
        }, "CarUpQisiOpen").start();
    }

    private static void refresh(Context context) {
        final CountDownLatch latch = new CountDownLatch(1);
        final IBinder[] holder = new IBinder[1];
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                holder[0] = service;
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
            }
        };
        Intent intent = new Intent("android.intent.action.MAIN").setComponent(SERVICE);
        boolean bound = false;
        try {
            bound = context.bindService(intent, conn, Context.BIND_AUTO_CREATE);
            if (!bound) {
                Log.i(TAG, "Qisi service not available");
                return;
            }
            if (!latch.await(3, TimeUnit.SECONDS)) {
                Log.i(TAG, "Qisi bind timeout");
                return;
            }
            IBinder root = holder[0];
            if (root == null) {
                Log.i(TAG, "Qisi binder null");
                return;
            }
            String rootDesc = root.getInterfaceDescriptor();
            if (!ROOT_DESCRIPTOR.equals(rootDesc)) {
                Log.i(TAG, "Qisi root descriptor mismatch: " + rootDesc);
                return;
            }
            IBinder eol = module(root, MODULE_EOL, EOL_DESCRIPTOR);
            IBinder net = module(root, MODULE_NET, NET_DESCRIPTOR);
            boolean supported = false;
            if (eol != null) {
                String part = readString(eol, EOL_DESCRIPTOR, 4);
                supported = isSupportedPart(part);
                Log.i(TAG, "Qisi part number=" + part + " supported=" + supported);
            }
            if (net == null) {
                Log.i(TAG, "Qisi network module unavailable");
                return;
            }
            boolean ready = waitReady(net, NET_DESCRIPTOR, 18, 20, 250L);
            if (!supported) {
                Log.i(TAG, "Qisi part not in DD4/DD5 whitelist; credentials not applied");
                return;
            }
            if (!ready) {
                // hotspot is off; ask Qisi to open it (transaction 6 = openAP).
                boolean opened = callInt(net, NET_DESCRIPTOR, TRANSACTION_OPEN_AP);
                Log.i(TAG, "Qisi openAP result=" + opened);
                if (opened) {
                    ready = waitReady(net, NET_DESCRIPTOR, 18, 30, 500L);
                }
            }
            String ssid = readString(net, NET_DESCRIPTOR, 23);
            String passphrase = readString(net, NET_DESCRIPTOR, 25);
            Log.i(TAG, "Qisi hotspot ready=" + ready + " ssid=" + ssid
                    + " passphraseLen=" + (passphrase == null ? -1 : passphrase.length()));
            if (ready && ssid != null && !ssid.isEmpty()
                    && passphrase != null && !passphrase.isEmpty()) {
                SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
                String oldSsid = prefs.getString(KEY_SSID, null);
                String oldPass = prefs.getString(KEY_PASSPHRASE, null);
                if (!ssid.equals(oldSsid) || !passphrase.equals(oldPass)) {
                    prefs.edit()
                            .putString(KEY_SSID, ssid)
                            .putString(KEY_PASSPHRASE, passphrase)
                            .apply();
                    Log.i(TAG, "Qisi hotspot credentials updated into preferences");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Qisi read failed", t);
        } finally {
            if (bound) {
                try {
                    context.unbindService(conn);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static IBinder module(IBinder root, int moduleId, String expected) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESCRIPTOR);
            data.writeInt(moduleId);
            if (!root.transact(1, data, reply, 0)) {
                throw new IllegalStateException("Qisi module transaction rejected");
            }
            reply.readException();
            IBinder binder = reply.readStrongBinder();
            if (binder == null) return null;
            String desc = binder.getInterfaceDescriptor();
            if (!expected.equals(desc)) {
                Log.i(TAG, "Qisi module descriptor mismatch: " + desc);
                return null;
            }
            return binder;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String readString(IBinder binder, String descriptor, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            if (!binder.transact(code, data, reply, 0)) {
                throw new IllegalStateException("Qisi transaction " + code + " rejected");
            }
            reply.readException();
            return reply.readString();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean readBool(IBinder binder, String descriptor, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            if (!binder.transact(code, data, reply, 0)) {
                throw new IllegalStateException("Qisi transaction " + code + " rejected");
            }
            reply.readException();
            return reply.readInt() == 1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean callInt(IBinder binder, String descriptor, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            if (!binder.transact(code, data, reply, 0)) {
                throw new IllegalStateException("Qisi transaction " + code + " rejected");
            }
            reply.readException();
            return reply.readInt() == 1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean isSupportedPart(String part) {
        if (part == null) return false;
        String normalized = part.replaceAll("[^A-Za-z0-9]", "");
        return normalized.startsWith("7901010DD4") || normalized.startsWith("7901010DD5");
    }

    private static boolean waitReady(IBinder binder, String descriptor, int code,
                                     int attempts, long intervalMs) throws Exception {
        for (int i = 0; i < attempts; i++) {
            if (readBool(binder, descriptor, code)) return true;
            if (i + 1 < attempts) Thread.sleep(intervalMs);
        }
        return false;
    }
}
