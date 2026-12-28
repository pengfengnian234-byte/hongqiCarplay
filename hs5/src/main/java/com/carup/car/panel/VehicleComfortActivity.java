package com.carup.car.panel;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.carup.car.cluster.Hs5VehicleReadOnlyClient;
import com.carup.car.cluster.Hs5VehicleReadOnlyClient.ReadOnlySnapshot;
import com.carup.car.cluster.VehicleReadOnlyService;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dedicated Real-Time Comfort System & Vehicle Read-Only Center Page
 * (replaces the summary AlertDialog and aligns 1:1 with reference implementation MainActivity P0.d() + P0.c() views).
 */
public final class VehicleComfortActivity extends Activity {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ExecutorService worker;
    private Hs5VehicleReadOnlyClient client;
    private volatile boolean active;

    private TextView sourceBadge;
    private TextView drivingText;
    private TextView closureText;
    private TextView warningText;
    private TextView comfortText;
    private TextView ambientText;
    private volatile ReadOnlySnapshot lastSnapshot;

    private final Runnable autoRefreshTask = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            triggerRefresh();
            mainHandler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "carup-comfort-ro");
            t.setDaemon(true);
            return t;
        });
        client = new Hs5VehicleReadOnlyClient(this);

        boolean dark = HongqiHomePage.isDarkMode(this);
        int bg = dark ? 0xFF0C0E12 : 0xFFF4F5F7;
        int cardFill = dark ? 0xFF161920 : 0xFFFFFFFF;
        int cardStroke = dark ? 0xFF252A35 : 0xFFE5E7EC;
        int primary = dark ? 0xFFF3F5F8 : 0xFF111318;
        int secondary = dark ? 0xFF9BA3B4 : 0xFF5D6472;

        try {
            if (Build.VERSION.SDK_INT >= 21 && getWindow() != null) {
                getWindow().setStatusBarColor(bg);
                getWindow().setNavigationBarColor(bg);
                getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bg));
            }
        } catch (Throwable ignored) {
        }
        applyImmersiveFullscreen();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setPadding(dp(28f), dp(18f), dp(28f), dp(24f));

        // Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView backBtn = makeActionBtn("← 返回", dark, v -> finish());
        topBar.addView(backBtn);

        TextView titleTv = new TextView(this);
        titleTv.setText("实时舒适与车况只读中心");
        titleTv.setTextColor(primary);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = dp(14f);
        topBar.addView(titleTv, titleLp);

        sourceBadge = new TextView(this);
        sourceBadge.setText("读取中…");
        sourceBadge.setTextColor(0xFF38BDF8);
        sourceBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        sourceBadge.setPadding(dp(10f), dp(4f), dp(10f), dp(4f));
        topBar.addView(sourceBadge);

        TextView refreshBtn = makeActionBtn("立即刷新", dark, v -> triggerRefresh());
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        refLp.leftMargin = dp(8f);
        topBar.addView(refreshBtn, refLp);

        TextView snapBtn = makeActionBtn("保存事件快照", dark, v -> saveManualSnapshot());
        LinearLayout.LayoutParams snapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        snapLp.leftMargin = dp(8f);
        topBar.addView(snapBtn, snapLp);

        root.addView(topBar);

        // 参照实现只读中心页没有第二个只读服务开关（后台行车 CSV 记录）；
        // 只读服务的启停只留仪表工具页那一个入口。

        // Main Scrollable Two-Column Grid
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        svLp.topMargin = dp(12f);
        root.addView(sv, svLp);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(20f));
        sv.addView(content);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        drivingText = addGroupCard(row1, "行驶与能量状态（TX 72-78, 94-96, 106）", cardFill, cardStroke, primary, secondary, 1f, 0);
        closureText = addGroupCard(row1, "车门 / 四窗 / 天窗 / 安全带（TX 75, 76, 103, 114, 118, 122）", cardFill, cardStroke, primary, secondary, 1f, dp(12f));
        content.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = dp(12f);
        warningText = addGroupCard(row2, "四轮胎压与智驾警示（TX 79-82, 92, 97, 98, 107, 110, 112）", cardFill, cardStroke, primary, secondary, 1f, 0);
        comfortText = addGroupCard(row2, "舒适系统 · 空调 / 座椅 / 方向盘（TX 41-48, 61, 124, 171-187）", cardFill, cardStroke, primary, secondary, 1f, dp(12f));
        content.addView(row2, row2Lp);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams row3Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        row3Lp.topMargin = dp(12f);
        ambientText = addGroupCard(row3, "氛围灯与原车音效原始值（TX 164, 166, 168, 170, 211）", cardFill, cardStroke, primary, secondary, 1f, 0);
        content.addView(row3, row3Lp);

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        mainHandler.post(autoRefreshTask);
    }

    @Override
    protected void onPause() {
        active = false;
        mainHandler.removeCallbacks(autoRefreshTask);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        active = false;
        mainHandler.removeCallbacksAndMessages(null);
        if (worker != null) {
            worker.execute(() -> {
                try {
                    if (client != null) client.close();
                } catch (Throwable ignored) {
                }
            });
            worker.shutdown();
        }
        super.onDestroy();
    }

    private void triggerRefresh() {
        if (worker == null || worker.isShutdown()) return;
        worker.execute(() -> {
            ReadOnlySnapshot snap = client != null ? client.readSnapshot() : null;
            if (snap == null) {
                snap = VehicleReadOnlyService.readSnapshotOnce(this);
            }
            final ReadOnlySnapshot finalSnap = snap;
            lastSnapshot = finalSnap;
            mainHandler.post(() -> renderSnapshot(finalSnap));
        });
    }

    private void saveManualSnapshot() {
        ReadOnlySnapshot snap = lastSnapshot;
        if (snap == null || worker == null || worker.isShutdown()) {
            Toast.makeText(this, "暂无可保存的车况快照", Toast.LENGTH_SHORT).show();
            return;
        }
        worker.execute(() -> {
            File f = VehicleReadOnlyService.exportEventSnapshotNow(this, snap);
            mainHandler.post(() -> Toast.makeText(
                    this,
                    f != null ? ("✓ 快照已保存：" + f.getName()) : "保存失败（存储空间不足或权限受限）",
                    Toast.LENGTH_LONG).show());
        });
    }

    private void renderSnapshot(ReadOnlySnapshot s) {
        if (s == null) return;
        String timeStr = new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(s.timestampMs));
        sourceBadge.setText((s.fromHqBinder ? "● HQVehicleService 原车直读 · " : "○ VehicleDataHub 缓存 · ") + timeStr);
        sourceBadge.setTextColor(s.fromHqBinder ? 0xFF34D399 : 0xFFFBBF24);

        drivingText.setText(
                "IGN 点火：" + ReadOnlySnapshot.fmtInt(s.ign)
                        + "    挡位：" + ReadOnlySnapshot.fmtInt(s.gear)
                        + "    车速：" + ReadOnlySnapshot.fmtInt(s.speed) + " km/h\n"
                        + "蓄电池：" + ReadOnlySnapshot.fmtInt(s.battery)
                        + "    剩余续航：" + ReadOnlySnapshot.fmtInt(s.remainMileage) + " km"
                        + "    纯电续航：" + ReadOnlySnapshot.fmtInt(s.remainElectric) + "\n"
                        + "总里程：" + ReadOnlySnapshot.fmtInt(s.totalMileage) + " km"
                        + "    平均油耗：" + ReadOnlySnapshot.fmtFloat(s.avgFuel)
                        + "    剩余油量：" + ReadOnlySnapshot.fmtInt(s.remainFuel));

        String exitWarn = s.buildExitWarning();
        closureText.setText(
                "车门：" + ReadOnlySnapshot.fmtIntZones(s.doors) + "\n"
                        + "四窗位置：" + ReadOnlySnapshot.fmtIntZones(s.windows) + "\n"
                        + "安全带：" + ReadOnlySnapshot.fmtIntZones(s.seatbelts) + "\n"
                        + "后备箱=" + ReadOnlySnapshot.fmtInt(s.trunk)
                        + "    天窗=" + ReadOnlySnapshot.fmtInt(s.sunroof)
                        + "    遮阳帘=" + ReadOnlySnapshot.fmtInt(s.sunshade) + "\n"
                        + "熄火离车未关检测：" + (exitWarn.isEmpty() ? "全部关闭" : exitWarn));

        warningText.setText(
                "轮胎状态：" + ReadOnlySnapshot.fmtIntZones(s.tireStatus) + "\n"
                        + "轮胎压力：" + ReadOnlySnapshot.fmtFloatZones(s.tirePressure) + "\n"
                        + "BMS=" + ReadOnlySnapshot.fmtInt(s.bms)
                        + "  FCW=" + ReadOnlySnapshot.fmtInt(s.fcw)
                        + "  AEB=" + ReadOnlySnapshot.fmtInt(s.aeb)
                        + "  制动=" + ReadOnlySnapshot.fmtInt(s.brake) + "\n"
                        + "DSM=" + ReadOnlySnapshot.fmtInt(s.dsm)
                        + "  疲劳=" + ReadOnlySnapshot.fmtInt(s.fatigue)
                        + "  BSD=" + ReadOnlySnapshot.fmtInt(s.bsd)
                        + "  LDW=" + ReadOnlySnapshot.fmtInt(s.ldw));

        comfortText.setText(
                "空调开关=" + ReadOnlySnapshot.fmtInt(s.acOn)
                        + "  温度=" + ReadOnlySnapshot.fmtFloat(s.acTemp)
                        + "  风量=" + ReadOnlySnapshot.fmtInt(s.acFan)
                        + "  模式=" + ReadOnlySnapshot.fmtInt(s.acMode) + "\n"
                        + "PM2.5=" + ReadOnlySnapshot.fmtInt(s.pm25)
                        + "  后风挡加热=" + ReadOnlySnapshot.fmtInt(s.rearDefog)
                        + "  方向盘加热=" + ReadOnlySnapshot.fmtInt(s.steeringHeat) + "\n"
                        + "左前座椅：加热=" + ReadOnlySnapshot.fmtInt(s.seatHeatA[0]) + "/" + ReadOnlySnapshot.fmtInt(s.seatHeatB[0])
                        + "  通风=" + ReadOnlySnapshot.fmtInt(s.seatVentA[0]) + "/" + ReadOnlySnapshot.fmtInt(s.seatVentB[0])
                        + "  按摩=" + ReadOnlySnapshot.fmtInt(s.seatMassageA[0]) + "/" + ReadOnlySnapshot.fmtInt(s.seatMassageB[0]) + "/" + ReadOnlySnapshot.fmtInt(s.seatMassageC[0]) + "\n"
                        + "右前座椅：加热=" + ReadOnlySnapshot.fmtInt(s.seatHeatA[1]) + "/" + ReadOnlySnapshot.fmtInt(s.seatHeatB[1])
                        + "  通风=" + ReadOnlySnapshot.fmtInt(s.seatVentA[1]) + "/" + ReadOnlySnapshot.fmtInt(s.seatVentB[1])
                        + "  按摩=" + ReadOnlySnapshot.fmtInt(s.seatMassageA[1]) + "/" + ReadOnlySnapshot.fmtInt(s.seatMassageB[1]) + "/" + ReadOnlySnapshot.fmtInt(s.seatMassageC[1]));

        ambientText.setText(
                "氛围灯开关(TX164)=" + ReadOnlySnapshot.fmtInt(s.ambientSwitch)
                        + "    亮度(TX166)=" + ReadOnlySnapshot.fmtInt(s.ambientBrightness)
                        + "    颜色(TX170)=" + ReadOnlySnapshot.fmtInt(s.ambientColor)
                        + "    音乐律动(TX168)=" + ReadOnlySnapshot.fmtInt(s.ambientRhythm)
                        + "    环境音效(TX211)=" + ReadOnlySnapshot.fmtInt(s.soundEffect));
    }

    private TextView addGroupCard(
            LinearLayout parent,
            String title,
            int fill,
            int stroke,
            int titleColor,
            int bodyColor,
            float weight,
            int leftMarginPx) {
        LinearLayout card = makeCard(fill, stroke);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight);
        lp.leftMargin = leftMarginPx;
        parent.addView(card, lp);

        TextView head = new TextView(this);
        head.setText(title);
        head.setTextColor(titleColor);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(head);

        TextView body = new TextView(this);
        body.setText("正在采集原车只读信号…");
        body.setTextColor(bodyColor);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        body.setTypeface(Typeface.MONOSPACE);
        body.setLineSpacing(dp(4f), 1f);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(8f);
        card.addView(body, bodyLp);
        return body;
    }

    private LinearLayout makeCard(int fill, int stroke) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(HongqiHomePage.roundedCard(fill, stroke, dp(16f), Math.max(1, dp(1f))));
        card.setPadding(dp(16f), dp(14f), dp(16f), dp(14f));
        return card;
    }

    private TextView makeActionBtn(String label, boolean dark, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(dark ? 0xFFF3F5F8 : 0xFF111318);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(HongqiHomePage.pressableButton(
                dark ? 0xFF161920 : 0xFFFFFFFF,
                dark ? 0xFF1F242E : 0xFFECEEF2,
                dp(12f),
                dark ? 0xFF252A35 : 0xFFE5E7EC,
                Math.max(1, dp(1f))));
        tv.setPadding(dp(16f), dp(10f), dp(16f), dp(10f));
        tv.setMinimumHeight(dp(44f));
        tv.setClickable(true);
        tv.setFocusable(true);
        HongqiHomePage.setDebouncedClick(tv, click);
        HongqiHomePage.attachPressBounce(tv);
        return tv;
    }

    private void applyImmersiveFullscreen() {
        try {
            android.view.Window w = getWindow();
            if (w == null) return;
            WindowCompat.setDecorFitsSystemWindows(w, false);
            if (Build.VERSION.SDK_INT >= 29) {
                w.setStatusBarContrastEnforced(false);
                w.setNavigationBarContrastEnforced(false);
            }
            WindowInsetsControllerCompat c = new WindowInsetsControllerCompat(w, w.getDecorView());
            c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsetsCompat.Type.systemBars());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveFullscreen();
        }
    }

    private int dp(float v) {
        return MerchantScreenAdapter.dp(this, v);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
    }
}
