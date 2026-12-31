package com.shilapi.xcertplay.ui.settings

import android.content.Context
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.ZeroConfigConnectionPolicy
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.ui.home.CarUpConnectionErrorMapper
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.ui.components.rememberMerchantAdaptedDensity
import com.shilapi.xcertplay.ui.theme.LavenderSans
import com.shilapi.xcertplay.update.GitHubAppUpdater
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

enum class HongqiSettingsTab(val title: String, @param:DrawableRes val icon: Int) {
    CONNECTION("连接", R.drawable.ic_ms_wifi),
    DISPLAY("显示与性能", R.drawable.ic_ms_display_settings),
    AUDIO("音频与通话", R.drawable.ic_ms_graphic_eq),
    APPEARANCE("外观与车标", R.drawable.ic_ms_image),
    CLUSTER("仪表与方控", R.drawable.ic_ms_speed),
    ADVANCED("高级与诊断", R.drawable.ic_ms_settings),
}

private class SettingsPalette(dark: Boolean) {
    val bgPage = Color(if (dark) 0xFF0C0E12 else 0xFFF4F5F7)
    val bgCard = Color(if (dark) 0xFF161920 else 0xFFFFFFFF)
    val bgCardAlt = Color(if (dark) 0xFF1F242E else 0xFFF7F8FA)
    val border = Color(if (dark) 0xFF252A35 else 0xFFE5E7EC)
    val pillBg = Color(if (dark) 0xFF161920 else 0xFFFFFFFF)
    val pillNeutral = Color(if (dark) 0xFF1F242E else 0xFFECEEF2)
    val selectedBg = Color(if (dark) 0xFF2E141B else 0xFFFDECEE)
    val selectedBorder = Color(if (dark) 0xFF7A2635 else 0xFFE8A4AE)
    val textPrimary = Color(if (dark) 0xFFF3F5F8 else 0xFF14171F)
    val textSecondary = Color(if (dark) 0xFF9AA3B5 else 0xFF5C6370)
    val textMuted = Color(if (dark) 0xFF6C7588 else 0xFF8890A0)
    val accent = Color(if (dark) 0xFFE5394E else 0xFFC81E32)
    val badgeBg = Color(if (dark) 0xFF2E141B else 0xFFFDECEE)
    val okBg = Color(if (dark) 0xFF122920 else 0xFFE6F5EE)
    val okBorder = Color(if (dark) 0xFF225B44 else 0xFFB3DFCA)
    val okText = Color(if (dark) 0xFF3CC48E else 0xFF168A5C)
    val warnText = Color(if (dark) 0xFFEEA143 else 0xFFC47614)
    val ctaBrush = Brush.horizontalGradient(
        listOf(Color(0xFFC81E32), Color(0xFFB1172A), Color(0xFF9E1425)),
    )
}

/**
 * 设置页三分支（常用/高级/音频质量）统一使用的安全 insets 修饰符。
 *
 * Host Activity 走 edge-to-edge + IMMERSIVE_STICKY，导航栏被 InsetsController 隐藏后
 * safeDrawing 的 bottom 变 0，但三键导航车机/平板的系统保留区仍在（22081283C：1200×2000，
 * navigationBars / mandatorySystemGestures / tappableElement 均为 [0,1917][1200,2000] = 83px），
 * 底部「高级设置」「退出应用」会落进去。这里在 safeDrawing 基础上并上：
 *  - navigationBarsIgnoringVisibility：导航栏无论是否隐藏都避让（API 30+；以下返回 0）；
 *  - mandatorySystemGestures / systemGestures：系统强制手势区（API 29+；以下返回 0）。
 * union 取各边最大值，导航栏可见时不会重复叠加。
 */
@OptIn(ExperimentalLayoutApi::class)
private fun Modifier.settingsSafeInsetsPadding(): Modifier = composed {
    val insets = WindowInsets.safeDrawing
        .union(WindowInsets.navigationBarsIgnoringVisibility)
        .union(WindowInsets.mandatorySystemGestures)
        .union(WindowInsets.systemGestures)
    windowInsetsPadding(insets)
}

@Composable
fun HongqiSettingsScreen(
    darkMode: Boolean,
    selectedTab: HongqiSettingsTab,
    initialExpandHotspot: Boolean = false,
    initialOpenHotspotEditor: Boolean = false,
    onConsumedHotspotNavigation: () -> Unit = {},
    onSelectTab: (HongqiSettingsTab) -> Unit,
    isHs5SosCapable: Boolean,
    firmwareLabel: String,
    // Connection state
    bondedIphones: List<Pair<String, String>>,
    preferredBtMac: String,
    onSelectPreferredBtMac: (String) -> Unit,
    onOpenSystemBluetooth: () -> Unit,
    onOpenHotspotSystemSettings: () -> Unit,
    autoApEnabled: Boolean,
    onToggleAutoAp: (Boolean) -> Unit,
    autoApReady: Boolean,
    autoApStarting: Boolean,
    autoApError: String?,
    onRetryAutoAp: () -> Unit,
    wirelessEnabled: Boolean,
    onToggleWireless: (Boolean) -> Unit,
    wirelessHotspotMode: WirelessHotspotMode,
    onSelectHotspotMode: (WirelessHotspotMode) -> Unit,
    wifiHighPerformance: Boolean,
    onToggleWifiHighPerformance: (Boolean) -> Unit,
    manualHotspotSsid: String,
    manualHotspotPassphrase: String,
    manualHotspotBand: ManualHotspotBand,
    manualHotspotChannelText: String,
    manualHotspotSecurity: ManualHotspotSecurity,
    manualHotspotError: String?,
    manualHotspotConfigured: Boolean = manualHotspotSsid.isNotBlank(),
    onSaveManualHotspot: (ssid: String, pass: String, band: ManualHotspotBand, channelText: String, sec: ManualHotspotSecurity) -> Unit,
    autoConnectOnOpen: Boolean,
    onToggleAutoConnectOnOpen: (Boolean) -> Unit,
    autoStartOnBoot: Boolean,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    wiredChargeCurrentMa: Int,
    onSelectWiredChargeCurrentMa: (Int) -> Unit,
    usbAutoConfirmEnabled: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    // Appearance & Logo
    appearanceMode: String,
    onSelectAppearanceMode: (String) -> Unit,
    autoNightMode: Boolean,
    onToggleAutoNightMode: (Boolean) -> Unit,
    // Cluster & Wheel
    clusterEnabled: Boolean,
    onToggleClusterEnabled: (Boolean) -> Unit,
    clusterMirrorMain: Boolean,
    onToggleClusterMirrorMain: (Boolean) -> Unit,
    ultraSessionActive: Boolean,
    ultraNegotiatedRounds: Int,
    onResetUltraNegotiation: () -> Unit,
    clusterFps: Int,
    onSelectClusterFps: (Int) -> Unit,
    clusterSizeOverride: String,
    clusterSafeInsets: String,
    clusterViewInsets: String,
    onSaveClusterAdvancedInsets: (sizeOverride: String, safeInsets: String, viewInsets: String) -> Unit,
    /** 参照实现 ia.java:2847「仪表主题」：当前 Ultra 主题布局·调色板标签（无主题时为空）。 */
    clusterThemeLabel: String = "",
    /** 参照实现 ia.java:2847「仪表主题」→ sz(9)：列出主题包布局/调色板并切换。 */
    onOpenClusterTheme: () -> Unit = {},
    /** 参照实现 ia.java:2840「导航与歌词设置 / 预览」：v2 暂无独立预览 View，先跳仪表工具。 */
    onOpenClusterNavPreview: () -> Unit = {},
    /** 「仪表与驾驶」卡下方可折叠组「仪表主题」的当前值标签（无主题时为空）。 */
    clusterThemeHasCenter: Boolean = false,
    /** 折叠组内四个按钮直调宿主现有的 chooseClusterLayout / chooseClusterPalette / chooseCenterLayout / clusterThemeImport。 */
    onChooseClusterThemeLayout: () -> Unit = {},
    onChooseClusterThemePalette: () -> Unit = {},
    onChooseClusterThemeCenter: () -> Unit = {},
    onImportClusterTheme: () -> Unit = {},
    keepAliveEnabled: Boolean,
    onToggleKeepAlive: (Boolean) -> Unit,
    returnBallEnabled: Boolean,
    onToggleReturnBall: (Boolean) -> Unit,
    hudForwardingEnabled: Boolean,
    onToggleHudForwarding: (Boolean) -> Unit,
    hudCallForwardingEnabled: Boolean = true,
    onToggleHudCallForwarding: (Boolean) -> Unit = {},
    onTestHudCall: () -> Unit = {},
    screenOffGraceSeconds: Int,
    onSelectScreenOffGraceSeconds: (Int) -> Unit,
    btAutoToggle: Boolean,
    onToggleBtAutoToggle: (Boolean) -> Unit,
    onOpenClusterTools: () -> Unit,
    // Brand reset
    onRestoreHongqiBrand: () -> Unit,
    // Sub-screens / existing composable slots from CarPlayHostActivity
    audioQualityOpen: Boolean,
    onCloseAudioQuality: () -> Unit,
    displayContent: @Composable () -> Unit,
    displayUltraContent: @Composable () -> Unit = {},
    displayWindowContent: @Composable () -> Unit = {},
    audioContent: @Composable () -> Unit,
    identityExtrasContent: @Composable () -> Unit,
    advancedContent: @Composable () -> Unit,
    advancedWebContent: @Composable () -> Unit = {},
    advancedVehicleContent: @Composable () -> Unit = {},
    advancedDiagnosticsContent: @Composable () -> Unit = {},
    // Top bar actions
    onBackHome: () -> Unit,
    /** 参照实现 ih3 标题栏「取消」→ oz case 11 → ia.r0。回滚到打开设置页时的状态并关页，保持 CarPlay 连接。 */
    onCancel: () -> Unit = {},
    onSaveAndReconnect: () -> Unit = {},
    onExitApp: () -> Unit,
    // 宿主回调：写入 HS5 固定预设并刷新宿主内存状态；未接线时前端降级为只写 SharedPreferences
    onResetPreset: (() -> Unit)? = null,
) {
    val p = remember(darkMode) { SettingsPalette(darkMode) }
    val ctx = LocalContext.current
    val settingsDensity = rememberMerchantAdaptedDensity()
    val badgeBmp = remember { loadAssetBmp(ctx, "hs5u/hongqi_badge.png") }

    var showIphonePicker by rememberSaveable { mutableStateOf(false) }
    var showHotspotDialog by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showUpdater by rememberSaveable { mutableStateOf(false) }
    var showResetPresetConfirm by rememberSaveable { mutableStateOf(false) }
    // 高级设置入口：单页收纳不重复的高级项（不再使用 6 标签页）。
    var showAllAdvanced by rememberSaveable { mutableStateOf(false) }

    CompositionLocalProvider(LocalDensity provides settingsDensity) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = if (showAllAdvanced || audioQualityOpen) 0f else 1f },
            ) {
                SimplifiedSettingsHome(
                    p = p,
                    badgeBmp = badgeBmp,
                    isHs5SosCapable = isHs5SosCapable,
                    firmwareLabel = firmwareLabel,
                    bondedIphones = bondedIphones,
                    preferredBtMac = preferredBtMac,
                    onOpenIphonePicker = { showIphonePicker = true },
                    autoApEnabled = autoApEnabled,
                    onToggleAutoAp = onToggleAutoAp,
                    autoApReady = autoApReady,
                    autoApStarting = autoApStarting,
                    autoApError = autoApError,
                    onRetryAutoAp = onRetryAutoAp,
                    manualHotspotSsid = manualHotspotSsid,
                    manualHotspotPassphrase = manualHotspotPassphrase,
                    manualHotspotBand = manualHotspotBand,
                    manualHotspotChannelText = manualHotspotChannelText,
                    manualHotspotSecurity = manualHotspotSecurity,
                    manualHotspotError = manualHotspotError,
                    manualHotspotConfigured = manualHotspotConfigured,
                    initialExpandHotspot = initialExpandHotspot,
                    initialOpenHotspotEditor = initialOpenHotspotEditor,
                    onConsumedHotspotNavigation = onConsumedHotspotNavigation,
                    onOpenHotspotDialog = { showHotspotDialog = true },
                    onOpenHotspotSystemSettings = onOpenHotspotSystemSettings,
                    wirelessHotspotMode = wirelessHotspotMode,
                    onSelectHotspotMode = onSelectHotspotMode,
                    wirelessEnabled = wirelessEnabled,
                    onToggleWireless = onToggleWireless,
                    autoConnectOnOpen = autoConnectOnOpen,
                    onToggleAutoConnectOnOpen = onToggleAutoConnectOnOpen,
                    autoStartOnBoot = autoStartOnBoot,
                    onToggleAutoStartOnBoot = onToggleAutoStartOnBoot,
                    appearanceMode = appearanceMode,
                    onSelectAppearanceMode = onSelectAppearanceMode,
                    autoNightMode = autoNightMode,
                    onToggleAutoNightMode = onToggleAutoNightMode,
                    clusterEnabled = clusterEnabled,
                    onToggleClusterEnabled = onToggleClusterEnabled,
                    returnBallEnabled = returnBallEnabled,
                    onToggleReturnBall = onToggleReturnBall,
                    hudForwardingEnabled = hudForwardingEnabled,
                    onToggleHudForwarding = onToggleHudForwarding,
                    hudCallForwardingEnabled = hudCallForwardingEnabled,
                    onToggleHudCallForwarding = onToggleHudCallForwarding,
                    onTestHudCall = onTestHudCall,
                    onOpenClusterTools = onOpenClusterTools,
                    clusterThemeLabel = clusterThemeLabel,
                    clusterThemeHasCenter = clusterThemeHasCenter,
                    onChooseClusterThemeLayout = onChooseClusterThemeLayout,
                    onChooseClusterThemePalette = onChooseClusterThemePalette,
                    onChooseClusterThemeCenter = onChooseClusterThemeCenter,
                    onImportClusterTheme = onImportClusterTheme,
                    onOpenAdvanced = { showAllAdvanced = true },
                    onBackHome = onBackHome,
                    onCancel = onCancel,
                    onShowAbout = { showAbout = true },
                    onCheckUpdate = { showUpdater = true },
                    onExitApp = onExitApp,
                )
            }
            if (audioQualityOpen) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(p.bgPage)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .settingsSafeInsetsPadding()
                    .padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SettingsTopBar(
                    p = p,
                    badgeBmp = badgeBmp,
                    isHs5SosCapable = isHs5SosCapable,
                    title = "音频质量",
                    backLabel = "返回",
                    onBackClick = onCloseAudioQuality,
                    onCancelClick = onCancel,
                    onAboutClick = { showAbout = true },
                    onHomeClick = onBackHome,
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(p.bgCard)
                        .border(1.dp, p.border, RoundedCornerShape(20.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    audioContent()
                }
            }
            } else if (showAllAdvanced) {
            // 高级设置：单页收纳全部不重复的高级项，顶部配分组直达胶囊条（一键滚至诊断日志等深层分组）
            var clusterAdvancedExpanded by rememberSaveable { mutableStateOf(false) }
            var draftClusterSize by remember(clusterSizeOverride) { mutableStateOf(clusterSizeOverride) }
            var draftClusterSafe by remember(clusterSafeInsets) { mutableStateOf(clusterSafeInsets) }
            var draftClusterView by remember(clusterViewInsets) { mutableStateOf(clusterViewInsets) }
            val advancedListState = rememberLazyListState()
            val advancedScope = rememberCoroutineScope()
            val advancedSections = remember {
                listOf("画面显示", "音频通话", "车标身份", "仪表座舱", "连接网络", "认证与诊断")
            }
            val sectionItemIndices = remember { listOf(1, 4, 5, 6, 7, 8) }
            val activeSection by remember {
                derivedStateOf {
                    val info = advancedListState.layoutInfo
                    if (!advancedListState.canScrollForward && info.totalItemsCount > 0) {
                        advancedSections.lastIndex
                    } else {
                        val firstIdx = advancedListState.firstVisibleItemIndex
                        var cur = 0
                        for (i in sectionItemIndices.indices) {
                            if (firstIdx >= sectionItemIndices[i]) cur = i
                        }
                        cur
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(p.bgPage)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .settingsSafeInsetsPadding()
                    .padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SettingsTopBar(
                    p = p,
                    badgeBmp = badgeBmp,
                    isHs5SosCapable = isHs5SosCapable,
                    title = "专业设置",
                    backLabel = "返回",
                    onBackClick = { showAllAdvanced = false },
                    onCancelClick = onCancel,
                    onAboutClick = { showAbout = true },
                    onHomeClick = onBackHome,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    advancedSections.forEachIndexed { idx, label ->
                        val selected = activeSection == idx
                        val pillShape = RoundedCornerShape(50)
                        Box(
                            modifier = Modifier
                                .height(38.dp)
                                .clip(pillShape)
                                .background(if (selected) p.selectedBg else p.bgCard)
                                .border(1.dp, if (selected) p.selectedBorder else p.border, pillShape)
                                .pressFeedback(p, pillShape, accentBorder = true) {
                                    advancedScope.launch {
                                        advancedListState.scrollToItem(sectionItemIndices[idx])
                                    }
                                }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) p.accent else p.textSecondary,
                                fontSize = 13.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                fontFamily = LavenderSans,
                                maxLines = 1,
                            )
                        }
                    }
                }
                LazyColumn(
                    state = advancedListState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(p.bgCard)
                        .border(1.dp, p.border, RoundedCornerShape(20.dp)),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "preset") {
                    // 还原 HS5 预设
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.bgCardAlt)
                            .border(1.dp, p.border, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "HS5 预置恢复",
                                color = p.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                            )
                            Text(
                                text = "把画面、音频、车标、仪表、认证与诊断恢复为红旗 HS5 预设默认值；不会清除蓝牙配对与手动热点凭据。",
                                color = p.textSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                fontFamily = LavenderSans,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .height(40.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(p.pillNeutral)
                                .border(1.dp, p.accent, RoundedCornerShape(11.dp))
                                .pressFeedback(p, RoundedCornerShape(11.dp), accentBorder = true) { showResetPresetConfirm = true }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "还原预设",
                                color = p.accent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                            )
                        }
                    }
                    }

                    item(key = "sec_display") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 1. 画面与显示（顶部仅挂载分辨率/视频/安全区，Ultra 娱乐与窗口段按需懒加载）
                    AdvancedSectionHeader(
                        p = p,
                        title = "画面与显示",
                        subtitle = "分辨率倍率、帧率、物理尺寸、HEVC、安全区、窗口与手势",
                    )
                    displayContent()
                    }
                    }

                    item(key = "sec_display_ultra") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    displayUltraContent()
                    }
                    }

                    item(key = "sec_display_window") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    displayWindowContent()
                    HorizontalDivider(color = p.border, thickness = 1.dp)
                    }
                    }

                    item(key = "sec_audio") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 2. 音频与通话
                    AdvancedSectionHeader(
                        p = p,
                        title = "音频与通话",
                        subtitle = "媒体缓冲、声道映射、音频焦点、闪避微调、麦克风增益与音频质量",
                    )
                    audioContent()

                    HorizontalDivider(color = p.border, thickness = 1.dp)
                    }
                    }

                    item(key = "sec_identity") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 3. 车标与设备身份
                    AdvancedSectionHeader(
                        p = p,
                        title = "车标与设备身份",
                        subtitle = "厂商 / 车型 / OEM 名称、自定义图标与驾驶侧",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bgCardAlt)
                            .border(1.dp, p.border, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "一键恢复红旗专属车标",
                                color = p.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                            )
                            Text(
                                text = "恢复官方红旗徽标并设 OEM 名称为「红旗」",
                                color = p.textMuted,
                                fontSize = 12.5.sp,
                                fontFamily = LavenderSans,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(p.ctaBrush)
                                .pressFeedback(p, RoundedCornerShape(9.dp), cta = true, onClick = onRestoreHongqiBrand)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "恢复红旗车标",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = LavenderSans,
                            )
                        }
                    }
                    identityExtrasContent()

                    HorizontalDivider(color = p.border, thickness = 1.dp)
                    }
                    }

                    item(key = "sec_cluster") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 4. 仪表与座舱高级（不重复简版的仪表总开关 / 返回球 / HUD / 工具入口）
                    AdvancedSectionHeader(
                        p = p,
                        title = "仪表与座舱高级",
                        subtitle = "仪表主题、副屏镜像、推流帧率、分辨率 / 安全区 / 视区、Ultra 协商、保活与熄屏宽限",
                    )
                    // 参照实现 ia.java:2847「仪表主题」+ :2840「导航与歌词设置 / 预览」（sz(9) → 预览页；主题列表来自 7.E() 读主题包）
                    SimpleNavRow(
                        p = p,
                        title = "仪表主题",
                        trailing = clusterThemeLabel.ifBlank { "未安装主题包" },
                        onClick = onOpenClusterTheme,
                    )
                    SimpleNavRow(
                        p = p,
                        title = "导航与歌词预览",
                        trailing = "预览页",
                        onClick = onOpenClusterNavPreview,
                    )
                    SettingSwitchRow(
                        p = p,
                        title = "副屏镜像主屏",
                        subtitle = "开启后不单独声明 111 仪表流，由仪表侧直接镜像主屏画面。",
                        checked = clusterMirrorMain,
                        onCheckedChange = onToggleClusterMirrorMain,
                    )
                    SimpleChoiceRow(
                        p = p,
                        title = "副屏推流帧率",
                        options = listOf(
                            "30" to "30 fps（节能流畅）",
                            "60" to "60 fps（高帧丝滑）",
                        ),
                        selected = clusterFps.toString(),
                        onSelect = { onSelectClusterFps(it.toIntOrNull() ?: 60) },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.bgCardAlt)
                            .pressFeedback(p, RoundedCornerShape(10.dp)) { clusterAdvancedExpanded = !clusterAdvancedExpanded }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "副屏高级参数（分辨率 / 安全区 / 视区）",
                            color = p.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = LavenderSans,
                        )
                        Text(
                            text = if (clusterAdvancedExpanded) "收起 ▴" else "展开 ▾",
                            color = p.accent,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = LavenderSans,
                        )
                    }
                    if (clusterAdvancedExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.bgCardAlt)
                                .border(1.dp, p.border, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = draftClusterSize,
                                onValueChange = {
                                    draftClusterSize = it
                                    onSaveClusterAdvancedInsets(it.trim(), draftClusterSafe.trim(), draftClusterView.trim())
                                },
                                label = { Text("副屏上报像素 (如 1920x720，留空自动)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = draftClusterSafe,
                                onValueChange = {
                                    draftClusterSafe = it
                                    onSaveClusterAdvancedInsets(draftClusterSize.trim(), it.trim(), draftClusterView.trim())
                                },
                                label = { Text("TBT / ETA 安全区 (上,下,左,右 如 100,100,250,250)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = draftClusterView,
                                onValueChange = {
                                    draftClusterView = it
                                    onSaveClusterAdvancedInsets(draftClusterSize.trim(), draftClusterSafe.trim(), it.trim())
                                },
                                label = { Text("视频视区 viewArea (上,下,左,右，留空默认)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "修改后自动保存，下次连接生效。",
                                color = p.textMuted,
                                fontSize = 11.5.sp,
                                fontFamily = LavenderSans,
                            )
                        }
                    }
                    val ultraStatusText = when {
                        ultraSessionActive -> "本会话已自动协商 CarPlay Ultra（已激活双屏 UI 同步与总线数据）"
                        ultraNegotiatedRounds >= 1 -> "已记忆 Ultra 协商状态（历史 $ultraNegotiatedRounds 轮），下次直连即同步声明"
                        else -> "自动协商待命：当 iPhone 在 SETUP 中请求 uiSync 时将自动跟随切换 Ultra，无需手动设置"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bgCardAlt)
                            .border(1.dp, p.border, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "CarPlay Ultra 自动协商",
                                    color = p.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = LavenderSans,
                                )
                                SmallTagBadge(
                                    p = p,
                                    text = when {
                                        ultraSessionActive -> "已激活"
                                        ultraNegotiatedRounds >= 1 -> "已记忆"
                                        else -> "自动"
                                    },
                                )
                            }
                            Text(
                                text = ultraStatusText,
                                color = p.textMuted,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                fontFamily = LavenderSans,
                            )
                        }
                        // 参照实现无「重置协商」用户入口，已删除（onResetUltraNegotiation 回调参数保留给宿主，不再调用）。
                    }
                    SettingSwitchRow(
                        p = p,
                        title = "后台保活与防清理守护",
                        subtitle = "开启常驻前台守护服务，避免后台被车机清理导致 CarPlay 断连。",
                        checked = keepAliveEnabled,
                        onCheckedChange = onToggleKeepAlive,
                    )
                    // 蓝牙防抢占与出画即关蓝牙改为全自动触发（不再暴露手动开关，避免误关导致来电抢屏/无声）。
                    SimpleChoiceRow(
                        p = p,
                        title = "息屏断连宽限时长",
                        options = listOf(
                            "1" to "1s",
                            "5" to "5s",
                            "10" to "10s",
                            "30" to "30s",
                            "60" to "60s",
                            "1800" to "30min",
                        ),
                        selected = screenOffGraceSeconds.toString(),
                        onSelect = { onSelectScreenOffGraceSeconds(it.toIntOrNull() ?: 1) },
                    )
                    Text(
                        text = "倒车 / 挂档或熄屏后等待该时长再判断车辆休眠并收尾重连，减少短暂灭屏导致的断连。",
                        color = p.textMuted,
                        fontSize = 12.sp,
                        fontFamily = LavenderSans,
                    )

                    HorizontalDivider(color = p.border, thickness = 1.dp)
                    }
                    }

                    item(key = "sec_network") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 5. 连接与网络高级
                    AdvancedSectionHeader(
                        p = p,
                        title = "连接与网络高级",
                        subtitle = "Wi-Fi 高性能低延迟、有线充电电流与 USB 弹窗自动确认",
                    )
                    SettingSwitchRow(
                        p = p,
                        title = "Wi-Fi 高性能低延迟锁",
                        subtitle = "投屏期间申请高吞吐低延迟 Wi-Fi 性能模式。",
                        checked = wifiHighPerformance,
                        onCheckedChange = onToggleWifiHighPerformance,
                    )
                    SimpleChoiceRow(
                        p = p,
                        title = "iPhone 充电电流（有线）",
                        options = listOf(
                            "500" to "0.5 A",
                            "1000" to "1 A",
                            "1500" to "1.5 A",
                            "2000" to "2 A",
                            "2400" to "2.4 A",
                        ),
                        selected = wiredChargeCurrentMa.toString(),
                        onSelect = { onSelectWiredChargeCurrentMa(it.toIntOrNull() ?: 500) },
                    )
                    Text(
                        text = "向 iPhone 声明可用电流，供电不足掉线时可尝试降低。",
                        color = p.textMuted,
                        fontSize = 12.sp,
                        fontFamily = LavenderSans,
                    )
                    SimpleNavRow(
                        p = p,
                        title = "USB 弹窗自动确认（无障碍）",
                        trailing = if (usbAutoConfirmEnabled) "已开启" else "去开启",
                        onClick = onOpenAccessibilitySettings,
                    )

                    HorizontalDivider(color = p.border, thickness = 1.dp)
                    }
                    }

                    item(key = "sec_diag_mfi") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 6. 认证、投屏与诊断（拆分为独立懒加载段，跳转直达秒开）
                    AdvancedSectionHeader(
                        p = p,
                        title = "认证、投屏与诊断",
                        subtitle = "MFI 认证、Web 显示、车辆数据与调试日志",
                    )
                    advancedContent()
                    }
                    }

                    item(key = "sec_diag_web") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    advancedWebContent()
                    }
                    }

                    item(key = "sec_diag_vehicle") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    advancedVehicleContent()
                    }
                    }

                    item(key = "sec_diag_diag") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    advancedDiagnosticsContent()

                    HorizontalDivider(color = p.border, thickness = 1.dp)
                    }
                    }

                    item(key = "footer") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.pillNeutral)
                                .border(1.dp, p.border, RoundedCornerShape(12.dp))
                                .pressFeedback(p, RoundedCornerShape(12.dp), accentBorder = true) { showAllAdvanced = false }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "返回常用设置",
                                color = p.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.pillNeutral)
                                .border(1.dp, p.accent, RoundedCornerShape(12.dp))
                                .pressFeedback(p, RoundedCornerShape(12.dp), accentBorder = true) { showResetPresetConfirm = true }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "一键还原 HS5 预设",
                                color = p.accent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                            )
                        }
                    }
                    }
                }
            }
            }
        }

        if (showIphonePicker) {
            SettingsIphonePickerDialog(
                p = p,
                bondedIphones = bondedIphones,
                preferredBtMac = preferredBtMac,
                onSelect = { mac ->
                    onSelectPreferredBtMac(mac)
                    showIphonePicker = false
                },
                onOpenSystemBt = {
                    showIphonePicker = false
                    onOpenSystemBluetooth()
                },
                onDismiss = { showIphonePicker = false },
            )
        }

        if (showHotspotDialog) {
            HotspotEditorDialog(
                p = p,
                initialSsid = manualHotspotSsid,
                initialPass = manualHotspotPassphrase,
                initialBand = manualHotspotBand,
                initialChannel = manualHotspotChannelText,
                initialSecurity = manualHotspotSecurity,
                onSave = { ssid, pass, band, ch, sec ->
                    onSaveManualHotspot(ssid, pass, band, ch, sec)
                    showHotspotDialog = false
                },
                onDismiss = { showHotspotDialog = false },
            )
        }

        if (showAbout) {
            AboutHongqiDialog(
                p = p,
                badgeBmp = badgeBmp,
                isHs5SosCapable = isHs5SosCapable,
                firmwareLabel = firmwareLabel,
                onCheckUpdate = {
                    showAbout = false
                    showUpdater = true
                },
                onDismiss = { showAbout = false },
            )
        }

        if (showUpdater) {
            AppUpdateDialog(
                p = p,
                badgeBmp = badgeBmp,
                onDismiss = { showUpdater = false },
            )
        }

        if (showResetPresetConfirm) {
            AlertDialog(
                onDismissRequest = { showResetPresetConfirm = false },
                containerColor = p.bgCard,
                title = {
                    Text(
                        text = "还原 HS5 预设？",
                        color = p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontFamily = LavenderSans,
                    )
                },
                text = {
                    Text(
                        text = "将把高级设置恢复为红旗 HS5 出厂预设默认值：画面规格、音频参数、车标身份、仪表参数、充电/热点默认项、MFI 认证与诊断开关。\n\n蓝牙配对和手动热点凭据不会被清除。",
                        color = p.textSecondary,
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        fontFamily = LavenderSans,
                    )
                },
                dismissButton = {
                    TextButton(onClick = { showResetPresetConfirm = false }) {
                        Text("取消", color = p.textSecondary, fontFamily = LavenderSans)
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showResetPresetConfirm = false
                            if (onResetPreset != null) {
                                onResetPreset()
                                android.widget.Toast.makeText(ctx, "已恢复 HS5 预设值", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                runCatching { com.carup.car.hs5.Hs5DevicePolicy.forceResetHs5FixedPreset(ctx) }
                                android.widget.Toast.makeText(ctx, "已写入 HS5 预设值，重新打开应用后生效", android.widget.Toast.LENGTH_LONG).show()
                            }
                        },
                    ) {
                        Text(
                            text = "确认还原",
                            color = p.accent,
                            fontWeight = FontWeight.Bold,
                            fontFamily = LavenderSans,
                        )
                    }
                },
            )
        }
    }
}

/** 折叠组「仪表主题」里的按钮，顺序同参照实现 y74 的 addView 顺序（y74.java:54-57）。 */
internal enum class ClusterThemeAction { LAYOUT, PALETTE, CENTER, IMPORT }

/** 参照实现 y74.java:75-78：「主屏背景」按钮只在主题含 centerLayouts 时可见，其余入口常驻。 */
internal fun clusterThemeInlineChooseActions(hasCenterLayouts: Boolean): List<ClusterThemeAction> =
    if (hasCenterLayouts) {
        listOf(ClusterThemeAction.LAYOUT, ClusterThemeAction.PALETTE, ClusterThemeAction.CENTER)
    } else {
        listOf(ClusterThemeAction.LAYOUT, ClusterThemeAction.PALETTE)
    }

/** 按钮文案，同 v2 现有「仪表主题」对话框与参照实现 y74.a() 的前三项。 */
internal fun clusterThemeActionLabel(action: ClusterThemeAction): String = when (action) {
    ClusterThemeAction.LAYOUT -> "款式"
    ClusterThemeAction.PALETTE -> "颜色"
    ClusterThemeAction.CENTER -> "主屏背景"
    ClusterThemeAction.IMPORT -> "导入主题包"
}

/** 折叠组里的当前值；没装主题包时同高级页入口的「未安装主题包」。 */
internal fun clusterThemeValueLabel(current: String): String = current.ifBlank { "未安装主题包" }

@Composable
private fun AdvancedSectionHeader(
    p: SettingsPalette,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            color = p.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = LavenderSans,
        )
        Text(
            text = subtitle,
            color = p.textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontFamily = LavenderSans,
        )
    }
}

@Composable
private fun SettingsTopBar(
    p: SettingsPalette,
    badgeBmp: ImageBitmap?,
    @Suppress("UNUSED_PARAMETER") isHs5SosCapable: Boolean,
    title: String,
    backLabel: String,
    onBackClick: () -> Unit,
    onCancelClick: (() -> Unit)? = null,
    onAboutClick: () -> Unit,
    onHomeClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsPillButton(
                p = p,
                text = backLabel,
                color = p.textPrimary,
                onClick = onBackClick,
                horizontalPadding = 16.dp,
            )

            if (badgeBmp != null) {
                Image(
                    bitmap = badgeBmp,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    contentScale = ContentScale.Fit,
                )
            }
            Text(
                text = title,
                color = p.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = LavenderSans,
                maxLines = 1,
            )
            if (onHomeClick != null) {
                val homeSource = remember { MutableInteractionSource() }
                val homePressed by homeSource.collectIsPressedAsState()
                Box(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (homePressed) p.selectedBg else Color.Transparent)
                        .clickable(
                            interactionSource = homeSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onHomeClick,
                        )
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "首页",
                        color = if (homePressed) p.accent else p.textSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = LavenderSans,
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onCancelClick != null) {
                val cancelSource = remember { MutableInteractionSource() }
                val cancelPressed by cancelSource.collectIsPressedAsState()
                Box(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (cancelPressed) p.selectedBg else Color.Transparent)
                        .clickable(
                            interactionSource = cancelSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onCancelClick,
                        )
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "取消",
                        color = if (cancelPressed) p.accent else p.textSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = LavenderSans,
                    )
                }
            }
            SettingsPillButton(
                p = p,
                text = "关于",
                color = p.textPrimary,
                onClick = onAboutClick,
                horizontalPadding = 16.dp,
            )
        }
    }
}

/**
 * 按下即时反馈（所有可点元素统一）：按下 60ms 内缩至 0.97，松开 140ms 回弹；底色/红边同步点亮，松开 160ms 恢复。
 * 同时承担 clickable（共用同一个 interactionSource，无 ripple），[role] 默认 Button。
 * [cta]：朱漆红实心按钮，按下只缩放 + 白色 12% 叠层；[accentBorder]：按下额外加红边。
 */
private fun Modifier.pressFeedback(
    p: SettingsPalette,
    shape: Shape,
    cta: Boolean = false,
    accentBorder: Boolean = false,
    role: Role? = Role.Button,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = tween(durationMillis = if (pressed) 60 else 140, easing = LinearEasing),
        label = "press-feedback-scale",
    )
    val overlay by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(durationMillis = if (pressed) 60 else 160, easing = LinearEasing),
        label = "press-feedback-overlay",
    )
    val borderAlpha by animateFloatAsState(
        targetValue = if (pressed && accentBorder) 1f else 0f,
        animationSpec = tween(durationMillis = if (pressed) 60 else 160, easing = LinearEasing),
        label = "press-feedback-border",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clip(shape)
        .background(
            if (cta) Color.Transparent else p.selectedBg.copy(alpha = 0.55f * overlay),
        )
        .then(
            if (cta) {
                Modifier.drawBehind {
                    if (overlay > 0f) {
                        drawRect(color = Color.White.copy(alpha = 0.12f * overlay))
                    }
                }
            } else {
                Modifier
            },
        )
        .border(
            1.dp,
            if (accentBorder) p.accent.copy(alpha = borderAlpha) else Color.Transparent,
            shape,
        )
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            role = role,
            onClick = onClick,
        )
}

@Composable
private fun SettingsPillButton(
    p: SettingsPalette,
    text: String,
    color: Color,
    onClick: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 14.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
        label = "settings-pill-press",
    )
    Box(
        modifier = Modifier
            .height(40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(50))
            .background(if (pressed) p.selectedBg else p.pillBg)
            .border(1.dp, if (pressed) p.accent else p.border, RoundedCornerShape(50))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (pressed) p.accent else color,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = LavenderSans,
            maxLines = 1,
        )
    }
}

@Composable
private fun SimplifiedSettingsHome(
    p: SettingsPalette,
    badgeBmp: ImageBitmap?,
    isHs5SosCapable: Boolean,
    firmwareLabel: String,
    bondedIphones: List<Pair<String, String>>,
    preferredBtMac: String,
    onOpenIphonePicker: () -> Unit,
    autoApEnabled: Boolean,
    onToggleAutoAp: (Boolean) -> Unit,
    autoApReady: Boolean,
    autoApStarting: Boolean,
    autoApError: String?,
    onRetryAutoAp: () -> Unit,
    manualHotspotSsid: String,
    manualHotspotPassphrase: String,
    manualHotspotBand: ManualHotspotBand,
    manualHotspotChannelText: String,
    manualHotspotSecurity: ManualHotspotSecurity,
    manualHotspotError: String?,
    manualHotspotConfigured: Boolean = manualHotspotSsid.isNotBlank(),
    initialExpandHotspot: Boolean = false,
    initialOpenHotspotEditor: Boolean = false,
    onConsumedHotspotNavigation: () -> Unit = {},
    onOpenHotspotDialog: () -> Unit,
    onOpenHotspotSystemSettings: () -> Unit,
    wirelessHotspotMode: WirelessHotspotMode,
    onSelectHotspotMode: (WirelessHotspotMode) -> Unit,
    wirelessEnabled: Boolean,
    onToggleWireless: (Boolean) -> Unit,
    autoConnectOnOpen: Boolean,
    onToggleAutoConnectOnOpen: (Boolean) -> Unit,
    autoStartOnBoot: Boolean,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    appearanceMode: String,
    onSelectAppearanceMode: (String) -> Unit,
    autoNightMode: Boolean,
    onToggleAutoNightMode: (Boolean) -> Unit,
    clusterEnabled: Boolean,
    onToggleClusterEnabled: (Boolean) -> Unit,
    returnBallEnabled: Boolean,
    onToggleReturnBall: (Boolean) -> Unit,
    hudForwardingEnabled: Boolean,
    onToggleHudForwarding: (Boolean) -> Unit,
    hudCallForwardingEnabled: Boolean = true,
    onToggleHudCallForwarding: (Boolean) -> Unit = {},
    onTestHudCall: () -> Unit = {},
    onOpenClusterTools: () -> Unit,
    clusterThemeLabel: String = "",
    clusterThemeHasCenter: Boolean = false,
    onChooseClusterThemeLayout: () -> Unit = {},
    onChooseClusterThemePalette: () -> Unit = {},
    onChooseClusterThemeCenter: () -> Unit = {},
    onImportClusterTheme: () -> Unit = {},
    onOpenAdvanced: () -> Unit,
    onBackHome: () -> Unit,
    onCancel: () -> Unit = {},
    onShowAbout: () -> Unit,
    onCheckUpdate: () -> Unit = {},
    onExitApp: () -> Unit,
) {
    val preferredName = bondedIphones.firstOrNull { (_, mac) ->
        preferredBtMac.isNotEmpty() && mac.equals(preferredBtMac, ignoreCase = true)
    }?.first ?: bondedIphones.firstOrNull()?.first
    val tboxPresent = remember {
        runCatching { com.carup.car.wireless.AlfusTboxCredentialSource.isTboxPresent() }.getOrDefault(false)
    }

    val needManualFill = !manualHotspotConfigured || manualHotspotSsid.isBlank() ||
        (manualHotspotSecurity != ManualHotspotSecurity.OPEN && manualHotspotPassphrase.length !in 8..63)
    val showAutoApOption = isHs5SosCapable || autoApEnabled
    // 「无线热点」区块在界面上时预检托管热点——进页、车机热点建好、
    // 应用设置（换来源 / 切自启开关）后各在 IO 线程读一次，结果带代际与宿主存活守卫回主线程写卡片里那一行。
    val hotspotPrecheck = rememberInstrumentHotspotPrecheck(
        mode = wirelessHotspotMode,
        autoAp = autoApEnabled,
        ready = autoApReady,
        autoApFailed = !autoApError.isNullOrBlank(),
        appContext = LocalContext.current.applicationContext,
        view = LocalView.current,
    )
    val manualBandLabel = when (manualHotspotBand) {
        ManualHotspotBand.AUTO -> "自动"
        ManualHotspotBand.GHZ_5 -> "5 GHz"
        ManualHotspotBand.GHZ_2_4 -> "2.4 GHz"
    }
    val manualChannelLabel = manualHotspotChannelText
        .takeIf { it.isNotBlank() && it != "0" }
        ?: "自动"
    val manualSecurityLabel = when (manualHotspotSecurity) {
        ManualHotspotSecurity.OPEN -> "开放（无密码）"
        ManualHotspotSecurity.WPA2 -> "WPA2"
        ManualHotspotSecurity.WPA3_TRANSITION -> "WPA2/WPA3 混合"
        ManualHotspotSecurity.WPA3 -> "WPA3"
    }
    val manualPassLabel = when {
        manualHotspotSecurity == ManualHotspotSecurity.OPEN -> "开放（无密码）"
        manualHotspotPassphrase.isNotBlank() -> "已设置（${manualHotspotPassphrase.length} 位）"
        else -> "未填写"
    }
    val hotspotStatusText = when {
        !autoApError.isNullOrBlank() && !autoApReady ->
            CarUpConnectionErrorMapper.mapAutoApError(autoApError)
        autoApEnabled && autoApReady ->
            "车机热点已就绪" + if (manualHotspotSsid.isNotBlank()) " · $manualHotspotSsid" else ""
        autoApEnabled && autoApStarting -> "正在打开车机热点…"
        autoApEnabled -> "车机热点尚未开启"
        wirelessHotspotMode == WirelessHotspotMode.TBOX ->
            "使用 TBOX 映射热点（自动读取车机配置，无需手填）"
        wirelessHotspotMode == WirelessHotspotMode.MANUAL ->
            when {
                needManualFill -> "手动热点尚未填写，请填写名称和密码"
                autoApReady -> "热点已就绪 · $manualHotspotSsid"
                else -> "手动热点：$manualHotspotSsid（请确认系统热点已开启）"
            }
        wirelessHotspotMode == WirelessHotspotMode.WIFI_P2P ->
            "系统 Wi-Fi 直连自动建链（平板 / 通用设备推荐）"
        wirelessHotspotMode == WirelessHotspotMode.LOCAL_ONLY_HOTSPOT ->
            "本机 LocalOnlyHotspot（Android 9 兼容）"
        wirelessHotspotMode == WirelessHotspotMode.EXISTING ->
            "使用系统或车机已开启的热点"
        else -> "请选择热点来源"
    }
    val hotspotStatusIsError = !autoApError.isNullOrBlank() && !autoApReady
    val hotspotSourceLabel = when {
        autoApEnabled -> "HS5 自启 AP"
        wirelessHotspotMode == WirelessHotspotMode.WIFI_P2P -> "Wi-Fi 直连自动热点"
        wirelessHotspotMode == WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> "本地热点（Android 9）"
        wirelessHotspotMode == WirelessHotspotMode.MANUAL -> "手动热点"
        wirelessHotspotMode == WirelessHotspotMode.EXISTING -> "已有 / 仪表热点"
        wirelessHotspotMode == WirelessHotspotMode.TBOX -> "TBOX 映射热点"
        else -> "自动"
    }
    // 参照实现 ia.java:2136/2436：参照实现主机只暴露一种热点模式（N2 = EXISTING「仪表自动热点」），因为参照实现从不在平板上跑。
    // v2 兼顾平板：Android 12+ 禁止读取/自启系统热点，非 HS5 设备必须保留手动填写路径，否则平板永远连不上。
    //  - HS5 实车：不列热点来源，只留「车机热点自动（HS5 自启 AP）」开关（开 = EXISTING 通道）。
    //  - 非 HS5（平板/通用）：「手动热点」首位（默认推荐）+ Wi-Fi 直连 + 本地热点；不列已有/仪表热点与 TBOX。
    //  已持久化的 TBOX/EXISTING 值不迁移，隐藏后仍按原值走控制器。
    val hotspotModes = buildList {
        if (!isHs5SosCapable) {
            add(
                Triple(
                    WirelessHotspotMode.MANUAL,
                    "手动热点",
                    "填写手机或车机已开热点的名称和密码，Android 12+ 平板推荐",
                ),
            )
            add(
                Triple(
                    WirelessHotspotMode.WIFI_P2P,
                    "Wi-Fi 直连自动热点",
                    "系统 Wi-Fi P2P 自动建链（需系统 Wi-Fi 直连可用）",
                ),
            )
            add(
                Triple(
                    WirelessHotspotMode.LOCAL_ONLY_HOTSPOT,
                    "本地热点（Android 9 兼容）",
                    "系统 LocalOnlyHotspot 兼容模式",
                ),
            )
        }
    }

    // 无线热点默认收起，保持主设置页简洁；仅在热点异常、手动热点未填完整或从首页直达填写时自动展开。
    val hotspotNeedsAttention = hotspotStatusIsError ||
        (!isHs5SosCapable && wirelessHotspotMode == WirelessHotspotMode.MANUAL && needManualFill)
    var hotspotExpanded by rememberSaveable { mutableStateOf(hotspotNeedsAttention || initialExpandHotspot) }
    LaunchedEffect(initialExpandHotspot, initialOpenHotspotEditor) {
        if (initialExpandHotspot) {
            hotspotExpanded = true
        }
        if (initialOpenHotspotEditor) {
            onOpenHotspotDialog()
        }
        if (initialExpandHotspot || initialOpenHotspotEditor) {
            onConsumedHotspotNavigation()
        }
    }
    val hotspotSummaryBadge = when {
        hotspotStatusIsError -> "需处理"
        autoApReady -> "已就绪"
        autoApEnabled && autoApStarting -> "正在打开"
        !isHs5SosCapable && wirelessHotspotMode == WirelessHotspotMode.MANUAL && needManualFill -> "去填写"
        !isHs5SosCapable && wirelessHotspotMode == WirelessHotspotMode.MANUAL -> "手动 · $manualHotspotSsid"
        else -> "未开启"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.bgPage)
            .settingsSafeInsetsPadding()
            .padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 34.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SettingsTopBar(
            p = p,
            badgeBmp = badgeBmp,
            isHs5SosCapable = isHs5SosCapable,
            title = "设置",
            backLabel = "返回",
            onBackClick = onBackHome,
            onCancelClick = onCancel,
            onAboutClick = onShowAbout,
        )

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 840.dp
            val connectionCard: @Composable (Modifier) -> Unit = { cardModifier ->
                SimpleSectionCard(
                    p = p,
                    title = "上车即连",
                    subtitle = "常用选项均已预设好，日常无需反复调整",
                    modifier = cardModifier,
                ) {
                    SimpleNavRow(
                        p = p,
                        title = "我的 iPhone",
                        trailing = preferredName ?: if (bondedIphones.isEmpty()) "去配对" else "自动选择",
                        onClick = onOpenIphonePicker,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleSwitchRow(
                        p = p,
                        title = "打开应用自动连接",
                        checked = autoConnectOnOpen,
                        onCheckedChange = onToggleAutoConnectOnOpen,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleSwitchRow(
                        p = p,
                        title = "车机开机自动启动",
                        checked = autoStartOnBoot,
                        onCheckedChange = onToggleAutoStartOnBoot,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleNavRow(
                        p = p,
                        title = "无线热点与连接模式",
                        trailing = if (hotspotExpanded) "收起" else hotspotSummaryBadge,
                        trailingAccent = hotspotNeedsAttention,
                        onClick = { hotspotExpanded = !hotspotExpanded },
                    )
                }
            }
            val hotspotCard: @Composable (Modifier) -> Unit = { cardModifier ->
                SimpleSectionCard(
                    p = p,
                    title = "无线热点",
                    subtitle = if (isHs5SosCapable) "车机热点自动管理，无需手动填写" else "如热点连接异常，可在此切换或修改凭据",
                    modifier = cardModifier,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bgCardAlt)
                            .border(
                                1.dp,
                                if (hotspotStatusIsError) p.accent else p.border,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = hotspotStatusText,
                            color = if (hotspotStatusIsError) p.accent else p.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = LavenderSans,
                        )
                        Text(
                            text = "当前来源：$hotspotSourceLabel",
                            color = p.textSecondary,
                            fontSize = 12.5.sp,
                            fontFamily = LavenderSans,
                        )
                        if (showAutoApOption) {
                            hotspotPrecheck.value?.let { precheck ->
                                val settled = precheck == InstrumentHotspotState.READY ||
                                    precheck == InstrumentHotspotState.CHECKING ||
                                    precheck == InstrumentHotspotState.STARTING
                                Text(
                                    text = InstrumentHotspotPrecheck.text(precheck),
                                    color = if (settled) p.textSecondary else p.accent,
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp,
                                    fontFamily = LavenderSans,
                                )
                            }
                        }
                    }
                    if (showAutoApOption) {
                        SimpleSwitchRow(
                            p = p,
                            title = "车机热点自动（HS5 自启 AP）",
                            subtitle = "名称和密码自动同步，无需填写",
                            checked = autoApEnabled,
                            onCheckedChange = onToggleAutoAp,
                        )
                        if (autoApEnabled && !autoApReady) {
                            SimpleNavRow(
                                p = p,
                                title = if (!autoApError.isNullOrBlank()) "车机热点没有打开" else "正在打开车机热点",
                                trailing = if (autoApStarting) "进行中" else "点此重试",
                                onClick = onRetryAutoAp,
                            )
                        }
                    }
                    if (!isHs5SosCapable) {
                    Text(
                        text = "热点来源",
                        color = p.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = LavenderSans,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                    )
                    hotspotModes.forEach { (mode, title, subtitle) ->
                        val selected = if (autoApEnabled) {
                            mode == WirelessHotspotMode.EXISTING
                        } else {
                            wirelessHotspotMode == mode
                        }
                        HotspotOptionRow(
                            p = p,
                            title = title,
                            subtitle = subtitle,
                            selected = selected,
                            onClick = {
                                when (mode) {
                                    WirelessHotspotMode.MANUAL -> {
                                        if (needManualFill) {
                                            onOpenHotspotDialog()
                                        } else {
                                            onSelectHotspotMode(WirelessHotspotMode.MANUAL)
                                        }
                                    }
                                    else -> onSelectHotspotMode(mode)
                                }
                            },
                        )
                    }
                    if (hotspotModes.any { it.first == WirelessHotspotMode.MANUAL }) {
                    Column(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bgCardAlt)
                            .border(
                                1.dp,
                                if (!manualHotspotError.isNullOrBlank()) p.accent else p.border,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "手动热点信息",
                                color = p.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                                modifier = Modifier.weight(1f),
                            )
                            if (!autoApEnabled && wirelessHotspotMode == WirelessHotspotMode.MANUAL && !needManualFill) {
                                SmallTagBadge(p = p, text = "当前")
                            }
                        }
                        Text(
                            text = "名称：${manualHotspotSsid.ifBlank { "未填写" }}  ·  密码：$manualPassLabel",
                            color = p.textSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontFamily = LavenderSans,
                        )
                        Text(
                            text = "加密：$manualSecurityLabel  ·  频段：$manualBandLabel  ·  信道：$manualChannelLabel",
                            color = p.textSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontFamily = LavenderSans,
                        )
                        if (!manualHotspotError.isNullOrBlank()) {
                            Text(
                                text = manualHotspotError,
                                color = p.accent,
                                fontSize = 12.sp,
                                fontFamily = LavenderSans,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .height(40.dp)
                                .clip(RoundedCornerShape(50))
                                .background(p.ctaBrush)
                                .clickable(role = Role.Button, onClick = onOpenHotspotDialog),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (manualHotspotSsid.isBlank()) "填写热点名称和密码" else "修改热点名称和密码",
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LavenderSans,
                            )
                        }
                    }
                    }
                    }
                    HorizontalDivider(color = p.border, thickness = 0.8.dp, modifier = Modifier.padding(top = 6.dp))
                    SimpleSwitchRow(
                        p = p,
                        title = "启用无线 CarPlay",
                        subtitle = "关闭后仅通过数据线连接",
                        checked = wirelessEnabled,
                        onCheckedChange = onToggleWireless,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleNavRow(
                        p = p,
                        title = "打开系统热点设置",
                        trailing = "系统网络",
                        onClick = onOpenHotspotSystemSettings,
                    )
                }
            }
            val clusterCard: @Composable (Modifier) -> Unit = { cardModifier ->
                SimpleSectionCard(
                    p = p,
                    title = "座舱联动",
                    subtitle = "仪表导航、返回浮球与原车 HUD",
                    modifier = cardModifier,
                ) {
                    SimpleSwitchRow(
                        p = p,
                        title = "仪表显示 CarPlay 导航",
                        checked = clusterEnabled,
                        onCheckedChange = onToggleClusterEnabled,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleSwitchRow(
                        p = p,
                        title = "悬浮返回小球",
                        checked = returnBallEnabled,
                        onCheckedChange = onToggleReturnBall,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleSwitchRow(
                        p = p,
                        title = "导航同步到原车 HUD",
                        checked = hudForwardingEnabled,
                        onCheckedChange = onToggleHudForwarding,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleSwitchRow(
                        p = p,
                        title = "来电同步到原车 HUD",
                        checked = hudCallForwardingEnabled,
                        onCheckedChange = onToggleHudCallForwarding,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleNavRow(
                        p = p,
                        title = "测试 HUD 来电",
                        trailing = "发送 3 秒测试",
                        onClick = onTestHudCall,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp)
                    SimpleNavRow(
                        p = p,
                        title = "仪表与座舱工具",
                        trailing = "全屏 / 高清 / 360",
                        onClick = onOpenClusterTools,
                    )
                }
            }
            var clusterThemeExpanded by rememberSaveable { mutableStateOf(false) }
            val clusterThemeGroup: @Composable () -> Unit = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(p.bgCard)
                        .border(1.dp, p.border, RoundedCornerShape(20.dp))
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { clusterThemeExpanded = !clusterThemeExpanded }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            AdvancedSectionHeader(p = p, title = "仪表主题", subtitle = "款式、颜色与主屏背景")
                        }
                        Text(
                            text = if (clusterThemeExpanded) "收起" else clusterThemeValueLabel(clusterThemeLabel),
                            color = p.textSecondary,
                            fontSize = 13.5.sp,
                            fontFamily = LavenderSans,
                        )
                        LvIcon(R.drawable.ic_ms_chevron_right, tint = p.textMuted, size = 18.dp)
                    }
                    if (clusterThemeExpanded) {
                        HorizontalDivider(color = p.border, thickness = 0.8.dp, modifier = Modifier.padding(vertical = 10.dp))
                        val choose = clusterThemeInlineChooseActions(clusterThemeHasCenter)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (action in choose) {
                                SettingsPillButton(
                                    p = p,
                                    text = clusterThemeActionLabel(action),
                                    color = p.textPrimary,
                                    onClick = when (action) {
                                        ClusterThemeAction.LAYOUT -> onChooseClusterThemeLayout
                                        ClusterThemeAction.PALETTE -> onChooseClusterThemePalette
                                        ClusterThemeAction.CENTER -> onChooseClusterThemeCenter
                                        ClusterThemeAction.IMPORT -> onImportClusterTheme
                                    },
                                )
                            }
                            SettingsPillButton(
                                p = p,
                                text = clusterThemeActionLabel(ClusterThemeAction.IMPORT),
                                color = p.accent,
                                onClick = onImportClusterTheme,
                            )
                        }
                    }
                }
            }
            val appearanceCard: @Composable (Modifier) -> Unit = { cardModifier ->
                SimpleSectionCard(
                    p = p,
                    title = "显示外观",
                    subtitle = "",
                    modifier = cardModifier,
                ) {
                    SimpleChoiceRow(
                        p = p,
                        title = "",
                        options = listOf("light" to "浅色", "dark" to "深色", "system" to "自动"),
                        selected = appearanceMode,
                        onSelect = onSelectAppearanceMode,
                    )
                    HorizontalDivider(color = p.border, thickness = 0.8.dp, modifier = Modifier.padding(top = 4.dp))
                    SimpleSwitchRow(
                        p = p,
                        title = "夜间自动深色",
                        subtitle = "18:30 – 06:30 自动切换",
                        checked = autoNightMode,
                        onCheckedChange = onToggleAutoNightMode,
                    )
                }
            }

            if (wide) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            connectionCard(Modifier.fillMaxWidth())
                            if (hotspotExpanded) {
                                hotspotCard(Modifier.fillMaxWidth())
                            }
                            appearanceCard(Modifier.fillMaxWidth())
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            clusterCard(Modifier.fillMaxWidth())
                            clusterThemeGroup()
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    connectionCard(Modifier.fillMaxWidth())
                    if (hotspotExpanded) {
                        hotspotCard(Modifier.fillMaxWidth())
                    }
                    clusterCard(Modifier.fillMaxWidth())
                    appearanceCard(Modifier.fillMaxWidth())
                    clusterThemeGroup()
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().height(46.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val ctxForVersion = LocalContext.current
            val installedVersion = remember(ctxForVersion) {
                GitHubAppUpdater.getInstalledVersionName(ctxForVersion)
            }
            Row(
                modifier = Modifier.fillMaxHeight(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val advancedSource = remember { MutableInteractionSource() }
                val advancedPressed by advancedSource.collectIsPressedAsState()
                val advancedScale by animateFloatAsState(
                    targetValue = if (advancedPressed) 0.96f else 1f,
                    animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
                    label = "advanced-press",
                )
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = advancedScale
                            scaleY = advancedScale
                        }
                        .clip(RoundedCornerShape(50))
                        .background(if (advancedPressed) p.selectedBg else p.bgCard)
                        .border(1.dp, if (advancedPressed) p.accent else p.border, RoundedCornerShape(50))
                        .clickable(
                            interactionSource = advancedSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onOpenAdvanced,
                        )
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "专业设置",
                        color = p.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                    )
                    Text(
                        text = "画面 / 音质 / 诊断",
                        color = p.textMuted,
                        fontSize = 12.5.sp,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                    )
                }
                val updateSource = remember { MutableInteractionSource() }
                val updatePressed by updateSource.collectIsPressedAsState()
                val updateScale by animateFloatAsState(
                    targetValue = if (updatePressed) 0.96f else 1f,
                    animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
                    label = "update-press",
                )
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = updateScale
                            scaleY = updateScale
                        }
                        .clip(RoundedCornerShape(50))
                        .background(if (updatePressed) p.selectedBg else p.bgCard)
                        .border(1.dp, if (updatePressed) p.accent else p.border, RoundedCornerShape(50))
                        .clickable(
                            interactionSource = updateSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onCheckUpdate,
                        )
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "在线更新",
                        color = p.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                    )
                    Text(
                        text = "v$installedVersion",
                        color = p.textMuted,
                        fontSize = 12.5.sp,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                    )
                }
            }
            val exitSource = remember { MutableInteractionSource() }
            val exitPressed by exitSource.collectIsPressedAsState()
            val exitScale by animateFloatAsState(
                targetValue = if (exitPressed) 0.96f else 1f,
                animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
                label = "exit-press",
            )
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = exitScale
                        scaleY = exitScale
                    }
                    .clip(RoundedCornerShape(50))
                    .background(if (exitPressed) p.selectedBg else p.bgCard)
                    .border(1.dp, if (exitPressed) p.accent else p.border, RoundedCornerShape(50))
                    .clickable(
                        interactionSource = exitSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onExitApp,
                    )
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "退出应用",
                    color = p.accent,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LavenderSans,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun HotspotOptionRow(
    p: SettingsPalette,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    selected -> p.selectedBg
                    pressed -> p.selectedBg
                    else -> p.bgCardAlt
                },
            )
            .border(
                1.dp,
                when {
                    selected || pressed -> p.accent
                    else -> p.border
                },
                RoundedCornerShape(12.dp),
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = title,
                color = p.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = LavenderSans,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Text("当前", color = p.accent, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
            }
        }
        Text(
            text = subtitle,
            color = p.textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontFamily = LavenderSans,
        )
    }
}

@Composable
private fun SimpleSectionCard(
    p: SettingsPalette,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scrollState = rememberScrollState()
    val base = modifier
        .clip(RoundedCornerShape(22.dp))
        .background(p.bgCard)
        .border(1.dp, p.border, RoundedCornerShape(22.dp))
    val scrolled = if (scrollable) base.verticalScroll(scrollState) else base
    Column(
        modifier = scrolled.padding(horizontal = 18.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            color = p.textPrimary,
            fontSize = 17.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = LavenderSans,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = p.textSecondary,
                fontSize = 13.sp,
                fontFamily = LavenderSans,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        } else {
            Spacer(Modifier.height(4.dp))
        }
        content()
    }
}

@Composable
private fun SimpleSwitchRow(
    p: SettingsPalette,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (subtitle.isNullOrBlank()) 46.dp else 52.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch,
                onClick = { onCheckedChange(!checked) },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                color = p.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = LavenderSans,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = p.textMuted,
                    fontSize = 12.5.sp,
                    fontFamily = LavenderSans,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HongqiSwitch(p = p, checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SimpleNavRow(
    p: SettingsPalette,
    title: String,
    trailing: String,
    onClick: () -> Unit,
    trailingAccent: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (pressed) p.selectedBg else Color.Transparent)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            color = p.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = LavenderSans,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = trailing,
            color = if (trailingAccent) p.accent else p.textSecondary,
            fontSize = 13.5.sp,
            fontWeight = if (trailingAccent) FontWeight.SemiBold else FontWeight.Normal,
            fontFamily = LavenderSans,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        LvIcon(R.drawable.ic_ms_chevron_right, tint = p.textMuted, size = 18.dp)
    }
}

@Composable
private fun SimpleChoiceRow(
    p: SettingsPalette,
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = if (title.isNotBlank()) 6.dp else 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (title.isNotBlank()) {
            Text(
                text = title,
                color = p.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = LavenderSans,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(RoundedCornerShape(50))
                .background(p.pillNeutral)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            options.forEach { (id, label) ->
                val active = selected.equals(id, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(if (active) p.bgCard else Color.Transparent)
                        .border(
                            1.dp,
                            if (active) p.selectedBorder else Color.Transparent,
                            RoundedCornerShape(50),
                        )
                        .pressFeedback(p, RoundedCornerShape(50), accentBorder = !active) { onSelect(id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (active) p.accent else p.textSecondary,
                        fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarNavItem(
    p: SettingsPalette,
    tab: HongqiSettingsTab,
    active: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) p.selectedBg else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(18.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (active) p.accent else Color.Transparent),
        )
        LvIcon(
            icon = tab.icon,
            tint = if (active) p.accent else p.textSecondary,
            size = 18.dp,
        )
        Text(
            text = tab.title,
            color = if (active) p.textPrimary else p.textSecondary,
            fontSize = 13.5.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SettingNavRow(
    p: SettingsPalette,
    title: String,
    trailing: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressFeedback(p, RoundedCornerShape(10.dp), onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(trailing, color = p.textSecondary, fontSize = 12.5.sp)
            LvIcon(R.drawable.ic_ms_chevron_right, tint = p.textMuted, size = 18.dp)
        }
    }
}

@Composable
private fun SettingSwitchRow(
    p: SettingsPalette,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = p.textMuted, fontSize = 11.5.sp)
        }
        HongqiSwitch(p = p, checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun HongqiSwitch(
    p: SettingsPalette,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = p.accent,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = p.textMuted.copy(alpha = 0.45f),
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
private fun SmallTagBadge(p: SettingsPalette, text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(p.badgeBg)
            .border(0.8.dp, p.selectedBorder, RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(text, color = p.accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SettingsIphonePickerDialog(
    p: SettingsPalette,
    bondedIphones: List<Pair<String, String>>,
    preferredBtMac: String,
    onSelect: (String) -> Unit,
    onOpenSystemBt: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.bgCard,
        title = { Text("选择或切换 iPhone", color = p.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bondedIphones.isEmpty()) {
                    Text(
                        text = "当前未发现已配对的 iPhone，请先前往系统蓝牙完成配对。",
                        color = p.textSecondary,
                        fontSize = 12.5.sp,
                    )
                } else {
                    bondedIphones.forEach { (name, mac) ->
                        val selected = preferredBtMac.isNotEmpty() && mac.equals(preferredBtMac, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) p.selectedBg else p.bgCardAlt)
                                .border(1.dp, if (selected) p.accent else p.border, RoundedCornerShape(10.dp))
                                .pressFeedback(p, RoundedCornerShape(10.dp), accentBorder = !selected) { onSelect(mac) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column {
                                Text(name, color = p.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(mac, color = p.textMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                            if (selected) {
                                Text("已选中", color = p.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenSystemBt) {
                Text("配对新 iPhone", color = p.textSecondary)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = p.accent, fontWeight = FontWeight.Bold)
            }
        },
    )
}

@Composable
private fun HotspotEditorDialog(
    p: SettingsPalette,
    initialSsid: String,
    initialPass: String,
    initialBand: ManualHotspotBand,
    initialChannel: String,
    initialSecurity: ManualHotspotSecurity,
    onSave: (String, String, ManualHotspotBand, String, ManualHotspotSecurity) -> Unit,
    onDismiss: () -> Unit,
) {
    var ssid by remember { mutableStateOf(initialSsid) }
    var pass by remember { mutableStateOf(initialPass) }
    var showPassword by remember { mutableStateOf(false) }
    var band by remember { mutableStateOf(initialBand) }
    var ch by remember { mutableStateOf(initialChannel.ifBlank { "0" }) }
    var sec by remember { mutableStateOf(initialSecurity) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.bgCard,
        title = { Text("填写并保存热点信息", color = p.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = ssid,
                    onValueChange = {
                        ssid = it
                        validationError = null
                    },
                    label = { Text("Wi-Fi 名称 (SSID)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pass,
                    onValueChange = {
                        pass = it
                        validationError = null
                    },
                    label = { Text("Wi-Fi 密码 (8-63 位)") },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    enabled = sec != ManualHotspotSecurity.OPEN,
                    singleLine = true,
                    trailingIcon = {
                        Text(
                            text = if (showPassword) "隐藏" else "显示",
                            color = p.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .pressFeedback(p, RoundedCornerShape(6.dp), accentBorder = true) { showPassword = !showPassword }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ch,
                    onValueChange = {
                        ch = it.filter { c -> c.isDigit() }
                        validationError = null
                    },
                    label = { Text("热点信道（0=自动，推荐留 0）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ManualHotspotBand.AUTO to "自动",
                        ManualHotspotBand.GHZ_5 to "5 GHz",
                        ManualHotspotBand.GHZ_2_4 to "2.4 GHz",
                    ).forEach { (b, lbl) ->
                        val active = band == b
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) p.accent else p.bgCardAlt)
                                .pressFeedback(p, RoundedCornerShape(8.dp), accentBorder = !active) {
                                    band = b
                                    ch = ZeroConfigConnectionPolicy.normalizeManualHotspotChannelForBand(b, ch)
                                    validationError = null
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(lbl, color = if (active) Color.White else p.textSecondary, fontSize = 12.sp)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ManualHotspotSecurity.WPA2 to "WPA2", ManualHotspotSecurity.OPEN to "开放").forEach { (s, lbl) ->
                        val active = sec == s
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) p.accent else p.bgCardAlt)
                                .pressFeedback(p, RoundedCornerShape(8.dp), accentBorder = !active) {
                                    sec = s
                                    validationError = null
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(lbl, color = if (active) Color.White else p.textSecondary, fontSize = 12.sp)
                        }
                    }
                }
                validationError?.let { err ->
                    Text(
                        text = err,
                        color = p.accent,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontFamily = LavenderSans,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = p.textSecondary)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val cleanSsid = ssid.trim()
                val resolvedPass = if (sec == ManualHotspotSecurity.OPEN) "" else pass
                val chInt = ch.toIntOrNull() ?: 0
                val err = when {
                    cleanSsid.isEmpty() -> "请填写 Wi-Fi 热点名称（SSID）"
                    cleanSsid.toByteArray(Charsets.UTF_8).size > 32 -> "热点名称过长（最多 32 字节）"
                    sec != ManualHotspotSecurity.OPEN && resolvedPass.length !in 8..63 ->
                        "WPA2 热点密码长度需为 8～63 位（当前 ${resolvedPass.length} 位）"
                    band == ManualHotspotBand.GHZ_2_4 && chInt != 0 && chInt !in 1..14 ->
                        "2.4 GHz 信道需填 0（自动）或 1～14"
                    band == ManualHotspotBand.GHZ_5 && chInt != 0 && chInt < 36 ->
                        "5 GHz 信道需填 0（自动）或 36 及以上"
                    else -> null
                }
                if (err != null) {
                    validationError = err
                } else {
                    onSave(cleanSsid, resolvedPass, band, ch, sec)
                }
            }) {
                Text("保存并启用手动热点", color = p.accent, fontWeight = FontWeight.Bold)
            }
        },
    )
}

@Composable
private fun AboutHongqiDialog(
    p: SettingsPalette,
    badgeBmp: ImageBitmap?,
    isHs5SosCapable: Boolean,
    firmwareLabel: String,
    onCheckUpdate: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val versionName = remember(ctx) { GitHubAppUpdater.getInstalledVersionName(ctx) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.bgCard,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (badgeBmp != null) {
                    Image(
                        bitmap = badgeBmp,
                        contentDescription = null,
                        modifier = Modifier.size(32.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
                Column {
                    Text("红旗车联 v$versionName", color = p.textPrimary, fontWeight = FontWeight.Bold, fontFamily = LavenderSans)
                    Text(
                        text = if (isHs5SosCapable) "HS5 无线 CarPlay 尊享版 ($firmwareLabel)" else "无线 CarPlay 尊享版",
                        color = p.accent,
                        fontSize = 12.sp,
                        fontFamily = LavenderSans,
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "红旗车联 · 智能座舱无线互联系统：\n" +
                        "• 无线 / 有线 CarPlay 双模互联与语音回声消除\n" +
                        "• 红旗 HS5 车机 5GHz 自动热点协同与秒连回切\n" +
                        "• 双屏仪表导航、全屏 V14、360 转向联动与 HUD 路名同步",
                    color = p.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontFamily = LavenderSans,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onCheckUpdate) {
                Text("检查在线更新", color = p.textPrimary, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = p.accent, fontWeight = FontWeight.Bold, fontFamily = LavenderSans)
            }
        },
    )
}

private sealed interface UpdateUiState {
    data object Checking : UpdateUiState
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateUiState
    data class Available(val currentVersion: String, val release: GitHubAppUpdater.ReleaseInfo) : UpdateUiState
    data class Downloading(
        val release: GitHubAppUpdater.ReleaseInfo,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val sourceLabel: String,
    ) : UpdateUiState
    data class ReadyToInstall(
        val release: GitHubAppUpdater.ReleaseInfo,
        val apkFile: File,
        val sha256Verified: Boolean,
        val needsUnknownSources: Boolean,
    ) : UpdateUiState
    data class Installing(
        val release: GitHubAppUpdater.ReleaseInfo,
    ) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

@Composable
private fun AppUpdateDialog(
    p: SettingsPalette,
    badgeBmp: ImageBitmap?,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val installedVersion = remember(ctx) { GitHubAppUpdater.getInstalledVersionName(ctx) }
    var state by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Checking) }
    val cancelFlag = remember { AtomicBoolean(false) }

    fun triggerCheck() {
        cancelFlag.set(false)
        state = UpdateUiState.Checking
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                GitHubAppUpdater.checkLatestUpdate(ctx)
            }
            if (cancelFlag.get()) return@launch
            state = when (result) {
                is GitHubAppUpdater.CheckResult.UpdateAvailable ->
                    UpdateUiState.Available(result.currentVersion, result.release)
                is GitHubAppUpdater.CheckResult.UpToDate ->
                    UpdateUiState.UpToDate(result.currentVersion, result.latestVersion)
                is GitHubAppUpdater.CheckResult.Error ->
                    UpdateUiState.Error(result.message)
            }
        }
    }

    fun triggerInstall(release: GitHubAppUpdater.ReleaseInfo, apkFile: File, verified: Boolean) {
        val isHs5RootInstall = com.carup.car.hs5.Hs5DevicePolicy.isHs5ExclusiveApDevice(ctx)
        if (isHs5RootInstall) {
            state = UpdateUiState.Installing(release)
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                GitHubAppUpdater.installApkPreferRootOnHs5(ctx, apkFile)
            }
            when (result) {
                GitHubAppUpdater.InstallLaunchResult.ROOT_SILENT_INSTALLING -> {
                    state = UpdateUiState.Installing(release)
                    // 兜底：若静默安装因存储不足或系统异常 22 秒仍未重启应用，自动切回系统安装器入口避免永久转圈
                    kotlinx.coroutines.delay(22_000L)
                    if (state is UpdateUiState.Installing) {
                        state = UpdateUiState.ReadyToInstall(release, apkFile, verified, needsUnknownSources = false)
                        android.widget.Toast.makeText(
                            ctx,
                            "后台静默安装超时，可点击「立即安装」重试或使用系统安装器",
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                GitHubAppUpdater.InstallLaunchResult.LAUNCHED -> {
                    state = UpdateUiState.ReadyToInstall(release, apkFile, verified, needsUnknownSources = false)
                }
                GitHubAppUpdater.InstallLaunchResult.NEEDS_UNKNOWN_SOURCES_PERMISSION -> {
                    state = UpdateUiState.ReadyToInstall(release, apkFile, verified, needsUnknownSources = true)
                }
                GitHubAppUpdater.InstallLaunchResult.FAILED -> {
                    state = UpdateUiState.Error("无法调起安装器，请检查安装包或车机存储空间")
                }
            }
        }
    }

    fun triggerDownload(release: GitHubAppUpdater.ReleaseInfo) {
        cancelFlag.set(false)
        state = UpdateUiState.Downloading(release, 0L, release.apkSizeBytes, "正在选择最快线路…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                GitHubAppUpdater.downloadUpdateApk(
                    context = ctx,
                    release = release,
                    onProgress = { downloaded, total, sourceLabel ->
                        scope.launch {
                            if (!cancelFlag.get()) {
                                state = UpdateUiState.Downloading(release, downloaded, total, sourceLabel)
                            }
                        }
                    },
                    isCancelled = { cancelFlag.get() },
                )
            }
            if (cancelFlag.get()) return@launch
            when (result) {
                is GitHubAppUpdater.DownloadResult.Success -> {
                    triggerInstall(release, result.apkFile, result.sha256Verified)
                }
                GitHubAppUpdater.DownloadResult.Cancelled -> {
                    state = UpdateUiState.Available(installedVersion, release)
                }
                is GitHubAppUpdater.DownloadResult.Error -> {
                    state = UpdateUiState.Error(result.message)
                }
            }
        }
    }

    LaunchedEffect(Unit) { triggerCheck() }
    DisposableEffect(Unit) {
        onDispose { cancelFlag.set(true) }
    }

    AlertDialog(
        onDismissRequest = {
            cancelFlag.set(true)
            onDismiss()
        },
        containerColor = p.bgCard,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (badgeBmp != null) {
                    Image(
                        bitmap = badgeBmp,
                        contentDescription = null,
                        modifier = Modifier.size(30.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
                Column {
                    Text(
                        text = "红旗车联 · 在线更新",
                        color = p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontFamily = LavenderSans,
                    )
                    Text(
                        text = "当前版本 v$installedVersion · GitHub Releases",
                        color = p.textMuted,
                        fontSize = 12.sp,
                        fontFamily = LavenderSans,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (val s = state) {
                    UpdateUiState.Checking -> {
                        Text(
                            text = "正在连接 GitHub 检查最新版本…",
                            color = p.textSecondary,
                            fontSize = 13.5.sp,
                            fontFamily = LavenderSans,
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = p.accent,
                            trackColor = p.border,
                        )
                    }
                    is UpdateUiState.UpToDate -> {
                        Text(
                            text = "当前已是最新版本（v${s.currentVersion}），无需更新。",
                            color = p.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = LavenderSans,
                        )
                        Text(
                            text = "最新线上版本：v${s.latestVersion}",
                            color = p.textMuted,
                            fontSize = 12.5.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                    is UpdateUiState.Available -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "发现新版本 v${s.release.versionName}",
                                color = p.accent,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = LavenderSans,
                            )
                            SmallTagBadge(p = p, text = GitHubAppUpdater.formatBytes(s.release.apkSizeBytes))
                        }
                        if (s.release.body.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(140.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(p.bgCardAlt)
                                    .border(1.dp, p.border, RoundedCornerShape(10.dp))
                                    .padding(10.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                Text(
                                    text = s.release.body,
                                    color = p.textSecondary,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    fontFamily = LavenderSans,
                                )
                            }
                        }
                        Text(
                            text = "覆盖安装保留原有车机设置与配对信息，下载完成后将自动校验 SHA-256。",
                            color = p.textMuted,
                            fontSize = 12.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                    is UpdateUiState.Downloading -> {
                        val fraction = if (s.totalBytes > 0L) {
                            (s.downloadedBytes.toFloat() / s.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val pct = (fraction * 100f).toInt()
                        Text(
                            text = "正在下载 v${s.release.versionName}（$pct%）",
                            color = p.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = LavenderSans,
                        )
                        if (s.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = p.accent,
                                trackColor = p.border,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = p.accent,
                                trackColor = p.border,
                            )
                        }
                        Text(
                            text = "${GitHubAppUpdater.formatBytes(s.downloadedBytes)} / ${GitHubAppUpdater.formatBytes(s.totalBytes)} · ${s.sourceLabel}",
                            color = p.textMuted,
                            fontSize = 12.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                    is UpdateUiState.ReadyToInstall -> {
                        Text(
                            text = if (s.sha256Verified) {
                                "v${s.release.versionName} 安装包已下载并通过 SHA-256 完整性校验。"
                            } else {
                                "v${s.release.versionName} 安装包已下载就绪。"
                            },
                            color = p.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = LavenderSans,
                        )
                        Text(
                            text = if (s.needsUnknownSources) {
                                "车机尚未授予「安装未知来源应用」权限，请先点击「去授权」开启开关，返回后再点「立即安装」。"
                            } else {
                                "如未弹出系统安装界面，请点击下方「立即安装」。"
                            },
                            color = if (s.needsUnknownSources) p.accent else p.textMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                    is UpdateUiState.Installing -> {
                        Text(
                            text = "正在后台静默安装 v${s.release.versionName}，完成后将自动重启红旗车联（约 5–10 秒）…",
                            color = p.textPrimary,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            fontFamily = LavenderSans,
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = p.accent,
                            trackColor = p.border,
                        )
                    }
                    is UpdateUiState.Error -> {
                        Text(
                            text = s.message,
                            color = p.accent,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                }
            }
        },
        dismissButton = {
            when (val s = state) {
                is UpdateUiState.Downloading -> {
                    TextButton(
                        onClick = {
                            cancelFlag.set(true)
                            state = UpdateUiState.Available(installedVersion, s.release)
                        },
                    ) {
                        Text("取消下载", color = p.textSecondary, fontFamily = LavenderSans)
                    }
                }
                else -> {
                    TextButton(
                        onClick = {
                            cancelFlag.set(true)
                            onDismiss()
                        },
                    ) {
                        Text("关闭", color = p.textSecondary, fontFamily = LavenderSans)
                    }
                }
            }
        },
        confirmButton = {
            when (val s = state) {
                UpdateUiState.Checking -> Unit
                is UpdateUiState.UpToDate -> {
                    TextButton(onClick = { triggerCheck() }) {
                        Text("重新检查", color = p.accent, fontWeight = FontWeight.Bold, fontFamily = LavenderSans)
                    }
                }
                is UpdateUiState.Available -> {
                    TextButton(onClick = { triggerDownload(s.release) }) {
                        Text("立即下载更新", color = p.accent, fontWeight = FontWeight.Bold, fontFamily = LavenderSans)
                    }
                }
                is UpdateUiState.Downloading -> Unit
                is UpdateUiState.Installing -> Unit
                is UpdateUiState.ReadyToInstall -> {
                    if (s.needsUnknownSources) {
                        TextButton(
                            onClick = {
                                val opened = GitHubAppUpdater.openUnknownSourcesSettings(ctx)
                                if (opened) {
                                    state = s.copy(needsUnknownSources = false)
                                } else {
                                    android.widget.Toast.makeText(
                                        ctx,
                                        "无法跳转未知来源开关，请在车机设置中为红旗车联允许安装应用",
                                        android.widget.Toast.LENGTH_LONG,
                                    ).show()
                                }
                            },
                        ) {
                            Text("去授权", color = p.accent, fontWeight = FontWeight.Bold, fontFamily = LavenderSans)
                        }
                    } else {
                        TextButton(onClick = { triggerInstall(s.release, s.apkFile, s.sha256Verified) }) {
                            Text("立即安装", color = p.accent, fontWeight = FontWeight.Bold, fontFamily = LavenderSans)
                        }
                    }
                }
                is UpdateUiState.Error -> {
                    TextButton(onClick = { triggerCheck() }) {
                        Text("重试", color = p.accent, fontWeight = FontWeight.Bold, fontFamily = LavenderSans)
                    }
                }
            }
        },
    )
}

private val settingsAssetBmpCache = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

private fun loadAssetBmp(context: Context, assetPath: String): ImageBitmap? {
    settingsAssetBmpCache[assetPath]?.let { return it }
    val decoded = runCatching {
        context.applicationContext.assets.open(assetPath).use { stream ->
            BitmapFactory.decodeStream(stream)?.asImageBitmap()
        }
    }.getOrNull()
    if (decoded != null) settingsAssetBmpCache.putIfAbsent(assetPath, decoded)
    return decoded
}
