package com.carup.car.panel;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcelable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.carup.car.cluster.AutoNaviLinkService;
import com.carup.car.cluster.FawClusterKeyController;
import com.carup.car.cluster.IncidentArchiveManager;
import com.carup.car.keepalive.KeepAliveBoot;
import com.carup.car.ultra.MerchantUi;
import com.carup.car.ultra.UltraClusterWindow;
import com.carup.car.wireless.GuestSoftApLauncher;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 极简旗舰版「仪表与智驾工具」（对齐红旗 HS5 极简美学 + 完整对齐参照实现前置条件、防硬刷安全拦截与免责声明）：
 * - 顶栏：实时固件/硬件能力检测徽章 + 「免责声明」按钮 + 顶部安全须知提示条（首次进入需确认免责声明）
 * - 左卡「仪表与显示」：6 项功能逐条展示适用条件徽章与详细前置要求；非 HS5 3110 强制拦截 V14/帧率/高清刷写
 * - 右卡「行车联动与守护」：5 项开关逐条展示适用条件与前置联动依赖 + 底部内嵌实时运行日志
 */
public final class ClusterToolsActivity extends Activity {

    private static final String PREFS_DISCLAIMER = "carup_tools_disclaimer";
    private static final String KEY_DISCLAIMER_ACCEPTED = "accepted_v1";

    private static final int TONE_OK = 0;
    private static final int TONE_WARN = 1;
    private static final int TONE_BLOCK = 2;

    /** 参照实现 Z.java case 6 确认框文案（Z.java:133）。 */
    static final String AUTO_MAP_CONFIRM_TITLE = "开启 CarPlay 自动切地图";
    static final String AUTO_MAP_CONFIRM_MESSAGE = "连接稳定后切入仪表地图，断开后退出。本次实验会话有效，退出 App 后停止。";
    /** 参照实现 Z.java case 6 关闭分支日志（Z.java:149）。 */
    static final String AUTO_MAP_LOG_DISABLED = "CarPlay 自动切地图已关闭并保存";
    /** 参照实现 Z.java case 4 日志（Z.java:99 / :90）。 */
    static final String READONLY_LOG_ENABLED = "已开启车辆只读行车记录、事件快照和熄火提醒";
    static final String READONLY_LOG_DISABLED = "车辆只读后台记录已关闭";

    private final StringBuilder logBuf = new StringBuilder();
    private final List<Dialog> activeDialogs = new ArrayList<>();
    private TextView inlineLogView;
    private ScrollView inlineLogScroll;
    private Hs5FirmwareCheck.Result fwInfo;
    private boolean togglingGuard = false;
    private boolean fullToolsMode = false;
    private int simpleCockpitPage = 0;
    /** 检测任务的代际（参照实现 MainActivity.n：点击检测时自增，回调开头比对）。 */
    private volatile int probeTaskGen;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fwInfo = Hs5FirmwareCheck.detect(this);
        applyImmersiveFullscreen();
        if (fullToolsMode) {
            buildFullToolbox();
        } else {
            buildSimpleCockpit();
            maybeShowFirstRunDisclaimer();
        }
    }

    @Override
    public void onBackPressed() {
        if (fullToolsMode) {
            fullToolsMode = false;
            buildSimpleCockpit();
        } else {
            super.onBackPressed();
        }
    }

    private void maybeShowFirstRunDisclaimer() {
        boolean hasVehicleTools = fwInfo.isHs5SosCapable || (fwInfo.hasHqVehicle && fwInfo.hasHvCtrl);
        SharedPreferences discPrefs = getSharedPreferences(PREFS_DISCLAIMER, 0);
        if (hasVehicleTools && !discPrefs.getBoolean(KEY_DISCLAIMER_ACCEPTED, false)) {
            getWindow().getDecorView().post(() -> {
                if (!isFinishing() && (Build.VERSION.SDK_INT < 17 || !isDestroyed())) {
                    showDisclaimerDialog(true);
                }
            });
        }
    }

    private void buildFullToolbox() {
        setTitle("仪表与智驾工具");

        fwInfo = Hs5FirmwareCheck.detect(this);
        final boolean dark = HongqiHomePage.isDarkMode(this);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float heightDp = MerchantScreenAdapter.logicalHeightDp(dm);
        float widthDp = MerchantScreenAdapter.logicalWidthDp(dm);
        boolean twoColumn = MerchantScreenAdapter.isTwoColumnLayout(dm);
        boolean compact = heightDp < 490f;
        boolean ultraCompact = heightDp < 400f;

        int bgPage = dark ? 0xFF0C0E12 : 0xFFF4F5F7;
        int pillFill = dark ? 0xFF161920 : 0xFFFFFFFF;
        int pillPressed = dark ? 0xFF1F242E : 0xFFECEEF2;
        int pillStroke = dark ? 0xFF252A35 : 0xFFE5E7EC;
        int chipFill = dark ? 0xFF1F242E : 0xFFECEEF2;
        int chipStroke = dark ? 0xFF2B3240 : 0xFFE2E5EC;
        int textPrimary = dark ? 0xFFF3F5F8 : 0xFF111318;
        int textSecondary = dark ? 0xFF9BA3B4 : 0xFF5D6472;
        int dividerColor = dark ? 0xFF252A35 : 0xFFE5E7EC;
        int accent = dark ? 0xFFE5394E : 0xFFC81E32;

        try {
            if (Build.VERSION.SDK_INT >= 21 && getWindow() != null) {
                getWindow().setStatusBarColor(bgPage);
                getWindow().setNavigationBarColor(bgPage);
                getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bgPage));
            }
        } catch (Throwable ignored) {
        }
        applyImmersiveFullscreen();

        int outerH = dp(widthDp > 900f ? 28f : 16f);
        int outerV = dp(ultraCompact ? 8f : (compact ? 12f : 16f));
        int gap = dp(ultraCompact ? 8f : (compact ? 10f : 14f));
        int stroke1 = Math.max(1, dp(0.85f));
        int cardPadH = dp(ultraCompact ? 14f : (compact ? 18f : 22f));
        int cardPadV = dp(ultraCompact ? 12f : (compact ? 15f : 18f));

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);
        page.setBackgroundColor(bgPage);
        page.setPadding(outerH, outerV, outerH, outerV + dp(ultraCompact ? 8f : 14f));

        // ==================== 1. 无框悬浮座舱顶栏 ====================
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);
        topBar.setClipToPadding(false);
        int topBarH = dp(ultraCompact ? 38f : (compact ? 42f : 46f));
        topBar.setPadding(dp(2f), 0, dp(2f), 0);

        TextView backBtn = new TextView(this);
        backBtn.setText(fullToolsMode ? "←  座舱首页" : "←  返回首页");
        backBtn.setTextColor(textPrimary);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 12f : 13f);
        backBtn.setTypeface(Typeface.DEFAULT_BOLD);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setPadding(dp(13f), 0, dp(13f), 0);
        backBtn.setBackground(HongqiHomePage.pressableButton(pillFill, pillPressed, dp(11f), pillStroke, stroke1));
        HongqiHomePage.applySoftShadow(backBtn, 2.5f, dark, false);
        backBtn.setClickable(true);
        backBtn.setFocusable(true);
        HongqiHomePage.setDebouncedClick(backBtn, v -> {
            if (fullToolsMode) {
                fullToolsMode = false;
                buildSimpleCockpit();
            } else {
                finish();
            }
        });
        HongqiHomePage.attachPressBounce(backBtn);
        topBar.addView(backBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(ultraCompact ? 32f : 36f)));

        View vLine = new View(this);
        vLine.setBackgroundColor(dividerColor);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(Math.max(1, dp(1f)), dp(16f));
        vlp.leftMargin = dp(10f);
        vlp.rightMargin = dp(10f);
        topBar.addView(vLine, vlp);

        Bitmap badgeBmp = HongqiHomePage.getBadgeBitmap(this);
        if (badgeBmp != null) {
            ImageView badge = new ImageView(this);
            badge.setImageBitmap(badgeBmp);
            badge.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int bs = dp(ultraCompact ? 20f : 24f);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(bs, bs);
            blp.rightMargin = dp(8f);
            topBar.addView(badge, blp);
        }

        TextView titleTv = new TextView(this);
        titleTv.setText("仪表与智驾工具");
        titleTv.setTextColor(textPrimary);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 15f : 17f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(titleTv);

        topBar.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1f));

        final boolean hasVehicleTools = fwInfo.isHs5SosCapable || (fwInfo.hasHqVehicle && fwInfo.hasHvCtrl);

        // 实时环境检测徽章（点击可查看固件与服务检测明细）
        TextView envBadge = makeConditionChip(
                fwInfo.shortBadge(),
                (fwInfo.isStrict3110 || fwInfo.is3092Family || fwInfo.isHs5SosCapable) ? TONE_OK : TONE_WARN,
                dark);
        envBadge.setPadding(dp(10f), dp(5f), dp(10f), dp(5f));
        envBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 10.5f : 11.5f);
        envBadge.setClickable(true);
        HongqiHomePage.setDebouncedClick(envBadge, v -> showEnvironmentDetailDialog());
        LinearLayout.LayoutParams eblp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        eblp.rightMargin = dp(8f);
        topBar.addView(envBadge, eblp);

        // 免责声明入口按钮
        TextView disclaimerBtn = new TextView(this);
        disclaimerBtn.setText("⚠ 免责声明");
        disclaimerBtn.setTextColor(accent);
        disclaimerBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 11f : 12f);
        disclaimerBtn.setTypeface(Typeface.DEFAULT_BOLD);
        disclaimerBtn.setGravity(Gravity.CENTER);
        disclaimerBtn.setPadding(dp(11f), 0, dp(11f), 0);
        disclaimerBtn.setBackground(HongqiHomePage.pressableButton(
                dark ? 0xFF281720 : 0xFFFFF1F3,
                dark ? 0xFF3A1F2D : 0xFFFFE2E7,
                dp(10f),
                dark ? 0xFF5A2A3D : 0xFFF3C4CD,
                stroke1));
        disclaimerBtn.setClickable(true);
        HongqiHomePage.setDebouncedClick(disclaimerBtn, v -> showDisclaimerDialog(false));
        HongqiHomePage.attachPressBounce(disclaimerBtn);
        topBar.addView(disclaimerBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(ultraCompact ? 30f : 34f)));

        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, topBarH);
        topLp.bottomMargin = dp(ultraCompact ? 5f : 7f);
        page.addView(topBar, topLp);

        // ==================== 1.5 紧凑免责声明与防误刷提示横幅（仅 HS5 实车显示） ====================
        if (hasVehicleTools) {
            LinearLayout noticeStrip = new LinearLayout(this);
            noticeStrip.setOrientation(LinearLayout.HORIZONTAL);
            noticeStrip.setGravity(Gravity.CENTER_VERTICAL);
            noticeStrip.setPadding(dp(12f), dp(ultraCompact ? 5f : 7f), dp(12f), dp(ultraCompact ? 5f : 7f));
            noticeStrip.setBackground(HongqiHomePage.roundedCard(
                    dark ? 0xFF1D1A18 : 0xFFFFF9EC,
                    dark ? 0xFF473722 : 0xFFF1DCAC,
                    dp(12f), stroke1));
            noticeStrip.setClickable(true);
            HongqiHomePage.setDebouncedClick(noticeStrip, v -> showDisclaimerDialog(false));

            TextView noticeText = new TextView(this);
            noticeText.setText(fwInfo.isStrict3110
                    ? "免责与防误刷提示：一键全屏 V14 仅限运动主题且勿处地图界面，刷前需先检测仪表连接；请驻车 P 挡、供电稳定，风险自担。"
                    : "免责与安全提示：已自动隐藏当前版本不支持的功能（仅保留兼容通道；当前：" + fwInfo.versionLabel + "）；请驻车 P 挡、供电稳定，风险自担。");
            noticeText.setTextColor(dark ? 0xFFE8C88A : 0xFF7C4D0B);
            noticeText.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 10f : 11.2f);
            noticeText.setMaxLines(2);
            noticeStrip.addView(noticeText, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView noticeMore = new TextView(this);
            noticeMore.setText("全文 ›");
            noticeMore.setTextColor(accent);
            noticeMore.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 10.5f : 11.5f);
            noticeMore.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams nmlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            nmlp.leftMargin = dp(8f);
            noticeStrip.addView(noticeMore, nmlp);

            LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            stripLp.bottomMargin = gap;
            page.addView(noticeStrip, stripLp);
        }

        // ==================== 2. 响应式双栏/单栏主卡片 ====================
        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(twoColumn ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        columns.setClipChildren(false);
        columns.setClipToPadding(false);
        if (twoColumn) {
            page.addView(columns, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            ScrollView pageScroll = new ScrollView(this);
            pageScroll.setVerticalScrollBarEnabled(false);
            pageScroll.addView(columns, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            page.addView(pageScroll, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        // -------------------- 左卡：仪表与显示 --------------------
        LinearLayout leftCard = makeCard(dark, stroke1, cardPadH, cardPadV);
        leftCard.addView(sectionHeader("仪表与显示",
                "仅展示当前机型与系统版本支持的功能（不支持项已自动隐藏）",
                textPrimary, textSecondary, ultraCompact));

        ScrollView leftScroll = new ScrollView(this);
        leftScroll.setVerticalScrollBarEnabled(false);
        LinearLayout leftList = new LinearLayout(this);
        leftList.setOrientation(LinearLayout.VERTICAL);
        if (twoColumn) {
            leftCard.addView(leftScroll, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            leftCard.addView(leftList, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        // 行 1：仪表布局（4 种参照实现模式弹窗单选，全机型支持）
        final TextView layoutVal = makeValuePill(layoutLabel(MerchantUi.getSavedLayout(this)), dark, chipFill, chipStroke, stroke1);
        addSectionRow(leftList, makeMenuRow(
                "仪表布局",
                fwInfo.hasClusterDisplay ? "✓ 副屏已检测" : "需 CarPlay 副屏",
                fwInfo.hasClusterDisplay ? TONE_OK : TONE_WARN,
                "全景地图+双表盘 / 纯全屏地图 / 详细导航 / 极简时钟\n条件：需连接 CarPlay 且具备独立仪表副屏（Cluster-Display）；不改底层文件。",
                layoutVal, dark, textPrimary, textSecondary, ultraCompact,
                v -> showLayoutPicker(layoutVal)), dividerColor);

        // 行 2：方向盘按键切换仪表布局（仅检测到 HVCtrlService 原车按键服务时展示）
        if (fwInfo.hasHvCtrl) {
            final TextView wheelLayoutVal = makeValuePill(FawClusterKeyController.getBoundSummary(this), dark, chipFill, chipStroke, stroke1);
            addSectionRow(leftList, makeMenuRow(
                    "方向盘切换仪表布局",
                    "✓ 原车按键就绪",
                    TONE_OK,
                    "绑定方向盘实体键，行车时一键循环切换 4 种仪表布局\n条件：须先完成按键学习，行车一键切换。",
                    wheelLayoutVal, dark, textPrimary, textSecondary, ultraCompact,
                    v -> showWheelLayoutMenu(wheelLayoutVal, layoutVal)), dividerColor);
        }

        // 行 3：仪表配色（8 套官方色，全机型支持）
        final int initColorIdx = MerchantUi.getSavedThemeIndex(this);
        final TextView themeVal = makeValuePill("● " + MerchantUi.THEME_NAMES[initColorIdx], dark, chipFill, chipStroke, stroke1);
        themeVal.setTextColor(MerchantUi.THEME_PREVIEW_COLORS[initColorIdx]);
        addSectionRow(leftList, makeMenuRow(
                "仪表主题配色",
                "✓ 全机型支持",
                TONE_OK,
                "支持 8 套官方仪表配色，连接 CarPlay 时实时生效\n条件：全机型支持（仅作用于软件自绘表盘层，不修改原车固件）。",
                themeVal, dark, textPrimary, textSecondary, ultraCompact,
                v -> showThemePicker(themeVal)), dividerColor);

        // 行 4 & 5：中控高清显示 & 开机自动应用高清（3110 / 3090 / 3092 均展示，已是 1920 时应用会跳过）
        if (fwInfo.isHs5SosCapable) {
            final TextView hdVal = makeValuePill(
                    HdDisplaySwitcher.current(this).contains("1920") ? "1920×720" : "原厂默认",
                    dark, chipFill, chipStroke, stroke1);
            addSectionRow(leftList, makeMenuRow(
                    "中控高清显示（1920×720）",
                    "✓ HS5 3110 支持",
                    TONE_OK,
                    "切换 Android Cluster Display 为 1920×720（独立属性，不刷 SOS）\n条件：仅 HS5 3110 支持；投屏中勿应用，还原时同步关闭开机自动高清。",
                    hdVal, dark, textPrimary, textSecondary, ultraCompact,
                    v -> showHdDialog(hdVal)), dividerColor);

            final Switch autoHdSw = new Switch(this);
            addSectionRow(leftList, makeToggleRow(
                    "开机自动应用高清",
                    "✓ HS5 3110 支持",
                    TONE_OK,
                    "车机启动后优先检查并自动设为 1920×720\n条件：仅 HS5 3110 支持；上次未完成自动跳过。",
                    KeepAliveBoot.isAutoHdOn(this), autoHdSw,
                    dark, textPrimary, textSecondary, ultraCompact,
                    (b, on) -> {
                        if (togglingGuard) return;
                        KeepAliveBoot.setAutoHd(this, on);
                        append(on ? "✓ 已开启开机自动高清（仅 3110 生效）" : "已关闭开机自动高清");
                    }), dividerColor);
        }

        // 行 6：仪表推流上限（wayland_vm 固件 -l 参数，30/12）——与上方中控高清、与设置页「副屏推流帧率」（k1 30..60）相互独立。
        // 拆成独立子卡片并改名消歧义（功能不变）。
        if (fwInfo.isHs5SosCapable) {
            leftList.addView(sectionHeader("仪表推流上限（wayland 固件）",
                    "仅改仪表端 wayland_vm 的 -l 帧率参数（30 / 12 FPS）；与上方中控高清、与设置页「副屏推流帧率」相互独立",
                    textPrimary, textSecondary, ultraCompact));
            final TextView sosVal = makeValuePill(
                    fwInfo.is3092Family ? "30 / 12 FPS" : "V14 / 帧率",
                    dark, chipFill, chipStroke, stroke1);
            addSectionRow(leftList, makeMenuRow(
                    fwInfo.is3092Family ? "仪表推流上限（wayland 固件，30 / 12）" : "仪表全屏与推流上限（V14 / 30·12）",
                    fwInfo.is3092Family ? "✓ 3092 原厂已全屏 · 支持 30FPS"
                            : "⚠ 单 KZB 支持·需先检测",
                    fwInfo.is3092Family ? TONE_OK : TONE_WARN,
                    fwInfo.is3092Family
                            ? "检测仪表内网并设置 wayland_vm 推流上限（30 / 12 FPS）\n与下方设置页「副屏推流帧率」（30..60 推流档位）相互独立；保留原车分辨率，仅修改 -l 参数；请驻车 P 挡、供电稳定。"
                            : "一键全屏 V14 / 恢复原厂 / 30·12 FPS\n与下方设置页「副屏推流帧率」相互独立；条件：3110/3090 单 KZB（运动主题·P 挡·勿处地图·先检指纹）；30/12 FPS 共用 SOS 通道。",
                    sosVal, dark, textPrimary, textSecondary, ultraCompact,
                    v -> showClusterFlashMenu()), dividerColor);
        }

        LinearLayout.LayoutParams leftLp;
        if (twoColumn) {
            leftLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.50f);
            leftLp.rightMargin = gap;
        } else {
            leftLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            leftLp.bottomMargin = gap;
        }
        columns.addView(leftCard, leftLp);

        // -------------------- 右卡：行车联动与守护 + 底部内嵌实时日志 --------------------
        LinearLayout rightCard = makeCard(dark, stroke1, cardPadH, cardPadV);
        rightCard.addView(sectionHeader("行车联动与守护",
                "仅展示当前设备可用的守护与联动功能",
                textPrimary, textSecondary, ultraCompact));

        ScrollView rightScroll = new ScrollView(this);
        rightScroll.setVerticalScrollBarEnabled(false);
        LinearLayout rightList = new LinearLayout(this);
        rightList.setOrientation(LinearLayout.VERTICAL);
        rightScroll.addView(rightList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rightCard.addView(rightScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.68f));

        final boolean vehicleSvcReady = fwInfo.hasHqVehicle && fwInfo.hasHvCtrl;
        final Switch turnAvmSw = new Switch(this);
        final Switch lowSpeedSw = new Switch(this);

        if (vehicleSvcReady) {
            // 7. 转向灯 360 全景联动（仅在原车服务就绪时显示）
            addSectionRow(rightList, makeToggleRow(
                    "转向灯 360 全景联动",
                    "✓ 原车服务就绪",
                    TONE_OK,
                    "车速低于 17 km/h 打转向灯自动唤起全景影像（双闪及已开影像不触发）；车机重启自动恢复。",
                    KeepAliveBoot.isTurnAvmOn(this), turnAvmSw,
                    dark, textPrimary, textSecondary, ultraCompact,
                    (b, on) -> {
                        if (togglingGuard) return;
                        try {
                            KeepAliveBoot.setTurnAvm(this, on);
                            if (!on && lowSpeedSw.isChecked()) {
                                togglingGuard = true;
                                lowSpeedSw.setChecked(false);
                                togglingGuard = false;
                                KeepAliveBoot.setLowSpeedAvm(this, false);
                                append("已同步关闭低速 360 备选（依赖转向灯 360 总开关）");
                            }
                            append(on ? "✓ 已开启转向灯 360 联动（< 17 km/h 生效，双闪不触发）" : "已关闭转向灯 360 联动");
                        } catch (Throwable t) {
                            togglingGuard = true;
                            b.setChecked(!on);
                            togglingGuard = false;
                            append("✗ 转向灯 360 切换失败：" + t.getClass().getSimpleName());
                        }
                    }), dividerColor);

            // 8. 低速自动唤起 360（备选）
            addSectionRow(rightList, makeToggleRow(
                    "低速自动唤起 360（备选）",
                    "需先开上方 360",
                    TONE_WARN,
                    "仪表内网连接失败 2 分钟后生效，车速 < 12 km/h 无需打转向灯自动唤起 360；需先开启上方「转向灯 360 联动」。",
                    KeepAliveBoot.isLowSpeedAvmOn(this), lowSpeedSw,
                    dark, textPrimary, textSecondary, ultraCompact,
                    (b, on) -> {
                        if (togglingGuard) return;
                        if (on && !turnAvmSw.isChecked()) {
                            togglingGuard = true;
                            b.setChecked(false);
                            togglingGuard = false;
                            String msg = "请先开启上方「转向灯 360 全景联动」开关后再启用低速备选（与原方案联动逻辑一致）。";
                            append("⚠ " + msg);
                            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                            return;
                        }
                        KeepAliveBoot.setLowSpeedAvm(this, on);
                        append(on ? "✓ 已开启低速 360 备选（仪表断连 2 分钟后 < 12 km/h 生效）" : "已关闭低速 360 备选");
                    }), dividerColor);
        }

        // 9. 后台防清理守护
        addSectionRow(rightList, makeToggleRow(
                "后台防清理守护",
                "✓ 全机型支持",
                TONE_OK,
                "常驻前台服务保护 + 可选 1 像素悬浮窗 + 蓝牙在位自动复活；1 像素悬浮窗需授予「显示在其他应用上层」权限。",
                KeepAliveBoot.isKeepAliveOn(this), null,
                dark, textPrimary, textSecondary, ultraCompact,
                (b, on) -> {
                    try {
                        KeepAliveBoot.setKeepAlive(this, on);
                        append(on ? "✓ 已开启后台防清理守护" : "已关闭后台防清理守护");
                    } catch (Throwable t) {
                        b.setChecked(!on);
                        append("✗ 后台防清理切换失败：" + t.getClass().getSimpleName());
                    }
                }), dividerColor);

        if (fwInfo.hasHqVehicle && fwInfo.isHs5SosCapable) {
            // 10. CarPlay 导航联动仪表
            addSectionRow(rightList, makeToggleRow(
                    "CarPlay 导航联动仪表",
                    "实验 · 原车服务就绪",
                    TONE_WARN,
                    "检测到 CarPlay 仪表副屏自动切入仪表地图，断开后自动退出（需副屏 mDisplayId=1 + 原车 HQVehicleService）。",
                    getSharedPreferences(AutoNaviLinkService.PREFS, 0)
                            .getBoolean(AutoNaviLinkService.KEY_ENABLED, false), null,
                    dark, textPrimary, textSecondary, ultraCompact,
                    (b, on) -> {
                        if (togglingGuard) return;
                        if (on) {
                            // 参照实现 Z.java case 6（Z.java:131-143）：开启先弹确认框，取消时开关回弹
                            confirmAutoMapEnable(b);
                        } else {
                            disableAutoMap(b);
                        }
                    }), dividerColor);

            // 10.5 手动一键进出仪表地图（对齐参照实现 MainActivity 手动切换按钮）
            final TextView manualNaviVal = makeValuePill("进入 / 退出", dark, chipFill, chipStroke, stroke1);
            addSectionRow(rightList, makeMenuRow(
                    "手动切换仪表地图",
                    "✓ 原车服务就绪",
                    TONE_OK,
                    "手动触发 HQVehicleService transact(18) + D-Bus setNaviShow/setNaviHide（进入或退出全屏仪表地图态）。",
                    manualNaviVal, dark, textPrimary, textSecondary, ultraCompact,
                    v -> {
                        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                                .setTitle("手动切换仪表地图")
                                .setItems(new String[]{"进入仪表地图", "退出仪表地图"}, (d, which) -> {
                                    boolean show = which == 0;
                                    append((show ? "正在请求进入仪表地图…" : "正在请求退出仪表地图…"));
                                    AutoNaviLinkService.triggerManualNaviMap(this, show,
                                            line -> runOnUiThread(() -> append(line)));
                                })
                                .setNegativeButton("取消", null)
                                .create();
                        showTrackedDialog(dlg);
                    }), dividerColor);
        }

        if (vehicleSvcReady) {
            // 10.8 原车信号只读记录（对齐参照实现 VehicleReadOnlyService）
            addSectionRow(rightList, makeToggleRow(
                    "原车信号只读记录（诊断）",
                    "✓ 原车服务就绪",
                    TONE_OK,
                    "每 5 秒只读记录车况 CSV（最多 8 份/14MB），异常开门与熄火未关自动留档。",
                    com.carup.car.cluster.VehicleReadOnlyService.isEnabled(this), null,
                    dark, textPrimary, textSecondary, ultraCompact,
                    (b, on) -> {
                        try {
                            com.carup.car.cluster.VehicleReadOnlyService.setEnabled(this, on);
                            append(on ? READONLY_LOG_ENABLED : READONLY_LOG_DISABLED);
                        } catch (Throwable t) {
                            b.setChecked(!on);
                            append("✗ 只读记录切换失败：" + t.getClass().getSimpleName());
                        }
                    }), dividerColor);
        }

        // 10.9 只读中心与无障碍开机恢复（04 实验诊断工具）
        // 参照实现实验页没有 CBC 学习这一行（CBC 属黑匣子范围），这里不再加入；
        // cluster 包下的 CBC 只读采样器在生产代码里没有其它调用点，保持不可达。
        addSectionRow(rightList, makeMenuRow(
                "实时舒适系统与车况只读中心",
                "✓ 只读诊断",
                TONE_OK,
                "打开独立实时分项页：四门/四窗/天窗/遮阳帘、空调、座椅加热通风按摩、胎压与氛围灯原值。",
                makeValuePill("进入只读中心", dark, chipFill, chipStroke, stroke1),
                dark, textPrimary, textSecondary, ultraCompact,
                v -> startActivity(new Intent(this, VehicleComfortActivity.class))), dividerColor);

        addSectionRow(rightList, makeMenuRow(
                "开机恢复辅助与日志",
                "✓ 无障碍兜底",
                TONE_OK,
                "查看 StartupRecoveryLogStore 恢复记录或授权系统无障碍开机恢复服务。",
                makeValuePill("日志 / 无障碍", dark, chipFill, chipStroke, stroke1),
                dark, textPrimary, textSecondary, ultraCompact,
                v -> {
                    java.util.List<String> logs = StartupRecoveryLogStore.readAll(this);
                    String body = logs.isEmpty() ? "暂无开机恢复记录" : String.join("\n", logs);
                    showTrackedDialog(new android.app.AlertDialog.Builder(this)
                            .setTitle("开机恢复日志（最多 50 条）")
                            .setMessage(body)
                            .setPositiveButton("系统无障碍设置", (d, w) -> {
                                try {
                                    startActivity(new android.content.Intent(
                                            android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                                } catch (Throwable ignored) {
                                }
                            })
                            .setNeutralButton("清空日志", (d, w) -> {
                                StartupRecoveryLogStore.clear(this);
                                append("已清空开机恢复日志");
                            })
                            .setNegativeButton("关闭", null)
                            .create());
                }), dividerColor);

        // 11. 智能夜间模式
        addSectionRow(rightList, makeToggleRow(
                "智能夜间模式（18:30–06:30）",
                "✓ 全机型支持",
                TONE_OK,
                "傍晚自动切换深色座舱与 CarPlay 夜间地图，白天自动恢复浅色；依据系统时间自动切换。",
                getSharedPreferences("diplay", 0)
                        .getBoolean(HongqiHomePage.KEY_AUTO_NIGHT, false), null,
                dark, textPrimary, textSecondary, ultraCompact,
                (b, on) -> {
                    getSharedPreferences("diplay", 0).edit()
                            .putBoolean(HongqiHomePage.KEY_AUTO_NIGHT, on).apply();
                    if (on) {
                        HongqiHomePage.applyScheduledNightModeIfEnabled(this);
                    }
                    append(on ? "✓ 已开启智能夜间模式（18:30–06:30 自动深色）" : "已关闭智能夜间模式");
                }), dividerColor);

        // 12. 一键导出故障诊断包
        addSectionRow(rightList, makeMenuRow(
                "一键导出故障诊断包",
                "✓ 立即打包",
                TONE_OK,
                "抓取 500 条分域运行事件、异常堆栈与内存快照，原子写入 GZIP 归档（<=4MB，保留最新 20 份）。",
                makeValuePill("立即导出", dark, chipFill, chipStroke, stroke1),
                dark, textPrimary, textSecondary, ultraCompact,
                v -> exportIncidentArchiveNow()), dividerColor);

        // 14. 原车实体按键实时监控
        addSectionRow(rightList, makeMenuRow(
                "原车实体按键实时监控",
                fwInfo.hasHvCtrl ? "✓ 支持 HVCtrl" : "⚠ 未检测到 HVCtrl",
                fwInfo.hasHvCtrl ? TONE_OK : TONE_WARN,
                "直连 HVCtrlService 订阅原车方控/面板按键（what=16/18/17），实时回显 keyCode 与动作码。",
                makeValuePill("实时监控", dark, chipFill, chipStroke, stroke1),
                dark, textPrimary, textSecondary, ultraCompact,
                v -> showHwKeyMonitorDialog()), dividerColor);

        // 右卡下半区：极简内嵌实时日志面板
        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lhlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lhlp.topMargin = dp(ultraCompact ? 6f : 10f);
        lhlp.bottomMargin = dp(5f);

        View greenDot = new View(this);
        GradientDrawable gDot = new GradientDrawable();
        gDot.setShape(GradientDrawable.OVAL);
        gDot.setColor(0xFF10B981);
        greenDot.setBackground(gDot);
        LinearLayout.LayoutParams gdlp = new LinearLayout.LayoutParams(dp(7f), dp(7f));
        gdlp.rightMargin = dp(7f);
        logHead.addView(greenDot, gdlp);

        TextView logTitle = new TextView(this);
        logTitle.setText("实时运行日志");
        logTitle.setTextColor(textSecondary);
        logTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        logTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        logHead.addView(logTitle);

        logHead.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView expandBtn = new TextView(this);
        expandBtn.setText("放大查看");
        expandBtn.setTextColor(textSecondary);
        expandBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        expandBtn.setPadding(dp(8f), dp(2f), dp(8f), dp(2f));
        expandBtn.setClickable(true);
        HongqiHomePage.setDebouncedClick(expandBtn, 400L, v -> showLogDialog());
        logHead.addView(expandBtn);

        TextView clearBtn = new TextView(this);
        clearBtn.setText("清空");
        clearBtn.setTextColor(accent);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        clearBtn.setPadding(dp(6f), dp(2f), dp(2f), dp(2f));
        clearBtn.setClickable(true);
        HongqiHomePage.setDebouncedClick(clearBtn, 400L, v -> {
            logBuf.setLength(0);
            if (inlineLogView != null) {
                inlineLogView.setText("日志已清空");
            }
        });
        logHead.addView(clearBtn);
        rightCard.addView(logHead, lhlp);

        inlineLogScroll = new ScrollView(this);
        inlineLogScroll.setVerticalScrollBarEnabled(false);
        inlineLogScroll.setBackground(HongqiHomePage.roundedCard(
                dark ? 0xFF0F131C : 0xFFF4F6FA,
                dark ? 0xFF232A3B : 0xFFE5E9F2,
                dp(14f), stroke1));
        inlineLogScroll.setPadding(dp(12f), dp(8f), dp(12f), dp(8f));

        inlineLogView = new TextView(this);
        inlineLogView.setTextColor(dark ? 0xFFB8E6CF : 0xFF343C4A);
        inlineLogView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 10.5f : 11.5f);
        inlineLogView.setLineSpacing(dp(2.5f), 1f);
        inlineLogView.setTypeface(Typeface.MONOSPACE);
        inlineLogScroll.addView(inlineLogView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (twoColumn) {
            rightCard.addView(inlineLogScroll, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.32f));
            columns.addView(rightCard, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.50f));
        } else {
            rightCard.addView(inlineLogScroll, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(160f)));
            columns.addView(rightCard, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        try {
            if (getWindow() != null) {
                getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                        dark ? 0xFF0E1014 : 0xFFEDEFF4));
            }
        } catch (Throwable ignored) {}
        setContentView(page);

        logBuf.append("红旗车联 · 仪表与智驾工具已就绪。\n");
        logBuf.append("环境检测：").append(fwInfo.shortBadge()).append("\n");
        if (fwInfo.is3092Family) {
            logBuf.append("适配说明：3092 原厂已是 1920×720 全屏，已自动隐藏 3110 V14/高清选项，保留 30/12 FPS 推流帧率通道。\n");
        } else if (!fwInfo.isStrict3110 && fwInfo.isHs5SosCapable) {
            logBuf.append("适配说明：当前 HS5 ").append(fwInfo.versionLabel)
                    .append("，已自动隐藏 3110 V14/高清选项，保留兼容的 30/12 FPS 与本机支持功能。\n");
        } else if (!fwInfo.isStrict3110) {
            logBuf.append("适配说明：通用设备模式（").append(fwInfo.versionLabel)
                    .append("），已自动隐藏车机专属功能，仅展示当前设备支持项。\n");
        }
        if (inlineLogView != null) {
            inlineLogView.setText(logBuf.toString().trim());
        }

        // 首次进入仅当当前设备存在车机底层刷写或原车联动项时弹出免责声明；通用设备不打断
        SharedPreferences discPrefs = getSharedPreferences(PREFS_DISCLAIMER, 0);
        if (hasVehicleTools && !discPrefs.getBoolean(KEY_DISCLAIMER_ACCEPTED, false)) {
            page.post(() -> {
                if (!isFinishing() && (Build.VERSION.SDK_INT < 17 || !isDestroyed())) {
                    showDisclaimerDialog(true);
                }
            });
        }
    }

    /**
     * 傻瓜式默认页「仪表与座舱」：三页常用功能（01 全屏 / 02 高清 / 03 360）加一页工程实验入口（04 实验）。
     * 热点的开关、名称与密码不在这里，统一由主设置界面管理。
     * 其余工程工具与实时日志仅保留源码，不再在简版页开放入口。
     */
    private void buildSimpleCockpit() {
        buildSimpleCockpit(simpleCockpitPage);
    }

    private void buildSimpleCockpit(final int pageIndex) {
        simpleCockpitPage = pageIndex;
        setTitle("仪表与座舱");
        inlineLogView = null;
        inlineLogScroll = null;

        final boolean dark = HongqiHomePage.isDarkMode(this);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float widthDp = MerchantScreenAdapter.logicalWidthDp(dm);
        float heightDp = MerchantScreenAdapter.logicalHeightDp(dm);
        boolean compact = heightDp < 480f;

        final int bgPage = dark ? 0xFF0C0E12 : 0xFFF4F5F7;
        final int surface = dark ? 0xFF161920 : 0xFFFFFFFF;
        final int surfaceSoft = dark ? 0xFF1F242E : 0xFFECEEF2;
        final int hairline = dark ? 0xFF252A35 : 0xFFE5E7EC;
        final int textPrimary = dark ? 0xFFF3F5F8 : 0xFF111318;
        final int textSecondary = dark ? 0xFF9BA3B4 : 0xFF5D6472;
        final int textMuted = dark ? 0xFF697284 : 0xFF8890A0;
        final int accent = dark ? 0xFFE5394E : 0xFFC81E32;
        final int ok = dark ? 0xFF34D399 : 0xFF15803D;
        final int warn = dark ? 0xFFFBBF24 : 0xFFB45309;
        final int stroke1 = Math.max(1, dp(1f));

        try {
            if (getWindow() != null) {
                getWindow().setStatusBarColor(bgPage);
                getWindow().setNavigationBarColor(bgPage);
                getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bgPage));
            }
        } catch (Throwable ignored) {
        }
        applyImmersiveFullscreen();

        int outerH = dp(widthDp > 900f ? 32f : 18f);
        int outerV = dp(compact ? 10f : 16f);
        int gap = dp(compact ? 10f : 14f);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(bgPage);
        page.setPadding(outerH, outerV, outerH, outerV + dp(compact ? 10f : 16f));

        // ---- 顶栏 ----
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView backBtn = new TextView(this);
        backBtn.setText("←  返回首页");
        backBtn.setTextColor(textPrimary);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        backBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setPadding(dp(16f), 0, dp(16f), 0);
        backBtn.setBackground(HongqiHomePage.pressableButton(surface, surfaceSoft, dp(12f), hairline, stroke1));
        backBtn.setClickable(true);
        backBtn.setFocusable(true);
        HongqiHomePage.setDebouncedClick(backBtn, v -> finish());
        HongqiHomePage.attachPressBounce(backBtn);
        topBar.addView(backBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44f)));

        View vLine = new View(this);
        vLine.setBackgroundColor(hairline);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(Math.max(1, dp(1f)), dp(16f));
        vlp.leftMargin = dp(10f);
        vlp.rightMargin = dp(10f);
        topBar.addView(vLine, vlp);

        Bitmap badgeBmp = HongqiHomePage.getBadgeBitmap(this);
        if (badgeBmp != null) {
            ImageView badge = new ImageView(this);
            badge.setImageBitmap(badgeBmp);
            badge.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(26f), dp(26f));
            blp.rightMargin = dp(8f);
            topBar.addView(badge, blp);
        }

        TextView titleTv = new TextView(this);
        titleTv.setText("仪表与座舱");
        titleTv.setTextColor(textPrimary);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 17f : 19f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        topBar.addView(titleTv);

        topBar.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView envBadge = new TextView(this);
        envBadge.setText(fwInfo.isHs5SosCapable ? "HS5 车机已就绪" : "通用设备");
        envBadge.setTextColor(fwInfo.isHs5SosCapable ? ok : warn);
        envBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        envBadge.setPadding(dp(10f), dp(5f), dp(10f), dp(5f));
        envBadge.setBackground(HongqiHomePage.roundedCard(
                fwInfo.isHs5SosCapable ? (dark ? 0xFF14281F : 0xFFE4F2EB) : (dark ? 0xFF2C2114 : 0xFFF8EEDD),
                fwInfo.isHs5SosCapable ? (dark ? 0xFF235341 : 0xFFB5DDC9) : (dark ? 0xFF57411F : 0xFFEBD3A8),
                dp(9f), stroke1));
        envBadge.setClickable(true);
        HongqiHomePage.setDebouncedClick(envBadge, v -> showEnvironmentDetailDialog());
        topBar.addView(envBadge);

        TextView disclaimerBtn = new TextView(this);
        disclaimerBtn.setText("安全须知");
        disclaimerBtn.setTextColor(textSecondary);
        disclaimerBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        disclaimerBtn.setGravity(Gravity.CENTER);
        disclaimerBtn.setPadding(dp(12f), 0, dp(12f), 0);
        disclaimerBtn.setClickable(true);
        HongqiHomePage.setDebouncedClick(disclaimerBtn, v -> showDisclaimerDialog(false));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f));
        dlp.leftMargin = dp(8f);
        topBar.addView(disclaimerBtn, dlp);

        page.addView(topBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48f)));

        // ---- 三项座舱导航（全屏仪表 / 中控高清 / 转向 360）+ 底部常驻「实验功能」直达卡 ----
        final int safePage = Math.max(0, Math.min(pageIndex, 2));
        simpleCockpitPage = safePage;
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabBar.setBackground(HongqiHomePage.roundedCard(surfaceSoft, hairline, dp(16f), stroke1));
        int segPad = dp(4f);
        tabBar.setPadding(segPad, segPad, segPad, segPad);
        String[] tabTitles = new String[]{"全屏仪表", "中控高清", "转向 360"};
        for (int i = 0; i < tabTitles.length; i++) {
            final int idx = i;
            boolean active = i == safePage;
            TextView tab = new TextView(this);
            tab.setText(tabTitles[i]);
            tab.setTextColor(active ? 0xFFFFFFFF : textSecondary);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 15f : 16f);
            tab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tab.setGravity(Gravity.CENTER);
            tab.setBackground(active
                    ? HongqiHomePage.roundedCard(accent, accent, dp(12f), 0)
                    : HongqiHomePage.pressableButton(0x00000000, surface, dp(12f), 0, 0));
            tab.setClickable(true);
            tab.setFocusable(true);
            HongqiHomePage.setDebouncedClick(tab, v -> {
                if (simpleCockpitPage == idx) {
                    return;
                }
                buildSimpleCockpit(idx);
            });
            HongqiHomePage.attachPressBounce(tab);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) {
                lp.leftMargin = dp(4f);
            }
            tabBar.addView(tab, lp);
        }
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(compact ? 48f : 52f));
        tabLp.topMargin = dp(compact ? 8f : 12f);
        page.addView(tabBar, tabLp);

        // ---- 内容卡片 ----
        LinearLayout contentCard = makeSimpleSectionCard(surface, hairline, stroke1,
                pageTitle(safePage), pageSubtitle(safePage), textPrimary, textSecondary, compact);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        if (safePage == 0) {
            final boolean sosReady = fwInfo.isHs5SosCapable;
            String desc = fwInfo.is3092Family
                    ? "当前为 HS5 " + fwInfo.versionLabel + "：原厂已是 1920×720 全屏，支持调整 12 / 30 FPS 推流上限。"
                    : (sosReady
                    ? "支持检测仪表内网并一键全屏 V14（仅运动主题）、还原原车与 12 / 30 FPS 推流。"
                    : "当前设备未检测到 HS5 仪表通道，全屏与帧率功能仅在红旗 HS5 车机可用。");
            body.addView(makeSimpleHintText(desc, textSecondary, compact));
            body.addView(makeSimpleActionButton("打开全屏与帧率设置", true,
                    surface, surfaceSoft, hairline, textPrimary, stroke1, compact, v -> {
                        if (!sosReady) {
                            Toast.makeText(this, "仅红旗 HS5 车机支持全屏与帧率设置", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        showClusterFlashMenu();
                    }));
            body.addView(makeSimpleHintText(
                    "进入后按顺序操作：先检测仪表内网连接，再一键全屏 V14 或切换 12 / 30 FPS；操作时保持驻车 P 挡。",
                    textMuted, compact));
        } else if (safePage == 1) {
            final String cur = HdDisplaySwitcher.current(this);
            body.addView(makeSimpleHintText(
                    "当前显示：" + (cur.contains("1920") ? "1920×720 高清" : "原厂默认")
                            + "（仅校验 HS5 3110 系统；投屏中勿应用）。",
                    textSecondary, compact));
            final TextView hdVal = makeSimpleValueText(
                    cur.contains("1920") ? "1920×720" : "原厂默认", textSecondary);
            body.addView(makeSimpleNavRow("中控高清显示", "应用 1920×720 / 恢复原尺寸", hdVal,
                    textPrimary, textMuted, textSecondary, compact, v -> showHdDialog(hdVal)));
            if (fwInfo.isHs5SosCapable) {
                body.addView(makeDivider(hairline));
                body.addView(makeSimpleSwitchRow(dark, "每次开启自动高清", "车机启动后自动应用 1920×720",
                        KeepAliveBoot.isAutoHdOn(this), textPrimary, textMuted, compact, (b, on) -> {
                            if (togglingGuard) return;
                            KeepAliveBoot.setAutoHd(this, on);
                            append(on ? "✓ 已开启开机自动高清（仅 3110 生效）" : "已关闭开机自动高清");
                        }));
            }
            body.addView(makeSimpleHintText("应用高清会重启显示服务；恢复原尺寸会同步关闭自动高清。", textMuted, compact));
        } else {
            final boolean vehicleSvcReady = fwInfo.hasHqVehicle && fwInfo.hasHvCtrl;
            if (!vehicleSvcReady) {
                body.addView(makeSimpleHintText(
                        "当前设备未检测到原车 360 服务（HQVehicleService / HVCtrlService）。",
                        textSecondary, compact));
            } else {
                final Switch lowSpeedSw = new Switch(this);
                final Switch turnAvmSw = new Switch(this);
                body.addView(makeSimpleSwitchRow(dark, "转向灯唤起 360", "车速低于 17 km/h 时生效；双闪不触发",
                        KeepAliveBoot.isTurnAvmOn(this), textPrimary, textMuted, compact, turnAvmSw, (b, on) -> {
                            if (togglingGuard) return;
                            try {
                                KeepAliveBoot.setTurnAvm(this, on);
                                if (!on && lowSpeedSw.isChecked()) {
                                    togglingGuard = true;
                                    lowSpeedSw.setChecked(false);
                                    togglingGuard = false;
                                    KeepAliveBoot.setLowSpeedAvm(this, false);
                                }
                                append(on ? "✓ 已开启转向灯 360 联动" : "已关闭转向灯 360 联动");
                            } catch (Throwable t) {
                                togglingGuard = true;
                                b.setChecked(!on);
                                togglingGuard = false;
                                append("✗ 转向灯 360 切换失败：" + t.getClass().getSimpleName());
                            }
                        }));
                body.addView(makeDivider(hairline));
                body.addView(makeSimpleSwitchRow(dark, "备选：低于 12 km/h 唤起 360",
                        "需开启上方开关；仪表连接失败两分钟后生效",
                        KeepAliveBoot.isLowSpeedAvmOn(this), textPrimary, textMuted, compact, lowSpeedSw, (b, on) -> {
                            if (togglingGuard) return;
                            if (on && !KeepAliveBoot.isTurnAvmOn(this)) {
                                togglingGuard = true;
                                b.setChecked(false);
                                togglingGuard = false;
                                Toast.makeText(this, "请先开启「转向灯唤起 360」", Toast.LENGTH_LONG).show();
                                return;
                            }
                            KeepAliveBoot.setLowSpeedAvm(this, on);
                            append(on ? "✓ 已开启低速 360 备选" : "已关闭低速 360 备选");
                        }));
            }
        }

        attachSimpleCardBody(contentCard, body, true);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        cardLp.topMargin = gap;
        page.addView(contentCard, cardLp);

        // ---- 底部常驻「实验功能」直达卡片（原 04 实验页收口，避免空页且随时一触直达）----
        LinearLayout labCard = new LinearLayout(this);
        labCard.setOrientation(LinearLayout.VERTICAL);
        labCard.setBackground(HongqiHomePage.roundedCard(surface, hairline, dp(18f), stroke1));
        labCard.setPadding(dp(compact ? 14f : 18f), dp(compact ? 6f : 8f),
                dp(compact ? 14f : 18f), dp(compact ? 6f : 8f));
        labCard.addView(makeSimpleNavRow("实验功能", "自动切地图 / 只读中心 / 按键监控",
                makeSimpleValueText("进入", textSecondary),
                textPrimary, textMuted, textSecondary, compact, v -> enterFullToolbox()));
        LinearLayout.LayoutParams labLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        labLp.topMargin = dp(compact ? 8f : 12f);
        page.addView(labCard, labLp);

        setContentView(page);
        append("仪表与座舱已就绪。");
    }

    /** P1-1：简版页 → 实验页（buildFullToolbox）唯一入口；返回键/顶栏返回简版。 */
    void enterFullToolbox() {
        if (fullToolsMode) {
            return;
        }
        fullToolsMode = true;
        buildFullToolbox();
    }

    /** 参照实现 Z.java case 6：开启前弹确认框；点「开启」才写 pref 并前台启动服务。 */
    private void confirmAutoMapEnable(final CompoundButton b) {
        showTrackedDialog(new android.app.AlertDialog.Builder(this)
                .setTitle(AUTO_MAP_CONFIRM_TITLE)
                .setMessage(AUTO_MAP_CONFIRM_MESSAGE)
                .setNegativeButton("取消", (d, which) -> bounceSwitch(b, false))
                .setPositiveButton("开启", (d, which) -> enableAutoMap(b))
                .setOnCancelListener(d -> bounceSwitch(b, false))
                .create());
    }

    private void enableAutoMap(CompoundButton b) {
        try {
            AutoNaviLinkService.setEnabled(this, true);
            append("✓ 已开启 CarPlay 导航联动仪表（监听副屏 mDisplayId=1）");
        } catch (Throwable t) {
            bounceSwitch(b, false);
            append("✗ 导航联动切换失败：" + t.getClass().getSimpleName());
        }
    }

    /** 参照实现 Z.java case 6 关闭分支（Z.java:146-150）：停服务并提示「…已关闭并保存」。 */
    private void disableAutoMap(CompoundButton b) {
        try {
            AutoNaviLinkService.setEnabled(this, false);
            append(AUTO_MAP_LOG_DISABLED);
        } catch (Throwable t) {
            bounceSwitch(b, true);
            append("✗ 导航联动切换失败：" + t.getClass().getSimpleName());
        }
    }

    private void bounceSwitch(CompoundButton b, boolean checked) {
        togglingGuard = true;
        b.setChecked(checked);
        togglingGuard = false;
    }

    private static String pageTitle(int pageIndex) {
        switch (pageIndex) {
            case 0:
                return "全屏仪表";
            case 1:
                return "中控高清";
            case 2:
                return "转向 360";
            default:
                return "实验功能";
        }
    }

    private static String pageSubtitle(int pageIndex) {
        switch (pageIndex) {
            case 0:
                return "仅运动主题；按顺序升级，可还原原车。";
            case 1:
                return "投屏尺寸与自动全屏。";
            case 2:
                return "转向灯唤起原车全景影像。";
            default:
                return "工程工具与实时日志；实验项退出 App 后自动复位。";
        }
    }

    private TextView makeSimpleActionButton(String label, boolean primary, int surface, int surfaceSoft,
                                            int hairline, int textPrimary, int stroke1,
                                            boolean compact, View.OnClickListener onClick) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(primary ? 0xFFFFFFFF : textPrimary);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 15f : 16.5f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(primary
                ? HongqiHomePage.primaryRedButton(dp(14f))
                : HongqiHomePage.pressableButton(surface, surfaceSoft, dp(14f), hairline, stroke1));
        btn.setClickable(true);
        btn.setFocusable(true);
        HongqiHomePage.setDebouncedClick(btn, onClick);
        HongqiHomePage.attachPressBounce(btn);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(compact ? 48f : 52f));
        lp.topMargin = dp(10f);
        btn.setLayoutParams(lp);
        return btn;
    }

    private TextView makeSimpleHintText(String text, int color, boolean compact) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 13.5f : 14.5f);
        tv.setLineSpacing(dp(3f), 1f);
        tv.setPadding(0, dp(4f), 0, dp(4f));
        return tv;
    }

    private LinearLayout makeSimpleSectionCard(int surface, int hairline, int stroke1,
                                               String title, String subtitle,
                                               int textPrimary, int textSecondary, boolean compact) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(HongqiHomePage.roundedCard(surface, hairline, dp(20f), stroke1));
        card.setPadding(dp(compact ? 14f : 16f), dp(compact ? 12f : 14f),
                dp(compact ? 14f : 16f), dp(compact ? 10f : 12f));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(textPrimary);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 18f : 20f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextColor(textSecondary);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(2f);
        slp.bottomMargin = dp(compact ? 4f : 6f);
        card.addView(s, slp);
        return card;
    }

    private void attachSimpleCardBody(LinearLayout card, LinearLayout list, boolean scrollable) {
        if (scrollable) {
            ScrollView sv = new ScrollView(this);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(list, new ViewGroup.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            card.addView(sv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            card.addView(list, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
    }

    private TextView makeSimpleValueText(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setSingleLine(true);
        return tv;
    }

    private LinearLayout makeSimpleNavRow(String title, String subtitle, TextView valueView,
                                          int textPrimary, int textMuted, int textSecondary,
                                          boolean compact, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(compact ? 46f : 50f));
        row.setPadding(0, dp(4f), 0, dp(4f));
        row.setClickable(true);
        row.setFocusable(true);
        HongqiHomePage.setDebouncedClick(row, onClick);
        HongqiHomePage.attachPressBounce(row);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(textPrimary);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextColor(textMuted);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        texts.addView(s);

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(8f);
        row.addView(texts, tlp);

        if (valueView != null) {
            valueView.setGravity(Gravity.CENTER_VERTICAL);
            valueView.setMaxLines(1);
            valueView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            vlp.rightMargin = dp(6f);
            row.addView(valueView, vlp);
        }

        TextView chevron = new TextView(this);
        chevron.setText("›");
        chevron.setTextColor(textSecondary);
        chevron.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        row.addView(chevron);
        return row;
    }

    private LinearLayout makeSimpleSwitchRow(boolean dark, String title, String subtitle, boolean checked,
                                             int textPrimary, int textMuted, boolean compact,
                                             CompoundButton.OnCheckedChangeListener listener) {
        return makeSimpleSwitchRow(dark, title, subtitle, checked, textPrimary, textMuted,
                compact, null, listener);
    }

    private LinearLayout makeSimpleSwitchRow(boolean dark, String title, String subtitle, boolean checked,
                                             int textPrimary, int textMuted, boolean compact,
                                             Switch existingSw,
                                             CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(compact ? 46f : 50f));
        row.setPadding(0, dp(4f), 0, dp(4f));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(textPrimary);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextColor(textMuted);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        texts.addView(s);

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(8f);
        row.addView(texts, tlp);

        Switch sw = existingSw != null ? existingSw : new Switch(this);
        HongqiSubPageEnhancer.styleCrispSwitch(this, sw, dark);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            if (sw.isEnabled()) {
                sw.toggle();
            }
        });
        return row;
    }

    /**
     * 全屏沉浸式，对齐首页 CarPlayHostActivity 的做法（prepareEdgeToEdgeWindow + applyFullscreenMode）：
     * 1. setDecorFitsSystemWindows(false)：窗口铺满整屏（含系统栏区域），否则隐藏导航栏后底部留黑边
     * 2. 系统栏颜色与页面背景一致，临时呼出时不突兀
     * 3. 隐藏状态栏 + 导航栏（sticky 模式，滑动临时呼出后自动隐藏）
     */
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
        // 弹窗/切走再回来后系统栏会重新出现，重新进入沉浸式
        if (hasFocus) {
            applyImmersiveFullscreen();
        }
    }

    @Override
    protected void onDestroy() {
        FawClusterKeyController.cancelLearning();
        for (Dialog d : new ArrayList<>(activeDialogs)) {
            try {
                if (d != null && d.isShowing()) {
                    d.dismiss();
                }
            } catch (Throwable ignored) {
            }
        }
        activeDialogs.clear();
        super.onDestroy();
    }

    // ---- 免责声明与环境详情弹窗 ----

    private void showDisclaimerDialog(final boolean mandatory) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackground(HongqiHomePage.roundedCard(
                dark ? 0xFF131722 : 0xFFF7F8FB,
                dark ? 0xFF283146 : 0xFFE4E8F0,
                dp(14f), Math.max(1, dp(0.8f))));
        sv.setPadding(dp(14f), dp(12f), dp(14f), dp(12f));

        TextView tv = new TextView(this);
        tv.setText("一、性质与范围说明\n"
                + "本工具仅用于个人、非盈利的车机显示优化、仪表投屏联动与技术研究，不代表一汽红旗或任何原车/软件厂商。\n\n"
                + "二、严格适用条件（防止不支持条件下硬刷）\n"
                + "1. 「一键全屏 V14」「还原原厂四文件」「中控高清 1920×720 / 开机自动高清」"
                + "仅严格校验并支持 22 款红旗 HS5 3110 车机系统（3092 固件实证原厂已是 1920×720 全屏且为新版多 KZB 架构，无 DashBoard_Main.kzb，无需也不允许刷 3110 V14；非 3110 均自动安全拦截）。\n"
                + "2. 「推流帧率 30 FPS / 12 FPS」与「检测仪表内网连接」：经固件实证，3110 / 3092 / 3090 共用同一 SOS(172.30.100.11)、vmdisplay-wayland 与 wayland_vm.service（仅调整 -l 帧率参数，不改分辨率），均支持安全调整；非红旗 HS5 实车自动拦截。\n"
                + "3. 「一键全屏 V14」仅适配 3110 仪表【运动主题】，刷入前必须先点击「检测仪表内网连接」核验 SOS 连通性及四文件 SHA-256 指纹，且 SOS 分区需预留 ≥16 MB 可用空间。\n"
                + "4. 「转向灯 360 全景联动」「低速 360 备选」「CarPlay 导航联动仪表」依赖原车 360 硬件及 HQVehicleService / HVCtrlService / SOS 内网服务；360 仅在车速低于 17 km/h（备选 < 12 km/h）生效且双闪不触发。\n"
                + "5. 「仪表布局」「仪表配色」需 CarPlay 连接并具备独立仪表副屏；「后台保活」「智能夜间模式」全机型支持。\n\n"
                + "三、实车安全操作规范\n"
                + "• 涉及刷写仪表文件或修改系统显示属性的操作会重启仪表/显示服务（weston / cluster-hmi / wayland_vm / surfaceflinger），请务必在【车辆完全静止、挂入 P 挡、蓄电池供电稳定】状态下操作。\n"
                + "• 执行一键全屏 V14 或还原原车前，请先让【仪表退出地图界面】；执行中控高清切换前，【投屏中请勿应用】。\n"
                + "• 首次刷入 V14 建议选择保存「用户初始四文件备份」（仅存一次不覆盖），便于随时原样恢复。\n"
                + "• 任何辅助联动功能均不能替代驾驶员观察，请始终以原车仪表警示灯、故障提示和实际路况为准，切勿在行驶中操作本页设置。\n\n"
                + "四、免责条款\n"
                + "底层文件修改、系统属性调整及跨版本车机差异均存在潜在黑屏、重启或显示异常风险。使用者在点击确认前应自行核实车型与系统版本，并自行承担使用、修改、维护及恢复过程中产生的一切直接或间接后果。");
        tv.setTextColor(dark ? 0xFFD0D7E3 : 0xFF2B3240);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setLineSpacing(dp(3.5f), 1f);
        sv.addView(tv);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(265f)));

        final Dialog[] holder = new Dialog[1];
        if (mandatory) {
            holder[0] = createHongqiDialog(
                    "免责声明与安全须知",
                    "请完整阅读适用条件与风险提示后再使用本工具箱",
                    sv,
                    "不同意并返回", v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        finish();
                    },
                    "我已阅读并同意", v -> {
                        getSharedPreferences(PREFS_DISCLAIMER, 0).edit()
                                .putBoolean(KEY_DISCLAIMER_ACCEPTED, true).apply();
                        append("✓ 已阅读并同意《免责声明与安全须知》");
                        if (holder[0] != null) holder[0].dismiss();
                    });
            holder[0].setCancelable(false);
        } else {
            holder[0] = createHongqiDialog(
                    "免责声明与安全须知",
                    "当前环境：" + fwInfo.shortBadge(),
                    sv,
                    null, null,
                    "我已知晓", null);
        }
        showTrackedDialog(holder[0]);
    }

    private void showEnvironmentDetailDialog() {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        SosFlashChannel.ProbeResult probe = SosFlashChannel.getLastProbe();
        TextView tv = new TextView(this);
        StringBuilder sb = new StringBuilder();
        sb.append("• 识别系统版本：").append(fwInfo.versionLabel).append("\n");
        sb.append("• 仪表架构判定：").append(fwInfo.is3092Family
                ? "博泰 Qisi 多 KZB（和 3092 同源，原厂自带 1920×720 + fullmap.kzb，不用刷 V14）"
                : (fwInfo.isStrict3110
                ? "东软单 KZB（DashBoard_Main.kzb，原厂 1030×509，支持 V14 全屏）"
                : (fwInfo.isHs5SosCapable
                ? "东软单 KZB 族（无 Qisi 服务，与 3110 同源、无 fullmap.kzb，请先点「检测仪表内网连接」核验）"
                : "非红旗 HS5 车机"))).append("\n");
        sb.append("• 3110 四文件/高清校验：").append(fwInfo.isStrict3110
                ? "✓ 通过（显示 V14 / 原厂还原 / 中控高清）"
                : (fwInfo.is3092Family
                ? "ℹ 博泰 Qisi 原厂已 1920×720 全屏（无需也不允许刷 3110 V14）"
                : "ℹ 需经下方 SOS 探针确认单 KZB 指纹后方可使用")).append("\n");
        sb.append("• SOS 帧率通道 (172.30.100.11)：").append(fwInfo.isHs5SosCapable
                ? "✓ 适用（3110/3092/3090 共用，支持 30/12 FPS 与 SOS 探针）"
                : "ℹ 非 HS5 实车（已自动隐藏）").append("\n");
        sb.append("• 原车车辆服务 (HQVehicleService)：").append(fwInfo.hasHqVehicle ? "✓ 已就绪" : "✗ 未检测到").append("\n");
        sb.append("• 原车按键/焦点服务 (HVCtrlService)：").append(fwInfo.hasHvCtrl ? "✓ 已就绪" : "✗ 未检测到").append("\n");
        sb.append("• 独立仪表副屏 (Display>0)：").append(fwInfo.hasClusterDisplay ? "✓ 已检测到" : "未检测到（连接副屏后可用）").append("\n");
        sb.append("• 博泰 Qisi 服务：").append(fwInfo.isQisi ? "是（3092/Qisi 族）" : "否").append("\n");
        sb.append("• 最近 SOS 仪表探针：").append(probe == null ? "尚未检测（刷 V14 前需在菜单中先检测）" : probe.profileName + " / " + probe.fps + " FPS").append("\n");
        if (fwInfo.rawIds != null && !fwInfo.rawIds.isEmpty()) {
            sb.append("\n系统检测标识：\n").append(fwInfo.rawIds);
        }
        tv.setText(sb.toString());
        tv.setTextColor(dark ? 0xFFC5CDDC : 0xFF343C4A);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
        tv.setLineSpacing(dp(3.5f), 1f);
        showTrackedDialog(createHongqiDialog("当前设备与适配条件检测",
                "对照原方案规则实时检测各项功能前置条件", tv,
                null, null, "关闭", null));
    }

    private void showBlockNotice(String title, String message) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        TextView tv = new TextView(this);
        tv.setText(message + "\n\n如需核对完整适用条件，请点击顶栏「⚠ 免责声明」或环境徽章查看。");
        tv.setTextColor(dark ? 0xFFE5C4C4 : 0xFF5A2525);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setLineSpacing(dp(4f), 1f);
        showTrackedDialog(createHongqiDialog(title, "前置条件未满足，系统已自动拦截以防误操作", tv,
                "查看免责声明", v -> showDisclaimerDialog(false),
                "我知道了", null));
    }

    private void showRiskConfirmDialog(String title, String subtitle, String checklist,
                                       String confirmLabel, final Runnable onConfirm) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        TextView tv = new TextView(this);
        tv.setText(checklist);
        tv.setTextColor(dark ? 0xFFD5DCE8 : 0xFF2B3240);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setLineSpacing(dp(4f), 1f);
        final Dialog[] holder = new Dialog[1];
        holder[0] = createHongqiDialog(title, subtitle, tv,
                "取消", v -> {
                    if (holder[0] != null) holder[0].dismiss();
                },
                confirmLabel, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    onConfirm.run();
                });
        showTrackedDialog(holder[0]);
    }

    // ---- 红旗 HS5 统一风格弹窗（日/夜双色同步） ----

    /** 弹窗窗口同步沉浸式：Dialog 是独立窗口，弹出抢焦点时若它不隐藏系统栏，系统栏会闪现一下 */
    private void applyImmersiveToDialog(Dialog d) {
        try {
            android.view.Window w = d.getWindow();
            if (w == null) return;
            WindowCompat.setDecorFitsSystemWindows(w, false);
            WindowInsetsControllerCompat c = new WindowInsetsControllerCompat(w, w.getDecorView());
            c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsetsCompat.Type.systemBars());
        } catch (Throwable ignored) {
        }
    }

    private void showTrackedDialog(Dialog d) {
        showTrackedDialog(d, null);
    }

    private void showTrackedDialog(Dialog d, Runnable onDismiss) {
        if (d == null || isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) {
            if (onDismiss != null) {
                try {
                    onDismiss.run();
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        applyImmersiveToDialog(d);
        activeDialogs.add(d);
        d.setOnDismissListener(dlg -> {
            activeDialogs.remove(d);
            if (onDismiss != null) {
                try {
                    onDismiss.run();
                } catch (Throwable ignored) {
                }
            }
        });
        d.show();
    }

    private Dialog createHongqiDialog(String title, String subtitle, View bodyView,
                                      String leftBtnText, View.OnClickListener onLeft,
                                      String rightBtnText, View.OnClickListener onRight) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        int textPrimary = dark ? 0xFFF3F5F9 : 0xFF17191E;
        int textSecondary = dark ? 0xFF8C94A3 : 0xFF6B7280;
        int dividerColor = dark ? 0xFF252B3A : 0xFFECEEF4;
        int btnFill = dark ? 0xFF222836 : 0xFFF2F4F8;
        int btnPressed = dark ? 0xFF2D3548 : 0xFFE4E8F0;
        int btnStroke = dark ? 0xFF2E3648 : 0xFFE3E7EE;
        int stroke1 = Math.max(1, dp(0.8f));

        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(HongqiHomePage.satinCard(dark, dp(22f), stroke1));
        card.setPadding(dp(22f), dp(20f), dp(22f), dp(18f));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View accentBar = new View(this);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(dark ? 0xFFE34663 : 0xFFC82A48);
        barBg.setCornerRadius(dp(99f));
        accentBar.setBackground(barBg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(3.2f), dp(16f));
        blp.rightMargin = dp(10f);
        head.addView(accentBar, blp);

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextColor(textPrimary);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(titleTv);
        card.addView(head);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = new TextView(this);
            subTv.setText(subtitle);
            subTv.setTextColor(textSecondary);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(4f);
            card.addView(subTv, slp);
        }

        View div = makeDivider(dividerColor);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f)));
        dlp.topMargin = dp(12f);
        dlp.bottomMargin = dp(12f);
        card.addView(div, dlp);

        if (bodyView != null) {
            DisplayMetrics dmBody = getResources().getDisplayMetrics();
            int maxBodyH = Math.round(dmBody.heightPixels * 0.45f);
            ViewGroup.LayoutParams origLp = bodyView.getLayoutParams();
            int targetH = ViewGroup.LayoutParams.WRAP_CONTENT;
            if (origLp != null && origLp.height > 0) {
                targetH = Math.min(origLp.height, maxBodyH);
            } else if (bodyView instanceof ScrollView) {
                targetH = maxBodyH;
            }
            card.addView(bodyView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, targetH));
        }

        if (leftBtnText != null || rightBtnText != null) {
            LinearLayout footer = new LinearLayout(this);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            flp.topMargin = dp(16f);
            int btnH = dp(40f);
            float btnR = dp(11f);

            if (leftBtnText != null) {
                TextView lb = new TextView(this);
                lb.setText(leftBtnText);
                lb.setTextColor(textPrimary);
                lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                lb.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                lb.setGravity(Gravity.CENTER);
                lb.setPadding(dp(18f), 0, dp(18f), 0);
                lb.setBackground(HongqiHomePage.pressableButton(btnFill, btnPressed, btnR, btnStroke, stroke1));
                lb.setClickable(true);
                lb.setOnClickListener(v -> {
                    if (onLeft != null) onLeft.onClick(v);
                });
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, btnH);
                llp.rightMargin = dp(10f);
                footer.addView(lb, llp);
            }
            if (rightBtnText != null) {
                TextView rb = new TextView(this);
                rb.setText(rightBtnText);
                rb.setTextColor(0xFFFFFFFF);
                rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                rb.setTypeface(Typeface.DEFAULT_BOLD);
                rb.setGravity(Gravity.CENTER);
                rb.setPadding(dp(22f), 0, dp(22f), 0);
                rb.setBackground(HongqiHomePage.primaryRedButton(btnR));
                rb.setClickable(true);
                rb.setOnClickListener(v -> {
                    if (onRight != null) {
                        onRight.onClick(v);
                    } else {
                        dialog.dismiss();
                    }
                });
                footer.addView(rb, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, btnH));
            }
            card.addView(footer, flp);
        }

        dialog.setContentView(card);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int dialogW = Math.min(dp(580f), Math.round(dm.widthPixels * 0.74f));
            dialog.getWindow().setLayout(dialogW, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return dialog;
    }

    private LinearLayout makeDialogChoiceRow(String title, String sub, boolean selected, Integer colorDot,
                                             boolean locked, boolean dark, View.OnClickListener onClick) {
        int textPrimary = dark ? 0xFFF3F5F9 : 0xFF17191E;
        int textSecondary = dark ? 0xFF8C94A3 : 0xFF6B7280;
        int accent = dark ? 0xFFE34663 : 0xFFC82A48;
        int stroke1 = Math.max(1, dp(0.8f));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14f), dp(10f), dp(14f), dp(10f));
        int bg = locked
                ? (dark ? 0xFF161922 : 0xFFF1F2F5)
                : (selected ? (dark ? 0xFF281922 : 0xFFFFF3F5) : (dark ? 0xFF1D2230 : 0xFFF5F7FB));
        int bd = locked
                ? (dark ? 0xFF252A38 : 0xFFE2E5EC)
                : (selected ? accent : (dark ? 0xFF2B3346 : 0xFFE8ECF2));
        row.setBackground(HongqiHomePage.roundedCard(bg, bd, dp(12f), selected ? Math.max(2, stroke1) : stroke1));
        if (locked) {
            row.setAlpha(0.72f);
        }
        row.setClickable(true);
        row.setOnClickListener(onClick);

        if (colorDot != null) {
            View dot = new View(this);
            GradientDrawable dbg = new GradientDrawable();
            dbg.setShape(GradientDrawable.OVAL);
            dbg.setColor(colorDot);
            dot.setBackground(dbg);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(12f), dp(12f));
            dlp.rightMargin = dp(10f);
            row.addView(dot, dlp);
        }

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(locked ? textSecondary : (selected ? (dark ? 0xFFFFFFFF : accent) : textPrimary));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f);
        t.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = new TextView(this);
            s.setText(sub);
            s.setTextColor(textSecondary);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            texts.addView(s);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (locked) {
            TextView lockTag = new TextView(this);
            lockTag.setText("已锁定");
            lockTag.setTextColor(dark ? 0xFFF87171 : 0xFFC82A48);
            lockTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            lockTag.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(lockTag);
        } else if (selected) {
            TextView check = new TextView(this);
            check.setText("✓");
            check.setTextColor(accent);
            check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            check.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(check);
        }

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(8f);
        row.setLayoutParams(rlp);
        return row;
    }

    private void showLayoutPicker(final TextView valueBadge) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        String cur = MerchantUi.getSavedLayout(this);
        String[] subs = {
                "全景 CarPlay 地图垫底 + 左右透明双表盘（推荐）",
                "隐藏左右双表盘，整屏展示 CarPlay 地图",
                "深色底双表盘 + 中间导航指引卡片",
                "深色底双表盘 + 居中极简时钟"
        };
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final Dialog[] holder = new Dialog[1];
        for (int i = 0; i < MerchantUi.LAYOUT_IDS.length; i++) {
            final int idx = i;
            final String modeId = MerchantUi.LAYOUT_IDS[i];
            list.addView(makeDialogChoiceRow(MerchantUi.LAYOUT_NAMES[i], subs[i],
                    modeId.equals(cur), null, false, dark, v -> {
                        UltraClusterWindow.applyClusterLayout(this, modeId);
                        valueBadge.setText(MerchantUi.LAYOUT_NAMES[idx]);
                        append("✓ 仪表布局已切换为：" + MerchantUi.LAYOUT_NAMES[idx]);
                        if (holder[0] != null) holder[0].dismiss();
                    }));
        }
        holder[0] = createHongqiDialog("选择仪表布局",
                "适用条件：连接 CarPlay 且具备独立仪表副屏（不修改原车底层，切换立即生效）",
                list, null, null, "取消", null);
        showTrackedDialog(holder[0]);
    }

    private static final int REQ_IMPORT_THEME_ZIP = 0x7E01;

    private void requestThemePackageImport() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_IMPORT_THEME_ZIP);
        } catch (Throwable t) {
            append("导入主题包失败：无法打开文件选择器 " + t.getClass().getSimpleName());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT_THEME_ZIP || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
            if (in == null) throw new IllegalArgumentException("Theme package is empty");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 64L * 1024 * 1024) {
                    throw new IllegalArgumentException("Theme package exceeds 64 MiB");
                }
                bos.write(buf, 0, n);
            }
            String id = com.carup.car.ultra.UltraThemePackage.importZip(this, bos.toByteArray());
            append("✓ 主题包已导入：" + id);
            android.widget.Toast.makeText(this, "主题包已导入：" + id, android.widget.Toast.LENGTH_SHORT).show();
            com.carup.car.ultra.UltraEapBridge.onClusterLayoutSelected(
                    com.carup.car.ultra.MerchantUi.getSavedLayout(this));
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            append("✗ 主题包导入失败：" + msg);
            android.widget.Toast.makeText(this, "主题包导入失败：" + msg, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void showThemePicker(final TextView valueBadge) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        int cur = MerchantUi.getSavedThemeIndex(this);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        final Dialog[] holder = new Dialog[1];
        // Ultra 主题包布局/调色板切换（Theme 44C9FA31EC 等）：按主题 layout × palette 列出可选组合
        try {
            com.carup.car.ultra.UltraThemePackage.Theme theme =
                    com.carup.car.ultra.UltraThemePackage.loadTheme(this);
            if (theme != null) {
                com.carup.car.ultra.UltraThemePackage.Selection curSel =
                        com.carup.car.ultra.UltraThemePackage.currentSelection(this, theme);
                for (final com.carup.car.ultra.UltraThemePackage.Layout tl : theme.clusterLayouts) {
                    final java.util.List<String> paletteIds = new java.util.ArrayList<>();
                    for (String pid : theme.palettes.keySet()) {
                        if (tl.palettes == null || tl.palettes.isEmpty() || tl.palettes.contains(pid)) {
                            paletteIds.add(pid);
                        }
                    }
                    if (paletteIds.isEmpty() && tl.palettes != null) paletteIds.addAll(tl.palettes);
                    for (final String pid : paletteIds) {
                        final String lid = tl.id;
                        boolean selected = curSel != null && lid.equals(curSel.layoutId)
                                && pid.equals(curSel.paletteId);
                        int color = 0xFF94A3B8;
                        try {
                            String[] colors = theme.palettes.get(pid);
                            if (colors != null && colors[0].startsWith("#") && colors[0].length() >= 7) {
                                color = (int) Long.parseLong(colors[0].substring(1, Math.min(colors[0].length(), 9)), 16)
                                        | 0xFF000000;
                            }
                        } catch (Throwable ignored) {
                        }
                        String layoutTag = ("MapsMedia".equalsIgnoreCase(tl.name)
                                || "DB7C6944-5DFF-58DF-94E9-91006781FA93".equalsIgnoreCase(lid))
                                ? tl.name + "（全屏地图）" : tl.name;
                        list.addView(makeDialogChoiceRow(layoutTag + " · " + pid, null,
                                selected, color, false, dark, v -> {
                                    if (com.carup.car.ultra.UltraThemePackage.selectClusterLayout(
                                            this, lid, pid)) {
                                        com.carup.car.ultra.UltraEapBridge.applySavedThemeToNative(this);
                                        valueBadge.setText("● " + layoutTag + " · " + pid);
                                        append("✓ 仪表主题布局已切换为：" + layoutTag + " / " + pid);
                                    }
                                    if (holder[0] != null) holder[0].dismiss();
                                }));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 主题包 zip 手动导入（ACTION_OPEN_DOCUMENT）
        list.addView(makeDialogChoiceRow("导入主题包 (.zip)…", "从文件选择 Ultra 主题包 zip 并校验安装",
                false, 0xFF38BDF8, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    requestThemePackageImport();
                }));
        try {
            com.carup.car.ultra.UltraThemePackage.Theme theme =
                    com.carup.car.ultra.UltraThemePackage.loadTheme(this);
            if (theme != null && !theme.centerLayouts.isEmpty()) {
                final android.content.SharedPreferences usp =
                        getSharedPreferences("hqplay_ultra", MODE_PRIVATE);
                String curCL = usp.getString("center_layout", "");
                String curCP = usp.getString("center_palette", "");
                for (final com.carup.car.ultra.UltraThemePackage.CenterLayout cl : theme.centerLayouts) {
                    for (final com.carup.car.ultra.UltraThemePackage.Wallpaper wp : cl.wallpapers) {
                        boolean selected = cl.id.equals(curCL) && wp.palette.equals(curCP);
                        list.addView(makeDialogChoiceRow("中心屏: " + cl.name + " · " + wp.name, null,
                                selected, 0xFF94A3B8, false, dark, v -> {
                                    if (com.carup.car.ultra.UltraThemePackage.selectCenterLayout(
                                            this, cl.id, wp.id)) {
                                        com.carup.car.ultra.UltraEapBridge.sendLayoutAction(
                                                "layout", "Center_Display", cl.id, wp.palette, true);
                                        valueBadge.setText("● 中心屏 " + cl.name + " · " + wp.name);
                                        append("✓ 中心屏布局已切换为：" + cl.name + " / " + wp.name);
                                    }
                                    if (holder[0] != null) holder[0].dismiss();
                                }));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < MerchantUi.THEME_NAMES.length; i++) {
            final int idx = i;
            list.addView(makeDialogChoiceRow(MerchantUi.THEME_NAMES[i], null,
                    i == cur, MerchantUi.THEME_PREVIEW_COLORS[i], false, dark, v -> {
                        UltraClusterWindow.applyClusterTheme(this, idx);
                        valueBadge.setText("● " + MerchantUi.THEME_NAMES[idx]);
                        valueBadge.setTextColor(MerchantUi.THEME_PREVIEW_COLORS[idx]);
                        append("✓ 仪表配色已切换为：" + MerchantUi.THEME_NAMES[idx]);
                        if (holder[0] != null) holder[0].dismiss();
                    }));
        }
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(290f)));
        holder[0] = createHongqiDialog("选择仪表主题配色",
                "适用条件：全机型支持（仅作用于软件自绘表盘层，连接 CarPlay 时同步生效）",
                sv, null, null, "取消", null);
        showTrackedDialog(holder[0]);
    }

    private void showHdDialog(final TextView valueBadge) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        if (!fwInfo.isHs5SosCapable) {
            String msg = fwInfo.nonSosBlockMessage("中控高清显示（1920×720）");
            append("✗ " + msg);
            showBlockNotice("中控高清显示已锁定", msg);
            return;
        }
        // 参照实现 B（字节码 574-591）在后台任务里读尺寸。v2 改前在主线程同步读，
        // DisplayManager 取不到时回落 dumpsys 最多卡约 4 秒。这里先用缓存值建对话框，没缓存再到后台补读。
        String cur = HdDisplaySwitcher.currentCached(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        TextView condCard = new TextView(this);
        condCard.setText("适用条件（对齐原方案 02 高清）：\n"
                + "• 支持 3110 / 3090 单 KZB；3092 原厂已是 1920×720，应用会自动跳过\n"
                + "• 投屏中勿应用；应用后会重启显示服务（surfaceflinger），屏幕会短暂黑屏\n"
                + "• 需车机 setprop 权限；恢复原尺寸需有备份，并同步关闭「开机自动应用高清」");
        condCard.setTextColor(dark ? 0xFFE8C88A : 0xFF7C4D0B);
        condCard.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        condCard.setLineSpacing(dp(2.5f), 1f);
        condCard.setPadding(dp(12f), dp(9f), dp(12f), dp(9f));
        condCard.setBackground(HongqiHomePage.roundedCard(
                dark ? 0xFF1D1A18 : 0xFFFFF9EC,
                dark ? 0xFF473722 : 0xFFF1DCAC,
                dp(11f), Math.max(1, dp(0.8f))));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(10f);
        list.addView(condCard, clp);

        final Dialog[] holder = new Dialog[1];
        list.addView(makeDialogChoiceRow("应用高清 1920×720",
                "写入 nested-display 属性并重启显示服务，首次自动备份原尺寸",
                cur.contains("1920"), null, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    showRiskConfirmDialog(
                            "确认切换为 1920×720？",
                            "操作前请核对以下条件",
                            "• 当前未处于 CarPlay 投屏状态\n"
                                    + "• 车辆静止且处于 P 挡、供电稳定\n"
                                    + "• 将写入 debug.hwc.nested-display 并重启 surfaceflinger（屏幕短暂闪烁）",
                            "确认应用", () -> bg(() -> {
                                String res = HdDisplaySwitcher.apply1920(this, this::append);
                                append(res);
                                // apply1920 返回前已刷新尺寸缓存，这里不再在主线程同步补读。
                                runOnUiThread(() -> valueBadge.setText(
                                        HdDisplaySwitcher.currentCached(this).contains("1920") ? "1920×720" : "原厂默认"));
                            }));
                }));
        list.addView(makeDialogChoiceRow("恢复原厂默认分辨率",
                "还原原显示属性并同步关闭「开机自动应用高清」",
                !cur.contains("1920"), null, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    showRiskConfirmDialog(
                            "确认恢复原厂分辨率？",
                            "将还原备份尺寸（无备份按 1030×509）并重启显示服务",
                            "• 请确保当前未处于 CarPlay 投屏中、P 挡供电稳定\n"
                                    + "• 恢复原尺寸会同步关闭「开机自动应用高清」",
                            "确认还原", () -> bg(() -> {
                                String res = HdDisplaySwitcher.restore(this, this::append);
                                append(res);
                                runOnUiThread(() -> valueBadge.setText("原厂默认"));
                            }));
                }));
        holder[0] = createHongqiDialog("中控高清显示（仅 HS5 3110）", "当前状态：" + cur, list,
                null, null, "取消", null);
        showTrackedDialog(holder[0]);
        if (!HdDisplaySwitcher.hasCachedActual()) {
            // 参照实现 o.1（字节码 295-326）：读不到时在原文本后追加「尺寸暂未读到，请稍后检查。」
            bg(() -> {
                String full = HdDisplaySwitcher.current(this);
                append(HdDisplaySwitcher.hasCachedActual()
                        ? "当前显示：" + full
                        : "当前状态：" + cur + "\n尺寸暂未读到，请稍后检查。");
            });
        }
    }

    private void showWheelLayoutMenu(final TextView wheelBadge, final TextView layoutBadge) {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        final boolean enabled = FawClusterKeyController.isEnabled(this);
        final int boundCode = FawClusterKeyController.getBoundKeyCode(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final Dialog[] holder = new Dialog[1];

        list.addView(makeDialogChoiceRow(
                "学习方向盘按键",
                fwInfo.hasHvCtrl
                        ? "已检测到红旗 HVCtrlService，点击后按下方向盘实体键绑定"
                        : "当前设备无原车按键服务，点击后可按本机实体键/音量键测试学习",
                false, null, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    startWheelKeyLearning(wheelBadge);
                }));

        if (boundCode > 0) {
            list.addView(makeDialogChoiceRow(
                    enabled ? "暂停方向盘切换" : "开启方向盘切换",
                    enabled ? "暂时停用已绑定的方向盘按键" : "恢复使用已绑定的方向盘按键循环切换仪表布局",
                    enabled, null, false, dark, v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        FawClusterKeyController.setEnabled(this, !enabled);
                        wheelBadge.setText(FawClusterKeyController.getBoundSummary(this));
                        append(!enabled ? "✓ 已开启方向盘切换仪表布局" : "已暂停方向盘切换仪表布局");
                    }));
        }

        list.addView(makeDialogChoiceRow(
                "立即切换下一个仪表布局（测试）",
                "模拟按一次方向盘按键，按顺序循环切换 4 种仪表布局",
                false, null, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    String nextName = FawClusterKeyController.cycleNextLayout(this);
                    layoutBadge.setText(layoutLabel(MerchantUi.getSavedLayout(this)));
                    append("✓ 已循环切换仪表布局 → " + nextName);
                }));

        if (boundCode > 0) {
            list.addView(makeDialogChoiceRow(
                    "清除按键绑定",
                    "解除当前绑定的方向盘实体键",
                    false, null, false, dark, v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        FawClusterKeyController.clearBinding(this);
                        wheelBadge.setText(FawClusterKeyController.getBoundSummary(this));
                        append("已清除方向盘仪表布局按键绑定");
                    }));
        }

        holder[0] = createHongqiDialog("方向盘切换仪表布局",
                "当前状态：" + FawClusterKeyController.getBoundSummary(this)
                        + " ｜ 原车按键服务：" + (fwInfo.hasHvCtrl ? "就绪" : "未检测到"),
                list, null, null, "取消", null);
        showTrackedDialog(holder[0]);
    }

    private void startWheelKeyLearning(final TextView wheelBadge) {
        final TextView msgTv = new TextView(this);
        boolean dark = HongqiHomePage.isDarkMode(this);
        msgTv.setText("正在连接红旗原车按键服务，请按下方向盘上的目标实体键…\n（按返回键可取消学习）");
        msgTv.setTextColor(dark ? 0xFFC5CDDC : 0xFF424B5C);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        msgTv.setLineSpacing(dp(4f), 1f);
        msgTv.setPadding(dp(4f), dp(4f), dp(4f), dp(6f));

        final Dialog[] learnDlgHolder = new Dialog[1];
        final Dialog learnDlg = createHongqiDialog(
                "等待按下方向盘按键", "学习成功后将自动启用 4 种仪表布局循环切换", msgTv,
                null, null, "取消", v -> {
                    FawClusterKeyController.cancelLearning();
                    if (learnDlgHolder[0] != null) {
                        try { learnDlgHolder[0].dismiss(); } catch (Throwable ignored) {}
                    }
                });
        learnDlgHolder[0] = learnDlg;
        learnDlg.setOnDismissListener(d -> {
            activeDialogs.remove(learnDlg);
            FawClusterKeyController.cancelLearning();
        });
        activeDialogs.add(learnDlg);
        applyImmersiveToDialog(learnDlg);
        learnDlg.show();

        FawClusterKeyController.startLearning(this, new FawClusterKeyController.LearnCallback() {
            @Override
            public void onLearned(int keyCode, String keyName) {
                runOnUiThread(() -> {
                    try {
                        if (learnDlg.isShowing()) learnDlg.dismiss();
                    } catch (Throwable ignored) {}
                    wheelBadge.setText(FawClusterKeyController.getBoundSummary(ClusterToolsActivity.this));
                    append("✓ 方向盘切布局按键已学习：" + keyName + " (keyCode=" + keyCode + ")");
                });
            }

            @Override
            public void onStatus(String msg) {
                runOnUiThread(() -> {
                    msgTv.setText(msg + "\n（按返回键可取消学习）");
                    append(msg);
                });
            }
        });
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (FawClusterKeyController.onLocalKeyEvent(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void exportIncidentArchiveNow() {
        append("正在生成结构化故障诊断包...");
        bg(() -> {
            File out = IncidentArchiveManager.captureNow(this, "MANUAL_CLUSTER_TOOLS");
            runOnUiThread(() -> {
                if (out != null && out.exists()) {
                    long kb = Math.max(1L, out.length() / 1024L);
                    String msg = "✓ 故障诊断包已保存（" + kb + " KB）：" + out.getAbsolutePath();
                    append(msg);
                    Toast.makeText(this, "✓ 已导出诊断包：" + out.getName(), Toast.LENGTH_LONG).show();
                } else {
                    append("✗ 故障诊断包导出失败");
                    Toast.makeText(this, "故障诊断包导出失败", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void showHwKeyMonitorDialog() {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        final int textSecondary = dark ? 0xFF9CA3AF : 0xFF4B5563;
        final StringBuilder monLog = new StringBuilder();
        monLog.append(fwInfo.hasHvCtrl
                ? "正在连接 faw.system.viewservice/.HVCtrlService...\n"
                : "⚠ 未检测到 HVCtrlService，仍尝试直连订阅（what=16/18/17）...\n");

        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220f));
        sv.setLayoutParams(svlp);

        final TextView logTv = new TextView(this);
        logTv.setText(monLog.toString().trim());
        logTv.setTextColor(textSecondary);
        logTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setLineSpacing(dp(2.5f), 1f);
        sv.addView(logTv);

        final Messenger[] remoteHolder = new Messenger[1];
        final boolean[] boundFlag = new boolean[1];

        Handler replyHandler = new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                if (msg == null) return;
                if (msg.what == 18) {
                    Bundle data = msg.getData();
                    if (data != null && getClassLoader() != null) {
                        data.setClassLoader(getClassLoader());
                    }
                    Parcelable ev = data != null ? data.getParcelable("HARD_KEY_EVENT") : null;
                    if (ev == null && msg.obj instanceof Parcelable) {
                        ev = (Parcelable) msg.obj;
                    }
                    String line = String.format(java.util.Locale.ROOT,
                            "KEY what=18 arg1=%d arg2=%d event=%s",
                            msg.arg1, msg.arg2, ev != null ? ev.toString() : String.valueOf(msg.obj));
                    monLog.append(line).append('\n');
                    logTv.setText(monLog.toString().trim());
                    sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
                    append(line);
                } else {
                    String line = "MSG what=" + msg.what + " arg1=" + msg.arg1 + " arg2=" + msg.arg2;
                    monLog.append(line).append('\n');
                    logTv.setText(monLog.toString().trim());
                }
            }
        };
        final Messenger localMessenger = new Messenger(replyHandler);

        final ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                try {
                    Messenger remote = new Messenger(service);
                    remoteHolder[0] = remote;
                    Message reg = Message.obtain(null, 16);
                    reg.replyTo = localMessenger;
                    remote.send(reg);
                    monLog.append("✓ 已连接 HVCtrlService，已发送订阅 what=16\n请按压方向盘/中控实体按键测试...\n");
                    logTv.setText(monLog.toString().trim());
                } catch (Throwable t) {
                    monLog.append("✗ 发送 what=16 失败：").append(t.getClass().getSimpleName()).append('\n');
                    logTv.setText(monLog.toString().trim());
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                remoteHolder[0] = null;
                monLog.append("HVCtrlService 已断开\n");
                logTv.setText(monLog.toString().trim());
            }
        };

        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName("faw.system.viewservice", "faw.system.viewservice.HVCtrlService"));
            boundFlag[0] = bindService(intent, conn, Context.BIND_AUTO_CREATE);
            if (!boundFlag[0]) {
                monLog.append("✗ bindService 返回 false\n");
                logTv.setText(monLog.toString().trim());
            }
        } catch (Throwable t) {
            monLog.append("✗ 绑定失败：").append(t.getClass().getSimpleName()).append(' ').append(t.getMessage()).append('\n');
            logTv.setText(monLog.toString().trim());
        }

        final Dialog[] holder = new Dialog[1];
        holder[0] = createHongqiDialog(
                "原车实体按键实时监控",
                "faw.system.viewservice/.HVCtrlService（关闭对话框自动注销并解绑）",
                sv,
                null, null,
                "停止并关闭", v -> {
                    if (holder[0] != null) holder[0].dismiss();
                });
        showTrackedDialog(holder[0], () -> {
            Messenger remote = remoteHolder[0];
            remoteHolder[0] = null;
            if (remote != null) {
                try {
                    Message unreg = Message.obtain(null, 17);
                    unreg.replyTo = localMessenger;
                    remote.send(unreg);
                } catch (Throwable ignored) {
                }
            }
            if (boundFlag[0]) {
                boundFlag[0] = false;
                try {
                    unbindService(conn);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void showClusterFlashMenu() {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        final boolean is3110 = fwInfo.isStrict3110;
        final boolean sosOk = fwInfo.isHs5SosCapable;
        if (!sosOk) {
            return;
        }
        final SosFlashChannel.ProbeResult probe = SosFlashChannel.getLastProbe();
        final boolean showV14 = is3110 || (!fwInfo.is3092Family && !fwInfo.isQisi && probe != null && probe.v14Compatible);
        final boolean showAcrnNaviTest = fwInfo.isHs5AcrnVehicle() && !fwInfo.isQisi;

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);

        // 顶部参照实现前置条件与实时校验卡片
        TextView condBox = new TextView(this);
        StringBuilder cb = new StringBuilder();
        cb.append("适用条件（已自动隐藏当前系统不支持的操作）：\n");
        cb.append("① 车机版本：").append(fwInfo.is3092Family
                ? "✓ HS5 " + fwInfo.versionLabel + "（多 KZB，原厂已 1920×720；仅 30/12 FPS）"
                : "✓ HS5 " + fwInfo.versionLabel + "（单 KZB：V14 四文件 + 30/12 FPS）").append("\n");
        cb.append("② 仪表内网与指纹：").append(probe == null
                ? "⚠ 未检测（刷 V14 前必先点击下方「1. 检测仪表内网连接」）"
                : (probe.v14Compatible
                ? "✓ " + probe.profileName + " ｜ " + probe.fps + " FPS（通过）"
                : (probe.fpsCompatible
                ? "✓ " + probe.profileName + " ｜ " + probe.fps + " FPS（探针通过，可按原方案流程刷入）"
                : "⚠ " + probe.profileName + "（探针通过，可按原方案流程刷入）"))).append("\n");
        cb.append("③ 实车条件：").append(fwInfo.is3092Family
                ? "3092 多 KZB 不支持 V14/还原，仅可改帧率；请车辆静止挂【P 挡】、供电稳定。"
                : "V14 请使用运动主题并退出仪表地图；全部操作须车辆静止挂【P 挡】、供电稳定。");
        condBox.setText(cb.toString());
        condBox.setTextColor(dark ? 0xFFE8C88A : 0xFF7C4D0B);
        condBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        condBox.setLineSpacing(dp(2.5f), 1f);
        condBox.setPadding(dp(12f), dp(9f), dp(12f), dp(9f));
        condBox.setBackground(HongqiHomePage.roundedCard(
                dark ? 0xFF1D1A18 : 0xFFFFF9EC,
                dark ? 0xFF473722 : 0xFFF1DCAC,
                dp(11f), Math.max(1, dp(0.8f))));
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cblp.bottomMargin = dp(10f);
        list.addView(condBox, cblp);

        final Dialog[] holder = new Dialog[1];
        int step = 1;

        // 检测仪表内网连接（3110 / 3092 / 3090 共用 SOS 通道）
        list.addView(makeDialogChoiceRow(
                (step++) + ". 检测仪表内网连接（3110/3092/3090 通用）",
                "连接 SOS 172.30.100.11，自动识别 3110 单 KZB / 3092 多 KZB、当前分辨率、帧率与初始备份",
                probe != null && (probe.v14Compatible || probe.fpsCompatible), null, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    ssh(true, s -> SosFlashChannel.checkConnection(this, s, this::append));
                }));

        // 一键全屏 V14（严格 3110；与参照实现一致：只要探针成功即可刷入）
        if (showV14) {
            String v14Sub = probe != null
                    ? "一次性刷入四文件（1920×720，保留当前 " + probe.fps + " FPS）；仅运动主题、仪表勿处地图界面"
                    : "需先执行上方「1. 检测仪表内网连接」确认仪表配置后刷入";
            list.addView(makeDialogChoiceRow(
                    (step++) + ". 一键全屏 V14（单 KZB · 1920×720）",
                    v14Sub,
                    probe != null && probe.isAlreadyV14, null, false, dark, v -> {
                        if (probe == null) {
                            showBlockNotice("请先检测仪表连接",
                                    "与原方案一致，刷入「一键全屏 V14」前必须先执行「1. 检测仪表内网连接」，确认当前仪表配置与服务状态后才允许安装。");
                            return;
                        }
                        if (holder[0] != null) holder[0].dismiss();
                        showRiskConfirmDialog(
                                "确认刷入一键全屏 V14？",
                                "请逐条核对以下前置条件（约 1–2 分钟，切勿断电）",
                                "1. 当前仪表主题为【运动主题】\n"
                                        + "2. 当前仪表【未处于地图界面】\n"
                                        + "3. 车辆静止且已挂入【P 挡】，蓄电池供电稳定\n"
                                        + "4. 首次刷入将询问是否保存用户初始四文件备份（保留当前 " + probe.fps + " FPS）\n"
                                        + "5. 刷入后将重启 weston / cluster-hmi / connect-hmi / wayland_vm 服务，仪表会短暂黑屏重启",
                                "确认刷入 V14", () -> ssh(s -> SosFlashChannel.flash(this, s, 4, this::append)));
                    }));
        }

        // 恢复原厂仪表（3110 / 3090 单 KZB 可用；3092 多 KZB 禁止显示）
        if (showV14) {
            list.addView(makeDialogChoiceRow(
                    (step++) + ". 恢复原厂仪表（仅 3110 · 优先用户初始备份）",
                    "优先还原用户初始四文件（原样恢复帧率）；无档案则还原内置原厂 1030×509、12 FPS",
                    false, null, false, dark, v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        showRiskConfirmDialog(
                                "确认还原原车仪表？",
                                "操作前请核对驻车安全条件",
                                "• 优先还原用户首次保存的初始四文件（尺寸与帧率原样恢复）\n"
                                        + "• 若无可用用户备份，则使用内置原厂四文件（1030×509、12 FPS）\n"
                                        + "• 请确认：仪表勿处于地图界面、保持驻车 P 挡且供电稳定\n"
                                        + "• 注意：中控投屏尺寸需在「中控高清显示」单独恢复",
                                "确认还原", () -> ssh(s -> SosFlashChannel.flash(this, s, 1, this::append)));
                    }));
        }

        // 30 FPS 与 12 FPS（3110 / 3092 / 3090 共用 SOS wayland_vm.service）
        list.addView(makeDialogChoiceRow(
                (step++) + ". 推流帧率：30 FPS（3110/3092/3090 通用推荐）",
                "仅修改 wayland_vm.service 的 -l 30 参数并重启推流服务，保留原分辨率（3092 原厂 1920×720 不受影响）",
                probe != null && probe.fps == 30, null, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    showRiskConfirmDialog(
                            "设置推流上限为 30 FPS？",
                            "适用 3110 / 3092 / 3090；修改 -l 30 并重启 wayland_vm.service",
                            "• 仅调整推流帧率上限（12 → 30 FPS），不修改原车分辨率与 KZB 文件\n"
                                    + "• 实际帧率取决于车机性能；请保持驻车 P 挡和供电稳定\n"
                                    + "• 修改期间仪表地图画面会短暂重启",
                            "继续设置", () -> ssh(s -> SosFlashChannel.setFrameRate(this, s, 30, this::append)));
                }));

        list.addView(makeDialogChoiceRow(
                (step++) + ". 推流帧率：12 FPS（3110/3092/3090 原厂默认）",
                "恢复 wayland_vm.service 为原厂 12 FPS 推流上限，保留原分辨率",
                probe != null && probe.fps == 12, null, false, dark, v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    showRiskConfirmDialog(
                            "恢复原车 12 FPS？",
                            "适用 3110 / 3092 / 3090；修改 -l 12 并重启 wayland_vm.service",
                            "• 将恢复为原车默认 12 FPS 推流上限（不改分辨率）\n"
                                    + "• 请保持驻车 P 挡和供电稳定",
                            "继续恢复", () -> ssh(s -> SosFlashChannel.setFrameRate(this, s, 12, this::append)));
                }));

        // 清理旧版冗余备份
        if (sosOk) {
            list.addView(makeDialogChoiceRow(
                    (step++) + ". 清理旧版冗余备份",
                    "安全清理重复或已校验的旧版修改档备份，保留用户初始档案与有效定制档案",
                    false, null, false, dark, v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        ssh(s -> {
                            // 参照实现 RunnableC0007d0 case 1 —— 只有成功才显示「清理完成」，
                            // 失败记「旧版备份清理未完成」并弹提示。v2 改前成败都追加一行 ✓。
                            boolean ok = SosFlashChannel.cleanLegacyBackupsResult(this, s, this::append);
                            if (!ok) {
                                append("✗ 旧版备份清理未完成");
                                runOnUiThread(() -> Toast.makeText(
                                        this, "备份清理未完成", Toast.LENGTH_LONG).show());
                            }
                            return ClusterToolsPolicy.cleanBackupsDoneLine(ok);
                        });
                    }));
        }

        // 进入/退出仪表地图测试（仅东软 3110/3090 D-Bus）
        if (showAcrnNaviTest) {
            list.addView(makeDialogChoiceRow(
                    (step++) + ". 手动测试：进入仪表地图（实验·东软 D-Bus）",
                    "通过 SOS D-Bus 发送 setNaviShow 测试信号，不修改系统文件",
                    false, null, false, dark, v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        bg(() -> SosFlashChannel.emitNavi(true, this::append));
                    }));

            list.addView(makeDialogChoiceRow(
                    (step++) + ". 手动测试：退出仪表地图（实验·东软 D-Bus）",
                    "通过 SOS D-Bus 发送 setNaviHide 测试信号，不修改系统文件",
                    false, null, false, dark, v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        bg(() -> SosFlashChannel.emitNavi(false, this::append));
                    }));
        }

        sv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(330f)));
        holder[0] = createHongqiDialog(
                (is3110 || showV14) ? "仪表全屏与推流上限（V14 / 30·12）"
                        : (!fwInfo.is3092Family && !fwInfo.isQisi
                        ? "仪表全屏与推流上限（先检测指纹 / 30·12）"
                        : "仪表推流上限（原厂全屏，30 / 12）"),
                (is3110 || showV14) ? "V14 须先检指纹确认单 KZB；30/12 FPS 支持 3110/3092/3090 共用通道"
                        : (!fwInfo.is3092Family && !fwInfo.isQisi
                        ? "请先点击「1. 检测仪表内网连接」：若指纹为单 KZB 将自动解锁 V14 全屏，否则仅保留 30/12 FPS"
                        : "3092 原厂已是 1920×720 全屏，保留兼容的 SOS 检测与 30/12 FPS 帧率调整"),
                sv, null, null, "关闭", null);
        showTrackedDialog(holder[0]);
    }

    private void showLogDialog() {
        final boolean dark = HongqiHomePage.isDarkMode(this);
        int boxFill = dark ? 0xFF0F131C : 0xFFF4F6FA;
        int boxStroke = dark ? 0xFF232A3B : 0xFFE3E7F0;
        int logTextColor = dark ? 0xFFB8E6CF : 0xFF2B3240;

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackground(HongqiHomePage.roundedCard(boxFill, boxStroke, dp(14f), Math.max(1, dp(0.8f))));
        sv.setPadding(dp(14f), dp(12f), dp(14f), dp(12f));

        final TextView tv = new TextView(this);
        tv.setText(logBuf.length() == 0 ? "暂无运行日志" : logBuf.toString().trim());
        tv.setTextColor(logTextColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setLineSpacing(dp(3.5f), 1f);
        tv.setTypeface(Typeface.MONOSPACE);
        sv.addView(tv);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(240f)));

        final Dialog[] holder = new Dialog[1];
        holder[0] = createHongqiDialog("运行日志", "记录仪表全屏、高清切换与智驾联动的实时执行状态", sv,
                "清空日志", v -> {
                    logBuf.setLength(0);
                    tv.setText("日志已清空");
                    if (inlineLogView != null) {
                        inlineLogView.setText("日志已清空");
                    }
                },
                "关闭", v -> {
                    if (holder[0] != null) holder[0].dismiss();
                });
        showTrackedDialog(holder[0]);
    }

    private String layoutLabel(String id) {
        for (int i = 0; i < MerchantUi.LAYOUT_IDS.length; i++) {
            if (MerchantUi.LAYOUT_IDS[i].equals(id)) {
                return MerchantUi.LAYOUT_NAMES[i];
            }
        }
        return MerchantUi.LAYOUT_NAMES[0];
    }

    // ---- 后台执行与静默日志记录 ----

    private interface SshTask {
        String run(Object session) throws Exception;
    }

    private void ssh(SshTask task) {
        ssh(false, task);
    }

    /**
     * latestOnly = true 只给「检测仪表内网连接」用：连点两次时只保留最后一次点击的结果
     * （参照实现 m0.1，字节码 45-63、171-192）。刷写、改帧率等任务不参与代际，免得它们的进度被后点的检测冲掉。
     */
    private void ssh(boolean latestOnly, SshTask task) {
        final int gen = latestOnly ? ++probeTaskGen : -1;
        final GuestSoftApLauncher.Reporter rep = line -> postSshLine(gen, line);
        append("正在连接仪表 SOS（172.30.100.11）…");
        bg(() -> {
            Object session = SosFlashChannel.connect(rep);
            if (session == null) {
                // （参照实现 m0.1，字节码 70-74）检测失败时把探针结果清空，
                // 刷写菜单随即回到「⚠ 未检测」，不再显示上一次的「（通过）」。
                SosFlashChannel.clearLastProbe();
                rep.log("✗ 无法登录 SOS（网络不可达或非实车环境）");
                return;
            }
            try {
                String result = task.run(session);
                if (result != null) {
                    rep.log(result);
                }
            } catch (Throwable t) {
                // 同上：任务抛异常说明这次没走完，缓存的探针结果不能继续当有效值用。
                SosFlashChannel.clearLastProbe();
                rep.log("✗ " + t.getClass().getSimpleName() + " " + t.getMessage());
            } finally {
                try {
                    session.getClass().getMethod("disconnect").invoke(session);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** 参照实现 m0.1（字节码 45-63）：回调先比对任务代际，再查 isFinishing() / isDestroyed()，不符即丢弃。 */
    private void postSshLine(final int gen, final String line) {
        runOnUiThread(() -> {
            if (!ClusterToolsPolicy.acceptSshCallback(gen, probeTaskGen, isFinishing(), isDestroyed())) {
                return;
            }
            appendOnUi(line);
        });
    }

    private void bg(Runnable r) {
        new Thread(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                append("✗ 异常：" + t.getClass().getSimpleName() + " " + t.getMessage());
            }
        }, "carup-tools").start();
    }

    private void append(final String line) {
        runOnUiThread(() -> appendOnUi(line));
    }

    /** 只在主线程调用。参照实现 RunnableC0005c0 case 1 追加后按 F0.d(str, 80, 6000) 截尾。 */
    private void appendOnUi(String line) {
        logBuf.append(line).append("\n");
        String kept = ClusterToolsPolicy.clampLog(logBuf.toString(),
                ClusterToolsPolicy.LOG_MAX_LINES, ClusterToolsPolicy.LOG_MAX_CHARS);
        if (kept.length() != logBuf.length()) {
            logBuf.setLength(0);
            logBuf.append(kept);
        }
        if (inlineLogView != null) {
            inlineLogView.setText(logBuf.toString().trim());
            if (inlineLogScroll != null) {
                inlineLogScroll.post(() -> inlineLogScroll.fullScroll(View.FOCUS_DOWN));
            }
        }
    }

    // ---- 红旗 HS5 极简 UI 构建辅助 ----

    private LinearLayout makeCard(boolean dark, int strokePx, int padH, int padV) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(HongqiHomePage.satinCard(dark, dp(22f), strokePx));
        HongqiHomePage.applySoftShadow(card, 4f, dark, false);
        card.setPadding(padH, padV, padH, padV);
        return card;
    }

    private LinearLayout sectionHeader(String title, String sub, int primary, int secondary, boolean ultraCompact) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(primary);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 14.5f : 16.5f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(secondary);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 10.5f : 11.5f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(2f);
        box.addView(s, slp);

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(ultraCompact ? 6f : 9f);
        box.setLayoutParams(blp);
        return box;
    }

    private TextView makeConditionChip(String text, int tone, boolean dark) {
        int bg, stroke, fg;
        if (tone == TONE_OK) {
            bg = dark ? 0xFF132A22 : 0xFFECFDF5;
            stroke = dark ? 0xFF1E4D3B : 0xFFA7F3D0;
            fg = dark ? 0xFF6EE7B7 : 0xFF047857;
        } else if (tone == TONE_BLOCK) {
            bg = dark ? 0xFF2D161C : 0xFFFEF2F2;
            stroke = dark ? 0xFF5F2531 : 0xFFFECACA;
            fg = dark ? 0xFFFCA5A5 : 0xFFB91C1C;
        } else {
            bg = dark ? 0xFF2B2214 : 0xFFFFFBEB;
            stroke = dark ? 0xFF55411F : 0xFFFDE68A;
            fg = dark ? 0xFFFCD34D : 0xFFB45309;
        }
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(6f), dp(2f), dp(6f), dp(2f));
        tv.setBackground(HongqiHomePage.roundedCard(bg, stroke, dp(6f), Math.max(1, dp(0.6f))));
        return tv;
    }

    private TextView makeValuePill(String text, boolean dark, int fill, int stroke, int strokePx) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(dark ? 0xFFD2D8E4 : 0xFF3E4552);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(9f), dp(4f), dp(9f), dp(4f));
        tv.setBackground(HongqiHomePage.roundedCard(fill, stroke, dp(8f), strokePx));
        return tv;
    }

    private LinearLayout makeMenuRow(
            String title, String condBadge, int condTone, String desc, TextView valueBadge,
            boolean dark, int primaryColor, int secondaryColor, boolean ultraCompact,
            View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ultraCompact ? 7f : 10f), 0, dp(ultraCompact ? 7f : 10f));
        row.setClickable(true);
        row.setFocusable(true);
        HongqiHomePage.setDebouncedClick(row, onClick);
        HongqiHomePage.attachPressBounce(row);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(primaryColor);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 13f : 14.2f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleLine.addView(t);

        if (condBadge != null && !condBadge.isEmpty()) {
            TextView chip = makeConditionChip(condBadge, condTone, dark);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(7f);
            titleLine.addView(chip, clp);
        }
        texts.addView(titleLine);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(secondaryColor);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 10f : 11f);
        d.setLineSpacing(dp(1.5f), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(3f);
        texts.addView(d, dlp);

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(8f);
        row.addView(texts, tlp);

        if (valueBadge != null) {
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            vlp.rightMargin = dp(6f);
            row.addView(valueBadge, vlp);
        }

        TextView chevron = new TextView(this);
        chevron.setText("›");
        chevron.setTextColor(secondaryColor);
        chevron.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        row.addView(chevron);
        return row;
    }

    private LinearLayout makeToggleRow(
            String title, String condBadge, int condTone, String desc, boolean checked, Switch existingSw,
            boolean dark, int primaryColor, int secondaryColor, boolean ultraCompact,
            CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ultraCompact ? 7f : 10f), 0, dp(ultraCompact ? 7f : 10f));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(primaryColor);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 13f : 14.2f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleLine.addView(t);

        if (condBadge != null && !condBadge.isEmpty()) {
            TextView chip = makeConditionChip(condBadge, condTone, dark);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(7f);
            titleLine.addView(chip, clp);
        }
        texts.addView(titleLine);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(secondaryColor);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, ultraCompact ? 10f : 11f);
        d.setLineSpacing(dp(1.5f), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(3f);
        texts.addView(d, dlp);

        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textLp.rightMargin = dp(8f);
        row.addView(texts, textLp);

        Switch sw = existingSw != null ? existingSw : new Switch(this);
        HongqiSubPageEnhancer.styleCrispSwitch(this, sw, dark);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void addSectionRow(LinearLayout list, View row, int dividerColor) {
        if (list.getChildCount() > 0) {
            list.addView(makeDivider(dividerColor));
        }
        list.addView(row);
    }

    private View makeDivider(int color) {
        View v = new View(this);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f))));
        return v;
    }

    private int dp(float v) {
        return MerchantScreenAdapter.dp(this, v);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyImmersiveFullscreen();
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }

    public static void open(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(ctx, ClusterToolsActivity.class);
            if (!(ctx instanceof Activity)) {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            ctx.startActivity(i);
            if (ctx instanceof Activity) {
                ((Activity) ctx).overridePendingTransition(0, 0);
            }
        } catch (Throwable t) {
            Toast.makeText(ctx, "工具页打开失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
        }
    }
}
