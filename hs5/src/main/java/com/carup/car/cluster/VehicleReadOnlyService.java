package com.carup.car.cluster;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.StatFs;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.ultra.VehicleDataHub;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Read-only vehicle telemetry diagnostic logger service (aligns with reference implementation VehicleReadOnlyService / P0.java / Q0.java):
 *  - 5-second CSV telemetry logs (max 8 files / 14 MB, 2 MB single-file auto-rotation, fsync, 128 MB low-storage guard)
 *  - Full 40+ read-only HQVehicleService signals (windows, sunroof, sunshade, seatbelts, tires, warnings, HVAC, seats)
 *  - Up to 20 event snapshots on ignition/door/warning transitions (max 2 MB, 60s warning throttle)
 *  - Ignition ON->OFF open door/window/sunroof/trunk reminder notification (ID 31015) with real windows + sunroof state
 */
public final class VehicleReadOnlyService extends Service {

    private static final String TAG = "CARUP-VEH-RO";
    public static final String PREFS = "vehicle_read_only";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_LATEST_FILE = "latest_file";
    private static final String CHANNEL = "carup_vehicle_ro";
    private static final int NOTIF_ID = 31014; // 参照实现 VehicleReadOnlyService：前台通知 31014
    private static final int REMINDER_NOTIF_ID = 31015;
    private static final long SAMPLE_INTERVAL_MS = 5000L;
    /** HQVehicleService 绑定失败 / 断开后的重试间隔，同时也是两次绑定尝试的最小间隔：
     *  参照实现 RunnableC0024m「车辆只读连接暂时失败：…；10秒后重试」后 Thread.sleep(10000L)。采样间隔仍是 5 秒（参照实现 sleep(5000L)）。 */
    static final long HQ_BIND_RETRY_MS = 10_000L;
    private static final int MAX_CSV_FILES = 8;
    private static final long MAX_SINGLE_CSV_BYTES = 2L * 1024L * 1024L;
    private static final long MAX_CSV_TOTAL_BYTES = 14L * 1024L * 1024L;
    private static final int MAX_EVENT_FILES = 20;
    private static final long MAX_EVENT_TOTAL_BYTES = 2L * 1024L * 1024L;
    private static final long MIN_FREE_BYTES = 128L * 1024L * 1024L;
    private static final long WARN_EVENT_THROTTLE_MS = 60_000L;

    private static final String HQ_PKG = "com.faw.hqzl3.hqvehicleservice";
    private static final String HQ_CLS = "com.faw.hqzl3.hqvehicleservice.HQVehicleService";
    private static final String HQ_DESC = "com.faw.hqzl3.hqvehicleproxy.IVehicleRemoteClienter";
    private static final int[] DOOR_MASKS = {1, 4, 16, 64};

    public static final class FullSnapshot {
        public long ts;
        public int ign = Integer.MIN_VALUE;
        public int gear = Integer.MIN_VALUE;
        public int speed = Integer.MIN_VALUE;
        public int batt = Integer.MIN_VALUE;
        public int range = Integer.MIN_VALUE;
        public int remBatt = Integer.MIN_VALUE;
        public int odo = Integer.MIN_VALUE;
        public int fuel = Integer.MIN_VALUE;
        public float avgFuel = Float.NaN;
        public int trunk = Integer.MIN_VALUE;
        public int sunroof = Integer.MIN_VALUE;
        public int sunshade = Integer.MIN_VALUE;
        public int pm25 = Integer.MIN_VALUE;
        public int acOn = Integer.MIN_VALUE;
        public float acTemp = Float.NaN;
        public int acFan = Integer.MIN_VALUE;
        public int acMode = Integer.MIN_VALUE;
        public int rearDefrost = Integer.MIN_VALUE;
        public int ambBrightness = Integer.MIN_VALUE;
        public int ambColor = Integer.MIN_VALUE;
        public int ambRhythm = Integer.MIN_VALUE;
        public int wheelHeat = Integer.MIN_VALUE;
        public int envSound = Integer.MIN_VALUE;
        public int warnBms = Integer.MIN_VALUE;
        public int warnFcw = Integer.MIN_VALUE;
        public int warnAeb = Integer.MIN_VALUE;
        public int warnBrake = Integer.MIN_VALUE;
        public int warnDsm = Integer.MIN_VALUE;
        public int warnFatigue = Integer.MIN_VALUE;
        public int warnBsd = Integer.MIN_VALUE;
        public int warnLdw = Integer.MIN_VALUE;
        public final int[] doors = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        public final int[] belts = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        public final int[] tireStatus = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        public final float[] tirePressure = {Float.NaN, Float.NaN, Float.NaN, Float.NaN};
        public final int[] windows = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        public final int[] seatHeat = {Integer.MIN_VALUE, Integer.MIN_VALUE};
        public final int[] seatVent = {Integer.MIN_VALUE, Integer.MIN_VALUE};
        public final int[] seatMassage = {Integer.MIN_VALUE, Integer.MIN_VALUE};
        public boolean hqConnected;
    }

    private static volatile FullSnapshot latestFullSnapshot;
    private static volatile Hs5VehicleReadOnlyClient.ReadOnlySnapshot latestReadOnlySnapshot;

    public static Hs5VehicleReadOnlyClient.ReadOnlySnapshot getLatestSnapshot() {
        return latestReadOnlySnapshot;
    }

    public static Hs5VehicleReadOnlyClient.ReadOnlySnapshot readSnapshotOnce(Context ctx) {
        Hs5VehicleReadOnlyClient.ReadOnlySnapshot live = latestReadOnlySnapshot;
        if (live != null && live.fromHqBinder && (System.currentTimeMillis() - live.timestampMs) < 3000L) {
            return live;
        }
        Hs5VehicleReadOnlyClient.ReadOnlySnapshot fresh = Hs5VehicleReadOnlyClient.readSnapshotOnce(ctx);
        latestReadOnlySnapshot = fresh;
        return fresh;
    }

    public static File exportEventSnapshotNow(Context ctx, Hs5VehicleReadOnlyClient.ReadOnlySnapshot snap) {
        if (ctx == null || snap == null) return null;
        try {
            File dir = ctx.getExternalFilesDir("vehicle-readonly");
            if (dir == null) {
                dir = new File(ctx.getFilesDir(), "vehicle-readonly");
            }
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            if (!hasEnoughStorage(dir)) return null;
            pruneFiles(dir, ".evt.txt", MAX_EVENT_FILES - 1, MAX_EVENT_TOTAL_BYTES);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            File f = new File(dir, "event-" + stamp + "-MANUAL.evt.txt");
            try (FileOutputStream efos = new FileOutputStream(f, false)) {
                String content = "HS5 车辆事件快照（只读原始值）\n\n"
                        + snap.formatSummary() + "\n\n"
                        + snap.formatComfortDetail() + "\n";
                efos.write(content.getBytes(StandardCharsets.UTF_8));
                efos.flush();
                efos.getFD().sync();
            }
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private HandlerThread workerThread;
    private Handler workerHandler;
    private FileOutputStream csvStream;
    private File currentFile;
    private volatile IBinder hqBinder;
    private boolean hqBound;
    private long lastHqBindAttemptMs = 0L;
    private int lastIgnition = -1;
    private String lastDoorSignature = "";
    private String lastWarningSignature = "";
    private long lastWarningEventMs = 0L;

    private final ServiceConnection hqConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            hqBinder = service;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            hqBinder = null;
            scheduleHqBindRetry();
        }

        @Override
        public void onBindingDied(ComponentName name) {
            hqBinder = null;
            scheduleHqBindRetry();
        }
    };

    private final Runnable hqBindRetryTask = this::ensureHqBound;

    private final Runnable sampleTask = new Runnable() {
        @Override
        public void run() {
            recordSample();
            Handler h = workerHandler;
            if (h != null) {
                h.postDelayed(this, SAMPLE_INTERVAL_MS);
            }
        }
    };

    public static String formatOpenItemsReminder(int[] windows, int sunroof, int trunk, int[] doors) {
        List<String> open = new ArrayList<>();
        String[] doorNames = {"左前门", "右前门", "左后门", "右后门"};
        if (doors != null) {
            for (int i = 0; i < Math.min(doors.length, doorNames.length); i++) {
                if (doors[i] > 0) open.add(doorNames[i]);
            }
        }
        String[] winNames = {"左前窗", "右前窗", "左后窗", "右后窗"};
        if (windows != null) {
            for (int i = 0; i < Math.min(windows.length, winNames.length); i++) {
                if (windows[i] > 0) open.add(winNames[i]);
            }
        }
        if (trunk > 0) open.add("后备箱");
        if (sunroof > 0) open.add("天窗");
        return String.join("、", open);
    }

    private static String fmtInt(int v) {
        return (v == Integer.MIN_VALUE || v <= -65000) ? "N/A" : String.valueOf(v);
    }

    private static String fmtFloat(float f) {
        return (Float.isNaN(f) || f <= -65000f) ? "N/A" : String.format(Locale.US, "%.1f", f);
    }

    private static String fmtZonesInt(int[] arr) {
        String[] names = {"左前", "右前", "左后", "右后"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(4, arr.length); i++) {
            if (i > 0) sb.append(" ");
            sb.append(names[i]).append("=").append(fmtInt(arr[i]));
        }
        return sb.toString();
    }

    public static String formatLiveComfortSnapshot() {
        FullSnapshot fs = latestFullSnapshot;
        if (fs != null && fs.hqConnected) {
            String open = formatOpenItemsReminder(
                    normalizeWindowOpenFlags(fs.windows),
                    fs.sunroof > 1 ? fs.sunroof : 0,
                    fs.trunk > 0 ? fs.trunk : 0,
                    normalizePositive(fs.doors));
            return String.format(
                    Locale.US,
                    "IGN=%s · 挡位=%s · 车速=%s km/h\n"
                            + "油量=%s%% · 续航=%s km · 总里程=%s km · 平均油耗=%s\n"
                            + "四窗: %s · 天窗=%s · 遮阳帘=%s\n"
                            + "空调=%s · 温度=%s℃ · 风量=%s · 模式=%s · PM2.5=%s\n"
                            + "座椅加热(L/R)=%s/%s · 通风=%s/%s · 方向盘加热=%s\n"
                            + "氛围灯=%s/%s · 音乐律动=%s · 警示 BMS=%s FCW=%s AEB=%s\n"
                            + "门窗未关项：%s",
                    fmtInt(fs.ign), fmtInt(fs.gear), fmtInt(fs.speed),
                    fmtInt(fs.fuel), fmtInt(fs.range), fmtInt(fs.odo), fmtFloat(fs.avgFuel),
                    fmtZonesInt(fs.windows), fmtInt(fs.sunroof), fmtInt(fs.sunshade),
                    fmtInt(fs.acOn), fmtFloat(fs.acTemp), fmtInt(fs.acFan), fmtInt(fs.acMode), fmtInt(fs.pm25),
                    fmtInt(fs.seatHeat[0]), fmtInt(fs.seatHeat[1]),
                    fmtInt(fs.seatVent[0]), fmtInt(fs.seatVent[1]),
                    fmtInt(fs.wheelHeat),
                    fmtInt(fs.ambColor), fmtInt(fs.ambBrightness), fmtInt(fs.ambRhythm),
                    fmtInt(fs.warnBms), fmtInt(fs.warnFcw), fmtInt(fs.warnAeb),
                    open.isEmpty() ? "全部关闭" : open);
        }
        VehicleDataHub.Snapshot s = VehicleDataHub.get().snapshot();
        if (s == null) {
            return "暂未收到实时车辆信号（请先在车机环境运行或启动数据通道）";
        }
        int[] windows = fs != null ? normalizeWindowOpenFlags(fs.windows) : null;
        int sunroof = fs != null && fs.sunroof > 1 ? fs.sunroof : 0;
        String openItems = formatOpenItemsReminder(
                windows, sunroof, s.trunk ? 1 : 0,
                new int[]{s.doorFL ? 1 : 0, s.doorFR ? 1 : 0, s.doorRL ? 1 : 0, s.doorRR ? 1 : 0});
        return String.format(
                Locale.US,
                "在线状态：%s · 挡位：%s · 车速：%d km/h · 转速：%d rpm\n"
                        + "点火：%d · 油量：%.1f%% · 续航：%d km · 里程：%d km\n"
                        + "水温：%.1f℃ · 夜间模式：%s · 前舱盖：%s\n"
                        + "胎压(kPa)：左前 %.0f / 右前 %.0f / 左后 %.0f / 右后 %.0f\n"
                        + "车门/窗/天窗/尾门未关项：%s",
                s.live ? "已连接" : "离线",
                s.gearText(), s.speed, s.rpm, s.ignition,
                Float.isNaN(s.fuelPct) ? 0f : s.fuelPct, s.rangeKm, s.mileageKm,
                Float.isNaN(s.coolantC) ? 0f : s.coolantC,
                s.nightMode ? "夜" : "昼",
                s.hood ? "开启" : "关闭",
                s.tireFL, s.tireFR, s.tireRL, s.tireRR,
                openItems.isEmpty() ? "全部关闭" : openItems);
    }

    private static int[] normalizeWindowOpenFlags(int[] raw) {
        if (raw == null) return null;
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            out[i] = (raw[i] > 1 && raw[i] < 65000) ? raw[i] : 0;
        }
        return out;
    }

    private static int[] normalizePositive(int[] raw) {
        if (raw == null) return null;
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            out[i] = (raw[i] > 0 && raw[i] < 65000) ? raw[i] : 0;
        }
        return out;
    }

    public static void setEnabled(Context ctx, boolean on) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_ENABLED, on).apply();
        Intent i = new Intent(app, VehicleReadOnlyService.class);
        if (on) {
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    app.startForegroundService(i);
                } else {
                    app.startService(i);
                }
            } catch (Throwable t) {
                try {
                    app.startService(i);
                } catch (Throwable ignored) {
                }
            }
        } else {
            try {
                app.stopService(i);
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, 0)
                .getBoolean(KEY_ENABLED, false);
    }

    public static String latestFileName(Context ctx) {
        if (ctx == null) return "";
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, 0)
                .getString(KEY_LATEST_FILE, "");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean ensureForegroundNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL, "原车信号只读记录", NotificationManager.IMPORTANCE_LOW));
            }
            Notification notif = (Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL)
                    : new Notification.Builder(this))
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentTitle("原车信号只读记录")
                    .setContentText("正在后台只读采样车辆状态用于诊断")
                    .setOngoing(true)
                    .build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "startForeground skipped: " + t.getClass().getSimpleName());
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!ensureForegroundNotification()) {
            stopSelf();
            return;
        }
        workerThread = new HandlerThread("CarUp-VehicleReadOnly");
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());
        ensureHqBound();
        workerHandler.postDelayed(sampleTask, 1000L);
        Log.i(TAG, "VehicleReadOnlyService started");
    }

    private void ensureHqBound() {
        IBinder b = hqBinder;
        if (b != null && b.isBinderAlive()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!hqBindAttemptAllowed(now, lastHqBindAttemptMs)) {
            return;
        }
        lastHqBindAttemptMs = now;
        if (hqBound) {
            try { unbindService(hqConn); } catch (Throwable ignored) {}
            hqBound = false;
        }
        boolean ok = false;
        try {
            Intent i = new Intent(HQ_CLS).setComponent(new ComponentName(HQ_PKG, HQ_CLS));
            ok = bindService(i, hqConn, Context.BIND_AUTO_CREATE);
            hqBound = ok;
        } catch (Throwable ignored) {
            hqBound = false;
        }
        if (!ok) {
            scheduleHqBindRetry();
        }
    }

    /** 两次绑定尝试的最小间隔 = 重试间隔（参照实现 10 秒重试一次）；0 表示尚未尝试过。 */
    static boolean hqBindAttemptAllowed(long nowMs, long lastAttemptMs) {
        return lastAttemptMs == 0L || (nowMs - lastAttemptMs) >= HQ_BIND_RETRY_MS;
    }

    private void scheduleHqBindRetry() {
        Handler h = workerHandler;
        if (h != null) {
            h.removeCallbacks(hqBindRetryTask);
            h.postDelayed(hqBindRetryTask, HQ_BIND_RETRY_MS);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!ensureForegroundNotification()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // Reference implementation cluster VehicleReadOnlyService.java:149-169 returns 2 (START_NOT_STICKY) on
        // every path (disabled / gated / enabled); the read-only service is never auto-restarted.
        if (!isEnabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (workerHandler != null) {
            workerHandler.removeCallbacksAndMessages(null);
            workerHandler = null;
        }
        if (workerThread != null) {
            try {
                workerThread.quitSafely();
            } catch (Throwable ignored) {
            }
            workerThread = null;
        }
        if (hqBound) {
            try { unbindService(hqConn); } catch (Throwable ignored) {}
            hqBound = false;
        }
        hqBinder = null;
        closeWriter();
        super.onDestroy();
    }

    private File resolveOutputDir() {
        File dir = getExternalFilesDir("vehicle-readonly");
        if (dir == null) {
            dir = new File(getFilesDir(), "vehicle-readonly");
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private static boolean hasEnoughStorage(File dir) {
        try {
            StatFs sf = new StatFs(dir.getAbsolutePath());
            return sf.getAvailableBytes() >= MIN_FREE_BYTES;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void openLogFile() {
        try {
            File dir = resolveOutputDir();
            if (!hasEnoughStorage(dir)) {
                Log.w(TAG, "storage < 128MB, stopping VehicleReadOnlyService");
                stopSelf();
                return;
            }
            pruneFiles(dir, ".csv", MAX_CSV_FILES - 1, MAX_CSV_TOTAL_BYTES);
            // 参照实现 RunnableC0024m：文件名 hs5-trip-readonly-<时间>-<毫秒>.csv，毫秒后缀避免同秒续写
            java.util.Date now = new java.util.Date();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
                    + "-" + String.format(Locale.US, "%03d", now.getTime() % 1000L);
            File f = new File(dir, "hs5-trip-readonly-" + stamp + ".csv");
            currentFile = f;
            boolean needHeader = !f.exists() || f.length() == 0L;
            csvStream = new FileOutputStream(f, true);
            if (needHeader) {
                csvStream.write(Hs5VehicleReadOnlyClient.CSV_HEADER.getBytes(StandardCharsets.UTF_8));
                csvStream.flush();
                csvStream.getFD().sync();
            }
            SharedPreferences sp = getSharedPreferences(PREFS, 0);
            sp.edit().putString(KEY_LATEST_FILE, f.getAbsolutePath()).apply();
            Log.i(TAG, "logging vehicle CSV snapshots to " + f.getAbsolutePath());
        } catch (Throwable t) {
            // 参照实现 RunnableC0024m：文件创建失败 → enabled=false + "滚动文件创建失败，已停止记录"，服务自停
            Log.w(TAG, "openLogFile failed: " + t.getClass().getSimpleName()
                    + (t.getMessage() != null ? (": " + t.getMessage()) : ""));
            csvStream = null;
            currentFile = null;
            closeWriter();
            stopSelf();
        }
    }

    private FullSnapshot pollHqSignalsIfBound() {
        IBinder b = hqBinder;
        if (b == null || !b.isBinderAlive()) {
            return null;
        }
        Hs5VehicleReadOnlyClient.ReadOnlySnapshot ro = Hs5VehicleReadOnlyClient.readFromBinder(b);
        if (ro == null) {
            return null;
        }
        latestReadOnlySnapshot = ro;
        FullSnapshot fs = new FullSnapshot();
        fs.ts = ro.timestampMs;
        fs.hqConnected = true;
        fs.ign = ro.ign;
        fs.gear = ro.gear;
        fs.speed = ro.speed;
        fs.batt = ro.battery;
        fs.range = ro.remainMileage;
        fs.remBatt = ro.remainElectric;
        fs.odo = ro.totalMileage;
        fs.avgFuel = ro.avgFuel;
        fs.fuel = ro.remainFuel;
        fs.warnBms = ro.bms;
        fs.warnFcw = ro.fcw;
        fs.warnAeb = ro.aeb;
        fs.warnBrake = ro.brake;
        fs.warnDsm = ro.dsm;
        fs.warnFatigue = ro.fatigue;
        fs.warnBsd = ro.bsd;
        fs.warnLdw = ro.ldw;
        fs.trunk = ro.trunk;
        fs.sunroof = ro.sunroof;
        fs.sunshade = ro.sunshade;
        fs.pm25 = ro.pm25;
        fs.acOn = ro.acOn;
        fs.acTemp = ro.acTemp;
        fs.acFan = ro.acFan;
        fs.acMode = ro.acMode;
        fs.rearDefrost = ro.rearDefog;
        fs.ambBrightness = ro.ambientBrightness;
        fs.ambRhythm = ro.ambientRhythm;
        fs.ambColor = ro.ambientColor;
        fs.wheelHeat = ro.steeringHeat;
        fs.envSound = ro.soundEffect;
        System.arraycopy(ro.doors, 0, fs.doors, 0, 4);
        System.arraycopy(ro.seatbelts, 0, fs.belts, 0, 4);
        System.arraycopy(ro.tireStatus, 0, fs.tireStatus, 0, 4);
        System.arraycopy(ro.tirePressure, 0, fs.tirePressure, 0, 4);
        System.arraycopy(ro.windows, 0, fs.windows, 0, 4);
        System.arraycopy(ro.seatHeatA, 0, fs.seatHeat, 0, 2);
        System.arraycopy(ro.seatVentA, 0, fs.seatVent, 0, 2);
        System.arraycopy(ro.seatMassageA, 0, fs.seatMassage, 0, 2);
        latestFullSnapshot = fs;
        return fs;
    }

    private void recordSample() {
        // 参照实现 Q0.a()/RunnableC0024m：HQVehicleService 未连上时不写任何行（不写降级数据），继续重连
        FullSnapshot fs = pollHqSignalsIfBound();
        if (fs == null) {
            ensureHqBound();
            return;
        }
        if (csvStream == null) {
            openLogFile();   // 连上后才建文件（参照实现同序）
        }
        FileOutputStream fos = csvStream;
        if (fos == null) return;
        File dir = resolveOutputDir();
        if (!hasEnoughStorage(dir)) {
            Log.w(TAG, "storage < 128MB during sample, stopping cleanly");
            closeWriter();
            stopSelf();
            return;
        }
        // 参照实现 RunnableC0024m:248：文件长度 > 2MB（不含当前行）才滚动
        if (currentFile != null && currentFile.length() > MAX_SINGLE_CSV_BYTES) {
            closeWriter();
            openLogFile();
            fos = csvStream;
            if (fos == null) return;
        }
        try {
            VehicleDataHub.Snapshot s = VehicleDataHub.get().snapshot();
            String line;
            int ignNow = fs != null && fs.ign != Integer.MIN_VALUE ? fs.ign : (s != null ? s.ignition : -1);
            int[] winArr = fs != null ? normalizeWindowOpenFlags(fs.windows) : new int[]{0, 0, 0, 0};
            int sunVal = fs != null && fs.sunroof > 1 ? fs.sunroof : 0;
            int trunkVal = fs != null && fs.trunk != Integer.MIN_VALUE
                    ? (fs.trunk > 0 ? 1 : 0) : (s != null && s.trunk ? 1 : 0);
            int[] doorArr = fs != null && fs.doors[0] != Integer.MIN_VALUE
                    ? normalizePositive(fs.doors)
                    : (s != null
                    ? new int[]{s.doorFL ? 1 : 0, s.doorFR ? 1 : 0, s.doorRL ? 1 : 0, s.doorRR ? 1 : 0}
                    : new int[]{0, 0, 0, 0});

            String doorSig = Arrays.toString(doorArr);
            String warnSig = fs != null
                    ? (fs.warnBms + "/" + fs.warnFcw + "/" + fs.warnAeb + "/" + fs.warnBrake
                    + "/" + fs.warnDsm + "/" + fs.warnFatigue + "/" + fs.warnBsd + "/" + fs.warnLdw)
                    : "0/0/0/0";
            Hs5VehicleReadOnlyClient.ReadOnlySnapshot ro = (latestReadOnlySnapshot != null
                    && latestReadOnlySnapshot.fromHqBinder)
                    ? latestReadOnlySnapshot
                    : Hs5VehicleReadOnlyClient.ReadOnlySnapshot.unavailableNa();
            boolean ignOffEvent = lastIgnition > 0 && ignNow == 0;
            String eventName = ignOffEvent ? "exit_warning"
                    : (!lastDoorSignature.isEmpty() && !lastDoorSignature.equals(doorSig)) ? "state_changed"
                    : "sample";
            line = ro.toCsvRow(eventName);
            fos.write(line.getBytes(StandardCharsets.UTF_8));
            if (ignOffEvent) {
                writeEventSnapshot("IGN_OFF");
                postOpenItemsReminderIfNeeded(winArr, sunVal, trunkVal, doorArr);
            } else if ("state_changed".equals(eventName)) {
                writeEventSnapshot("DOOR_CHANGE");
            } else if (!lastWarningSignature.isEmpty() && !lastWarningSignature.equals(warnSig)) {
                long nowMs = SystemClock.elapsedRealtime();
                if ((nowMs - lastWarningEventMs) >= WARN_EVENT_THROTTLE_MS) {
                    lastWarningEventMs = nowMs;
                    writeEventSnapshot("WARN_CHANGE");
                }
            }
            lastIgnition = ignNow;
            lastDoorSignature = doorSig;
            lastWarningSignature = warnSig;
            fos.flush();
            fos.getFD().sync();
        } catch (Throwable t) {
            Log.w(TAG, "recordSample failed: " + t.getClass().getSimpleName());
        }
    }

    private void writeEventSnapshot(String eventName) {
        try {
            File dir = resolveOutputDir();
            if (!hasEnoughStorage(dir)) return;
            pruneFiles(dir, ".evt.txt", MAX_EVENT_FILES - 1, MAX_EVENT_TOTAL_BYTES);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            File f = new File(dir, "event-" + stamp + "-" + eventName + ".evt.txt");
            try (FileOutputStream efos = new FileOutputStream(f, false)) {
                String content = eventName + " ts=" + System.currentTimeMillis() + "\n"
                        + formatLiveComfortSnapshot() + "\n";
                efos.write(content.getBytes(StandardCharsets.UTF_8));
                efos.flush();
                efos.getFD().sync();
            }
        } catch (Throwable ignored) {
        }
    }

    private void postOpenItemsReminderIfNeeded(int[] windows, int sunroof, int trunk, int[] doors) {
        String open = formatOpenItemsReminder(windows, sunroof, trunk, doors);
        if (open.isEmpty()) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification notif = (Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL)
                    : new Notification.Builder(this))
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("熄火离车未关提醒")
                    .setContentText("检测到未关项：" + open)
                    .setAutoCancel(true)
                    .build();
            nm.notify(REMINDER_NOTIF_ID, notif);
        } catch (Throwable ignored) {
        }
    }

    private static void pruneFiles(File dir, String suffix, int maxKeep, long maxTotalBytes) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(suffix));
        if (files == null || files.length == 0) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        long total = 0L;
        for (File f : files) total += f.length();
        int count = files.length;
        for (File f : files) {
            if (count <= maxKeep && total <= maxTotalBytes) break;
            long len = f.length();
            if (f.delete()) {
                count--;
                total -= len;
            }
        }
    }

    private void closeWriter() {
        FileOutputStream fos = csvStream;
        csvStream = null;
        if (fos != null) {
            try {
                fos.flush();
                fos.getFD().sync();
            } catch (Throwable ignored) {
            }
            try {
                fos.close();
            } catch (Throwable ignored) {
            }
        }
        Log.i(TAG, "VehicleReadOnlyService stopped file=" + (currentFile != null ? currentFile.getName() : "none"));
    }
}
