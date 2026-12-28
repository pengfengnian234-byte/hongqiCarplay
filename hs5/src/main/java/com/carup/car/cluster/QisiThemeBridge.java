package com.carup.car.cluster;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Qisi cluster theme sync for HS5 3092/3090.
 *
 * Modules (IVehicleRemoteClienter.queryBinder):
 *   51 ICarConfigManager          transaction 15 getSkinList() -> String[]
 *   13 ICarSystemControlManager   transaction 34 getSystemTheme() -> int
 *   53 ICarClusterUpdateManager   transaction 4  getSystemThemeToInt(String) -> int
 *                                 transaction 2  changeClusterTheme(String) -> void
 *
 * The cluster skin whose mapped system-theme id equals the current system theme
 * is selected on CarPlay start. No skin is changed when no exact match exists.
 */
public final class QisiThemeBridge {
    private static final String TAG = "CARUP-QISI-THEME";
    private static final ComponentName SERVICE = new ComponentName(
            "ltd.qisi.adapterservice", "ltd.qisi.adapterservice.QISIAdapterService");
    private static final String ROOT_DESC = "ltd.qisi.adapterproxy.IVehicleRemoteClienter";
    private static final String CONFIG_DESC = "ltd.qisi.adapterproxy.ICarConfigManager";
    private static final String SYSTEM_DESC = "ltd.qisi.adapterproxy.ICarSystemControlManager";
    private static final String CLUSTER_DESC = "ltd.qisi.adapterproxy.ICarClusterUpdateManager";
    private static final int MODULE_CONFIG = 51;
    private static final int MODULE_SYSTEM = 13;
    private static final int MODULE_CLUSTER = 53;

    private static final int TRANSACT_GET_SKINS = 15;
    private static final int TRANSACT_GET_SYSTEM_THEME = 34;
    private static final int TRANSACT_GET_SYSTEM_THEME_INT = 4;
    private static final int TRANSACT_CHANGE_CLUSTER_THEME = 2;

    /** 手动选肤持久化：存在则自动 sync 时优先于系统主题匹配。 */
    private static final String PREFS = "carup_qisi_theme";
    private static final String KEY_MANUAL_SKIN = "manual_skin";

    /** 皮肤探测结果（供诊断页列表使用）。 */
    public static final class Skin {
        public final String name;
        public final int mappedTheme;
        public final boolean current;

        Skin(String name, int mappedTheme, boolean current) {
            this.name = name;
            this.mappedTheme = mappedTheme;
            this.current = current;
        }
    }

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder root;
    private static volatile IBinder config;
    private static volatile IBinder system;
    private static volatile IBinder cluster;
    private static boolean binding;
    private static Context app;
    private static volatile boolean synced;
    private static volatile ServiceConnection connection;

    private QisiThemeBridge() {
    }

    public static void start(Context context) {
        if (context == null) return;
        final Context application = context.getApplicationContext();
        if (application == null) return;
        synchronized (LOCK) {
            app = application;
        }
        new Thread("CarUp-QisiTheme") {
            @Override
            public void run() {
                sync(application);
            }
        }.start();
    }

    public static void stop() {
        final Context context;
        final ServiceConnection active;
        synchronized (LOCK) {
            context = app;
            active = connection;
            app = null;
            connection = null;
            root = null;
            config = null;
            system = null;
            cluster = null;
            binding = false;
            synced = false;
        }
        if (context == null || active == null) return;
        MAIN.post(() -> {
            try {
                context.unbindService(active);
            } catch (RuntimeException ignored) {
            }
        });
    }

    private static void sync(Context context) {
        synchronized (LOCK) {
            if (synced) return;
            synced = true;
        }
        CountDownLatch latch = new CountDownLatch(1);
        Connection active = new Connection(latch);
        synchronized (LOCK) {
            connection = active;
        }
        boolean bound = false;
        try {
            bound = context.bindService(new Intent().setComponent(SERVICE),
                    active, Context.BIND_AUTO_CREATE);
            if (!bound) {
                Log.i(TAG, "Qisi service not available");
                return;
            }
            if (!latch.await(3, TimeUnit.SECONDS)) {
                Log.i(TAG, "Qisi bind timeout");
                return;
            }
            IBinder configModule;
            IBinder systemModule;
            IBinder clusterModule;
            synchronized (LOCK) {
                configModule = config;
                systemModule = system;
                clusterModule = cluster;
            }
            if (configModule == null || systemModule == null || clusterModule == null) {
                Log.i(TAG, "Qisi theme modules unavailable");
                return;
            }
            String[] skins = readStringArray(configModule, CONFIG_DESC, TRANSACT_GET_SKINS);
            int systemTheme = readInt(systemModule, SYSTEM_DESC, TRANSACT_GET_SYSTEM_THEME);
            if (skins == null || skins.length == 0 || systemTheme < 0) {
                Log.i(TAG, "theme sync skipped skins="
                        + (skins == null ? -1 : skins.length) + " system=" + systemTheme);
                return;
            }
            // 用户手动选肤优先（诊断页写入）；皮肤已不在列表则回退自动匹配
            String manual = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_MANUAL_SKIN, null);
            if (manual != null) {
                boolean installed = false;
                for (String skin : skins) {
                    if (manual.equals(skin)) { installed = true; break; }
                }
                if (installed) {
                    boolean changed = changeTheme(clusterModule, manual);
                    Log.i(TAG, "manual cluster theme applied skin=" + manual
                            + " ok=" + changed);
                    return;
                }
                Log.i(TAG, "manual skin " + manual
                        + " not installed, fallback to system-theme match");
            }
            String match = null;
            for (String skin : skins) {
                if (skin == null || skin.isEmpty()) continue;
                int mapped = readIntString(clusterModule, CLUSTER_DESC,
                        TRANSACT_GET_SYSTEM_THEME_INT, skin);
                Log.i(TAG, "skin=" + skin + " mappedTheme=" + mapped
                        + " systemTheme=" + systemTheme);
                if (mapped == systemTheme && match == null) {
                    match = skin;
                }
            }
            if (match == null) {
                Log.i(TAG, "no cluster skin matches system theme " + systemTheme);
                return;
            }
            boolean changed = changeTheme(clusterModule, match);
            Log.i(TAG, "cluster theme applied skin=" + match
                    + " systemTheme=" + systemTheme + " ok=" + changed);
        } catch (Throwable failure) {
            Log.w(TAG, "theme sync failed", failure);
        } finally {
            if (bound) {
                try {
                    context.unbindService(active);
                } catch (Throwable ignored) {
                }
            }
            synchronized (LOCK) {
                if (connection == active) connection = null;
                config = null;
                system = null;
                cluster = null;
            }
        }
    }

    /**
     * 按需探测车机已安装皮肤（诊断页调用，须在工作线程）。
     * @return 皮肤列表；null=Qisi 服务不可用/模块缺失；空列表=服务在线但无皮肤
     */
    public static java.util.List<Skin> probeSkins(Context context) {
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
        boolean bound = false;
        try {
            bound = context.bindService(new Intent().setComponent(SERVICE),
                    conn, Context.BIND_AUTO_CREATE);
            if (!bound || !latch.await(3, TimeUnit.SECONDS) || holder[0] == null) {
                Log.i(TAG, "probe: qisi service unavailable");
                return null;
            }
            IBinder cfg = module(holder[0], MODULE_CONFIG, CONFIG_DESC);
            IBinder sys = module(holder[0], MODULE_SYSTEM, SYSTEM_DESC);
            IBinder clu = module(holder[0], MODULE_CLUSTER, CLUSTER_DESC);
            if (cfg == null || sys == null || clu == null) {
                Log.i(TAG, "probe: theme modules unavailable");
                return null;
            }
            String[] skins = readStringArray(cfg, CONFIG_DESC, TRANSACT_GET_SKINS);
            int systemTheme = readInt(sys, SYSTEM_DESC, TRANSACT_GET_SYSTEM_THEME);
            String manual = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_MANUAL_SKIN, null);
            java.util.List<Skin> out = new java.util.ArrayList<>();
            if (skins != null) {
                for (String skin : skins) {
                    if (skin == null || skin.isEmpty()) continue;
                    int mapped = readIntString(clu, CLUSTER_DESC,
                            TRANSACT_GET_SYSTEM_THEME_INT, skin);
                    boolean current = manual != null
                            ? manual.equals(skin) : mapped == systemTheme;
                    out.add(new Skin(skin, mapped, current));
                }
            }
            Log.i(TAG, "probe skins=" + out.size() + " systemTheme=" + systemTheme
                    + " manual=" + manual);
            return out;
        } catch (Throwable failure) {
            Log.w(TAG, "probe failed", failure);
            return null;
        } finally {
            if (bound) {
                try { context.unbindService(conn); } catch (RuntimeException ignored) { }
            }
        }
    }

    /**
     * 按需切换仪表皮肤（诊断页调用，须在工作线程）。
     * @param name 皮肤名；null/空=清除手动选择并立即按系统主题自动匹配
     * @return 面向用户的结果文案
     */
    public static String applySkin(Context context, String name) {
        final Context app = context.getApplicationContext();
        if (name == null || name.isEmpty()) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_MANUAL_SKIN).apply();
            synced = false; // 允许自动 sync 重跑
            sync(app);
            Log.i(TAG, "manual skin cleared; auto sync re-triggered");
            return "已恢复自动跟随系统主题";
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final IBinder[] holder = new IBinder[1];
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName n, IBinder service) {
                holder[0] = service;
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName n) {
            }
        };
        boolean bound = false;
        try {
            bound = app.bindService(new Intent().setComponent(SERVICE),
                    conn, Context.BIND_AUTO_CREATE);
            if (!bound || !latch.await(3, TimeUnit.SECONDS) || holder[0] == null) {
                return "Qisi 服务不可用，切换失败：" + name;
            }
            IBinder clu = module(holder[0], MODULE_CLUSTER, CLUSTER_DESC);
            if (clu == null) {
                return "仪表主题模块（53）缺失，切换失败";
            }
            boolean ok = changeTheme(clu, name);
            if (ok) {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString(KEY_MANUAL_SKIN, name).apply();
            }
            Log.i(TAG, "manual changeClusterTheme skin=" + name + " ok=" + ok);
            return ok ? "已切换仪表皮肤：" + name : "车机拒绝切换：" + name;
        } catch (Throwable failure) {
            Log.w(TAG, "applySkin failed", failure);
            return "切换异常：" + failure.getClass().getSimpleName();
        } finally {
            if (bound) {
                try { app.unbindService(conn); } catch (RuntimeException ignored) { }
            }
        }
    }

    private static String[] readStringArray(IBinder binder, String desc, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(desc);
            if (!binder.transact(code, data, reply, 0)) return null;
            reply.readException();
            return reply.createStringArray();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int readInt(IBinder binder, String desc, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(desc);
            if (!binder.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int readIntString(IBinder binder, String desc, int code,
                                     String value) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(desc);
            data.writeString(value);
            if (!binder.transact(code, data, reply, 0)) return -1;
            reply.readException();
            return reply.dataAvail() >= 4 ? reply.readInt() : -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean changeTheme(IBinder binder, String skin) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(CLUSTER_DESC);
            data.writeString(skin);
            boolean handled = binder.transact(TRANSACT_CHANGE_CLUSTER_THEME, data, reply, 0);
            if (!handled) return false;
            reply.readException();
            return true;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static final class Connection implements ServiceConnection {
        private final CountDownLatch latch;

        Connection(CountDownLatch latch) {
            this.latch = latch;
        }

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            Log.i(TAG, "Qisi service connected: " + name);
            IBinder cfg = module(service, MODULE_CONFIG, CONFIG_DESC);
            IBinder sys = module(service, MODULE_SYSTEM, SYSTEM_DESC);
            IBinder clu = module(service, MODULE_CLUSTER, CLUSTER_DESC);
            synchronized (LOCK) {
                binding = false;
                root = service;
                config = cfg;
                system = sys;
                cluster = clu;
            }
            latch.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            Log.i(TAG, "Qisi service disconnected: " + name);
            synchronized (LOCK) {
                binding = false;
                root = null;
                config = null;
                system = null;
                cluster = null;
            }
        }
    }

    private static IBinder module(IBinder rootBinder, int moduleId, String expected) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ROOT_DESC);
            data.writeInt(moduleId);
            if (!rootBinder.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder module = reply.readStrongBinder();
            if (module == null) return null;
            String desc = module.getInterfaceDescriptor();
            if (!expected.equals(desc)) {
                Log.i(TAG, "module " + moduleId + " descriptor mismatch: " + desc);
                return null;
            }
            return module;
        } catch (Throwable failure) {
            Log.w(TAG, "module " + moduleId + " query failed: "
                    + failure.getClass().getSimpleName());
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
