package com.shilapi.xcertplay.ui.home

import android.bluetooth.BluetoothManager
import android.content.Context
import android.graphics.BitmapFactory
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.HandshakeTimeline
import com.shilapi.xcertplay.ScreenLogLine
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.ui.components.rememberMerchantAdaptedDensity
import com.shilapi.xcertplay.ui.theme.LavenderSans
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 红旗车联现代座舱色板：
 * 日间精瓷银白 + 夜间曜石深空 + 红旗朱红，克制留白，零冗余边框。
 */
private class CockpitPalette(dark: Boolean) {
    val bg = Color(if (dark) 0xFF0C0E12 else 0xFFF4F5F7)
    val surface = Color(if (dark) 0xFF161920 else 0xFFFFFFFF)
    val surfaceSoft = Color(if (dark) 0xFF1F242E else 0xFFECEEF2)
    val hairline = Color(if (dark) 0xFF252A35 else 0xFFE5E7EC)
    val text = Color(if (dark) 0xFFF3F5F8 else 0xFF14171F)
    val sub = Color(if (dark) 0xFF9AA3B5 else 0xFF5C6370)
    val muted = Color(if (dark) 0xFF6C7588 else 0xFF8890A0)
    val accent = Color(if (dark) 0xFFE5394E else 0xFFC81E32)
    val accentDeep = Color(if (dark) 0xFFBE2237 else 0xFF9E1425)
    val accentSoft = Color(if (dark) 0xFF2E141B else 0xFFFDECEE)
    val brass = Color(if (dark) 0xFFD4B278 else 0xFFB58A4A)
    val ok = Color(if (dark) 0xFF3CC48E else 0xFF168A5C)
    val okSoft = Color(if (dark) 0xFF122920 else 0xFFE6F5EE)
    val warn = Color(if (dark) 0xFFEEA143 else 0xFFC47614)
    val warnSoft = Color(if (dark) 0xFF2D2111 else 0xFFFDF3E3)
    val carBackdrop = Color(if (dark) 0xFF202736 else 0xFFE2E6EE)
    val floorShadow = Color(if (dark) 0xFF040507 else 0xFF1B202C)
}

private enum class HomeVisualState { IDLE, CONNECTING, CONNECTED, NEEDS_ACTION, ERROR }

private data class PrimaryPlan(
    val state: HomeVisualState,
    val headline: String,
    val subtitle: String,
    val actionLabel: String,
    val action: () -> Unit,
    /** 错误/需处理态的次级直达操作（如「去开蓝牙」「查看热点」）；CTA 仍是主操作。 */
    val secondaryLabel: String? = null,
    val secondaryAction: (() -> Unit)? = null,
)

@Composable
fun HongqiHomeScreen(
    darkMode: Boolean,
    timeline: HandshakeTimeline?,
    revision: Int,
    statusText: String,
    isConnecting: Boolean,
    isResetting: Boolean = false,
    btEnabled: Boolean? = null,
    isSessionActive: Boolean,
    reconnectExhausted: Boolean,
    hasUsbHost: Boolean,
    transportMode: String,
    detectedUsbIphoneName: String?,
    bondedIphones: List<Pair<String, String>>,
    preferredBtMac: String,
    autoApEnabled: Boolean,
    autoApReady: Boolean,
    autoApStarting: Boolean,
    autoApError: String?,
    hotspotSsid: String,
    hotspotPassphrase: String,
    hotspotChannel: Int,
    manualHotspotConfigured: Boolean = hotspotSsid.isNotBlank(),
    videoBadge: String,
    ultraSessionActive: Boolean,
    ultraNegotiatedRounds: Int,
    firmwareLabel: String,
    isHs5SosCapable: Boolean,
    logLines: List<ScreenLogLine>,
    lastAttemptFailure: String? = null,
    onSelectTransport: (String) -> Unit,
    onPrimaryCtaClick: () -> Unit,
    onSelectPreferredIphone: (String) -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onRetryAutoAp: () -> Unit,
    onOpenConnectionSettings: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    onOpenClusterTools: () -> Unit,
    onOpenSettings: () -> Unit,
    wirelessHotspotMode: WirelessHotspotMode = WirelessHotspotMode.WIFI_P2P,
    onEnableBluetooth: () -> Unit = onOpenBluetoothSettings,
    onOpenWifiSettings: () -> Unit = onOpenConnectionSettings,
    onOpenAppPermissions: (() -> Unit)? = null,
    // 有线 VPN 授权失败时错误卡上的「打开 VPN 设置」。
    onOpenVpnSettings: () -> Unit = {},
    onConnectNow: () -> Unit = onPrimaryCtaClick,
    missingMicrophonePermission: Boolean = false,
    missingOverlayPermission: Boolean = false,
    onRequestMicrophonePermission: () -> Unit = {},
    onRequestOverlayPermission: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val p = remember(darkMode) { CockpitPalette(darkMode) }
    val ctx = LocalContext.current
    val homeDensity = rememberMerchantAdaptedDensity()
    val badgeBmp = remember { loadAssetImageBitmap(ctx, "hs5u/hongqi_badge.png") }
    val carBmp = remember { loadAssetImageBitmap(ctx, "hs5u/hongqi_hs5_car.png") }

    var showLogs by rememberSaveable { mutableStateOf(false) }
    var showDisclaimer by rememberSaveable { mutableStateOf(false) }
    var showHotspotInfo by rememberSaveable { mutableStateOf(false) }
    var showIphonePicker by rememberSaveable { mutableStateOf(false) }
    var showConnectWizard by rememberSaveable { mutableStateOf(false) }
    var showTransportPicker by rememberSaveable { mutableStateOf(false) }
    // 模式切换先用本地状态即时点亮选中态（不等宿主回调）；
    // 宿主侧 onSelectTransport 只保存偏好，不主动发起连接。
    var selectedTransport by rememberSaveable { mutableStateOf(transportMode) }
    LaunchedEffect(transportMode) {
        if (!transportMode.equals(selectedTransport, ignoreCase = true)) {
            selectedTransport = transportMode
        }
    }
    val optimisticOnSelectTransport: (String) -> Unit = { mode ->
        val norm = mode.uppercase(Locale.ROOT)
        val current = selectedTransport.uppercase(Locale.ROOT)
        if (norm != current) {
            selectedTransport = norm
            onSelectTransport(norm)
        }
    }

    // 静音/关闭动画时，仪表环停止呼吸扫描，避免干扰。
    val motionEnabled = remember {
        runCatching {
            AndroidSettings.Global.getFloat(
                ctx.contentResolver,
                AndroidSettings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0.01f
        }.getOrDefault(true)
    }

    val effectiveBtEnabled = btEnabled ?: remember(revision, isConnecting, isSessionActive) {
        runCatching {
            ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        }.getOrDefault(false)
    }

    val preferredName = remember(bondedIphones, preferredBtMac) {
        bondedIphones.firstOrNull { (_, mac) ->
            preferredBtMac.isNotEmpty() && mac.equals(preferredBtMac, ignoreCase = true)
        }?.first ?: bondedIphones.firstOrNull()?.first
    }
    val normMode = selectedTransport.uppercase(Locale.ROOT)
    val isWiredActive = normMode == "WIRED" ||
        (normMode == "AUTO" && detectedUsbIphoneName != null)

    val summary = remember(
        revision, statusText, isConnecting, isSessionActive, reconnectExhausted,
        isWiredActive, normMode, detectedUsbIphoneName, preferredName, bondedIphones.size,
        autoApStarting, autoApError, lastAttemptFailure,
    ) {
        CarUpConnectionErrorMapper.summarizeForHome(
            timeline = timeline,
            statusText = statusText,
            isConnecting = isConnecting,
            isSessionActive = isSessionActive,
            reconnectExhausted = reconnectExhausted,
            isWiredActive = isWiredActive,
            normMode = normMode,
            detectedUsbIphoneName = detectedUsbIphoneName,
            preferredName = preferredName,
            bondedCount = bondedIphones.size,
            autoApStarting = autoApStarting,
            autoApError = autoApError,
            lastAttemptFailure = lastAttemptFailure,
        )
    }

    // P1-a：连接等待计时。isConnecting 置位时记起点，取消/结束清零；每秒刷新已等待秒数。
    var connectStartedAt by remember { mutableStateOf(0L) }
    LaunchedEffect(isConnecting) {
        if (isConnecting) {
            if (connectStartedAt == 0L) connectStartedAt = System.currentTimeMillis()
        } else {
            connectStartedAt = 0L
        }
    }
    var connectElapsedSec by remember { mutableStateOf(0) }
    LaunchedEffect(connectStartedAt) {
        if (connectStartedAt == 0L) {
            connectElapsedSec = 0
        } else {
            while (true) {
                connectElapsedSec = ((System.currentTimeMillis() - connectStartedAt) / 1000L).toInt()
                delay(1000)
            }
        }
    }
    val connectStep = if (isConnecting) summary.stepProgress?.currentStep else null

    val plan: PrimaryPlan = when {
        isSessionActive -> PrimaryPlan(
            state = HomeVisualState.CONNECTED,
            headline = "CarPlay 已连接",
            subtitle = "正在显示 ${preferredName ?: detectedUsbIphoneName ?: "iPhone"} 的画面。",
            actionLabel = "进入 CarPlay",
            action = onPrimaryCtaClick,
        )
        isResetting -> PrimaryPlan(
            state = HomeVisualState.CONNECTING,
            headline = "正在断开上次连接",
            subtitle = "稍等 1–2 秒清理旧通道，点按钮可排队自动重连。",
            actionLabel = "排队重新连接",
            action = onPrimaryCtaClick,
        )
        isConnecting -> PrimaryPlan(
            state = HomeVisualState.CONNECTING,
            headline = "正在连接 iPhone",
            subtitle = friendlyConnectingStage(statusText, isWiredActive),
            actionLabel = "取消连接",
            action = onPrimaryCtaClick,
        )
        autoApStarting && !isWiredActive -> PrimaryPlan(
            state = HomeVisualState.CONNECTING,
            headline = "正在打开车机热点",
            subtitle = "稍等几秒，热点就绪后点一下即可连接 iPhone。",
            actionLabel = "连接 CarPlay",
            action = onPrimaryCtaClick,
        )
        !isWiredActive && !effectiveBtEnabled -> PrimaryPlan(
            state = HomeVisualState.NEEDS_ACTION,
            headline = "先打开车机蓝牙",
            subtitle = "无线 CarPlay 需要蓝牙找到你的 iPhone。",
            actionLabel = "打开蓝牙",
            action = onEnableBluetooth,
        )
        !isWiredActive && effectiveBtEnabled && bondedIphones.isEmpty() -> PrimaryPlan(
            state = HomeVisualState.NEEDS_ACTION,
            headline = "还没有配对 iPhone",
            subtitle = "用车机蓝牙配对一次，以后上车会自动连接。",
            actionLabel = "去配对 iPhone",
            action = onOpenBluetoothSettings,
        )
        !isWiredActive && autoApEnabled && !autoApReady && !autoApStarting &&
            !autoApError.isNullOrBlank() -> PrimaryPlan(
            state = HomeVisualState.ERROR,
            headline = "车机热点没有打开",
            subtitle = CarUpConnectionErrorMapper.mapAutoApError(autoApError),
            actionLabel = "重试打开热点",
            action = onRetryAutoAp,
            secondaryLabel = "查看热点",
            secondaryAction = { showHotspotInfo = true },
        )
        !isWiredActive && !autoApEnabled &&
            wirelessHotspotMode == WirelessHotspotMode.MANUAL &&
            (!manualHotspotConfigured || hotspotSsid.isBlank()) -> PrimaryPlan(
            state = HomeVisualState.NEEDS_ACTION,
            headline = "填写一次车机热点",
            subtitle = "填好热点名称和密码，以后会自动使用。",
            actionLabel = "填写热点信息",
            action = onOpenConnectionSettings,
        )
        reconnectExhausted || summary.isError -> {
            // 按错误码精准给出车机端直达的次级恢复入口（缺权→权限页，蓝牙无应答/未配对→配对弹窗，热点→热点详情，解码→显示设置）
            val errCode = summary.errorCode ?: ""
            val secondary: Pair<String, () -> Unit>? = when {
                errCode.startsWith("WL-02") || errCode.startsWith("BT-03") ->
                    "前往授权" to (onOpenAppPermissions ?: onOpenConnectionSettings)
                errCode.startsWith("BT-04") || errCode.startsWith("WL-04") ->
                    "配对 / 选手机" to onOpenBluetoothSettings
                errCode.startsWith("BT") ->
                    (if (effectiveBtEnabled) "配对 / 选手机" else "打开蓝牙") to
                        (if (effectiveBtEnabled) onOpenBluetoothSettings else onEnableBluetooth)
                errCode.startsWith("WL-03") ->
                    "Wi-Fi 设置" to onOpenWifiSettings
                errCode.startsWith("HS") || errCode.startsWith("WL-34") ->
                    "查看热点" to ({ showHotspotInfo = true })
                errCode.endsWith("DECODE") -> "画面设置" to onOpenDisplaySettings
                errCode.startsWith("WD-14") -> "打开 VPN 设置" to onOpenVpnSettings
                else -> null
            }
            val conciseReason = summary.mappedError?.title?.takeIf { it.isNotBlank() }
            PrimaryPlan(
                state = HomeVisualState.ERROR,
                headline = conciseReason ?: if (isWiredActive) "有线 CarPlay 没连上" else "无线 CarPlay 没连上",
                subtitle = summary.mappedError?.nextHint?.takeIf { it.isNotBlank() }
                    ?: "检查 iPhone 的蓝牙和 Wi-Fi 是否打开，然后再试一次。",
                actionLabel = "重新连接",
                action = onPrimaryCtaClick,
                secondaryLabel = secondary?.first,
                secondaryAction = secondary?.second,
            )
        }
        detectedUsbIphoneName != null && (normMode == "AUTO" || normMode == "WIRED") -> PrimaryPlan(
            state = HomeVisualState.IDLE,
            headline = "已发现 $detectedUsbIphoneName",
            subtitle = "点一下按钮，用数据线开始有线 CarPlay。",
            actionLabel = "有线连接 CarPlay",
            action = onPrimaryCtaClick,
        )
        normMode == "WIRED" -> PrimaryPlan(
            state = HomeVisualState.IDLE,
            headline = "插入 iPhone 数据线",
            subtitle = "连接并解锁 iPhone 后，点一下开始 CarPlay。",
            actionLabel = "连接 CarPlay",
            action = onPrimaryCtaClick,
        )
        preferredName != null -> PrimaryPlan(
            state = HomeVisualState.IDLE,
            headline = "连接 $preferredName",
            subtitle = if (autoApReady) {
                "车机热点已就绪，点一下开始无线连接。"
            } else {
                "打开 iPhone 蓝牙和 CarPlay，点一下开始连接。"
            },
            actionLabel = "连接 CarPlay",
            action = onPrimaryCtaClick,
        )
        else -> PrimaryPlan(
            state = HomeVisualState.IDLE,
            headline = "连接你的 iPhone",
            subtitle = "先配对一次，以后每次上车都会自动连接。",
            actionLabel = "连接 CarPlay",
            action = onPrimaryCtaClick,
        )
    }

    val modeShortLabel = when (normMode) {
        "WIRED" -> "仅数据线"
        "WIRELESS" -> "仅无线"
        else -> "自动连接"
    }
    val phoneChipLabel = when {
        detectedUsbIphoneName != null -> "$detectedUsbIphoneName（数据线）"
        preferredName != null -> preferredName
        else -> "配对 iPhone"
    }
    val cockpitBadge = when {
        isHs5SosCapable && firmwareLabel.isNotBlank() -> "HS5"
        isHs5SosCapable -> "HS5"
        else -> ""
    }
    val hotspotShortStatus = resolveHomeHotspotShortStatus(
        autoApReady = autoApReady,
        autoApStarting = autoApStarting,
        autoApError = autoApError,
        autoApEnabled = autoApEnabled,
        wirelessHotspotMode = wirelessHotspotMode,
        manualHotspotConfigured = manualHotspotConfigured,
        hotspotSsid = hotspotSsid,
    )
    val hotspotTone = when {
        autoApReady -> ManifestTone.OK
        autoApStarting -> ManifestTone.WARN
        !autoApError.isNullOrBlank() -> ManifestTone.ERROR
        wirelessHotspotMode == WirelessHotspotMode.MANUAL && !autoApEnabled && (!manualHotspotConfigured || hotspotSsid.isBlank()) -> ManifestTone.WARN
        wirelessHotspotMode == WirelessHotspotMode.MANUAL && !autoApEnabled && manualHotspotConfigured -> ManifestTone.NEUTRAL
        else -> ManifestTone.OFF
    }

    CompositionLocalProvider(LocalDensity provides homeDensity) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(p.bg)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 32.dp, end = 32.dp, top = 18.dp, bottom = 28.dp),
        ) {
            val wide = maxWidth >= 720.dp
            if (wide) {
                Column(Modifier.fillMaxSize()) {
                    CockpitTopBar(
                        p = p,
                        darkMode = darkMode,
                        badgeBmp = badgeBmp,
                        cockpitBadge = cockpitBadge,
                        onOpenDisclaimer = { showDisclaimer = true },
                        onOpenSettings = onOpenSettings,
                    )
                    if (!isSessionActive && (missingMicrophonePermission || missingOverlayPermission)) {
                        Spacer(Modifier.height(10.dp))
                        PermissionGapBar(
                            p = p,
                            missingMic = missingMicrophonePermission,
                            missingOverlay = missingOverlayPermission,
                            onGrantMic = onRequestMicrophonePermission,
                            onGrantOverlay = onRequestOverlayPermission,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(36.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        LeftHeroStage(
                            p = p,
                            plan = plan,
                            state = plan.state,
                            phoneChipLabel = phoneChipLabel,
                            hasBondedIphone = bondedIphones.isNotEmpty(),
                            hasUsbHost = hasUsbHost,
                            modeShortLabel = modeShortLabel,
                            isConnecting = isConnecting,
                            isSessionActive = isSessionActive,
                            motionEnabled = motionEnabled,
                            connectStep = connectStep,
                            connectWired = isWiredActive,
                            connectElapsedSec = connectElapsedSec,
                            onPhoneClick = {
                                if (bondedIphones.isEmpty()) onOpenBluetoothSettings() else showIphonePicker = true
                            },
                            onModeClick = { showTransportPicker = true },
                            onOpenDiagnostics = { showLogs = true },
                            modifier = Modifier.weight(0.96f).fillMaxHeight().padding(top = 18.dp),
                        )
                        RightVehicleStage(
                            p = p,
                            carBmp = carBmp,
                            state = plan.state,
                            motionEnabled = motionEnabled,
                            hotspotShortStatus = hotspotShortStatus,
                            hotspotTone = hotspotTone,
                            onHotspotClick = { showHotspotInfo = true },
                            onOpenClusterTools = onOpenClusterTools,
                            modifier = Modifier.weight(1.04f).fillMaxHeight(),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    CockpitTopBar(
                        p = p,
                        darkMode = darkMode,
                        badgeBmp = badgeBmp,
                        cockpitBadge = cockpitBadge,
                        onOpenDisclaimer = { showDisclaimer = true },
                        onOpenSettings = onOpenSettings,
                    )
                    if (!isSessionActive && (missingMicrophonePermission || missingOverlayPermission)) {
                        PermissionGapBar(
                            p = p,
                            missingMic = missingMicrophonePermission,
                            missingOverlay = missingOverlayPermission,
                            onGrantMic = onRequestMicrophonePermission,
                            onGrantOverlay = onRequestOverlayPermission,
                        )
                    }
                    RightVehicleStage(
                        p = p,
                        carBmp = carBmp,
                        state = plan.state,
                        motionEnabled = motionEnabled,
                        hotspotShortStatus = hotspotShortStatus,
                        hotspotTone = hotspotTone,
                        onHotspotClick = { showHotspotInfo = true },
                        onOpenClusterTools = onOpenClusterTools,
                        compact = true,
                        showDock = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LeftHeroStage(
                        p = p,
                        plan = plan,
                        state = plan.state,
                        phoneChipLabel = phoneChipLabel,
                        hasBondedIphone = bondedIphones.isNotEmpty(),
                        hasUsbHost = hasUsbHost,
                        modeShortLabel = modeShortLabel,
                        isConnecting = isConnecting,
                        isSessionActive = isSessionActive,
                        motionEnabled = motionEnabled,
                        connectStep = connectStep,
                        connectWired = isWiredActive,
                        connectElapsedSec = connectElapsedSec,
                        onPhoneClick = {
                            if (bondedIphones.isEmpty()) onOpenBluetoothSettings() else showIphonePicker = true
                        },
                        onModeClick = { showTransportPicker = true },
                        onOpenDiagnostics = { showLogs = true },
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    VehicleQuickDock(
                        p = p,
                        hotspotShortStatus = hotspotShortStatus,
                        hotspotTone = hotspotTone,
                        onHotspotClick = { showHotspotInfo = true },
                        onOpenClusterTools = onOpenClusterTools,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        if (showTransportPicker) {
            TransportModeDialog(
                p = p,
                selected = selectedTransport,
                onSelect = { mode ->
                    optimisticOnSelectTransport(mode)
                    showTransportPicker = false
                },
                onDismiss = { showTransportPicker = false },
            )
        }

        if (showLogs) {
            DiagnosticLogDialog(
                p = p,
                timeline = timeline,
                revision = revision,
                statusText = statusText,
                isConnecting = isConnecting,
                isSessionActive = isSessionActive,
                reconnectExhausted = reconnectExhausted,
                isWired = isWiredActive,
                autoApEnabled = autoApEnabled,
                autoApReady = autoApReady,
                wirelessHotspotMode = wirelessHotspotMode,
                manualHotspotConfigured = manualHotspotConfigured,
                autoApError = autoApError,
                lastAttemptFailure = lastAttemptFailure,
                hotspotSsid = hotspotSsid,
                logLines = logLines,
                onOpenHotspotInfo = {
                    showLogs = false
                    showHotspotInfo = true
                },
                onOpenConnectWizard = {
                    showLogs = false
                    showConnectWizard = true
                },
                onDismiss = { showLogs = false },
            )
        }

        if (showDisclaimer) {
            DisclaimerDialog(p = p, onDismiss = { showDisclaimer = false })
        }

        if (showHotspotInfo) {
            HotspotInfoDialog(
                p = p,
                autoApEnabled = autoApEnabled,
                autoApReady = autoApReady,
                autoApStarting = autoApStarting,
                autoApError = autoApError,
                wirelessHotspotMode = wirelessHotspotMode,
                manualHotspotConfigured = manualHotspotConfigured,
                ssid = hotspotSsid,
                passphrase = hotspotPassphrase,
                channel = hotspotChannel,
                onRetryAp = onRetryAutoAp,
                onOpenConnectionSettings = {
                    showHotspotInfo = false
                    onOpenConnectionSettings()
                },
                onDismiss = { showHotspotInfo = false },
            )
        }

        if (showIphonePicker) {
            IphonePickerDialog(
                p = p,
                bondedIphones = bondedIphones,
                preferredBtMac = preferredBtMac,
                onSelect = { mac ->
                    onSelectPreferredIphone(mac)
                    showIphonePicker = false
                },
                onOpenSystemBluetooth = {
                    showIphonePicker = false
                    onOpenBluetoothSettings()
                },
                onDismiss = { showIphonePicker = false },
            )
        }

        if (showConnectWizard) {
            ConnectWizardDialog(
                p = p,
                btEnabled = effectiveBtEnabled,
                autoApEnabled = autoApEnabled,
                autoApReady = autoApReady,
                wirelessHotspotMode = wirelessHotspotMode,
                manualHotspotConfigured = manualHotspotConfigured,
                hotspotSsid = hotspotSsid,
                bondedCount = bondedIphones.size,
                isConnecting = isConnecting,
                onStep1Click = {
                    showConnectWizard = false
                    onOpenBluetoothSettings()
                },
                onStep2Click = {
                    showConnectWizard = false
                    onOpenConnectionSettings()
                },
                onStep3Click = {
                    showConnectWizard = false
                    if (bondedIphones.isEmpty()) onOpenBluetoothSettings() else showIphonePicker = true
                },
                onConnectNow = {
                    showConnectWizard = false
                    onConnectNow()
                },
                onDismiss = { showConnectWizard = false },
            )
        }
    }
}

@Composable
private fun CockpitTopBar(
    p: CockpitPalette,
    darkMode: Boolean,
    badgeBmp: ImageBitmap?,
    cockpitBadge: String,
    onOpenDisclaimer: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
            } else {
                Box(
                    modifier = Modifier.size(30.dp).clip(CircleShape).background(p.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("红", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
                }
            }
            Text(
                text = "红旗车联",
                color = p.text,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = LavenderSans,
                maxLines = 1,
            )
            if (cockpitBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(p.surfaceSoft)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = cockpitBadge,
                        color = p.sub,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onOpenDisclaimer)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("安全须知", color = p.sub, fontSize = 14.sp, fontFamily = LavenderSans, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        HongqiHeaderIconButton(
            darkMode = darkMode,
            description = "设置",
            onClick = onOpenSettings,
            size = 46.dp,
        ) {
            LvIcon(R.drawable.ic_ms_settings, tint = p.text, size = 21.dp)
        }
    }
}

private data class LiveBadgeStyle(
    val dot: Color,
    val bg: Color,
    val fg: Color,
    val label: String,
)

@Composable
private fun PermissionGapBar(
    p: CockpitPalette,
    missingMic: Boolean,
    missingOverlay: Boolean,
    onGrantMic: () -> Unit,
    onGrantOverlay: () -> Unit,
) {
    val label = when {
        missingMic && missingOverlay -> "还差麦克风与悬浮窗权限，开启后车机出声且支持后台悬浮返回"
        missingMic -> "未开启麦克风权限，连接后声音可能留在手机且无法唤醒 Siri"
        else -> "未开启悬浮窗权限，切换其他应用后无法显示返回悬浮球"
    }
    val actionLabel = if (missingMic) "开启麦克风" else "开启悬浮窗"
    val onClick = if (missingMic) onGrantMic else onGrantOverlay

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.warnSoft)
            .border(1.dp, p.warn.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(p.warn),
        )
        Text(
            text = label,
            color = p.text,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = LavenderSans,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(50))
                .background(p.warn)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = actionLabel,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = LavenderSans,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LiveStateBadge(
    p: CockpitPalette,
    state: HomeVisualState,
    motionEnabled: Boolean,
) {
    val pulse: State<Float>? = if (motionEnabled && state == HomeVisualState.CONNECTING) {
        val transition = rememberInfiniteTransition(label = "state-dot")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "state-dot-alpha",
        )
    } else {
        null
    }
    val style = when (state) {
        HomeVisualState.CONNECTED -> LiveBadgeStyle(p.ok, p.okSoft, p.ok, "已连接")
        HomeVisualState.CONNECTING -> LiveBadgeStyle(p.brass, p.warnSoft, p.warn, "正在连接")
        HomeVisualState.NEEDS_ACTION -> LiveBadgeStyle(p.warn, p.warnSoft, p.warn, "需要一步设置")
        HomeVisualState.ERROR -> LiveBadgeStyle(p.accent, p.accentSoft, p.accent, "连接中断")
        HomeVisualState.IDLE -> LiveBadgeStyle(p.ok, p.surface, p.sub, "准备就绪")
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(style.bg)
            .then(
                if (state == HomeVisualState.IDLE) {
                    Modifier.border(1.dp, p.hairline, RoundedCornerShape(50))
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .graphicsLayer { alpha = pulse?.value ?: 1f }
                .clip(CircleShape)
                .background(style.dot),
        )
        Text(
            text = style.label,
            color = style.fg,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = LavenderSans,
            maxLines = 1,
        )
    }
}

@Composable
private fun LeftHeroStage(
    p: CockpitPalette,
    plan: PrimaryPlan,
    state: HomeVisualState,
    phoneChipLabel: String,
    hasBondedIphone: Boolean,
    hasUsbHost: Boolean,
    modeShortLabel: String,
    isConnecting: Boolean,
    isSessionActive: Boolean,
    motionEnabled: Boolean,
    connectStep: Int?,
    connectWired: Boolean,
    connectElapsedSec: Int,
    onPhoneClick: () -> Unit,
    onModeClick: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Top,
    ) {
        LiveStateBadge(p = p, state = state, motionEnabled = motionEnabled)
        Spacer(Modifier.height(if (compact) 12.dp else 16.dp))

        Text(
            text = plan.headline,
            color = if (state == HomeVisualState.ERROR) p.accent else p.text,
            fontSize = if (compact) 28.sp else 35.sp,
            lineHeight = if (compact) 35.sp else 43.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = LavenderSans,
            letterSpacing = (-0.5).sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = plan.subtitle,
            color = p.sub,
            fontSize = if (compact) 15.sp else 16.sp,
            lineHeight = if (compact) 22.sp else 24.sp,
            fontFamily = LavenderSans,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )

        if (isConnecting && connectStep != null) {
            Spacer(Modifier.height(18.dp))
            ConnectStepTracker(
                p = p,
                wired = connectWired,
                currentStep = connectStep,
                elapsedSec = connectElapsedSec,
                motionEnabled = motionEnabled,
            )
        }

        if (!isConnecting && plan.secondaryAction != null && plan.secondaryLabel != null) {
            Spacer(Modifier.height(14.dp))
            DiagnosticLinkButton(
                p = p,
                label = plan.secondaryLabel,
                onClick = plan.secondaryAction,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(if (compact) 20.dp else 28.dp))

        PrimaryCockpitButton(
            p = p,
            label = plan.actionLabel,
            compact = compact,
            motionEnabled = motionEnabled,
            onClick = plan.action,
        )

        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val phoneSource = remember { MutableInteractionSource() }
            val phonePressed by phoneSource.collectIsPressedAsState()
            Row(
                modifier = Modifier
                    .height(44.dp)
                    .weight(1f, fill = false)
                    .clip(RoundedCornerShape(50))
                    .background(if (phonePressed) p.accentSoft else p.surface)
                    .border(1.dp, if (phonePressed) p.accent else p.hairline, RoundedCornerShape(50))
                    .clickable(
                        interactionSource = phoneSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onPhoneClick,
                    )
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (hasBondedIphone) p.ok else p.warn),
                )
                Text(
                    text = phoneChipLabel,
                    color = p.text,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LavenderSans,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LvIcon(R.drawable.ic_ms_chevron_right, tint = p.muted, size = 16.dp)
            }

            if (hasUsbHost && !isConnecting && !isSessionActive) {
                val modeSource = remember { MutableInteractionSource() }
                val modePressed by modeSource.collectIsPressedAsState()
                Box(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (modePressed) p.accentSoft else p.surfaceSoft)
                        .clickable(
                            interactionSource = modeSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onModeClick,
                        )
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = modeShortLabel,
                        color = if (modePressed) p.accent else p.sub,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onOpenDiagnostics)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "连不上？排查",
                    color = p.sub,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = LavenderSans,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PrimaryCockpitButton(
    p: CockpitPalette,
    label: String,
    compact: Boolean,
    motionEnabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(32.dp)
    val sheen = remember { Animatable(1f) }
    LaunchedEffect(motionEnabled) {
        if (!motionEnabled) {
            sheen.snapTo(1f)
            return@LaunchedEffect
        }
        while (runCatching { com.carup.car.panel.HongqiSplashOverlay.isShowing() }.getOrDefault(false)) {
            delay(120)
        }
        while (true) {
            delay(1400)
            sheen.snapTo(0f)
            sheen.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 880, easing = LinearEasing),
            )
            delay(3400)
        }
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = tween(durationMillis = 80, easing = FastOutSlowInEasing),
        label = "cta-press",
    )
    Box(
        modifier = Modifier
            .then(if (compact) Modifier.widthIn(max = 560.dp).fillMaxWidth() else Modifier.fillMaxWidth())
            .height(if (compact) 64.dp else 62.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(p.accent, p.accentDeep)))
            .drawWithContent {
                drawContent()
                val t = sheen.value
                if (motionEnabled && t < 0.999f) {
                    val band = size.width * 0.24f
                    val centerX = -band + (size.width + band * 2f) * t.coerceIn(0f, 1f)
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = 0.20f),
                                Color.Transparent,
                            ),
                            start = Offset(centerX - band * 0.5f, 0f),
                            end = Offset(centerX + band * 0.5f, size.height * 0.45f),
                        ),
                        size = size,
                    )
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = LavenderSans,
            maxLines = 1,
        )
    }
}

@Composable
private fun RightVehicleStage(
    p: CockpitPalette,
    carBmp: ImageBitmap?,
    state: HomeVisualState,
    motionEnabled: Boolean,
    hotspotShortStatus: String,
    hotspotTone: ManifestTone,
    onHotspotClick: () -> Unit,
    onOpenClusterTools: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    showDock: Boolean = true,
) {
    val haloColor = when (state) {
        HomeVisualState.CONNECTED -> p.ok
        HomeVisualState.CONNECTING -> p.brass
        HomeVisualState.ERROR -> p.accent
        else -> p.carBackdrop
    }
    val haloPulse: State<Float>? = if (motionEnabled && state == HomeVisualState.CONNECTING) {
        val transition = rememberInfiniteTransition(label = "car-halo")
        transition.animateFloat(
            initialValue = 0.14f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "car-halo-alpha",
        )
    } else {
        null
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (compact) Modifier.height(216.dp) else Modifier.weight(1f)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.52f
                val radius = (minOf(size.width * 0.48f, size.height * 0.58f)).coerceAtLeast(1f)
                val baseAlpha = when (state) {
                    HomeVisualState.CONNECTED -> 0.18f
                    HomeVisualState.CONNECTING -> haloPulse?.value ?: 0.20f
                    HomeVisualState.ERROR -> 0.15f
                    else -> 0.85f
                }
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(haloColor.copy(alpha = baseAlpha), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = radius,
                    ),
                    radius = radius,
                    center = Offset(cx, cy),
                )
                // Ground contact horizon shadow under the vehicle tires
                val shadowW = size.width * 0.62f
                val shadowH = (size.height * 0.085f).coerceAtLeast(14f)
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(p.floorShadow.copy(alpha = 0.18f), Color.Transparent),
                        center = Offset(cx, size.height * 0.80f),
                        radius = shadowW * 0.52f,
                    ),
                    topLeft = Offset(cx - shadowW * 0.5f, size.height * 0.80f - shadowH * 0.5f),
                    size = Size(shadowW, shadowH),
                )
            }
            if (carBmp != null) {
                val entered = remember { Animatable(0f) }
                LaunchedEffect(Unit) {
                    while (runCatching { com.carup.car.panel.HongqiSplashOverlay.isShowing() }.getOrDefault(false)) {
                        delay(100)
                    }
                    entered.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                    )
                }
                Image(
                    bitmap = carBmp,
                    contentDescription = "红旗 HS5",
                    modifier = Modifier
                        .fillMaxSize(fraction = 0.92f)
                        .padding(horizontal = 6.dp)
                        .graphicsLayer {
                            alpha = entered.value
                            val s = 1.03f - 0.03f * entered.value
                            scaleX = s
                            scaleY = s
                        },
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    text = "红旗 HS5",
                    color = p.sub,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LavenderSans,
                )
            }
        }

        if (showDock) {
            VehicleQuickDock(
                p = p,
                hotspotShortStatus = hotspotShortStatus,
                hotspotTone = hotspotTone,
                onHotspotClick = onHotspotClick,
                onOpenClusterTools = onOpenClusterTools,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun VehicleQuickDock(
    p: CockpitPalette,
    hotspotShortStatus: String,
    hotspotTone: ManifestTone,
    onHotspotClick: () -> Unit,
    onOpenClusterTools: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DockActionTile(
            p = p,
            title = "无线热点",
            subtitle = hotspotShortStatus,
            tone = hotspotTone,
            onClick = onHotspotClick,
            modifier = Modifier.weight(1f),
        )
        DockActionTile(
            p = p,
            title = "仪表与座舱",
            subtitle = "全屏导航与 360 联动",
            tone = ManifestTone.NEUTRAL,
            onClick = onOpenClusterTools,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DockActionTile(
    p: CockpitPalette,
    title: String,
    subtitle: String,
    tone: ManifestTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = tween(durationMillis = 75, easing = FastOutSlowInEasing),
        label = "dock-tile-press",
    )
    val dotColor = when (tone) {
        ManifestTone.OK -> p.ok
        ManifestTone.WARN -> p.warn
        ManifestTone.ERROR -> p.accent
        ManifestTone.OFF, ManifestTone.NEUTRAL -> null
    }
    Row(
        modifier = modifier
            .height(60.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(RoundedCornerShape(16.dp))
            .background(if (pressed) p.accentSoft else p.surface)
            .border(1.dp, if (pressed) p.accent else p.hairline, RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (dotColor != null) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                }
                Text(
                    text = title,
                    color = p.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LavenderSans,
                    maxLines = 1,
                )
            }
            Text(
                text = subtitle,
                color = when (tone) {
                    ManifestTone.OK -> p.ok
                    ManifestTone.WARN -> p.warn
                    ManifestTone.ERROR -> p.accent
                    else -> p.sub
                },
                fontSize = 12.5.sp,
                fontFamily = LavenderSans,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LvIcon(R.drawable.ic_ms_chevron_right, tint = p.muted, size = 18.dp)
    }
}

@Composable
private fun TransportModeDialog(
    p: CockpitPalette,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val norm = selected.uppercase(Locale.ROOT)
    val options = listOf(
        Triple("AUTO", "自动连接（推荐）", "插线走有线，不插线走无线，日常无需操心"),
        Triple("WIRELESS", "仅无线 CarPlay", "始终通过蓝牙与车机热点无线连接"),
        Triple("WIRED", "仅数据线 CarPlay", "仅在插入 USB 数据线时连接"),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface,
        title = { Text("连接方式", color = p.text, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { (id, title, desc) ->
                    val active = norm == id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (active) p.accentSoft else p.bg)
                            .border(1.dp, if (active) p.accent else p.hairline, RoundedCornerShape(14.dp))
                            .clickable(role = Role.Button) { onSelect(id) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(title, color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
                            Text(desc, color = p.sub, fontSize = 12.5.sp, lineHeight = 17.sp, fontFamily = LavenderSans)
                        }
                        if (active) {
                            Text("当前", color = p.accent, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = p.accent, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
            }
        },
    )
}

/** 状态色调：就绪绿 / 等待琥珀 / 失败朱红 / 常规 / 未启用。 */
private enum class ManifestTone { NEUTRAL, OK, WARN, ERROR, OFF }

// 「等待已配对的 iPhone」是等手机出现，不能因含「配对/pair」被判成「已找到」。
// 这里先判「等待」类（等待/waiting），再判「寻找/发现」，再判「已找到」（配对/连接/airplay）。
internal fun friendlyConnectingStage(statusText: String, wired: Boolean): String {
    val lower = statusText.trim().lowercase(Locale.ROOT)
    val waiting = lower.contains("等待") || lower.contains("waiting")
    return when {
        // 等待类优先：等 iPhone 出现 / 等 USB 接入 / 等重新枚举 / 等权限 —— 都还没找到手机
        waiting ->
            if (wired) "正在等待 iPhone 通过数据线接入，请保持解锁。" else "正在等待你的 iPhone，请确认蓝牙已打开。"
        wired && (lower.contains("usb") || lower.contains("ncm")) ->
            "正在通过数据线连接 iPhone，请保持解锁。"
        lower.contains("bonjour") || lower.contains("discover") || lower.contains("发现") || lower.contains("寻找") ->
            "正在寻找你的 iPhone，请确认蓝牙已打开。"
        lower.contains("airplay") || lower.contains("pair") || lower.contains("配对") || lower.contains("video") ||
            lower.contains("stream") || lower.contains("handshake") || lower.contains("画面") || lower.contains("iap2") ->
            "已找到 iPhone，正在建立 CarPlay 画面。"
        (lower.contains("hotspot") || lower.contains("softap") || lower.contains("热点")) && !wired ->
            "正在准备无线热点，稍等几秒。"
        else ->
            if (wired) "正在通过数据线连接 iPhone…" else "正在连接，请稍候几秒…"
    }
}

/**
 * P1-a：把 CarUpConnectionErrorMapper 的细粒度步骤（无线 37 / 有线 23）折成 4 个用户阶段。
 * 阶段边界按 StepSpec 语义划分：
 *  - 无线：1..13 车机侧准备（MFi/热点/外置蓝牙/Bonjour）；14..20 找到 iPhone（配对码→蓝牙通道）；
 *          21..33 建立连接（iAP2 协商→iPhone 加入车机网络）；34..37 显示画面。
 *  - 有线：1..2 车机侧准备；3..8 发现 iPhone；9..19 数据通道与信任；20..23 会话与画面。
 */
internal fun connectStageIndex(currentStep: Int, wired: Boolean): Int {
    val stage = if (wired) {
        when {
            currentStep <= 2 -> 1
            currentStep <= 8 -> 2
            currentStep <= 19 -> 3
            else -> 4
        }
    } else {
        when {
            currentStep <= 13 -> 1
            currentStep <= 20 -> 2
            currentStep <= 33 -> 3
            else -> 4
        }
    }
    return stage.coerceIn(1, 4)
}

private fun connectStageLabels(wired: Boolean): List<String> =
    if (wired) listOf("车机就绪", "手机接入", "建立连接", "显示画面")
    else listOf("车机就绪", "找到手机", "建立连接", "显示画面")

/**
 * P1-a：连接等待期的四段分步进度条 + 已等待秒数。
 * 完成段就绪绿、当前段香槟铜呼吸（仅连接中运行）、未到段发丝线灰。
 * 耗时预期来自平板实测：ap-ready ≈0.2s、网络附着 ≈0.35s、RFCOMM 建链 ≈10s（iPhone 侧主导）。
 */
@Composable
private fun ConnectStepTracker(
    p: CockpitPalette,
    wired: Boolean,
    currentStep: Int,
    elapsedSec: Int,
    motionEnabled: Boolean,
) {
    val labels = connectStageLabels(wired)
    val stage = connectStageIndex(currentStep, wired)
    val pulse: State<Float>? = if (motionEnabled) {
        val transition = rememberInfiniteTransition(label = "connect-steps")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "connect-step-pulse",
        )
    } else {
        null
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            labels.forEachIndexed { i, label ->
                val done = i < stage - 1
                val active = i == stage - 1
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                when {
                                    done -> p.ok
                                    active -> p.brass.copy(alpha = pulse?.value ?: 1f)
                                    else -> p.hairline
                                }
                            ),
                    )
                    Text(
                        text = label,
                        color = when {
                            active -> p.text
                            done -> p.sub
                            else -> p.muted
                        },
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        fontFamily = LavenderSans,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            text = "已等待 ${elapsedSec} 秒 · 通常 ${if (wired) 10 else 15} 秒内完成",
            color = p.muted,
            fontSize = 12.sp,
            fontFamily = LavenderSans,
            maxLines = 1,
        )
        if (elapsedSec >= 20) {
            val slowTip = when {
                wired -> "等待较久：请确认 iPhone 已解锁、点击了「信任此电脑」，且数据线支持数据传输"
                stage <= 1 -> "等待较久：请确认 iPhone 蓝牙已开、处于解锁状态且在车机附近"
                else -> "等待较久：请看 iPhone 是否弹出「使用 CarPlay」授权框，或已开启 Wi-Fi 开关"
            }
            Text(
                text = slowTip,
                color = p.warn,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontFamily = LavenderSans,
            )
        }
    }
}

@Composable
private fun HotspotInfoDialog(
    p: CockpitPalette,
    autoApEnabled: Boolean,
    autoApReady: Boolean,
    autoApStarting: Boolean,
    autoApError: String?,
    wirelessHotspotMode: WirelessHotspotMode,
    manualHotspotConfigured: Boolean,
    ssid: String,
    passphrase: String,
    channel: Int,
    onRetryAp: () -> Unit,
    onOpenConnectionSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface,
        title = { Text("车机热点", color = p.text, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val isManualSaved = !autoApEnabled &&
                    wirelessHotspotMode == WirelessHotspotMode.MANUAL &&
                    manualHotspotConfigured &&
                    ssid.isNotBlank()
                val showCredentials = shouldShowHotspotCredentials(
                    autoApReady = autoApReady,
                    autoApEnabled = autoApEnabled,
                    wirelessHotspotMode = wirelessHotspotMode,
                    manualHotspotConfigured = manualHotspotConfigured,
                    ssid = ssid,
                )
                val stateDesc = when {
                    autoApReady -> "热点已就绪"
                    autoApStarting -> "正在打开热点…"
                    !autoApError.isNullOrBlank() -> CarUpConnectionErrorMapper.mapAutoApError(autoApError)
                    isManualSaved -> "手动热点（请确认设备系统热点已开启）"
                    !autoApEnabled && wirelessHotspotMode == WirelessHotspotMode.MANUAL -> "尚未填写手动热点"
                    else -> "热点尚未开启"
                }
                Text(
                    text = stateDesc,
                    color = if (autoApReady) p.ok else if (!autoApError.isNullOrBlank()) p.accent else p.sub,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LavenderSans,
                )
                if (showCredentials) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bg)
                            .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("热点名称：$ssid", color = p.text, fontSize = 14.5.sp, fontFamily = LavenderSans)
                        Text("热点密码：${passphrase.ifBlank { "无密码" }}", color = p.text, fontSize = 14.5.sp, fontFamily = LavenderSans)
                        Text(
                            "频段：${if (channel > 0) "5GHz 信道 $channel" else "自动"}",
                            color = p.sub,
                            fontSize = 14.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                    val qrBmp = remember(ssid, passphrase) {
                        val uri = WifiQrHelper.buildWifiQrUri(ssid, passphrase)
                        WifiQrHelper.renderQrBitmap(uri, 340)?.asImageBitmap()
                    }
                    if (qrBmp != null) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(160.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White)
                                    .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                                    .padding(8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    bitmap = qrBmp,
                                    contentDescription = "热点二维码",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit,
                                )
                            }
                            Text(
                                text = "用 iPhone 相机扫码即可加入热点",
                                color = p.muted,
                                fontSize = 14.sp,
                                fontFamily = LavenderSans,
                            )
                        }
                    }
                } else {
                    val emptyHint = when {
                        autoApStarting -> "热点启动完成后，这里会自动显示名称、密码与扫码二维码。"
                        !autoApError.isNullOrBlank() -> "当前未检测到可用热点，可点击「重试」重新打开，或前往「连接设置」检查。"
                        autoApEnabled -> "车机热点尚未启动，开启后这里会显示热点名称、密码与扫码二维码。"
                        wirelessHotspotMode == WirelessHotspotMode.MANUAL -> "首次使用请先开启设备系统热点，再前往「连接设置」填写热点名称和密码。"
                        else -> "点击连接 CarPlay 后会自动建立热点，就绪后这里将显示热点信息。"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bg)
                            .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                    ) {
                        Text(
                            text = emptyHint,
                            color = p.sub,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenConnectionSettings) {
                Text("连接设置", color = p.sub, fontFamily = LavenderSans)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (autoApEnabled && !autoApReady) {
                    TextButton(onClick = onRetryAp) {
                        Text("重试", color = p.accent, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = p.accent, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
                }
            }
        },
    )
}

@Composable
private fun IphonePickerDialog(
    p: CockpitPalette,
    bondedIphones: List<Pair<String, String>>,
    preferredBtMac: String,
    onSelect: (String) -> Unit,
    onOpenSystemBluetooth: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface,
        title = { Text("选择你的 iPhone", color = p.text, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bondedIphones.isEmpty()) {
                    Text(
                        text = "还没有已配对的 iPhone，请先打开系统蓝牙完成配对。",
                        color = p.sub,
                        fontSize = 14.5.sp,
                        fontFamily = LavenderSans,
                    )
                }
                bondedIphones.forEach { (name, mac) ->
                    val selected = preferredBtMac.isNotEmpty() && mac.equals(preferredBtMac, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) p.accentSoft else p.bg)
                            .border(1.dp, if (selected) p.accent else p.hairline, RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) { onSelect(mac) }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = name,
                            color = p.text,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = LavenderSans,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Text("当前", color = p.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenSystemBluetooth) {
                Text("配对新 iPhone", color = p.sub, fontFamily = LavenderSans)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = p.accent, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
            }
        },
    )
}

@Composable
private fun DisclaimerDialog(p: CockpitPalette, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface,
        title = { Text("安全须知与免责声明", color = p.text, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans) },
        text = {
            Text(
                text = "1. 本软件（红旗车联）仅供个人技术研究与红旗 HS5 智能座舱互联适配使用。\n" +
                    "2. 严禁在车辆行驶过程中操作本软件的设置、仪表刷写及高级调试选项，驾驶安全第一。\n" +
                    "3. 仪表工具的刷写与分辨率切换仅限确认支持的 HS5 车型按提示使用，操作前请保持驻车 P 挡。",
                color = p.sub,
                fontSize = 14.5.sp,
                lineHeight = 22.sp,
                fontFamily = LavenderSans,
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("我已知晓", color = p.accent, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
            }
        },
    )
}

@Composable
private fun DiagnosticLogDialog(
    p: CockpitPalette,
    timeline: HandshakeTimeline?,
    revision: Int,
    statusText: String,
    isConnecting: Boolean,
    isSessionActive: Boolean,
    reconnectExhausted: Boolean,
    isWired: Boolean,
    autoApEnabled: Boolean,
    autoApReady: Boolean,
    wirelessHotspotMode: WirelessHotspotMode,
    manualHotspotConfigured: Boolean,
    autoApError: String?,
    lastAttemptFailure: String?,
    hotspotSsid: String,
    logLines: List<ScreenLogLine>,
    onOpenHotspotInfo: () -> Unit,
    onOpenConnectWizard: () -> Unit,
    onDismiss: () -> Unit,
) {
    @Suppress("UNUSED_EXPRESSION")
    revision
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val diagSummary = remember(
        revision, statusText, isConnecting, isSessionActive, reconnectExhausted,
        isWired, autoApError, lastAttemptFailure,
    ) {
        CarUpConnectionErrorMapper.summarizeForHome(
            timeline = timeline,
            statusText = statusText,
            isConnecting = isConnecting,
            isSessionActive = isSessionActive,
            reconnectExhausted = reconnectExhausted,
            isWiredActive = isWired,
            normMode = if (isWired) "WIRED" else "WIRELESS",
            detectedUsbIphoneName = null,
            preferredName = null,
            bondedCount = 0,
            autoApStarting = false,
            autoApError = autoApError,
            lastAttemptFailure = lastAttemptFailure,
        )
    }
    val mapped = diagSummary.mappedError
    var showRawLog by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface,
        title = { Text("连接诊断", color = p.text, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (mapped != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.accentSoft)
                            .border(1.dp, p.accent.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = mapped.title,
                            color = p.accent,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = LavenderSans,
                        )
                        Text(
                            text = mapped.reason,
                            color = p.text,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontFamily = LavenderSans,
                        )
                        Text(
                            text = "怎么处理：${mapped.nextHint}",
                            color = p.sub,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontFamily = LavenderSans,
                        )
                    }
                } else {
                    Text(
                        text = if (isConnecting) "正在连接，请稍候。" else if (isSessionActive) "CarPlay 已连接。" else "当前没有报错。",
                        color = p.text,
                        fontSize = 15.sp,
                        fontFamily = LavenderSans,
                    )
                    Text(
                        text = "当前状态：${statusText.ifBlank { "等待连接" }}",
                        color = p.sub,
                        fontSize = 14.sp,
                        fontFamily = LavenderSans,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DiagnosticLinkButton(p, "三步连接指引", onOpenConnectWizard, Modifier.weight(1f))
                    if (shouldShowHotspotCredentials(
                            autoApReady = autoApReady,
                            autoApEnabled = autoApEnabled,
                            wirelessHotspotMode = wirelessHotspotMode,
                            manualHotspotConfigured = manualHotspotConfigured,
                            ssid = hotspotSsid,
                        )
                    ) {
                        DiagnosticLinkButton(p, "热点二维码", onOpenHotspotInfo, Modifier.weight(1f))
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { showRawLog = !showRawLog }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = if (showRawLog) "收起原始日志" else "查看原始诊断日志（${logLines.size} 条）",
                        color = p.sub,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = LavenderSans,
                    )
                }
                if (showRawLog) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.bg)
                            .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                    ) {
                        if (logLines.isEmpty()) {
                            Text(
                                text = "暂无日志",
                                color = p.muted,
                                fontSize = 13.5.sp,
                                fontFamily = LavenderSans,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(logLines.takeLast(80).reversed()) { entry ->
                                    val ts = fmt.format(Date(entry.timestampMillis))
                                    Text(
                                        text = "[$ts] ${entry.text}",
                                        color = p.sub,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = p.accent, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
            }
        },
    )
}

@Composable
private fun DiagnosticLinkButton(
    p: CockpitPalette,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (pressed) p.accentSoft else p.bg)
            .border(1.dp, if (pressed) p.accent else p.hairline, RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
    }
}

@Composable
private fun ConnectWizardDialog(
    p: CockpitPalette,
    btEnabled: Boolean,
    autoApEnabled: Boolean,
    autoApReady: Boolean,
    wirelessHotspotMode: WirelessHotspotMode,
    manualHotspotConfigured: Boolean,
    hotspotSsid: String,
    bondedCount: Int,
    isConnecting: Boolean,
    onStep1Click: () -> Unit,
    onStep2Click: () -> Unit,
    onStep3Click: () -> Unit,
    onConnectNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val step1Ok = btEnabled
    val step1Sub = if (step1Ok) "车机蓝牙已打开" else "车机蓝牙还没打开，点这里去打开"
    val step2Ok = autoApReady
    val step2Sub = when {
        step2Ok -> "热点已就绪${if (hotspotSsid.isNotBlank()) "（$hotspotSsid）" else ""}"
        !autoApEnabled && wirelessHotspotMode == WirelessHotspotMode.MANUAL && manualHotspotConfigured && hotspotSsid.isNotBlank() ->
            "已填写手动热点（$hotspotSsid），请确认设备系统热点已开启"
        !autoApEnabled && wirelessHotspotMode == WirelessHotspotMode.MANUAL ->
            "请先开启设备系统热点，点这里填写名称和密码"
        else -> "车机热点尚未开启，点这里去开启或检查"
    }
    val step3Ok = bondedCount > 0
    val step3Sub = if (step3Ok) {
        "已配对 $bondedCount 台 iPhone，在 iPhone 弹窗点「使用 CarPlay」"
    } else {
        "用 iPhone 蓝牙连接车机，配对后点「使用 CarPlay」"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface,
        title = { Text("三步连上 CarPlay", color = p.text, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "按顺序确认这三项，没完成的那一项点一下就能去处理。",
                    color = p.sub,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontFamily = LavenderSans,
                )
                WizardStepCard(p, "1", "打开车机蓝牙", step1Sub, step1Ok, onStep1Click)
                WizardStepCard(p, "2", "确认车机热点", step2Sub, step2Ok, onStep2Click)
                WizardStepCard(p, "3", "配对 iPhone 并允许 CarPlay", step3Sub, step3Ok, onStep3Click)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = p.sub, fontFamily = LavenderSans)
            }
        },
        confirmButton = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(p.accent)
                    .clickable(role = Role.Button, onClick = if (isConnecting) onDismiss else onConnectNow)
                    .padding(horizontal = 18.dp, vertical = 11.dp),
            ) {
                Text(
                    text = if (isConnecting) "查看连接进度" else "立即连接 CarPlay",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LavenderSans,
                )
            }
        },
    )
}

@Composable
private fun WizardStepCard(
    p: CockpitPalette,
    num: String,
    title: String,
    subtitle: String,
    done: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (done) p.okSoft else p.bg)
            .border(1.dp, if (done) p.ok.copy(alpha = 0.35f) else p.hairline, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(if (done) p.ok else p.accent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (done) "✓" else num,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = LavenderSans,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = LavenderSans)
            Text(subtitle, color = p.sub, fontSize = 13.5.sp, lineHeight = 18.sp, fontFamily = LavenderSans)
        }
        Text(
            text = if (done) "已就绪" else "去处理 ›",
            color = if (done) p.ok else p.accent,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = LavenderSans,
            maxLines = 1,
        )
    }
}

private val homeAssetBmpCache = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

private fun loadAssetImageBitmap(context: Context, assetPath: String): ImageBitmap? {
    homeAssetBmpCache[assetPath]?.let { return it }
    val decoded = runCatching {
        context.applicationContext.assets.open(assetPath).use { stream ->
            BitmapFactory.decodeStream(stream)?.asImageBitmap()
        }
    }.getOrNull()
    if (decoded != null) homeAssetBmpCache.putIfAbsent(assetPath, decoded)
    return decoded
}

/**
 * 是否向用户展示热点凭据与二维码：
 * - 自启 AP / 连接器拉起的热点：仅当实际就绪（autoApReady == true）时展示，未开启前绝不制造已开启错觉；
 * - 手动热点（Android 12+ 无法检测系统热点开关）：仅当用户自己填写保存过（manualHotspotConfigured == true）时展示，
 *   首次安装未填写时绝不展示默认占位名称/密码/二维码。
 */
internal fun shouldShowHotspotCredentials(
    autoApReady: Boolean,
    autoApEnabled: Boolean,
    wirelessHotspotMode: WirelessHotspotMode,
    manualHotspotConfigured: Boolean,
    ssid: String,
): Boolean {
    if (ssid.isBlank()) return false
    if (autoApReady) return true
    return !autoApEnabled &&
        wirelessHotspotMode == WirelessHotspotMode.MANUAL &&
        manualHotspotConfigured
}

/** 首页「无线热点」快捷卡片副标题：区分可检测的自启热点与不可检测的手动热点。 */
internal fun resolveHomeHotspotShortStatus(
    autoApReady: Boolean,
    autoApStarting: Boolean,
    autoApError: String?,
    autoApEnabled: Boolean,
    wirelessHotspotMode: WirelessHotspotMode,
    manualHotspotConfigured: Boolean,
    hotspotSsid: String,
): String = when {
    autoApReady -> hotspotSsid.ifBlank { "已就绪" }
    autoApStarting -> "正在打开"
    !autoApError.isNullOrBlank() -> "未开启（打开失败）"
    autoApEnabled -> "未开启"
    wirelessHotspotMode == WirelessHotspotMode.MANUAL && manualHotspotConfigured && hotspotSsid.isNotBlank() ->
        "手动 · $hotspotSsid"
    wirelessHotspotMode == WirelessHotspotMode.MANUAL -> "去填写热点"
    wirelessHotspotMode == WirelessHotspotMode.WIFI_P2P ||
        wirelessHotspotMode == WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> "连接时自动开启"
    else -> "未开启"
}
