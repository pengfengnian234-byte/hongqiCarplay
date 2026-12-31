package com.shilapi.xcertplay

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import android.app.KeyguardManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioQualityLimit
import com.shilapi.xcertplay.airplay.AudioQualityProfiles
import com.shilapi.xcertplay.airplay.AudioQualitySettings
import com.shilapi.xcertplay.media.AudioQualityCapabilities
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlayPhysicalSizeBasis
import com.shilapi.xcertplay.airplay.AirPlayPhysicalSizeMm
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayViewArea
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import com.shilapi.xcertplay.airplay.AirPlayIcon
import com.shilapi.xcertplay.airplay.AirPlayInsets
import com.shilapi.xcertplay.airplay.AirPlaySafeArea
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.AirPlayVideoPlaybackConfig
import com.shilapi.xcertplay.airplay.CarPlayMediaEngine
import com.shilapi.xcertplay.airplay.SafeAreaRect
import com.carup.car.cluster.AutoNaviLinkService
import com.carup.car.cluster.FawClusterKeyController
import com.carup.car.cluster.FawHudCallBridge
import com.carup.car.cluster.FawNavigationBridge
import com.carup.car.cluster.Hs5PowerApController
import com.carup.car.cluster.Hs5VehicleLifecycleGuard
import com.carup.car.cluster.IncidentArchiveManager
import com.carup.car.cluster.LogcatCaptureService
import com.carup.car.cluster.QisiCapabilityBridge
import com.carup.car.cluster.HqClimateBridge
import com.carup.car.cluster.QisiClimateBridge
import com.carup.car.cluster.QisiClusterBridge
import com.carup.car.cluster.QisiConfigBridge
import com.carup.car.cluster.QisiHudBridge
import com.carup.car.cluster.QisiSystemBridge
import com.carup.car.cluster.QisiThemeBridge
import com.carup.car.hs5.Hs5DevicePolicy
import com.carup.car.hs5.Hs5SessionState
import com.carup.car.keepalive.CarUpKeepAliveService
import com.carup.car.keepalive.KeepAliveBoot
import com.carup.car.media.QisiMediaBridge
import com.carup.car.panel.ClusterToolsActivity
import com.carup.car.panel.HongqiBrandDefault
import com.carup.car.panel.HongqiHomePage
import com.carup.car.panel.HongqiSplashOverlay
import com.carup.car.panel.Hs5FirmwareCheck
import com.carup.car.ultra.AmbientRhythmController
import com.carup.car.ultra.UltraClusterGate
import com.carup.car.ultra.UltraClusterWindow
import com.carup.car.ultra.UltraEapBridge
import com.carup.car.ultra.UltraEntertainmentConfig
import com.carup.car.ultra.VehicleDataHub
import com.carup.car.wireless.ApInfoBridge
import com.carup.car.wireless.AudioProfileSuppressor
import com.carup.car.wireless.ClusterManagedHotspotProvider
import com.carup.car.wireless.DirectedBonjour
import com.carup.car.wireless.GuestSoftApLauncher
import com.carup.car.wireless.HotspotCredentialBootstrap
import com.carup.car.wireless.Hs5LocalApCoordinator
import com.carup.car.wireless.ReconnectBackoffPolicy
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.Banner
import com.shilapi.xcertplay.ui.components.BannerKind
import com.shilapi.xcertplay.ui.components.FieldRow
import com.shilapi.xcertplay.ui.components.HelpText
import com.shilapi.xcertplay.ui.components.IconVectors
import com.shilapi.xcertplay.ui.components.KeyValueList
import com.shilapi.xcertplay.ui.components.LargeTopBar
import com.shilapi.xcertplay.ui.components.LinearMeter
import com.shilapi.xcertplay.ui.components.ListRow
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.ui.components.LvIconButton
import com.shilapi.xcertplay.ui.components.PercentSliderRow
import com.shilapi.xcertplay.ui.components.PillKind
import com.shilapi.xcertplay.ui.components.ProvideGroupColor
import com.shilapi.xcertplay.ui.components.SectionHeader
import com.shilapi.xcertplay.ui.components.SegmentedRow
import com.shilapi.xcertplay.ui.components.SelectRow
import com.shilapi.xcertplay.ui.components.SettingsGroup
import com.shilapi.xcertplay.ui.components.SliderRow
import com.shilapi.xcertplay.ui.components.SmallTopBar
import com.shilapi.xcertplay.ui.components.StatusPill
import com.shilapi.xcertplay.ui.components.SwitchRow
import com.shilapi.xcertplay.ui.components.TrailingValue
import com.shilapi.xcertplay.ui.components.tabular
import com.shilapi.xcertplay.ui.home.HOME_SCREEN_ICONS
import com.shilapi.xcertplay.ui.home.HongqiHomeScreen
import com.shilapi.xcertplay.ui.home.StreamingLogOverlay
import com.shilapi.xcertplay.ui.reconnect.HongqiReconnectScreen
import com.shilapi.xcertplay.ui.settings.DiagnosticLogScreen
import com.shilapi.xcertplay.ui.UsbAutoConfirmGuideDialog
import com.shilapi.xcertplay.ui.settings.HongqiSettingsScreen
import com.shilapi.xcertplay.ui.settings.HongqiSettingsTab
import com.shilapi.xcertplay.ui.settings.LiviVehicleSettingsEntry
import com.shilapi.xcertplay.ui.settings.LiviVehicleSettingsUi
import com.shilapi.xcertplay.ui.settings.LiveLogPanel
import com.shilapi.xcertplay.ui.ultra.ImmersiveEntertainmentOverlay
import com.shilapi.xcertplay.ui.ultra.UltraDualScreenPreviewCard
import com.shilapi.xcertplay.ui.i18n.I18n
import com.shilapi.xcertplay.ui.i18n.tr
import com.shilapi.xcertplay.ui.i18n.trOr
import com.shilapi.xcertplay.ui.theme.LavenderCode
import com.shilapi.xcertplay.ui.theme.LavenderDark
import com.shilapi.xcertplay.ui.theme.LavenderLight
import com.shilapi.xcertplay.ui.theme.Radius
import com.shilapi.xcertplay.ui.theme.Space
import com.shilapi.xcertplay.ui.theme.XcertplayTheme
import com.shilapi.xcertplay.vehicle.VehicleDataConfig
import com.shilapi.xcertplay.vehicle.VehicleDataFeature
import com.shilapi.xcertplay.vehicle.VehicleLocationProvider
import com.shilapi.xcertplay.location.AndroidCarPlayLocationProvider
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.media.CarPlayTouchMapper
import com.shilapi.xcertplay.media.MainMediaAudioBuffer
import com.shilapi.xcertplay.media.MediaMetricsMonitor
import com.shilapi.xcertplay.media.MicrophoneGain
import com.shilapi.xcertplay.media.MicrophoneLevelMonitor
import com.shilapi.xcertplay.media.microphoneDiagnosticLogging
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.isManualHotspotChannelCompatible
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.UsbDeviceId
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Full-screen CarPlay host. It renders decoded video through a [SurfaceView], forwards touch to
 * the active AirPlay session, and drives the complete wired or wireless bring-up through
 * [CarPlayController].
 *
 * Apple devices are discovered by vendor ID; CH341 uses the configured VID/PID below.
 */
class CarPlayHostActivity : ComponentActivity() {
    private data class SettingsBaseline(
        val safeAreaSize: DisplaySize?,
        val safeAreaRect: SafeAreaRect?,
        val customIconBytes: ByteArray?,
    )

    private lateinit var airPlayIdentity: AirPlayIdentity

    // CH341 USB\VID_1A86&PID_5512&REV_0304 is the deployment-supplied bridge identity.
    private fun createRuntimeConfig(): CarPlayRuntimeConfig = CarPlayRuntimeConfig(
        mfiTarget = mfiTarget,
        ch341Devices = if (mfiTarget == MfiTarget.USB_CH341) {
            listOf(UsbDeviceId(0x1a86, 0x5512))
        } else {
            emptyList()
        },
        // The CP latches its I2C address from the RST level at its own power-up, so the host must
        // not pulse RST before discovery. Driving D0 re-latches the part onto the alternate
        // address (0x10), where the accessory certificate is not readable. Leave RST at its
        // hardware pull (VCC -> 0x11) and let the scanner find the part with its certificate.
        // Set this back to 0 to restore the D0 pulse.
        ch341MfiResetGpio = null,
        linuxI2cPath = if (mfiTarget == MfiTarget.I2C) mfiI2cPath.trim() else null,
        remoteMfiServer = remoteMfiServer.trim().takeIf { it.isNotEmpty() },
        remoteMfiToken = remoteMfiToken.takeIf { it.isNotEmpty() },
        localMfiCertificateUri = localMfiCertificateUri.takeIf { it.isNotEmpty() },
        localMfiPrivateKeyUri = localMfiPrivateKeyUri.takeIf { it.isNotEmpty() },
        identification = Iap2IdentificationConfig(
            name = Hs5DevicePolicy.resolveCarPlayDeviceName(this),
            modelIdentifier = normalizedModel(),
            manufacturer = normalizedManufacturer(),
            serialNumber = "xcertplay",
            firmwareVersion = "1.0.0",
            hardwareVersion = "1.0",
            carPlayUsbInterfaceNumber = 3,
            locationInformationEnabled = locationReportingEnabled,
        ),
        transport = if (wirelessEnabled) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED,
        availableCurrentMilliAmps = Hs5DevicePolicy.readWiredChargeCurrentMa(this),
        wirelessHotspotMode = resolvedWirelessHotspotMode(),
        wifiHighPerformanceEnabled = wifiHighPerformanceEnabled,
        manualHotspotSsid = manualHotspotSsid,
        manualHotspotPassphrase = manualHotspotPassphrase,
        manualHotspotBand = manualHotspotBand,
        manualHotspotChannel = manualHotspotChannel,
        manualHotspotSecurity = manualHotspotSecurity,
        locationReportingEnabled = locationReportingEnabled,
    )

    private val vpnConsent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            awaitingVpnConsent = false
            if (result.resultCode == RESULT_OK) {
                vpnReady = true
                if (!menuOpen && (!userInitiatedConnect || ensureConnectPermissionsReady(fromUserClick = true))) {
                    maybeStartCarPlay()
                }
            } else {
                // （参照实现 nz.java:217-218）状态行与日志同一句，文案走 i18n
                setStatus(tr("status.stage.vpn_denied"))
            }
        }
    private val wirelessPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            awaitingWirelessPermissions = false
            wirelessPermissionsReady = hasRequiredWirelessPermissions()
            appendLog(
                if (wirelessPermissionsReady) {
                    "Wireless startup permissions granted"
                } else {
                    "Wireless startup permissions denied"
                },
            )
            updateHotspotStatusBlock()
            if (wirelessPermissionsReady) {
                if (openBtPairingAfterPermission) {
                    openBtPairingAfterPermission = false
                    inAppBtPairingOpen = true
                    return@registerForActivityResult
                }
                if (!menuOpen && (!userInitiatedConnect || ensureConnectPermissionsReady(fromUserClick = true))) {
                    maybeStartCarPlay()
                }
            } else {
                val forPairing = openBtPairingAfterPermission
                openBtPairingAfterPermission = false
                connectStarting = false
                setConnectionStage(
                    HostLifecyclePolicy.missingPermissionStatusHint(
                        HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS,
                    ),
                )
                if ((userInitiatedConnect || forPairing) && !isFinishing && !isDestroyed) {
                    showMissingWirelessPermissionDialog()
                }
            }
        }
    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            awaitingMicrophonePermission = false
            microphoneAvailable = granted
            homeMicPermissionGranted = granted
            val startGainTest = granted && microphoneGainTestAfterPermission && menuOpen
            microphoneGainTestAfterPermission = false
            if (granted) {
                microphonePermissionResolved = true
                allowConnectWithoutMicrophoneThisSession = false
                micPromptDismissedUntilUserConnect = false
                micPermissionDialog?.dismiss()
                micPermissionDialog = null
                appendLog("Microphone permission granted")
                if (!menuOpen && userInitiatedConnect && ensureConnectPermissionsReady(fromUserClick = true)) {
                    maybeStartCarPlay()
                }
                if (startGainTest) startMicrophoneGainTest()
            } else {
                appendLog("Microphone permission denied")
                connectStarting = false
                if (!menuOpen && !isFinishing && !isDestroyed) {
                    val elapsedMs = SystemClock.elapsedRealtime() - lastMicRequestLaunchedAtMs
                    val permanentlyDenied =
                        !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) &&
                            (!lastMicRationaleBeforeLaunch || elapsedMs < 350L)
                    showMicrophonePermissionDialog(permanentlyDenied)
                }
            }
        }
    private var vehicleSpeedPermissionPending = false
    private var vehicleSpeedPermissionAttempted = false
    private val vehicleSpeedPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            vehicleSpeedPermissionPending = false
            appendLog(if (granted) "Vehicle speed permission granted; save and reconnect to retry the source"
                else tr("settings.vehicle.speed_permission_denied"))
            updateVehicleDataStatus()
            if (!menuOpen) requestStartupPrerequisites()
        }
    private val locationPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            awaitingLocationPermission = false
            locationPermissionAvailable = hasFineLocationPermission()
            if (locationPermissionAvailable) {
                appendLog("Location permission granted")
            } else if (locationReportingEnabled) {
                // 参照实现 pz（字节码 99-141）：定位被拒即无条件落盘关闭位置上报（设置菜单打开时也一样），
                // 否则重进页面又回到开启并再次请求。
                locationReportingEnabled = HostLifecyclePolicy.locationReportingAfterDeny(menuOpen)
                AirPlayPersistence.saveLocationReportingEnabled(
                    this@CarPlayHostActivity,
                    false,
                )
                val approximateOnly =
                    grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
                appendLog(
                    if (approximateOnly) {
                        "Precise location permission denied; location reporting disabled"
                    } else {
                        "Location permission denied; location reporting disabled"
                    },
                )
            }
            updateResolutionMenu()
            if (!menuOpen) requestStartupPrerequisites()
        }

    private val imagePicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) {
                externalActivityInProgress = false
                return@registerForActivityResult
            }
            imageCrop.launch(
                Intent(this, ImageCropActivity::class.java)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
    private val imageCrop =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            externalActivityInProgress = false
            if (result.resultCode == RESULT_OK) {
                updateAirPlayIconPreview()
                appendLog("Custom AirPlay icon updated")
            }
        }
    private val localMfiCertificatePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            externalActivityInProgress = false
            if (uri != null && retainDocumentReadPermission(uri, "certificate")) {
                localMfiCertificateUri = uri.toString()
                mfiError = null
            }
        }
    private val localMfiPrivateKeyPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            externalActivityInProgress = false
            if (uri != null && retainDocumentReadPermission(uri, "private key")) {
                localMfiPrivateKeyUri = uri.toString()
                mfiError = null
            }
        }

    // Settings and UI state is snapshot state, so the Compose UI follows every change.
    private var mainWebDisplay by mutableStateOf(CarPlayWebDisplayConfig())
    private var clusterWebDisplay by mutableStateOf(CarPlayWebDisplayConfig(width = 1920))
    private val webDisplays get() = CarPlayWebDisplayFactory.find(sink)
    private var clusterPreview: TextureView? = null
    private var clusterPreviewSurface: Surface? = null
    private var clusterPreviewWindow: FrameLayout? = null
    private var clusterPreviewHandle: android.widget.ImageView? = null
    private var clusterPreviewMinimize: android.widget.ImageView? = null
    private var clusterWindowX = 0f
    private var clusterWindowY = 0f
    private var clusterWindowScale = 1f
    private var clusterPreviewContainer: FrameLayout? = null
    private var clusterPreviewCollapsed = false
    private val webDisplayDrafts = mutableStateMapOf<Int, WebDisplayDraft>()
    private var webDisplayAddresses by mutableStateOf<Map<Int, List<WebDisplayAddress>>>(emptyMap())
    private var videoView: SurfaceView? = null
    private var videoArea: FrameLayout? = null
    private var contentRoot: FrameLayout? = null
    private var displaysContainer: FrameLayout? = null
    private var mainFrame: FrameLayout? = null
    private var gestureOverlay: View? = null
    private var mfiError by mutableStateOf<String?>(null)
    private var settingsBaseline: SettingsBaseline? = null
    private var microphoneLevelMonitor: MicrophoneLevelMonitor? = null
    private var microphoneGainTestAfterPermission = false
    private var micTestRunning by mutableStateOf(false)
    private var micPeakPercent by mutableIntStateOf(0)
    private var micLevelText by mutableStateOf("0%")
    private var connectionStatus by mutableStateOf("Preparing CarPlay")
    private var handshakeTimeline by mutableStateOf<HandshakeTimeline?>(null)
    private var timelineRevision by mutableIntStateOf(0)
    private var timelineDirty = false
    private var lastAttemptFailure: String? = null
    private var configSummary by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var manualHotspotError by mutableStateOf<String?>(null)
    private var manualHotspotChannelText by mutableStateOf("0")
    private var airPlayIcon by mutableStateOf<ImageBitmap?>(null)
    private var airPlayIconCustom by mutableStateOf(false)
    private var safeAreaSummaryText by mutableStateOf("")
    private var safeAreaEditor: View? = null
    private var safeAreaEditorView: SafeAreaEditorView? = null
    private var safeAreaEditSize: DisplaySize? = null
    private var safeAreaEditorActive by mutableStateOf(false)
    private var mediaMetricsOverlay: MediaMetricsOverlayView? = null
    private var mediaMetricsMonitor: MediaMetricsMonitor? = null
    private var externalActivityInProgress = false
    private var sink: AndroidMediaSink? = null
    private var controller: CarPlayController? = null
    private var currentSurface: Surface? = null
    private var activeDisplaySize: DisplaySize? = null
    private data class DisplayLayout(val splitScreen: Boolean, val portrait: Boolean)
    private fun currentDisplayLayout() = DisplayLayout(
        isInMultiWindowMode,
        resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT,
    )
    private var activeDisplayLayout: DisplayLayout? = null
    private var pendingDisplayLayout: DisplayLayout? = null
    private var pendingDisplaySize: DisplaySize? = null
    /** View areas declared by the current controller; null for a web display or no controller. */
    private var viewAreas: CarPlayViewAreas? = null
    private var displayScaleTenths by mutableIntStateOf(CarPlayDisplayScale.DEFAULT_TENTHS)
    private var hevcEnabled by mutableStateOf(true)
    private var hevcSoftwareDecoderEnabled by mutableStateOf(false)
    private var advancedAudioChannelMappingSupported = false
    private var advancedAudioChannelMapping by mutableStateOf(false)
    private var audioFocusEnabled by mutableStateOf(true)
    private var audioQuality by mutableStateOf(AudioQualitySettings())
    private var audioQualityOpen by mutableStateOf(false)
    private var audioQualityCapabilities by mutableStateOf<AudioQualityCapabilities.Result?>(null)
    private var audioQualityChecking by mutableStateOf(false)
    private var audioQualityProbeFailure by mutableStateOf<String?>(null)
    private var audioQualityProbeJob: Job? = null
    private var mainMediaAudioBufferDurationMs by mutableIntStateOf(MainMediaAudioBuffer.DEFAULT_DURATION_MS)
    // Snapshot state is safe to read from the media and log threads.
    private var debugLogsEnabled by mutableStateOf(false)
    // Diagnostic logging switch (reference implementation `uz.java:220`): background logcat capture + event ring,
    // separate from the on-screen debug overlay above.
    private var diagnosticLoggingEnabled by mutableStateOf(false)
    private var diagnosticLogViewerOpen by mutableStateOf(false)
    private var videoFrameLogsEnabled by mutableStateOf(false)
    private var mediaMetricsEnabled by mutableStateOf(false)
    private var audioPacketCaptureEnabled by mutableStateOf(false)
    private var moreGesturesToSettings by mutableStateOf(false)
    private var autoStartOnBoot by mutableStateOf(false)
    private var manufacturer by mutableStateOf(AirPlayPersistence.DEFAULT_MANUFACTURER)
    private var model by mutableStateOf(AirPlayPersistence.DEFAULT_MODEL)
    private var oemLabel by mutableStateOf(AirPlayPersistence.DEFAULT_OEM_LABEL)
    private var fps by mutableIntStateOf(AirPlayDisplaySettings.DEFAULT_FPS)
    private var widthPhysicalMm by mutableIntStateOf(AirPlayDisplaySettings.DEFAULT_WIDTH_PHYSICAL_MM)
    private var physicalSizeBasis by mutableStateOf(AirPlayDisplaySettings.DEFAULT_PHYSICAL_SIZE_BASIS)
    private var maximumDetectedWidthPixels = 0
    private var maximumDetectedHeightPixels = 0
    private var rightHandDrive by mutableStateOf(false)
    private var hideTopBar by mutableStateOf(true)
    private var hideBottomBar by mutableStateOf(true)
    private var safeAreaDrawOutside by mutableStateOf(true)
    private var currentVehicleProvider: com.shilapi.xcertplay.vehicle.source.VehicleDataSource? = null
    private var diagnosticVehicleProvider: com.shilapi.xcertplay.vehicle.source.VehicleDataSource? = null
    private var vehicleProfileJson by mutableStateOf("")
    /** Where [vehicleProfileJson] came from; remembered on Save & Reconnect like other settings. */
    private var vehicleProfileSource by mutableStateOf("")
    private var vehicleProfileMessage by mutableStateOf("")
    private val bundledProfileNames by lazy { VehicleProfileRepository(this).bundledProfiles() }
    private val vehicleDataEntries by lazy { InstalledVehicleDataEntries.all { selectedVehicleProfile() } }
    private val vehicleProfileImport = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { VehicleProfileRepository(this@CarPlayHostActivity).import(uri) } }
                .onSuccess { stopVehicleDiagnostics(); vehicleProfileJson=it; vehicleProfileSource=VehicleProfileRepository.IMPORTED; vehicleProfileMessage=tr("settings.vehicle.profile.validated") }
                .onFailure { vehicleProfileMessage=tr("settings.vehicle.profile.import_rejected", "reason" to (it.message ?: it.javaClass.simpleName)) }
        }
    }
    /**
     * Many head units ship without a document picker, so launching OPEN_DOCUMENT throws
     * ActivityNotFoundException on the main thread. Probe first and never kill the Activity.
     */
    private fun launchDocumentPicker(
        launcher: androidx.activity.result.ActivityResultLauncher<Array<String>>,
        mimeTypes: Array<String>,
        onUnavailable: (String) -> Unit = {},
    ) {
        val probe = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mimeTypes.firstOrNull() ?: "*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
        if (probe.resolveActivity(packageManager) == null) { onUnavailable("no document picker on this device"); return }
        runCatching { launcher.launch(mimeTypes) }.onFailure { onUnavailable("${it.javaClass.simpleName}: ${it.message}") }
    }
    /**
     * Fallback import for picker-less head units: the profile is read from the app's external
     * files directory, which adb can push into without any storage permission.
     */
    private fun importVehicleProfileFromDisk(reason: String) {
        val file = VehicleProfileRepository(this).externalImportFile()
        lifecycleScope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { VehicleProfileRepository(this@CarPlayHostActivity).importFile(file) } }
                .onSuccess {
                    stopVehicleDiagnostics(); vehicleProfileJson=it; vehicleProfileSource=VehicleProfileRepository.IMPORTED
                    vehicleProfileMessage=tr("settings.vehicle.profile.loaded_picker_unavailable", "name" to file.name, "reason" to reason)
                }
                .onFailure {
                    vehicleProfileMessage=tr("settings.vehicle.profile.picker_unavailable", "reason" to reason, "path" to file.absolutePath, "error" to (it.message ?: it.javaClass.simpleName))
                }
        }
    }
    private fun loadVehicleProfile() {
        val selection = VehicleProfileRepository(this).load()
        vehicleProfileJson = selection.text
        vehicleProfileSource = selection.source
        vehicleProfileMessage = selection.message.orEmpty()
    }
    private fun selectedVehicleProfile(): com.shilapi.xcertplay.vehicle.profile.VehicleProfile {
        if (vehicleProfileJson.isBlank()) loadVehicleProfile()
        return com.shilapi.xcertplay.vehicle.profile.VehicleProfileParser.parse(vehicleProfileJson)
    }
    private fun selectedVehicleDataEntry() =
        com.shilapi.xcertplay.vehicle.source.VehicleDataEntries.select(vehicleDataEntries, vehicleDataConfig.sourceId)
    private fun createVehicleDataSource(diagnostic: Boolean=false): com.shilapi.xcertplay.vehicle.source.VehicleDataSource =
        // The source is handed to the long-lived controller; never let it capture the Activity.
        selectedVehicleDataEntry().create(com.shilapi.xcertplay.vehicle.source.VehicleDataSourceRequest(
            applicationContext, vehicleDataConfig, diagnostic))
    private fun stopVehicleDiagnostics() { diagnosticVehicleProvider?.close(); diagnosticVehicleProvider=null }
    private fun startVehicleDiagnostics() {
        stopVehicleDiagnostics()
        val provider=createVehicleDataSource(true);diagnosticVehicleProvider=provider;provider.start()
        lifecycleScope.launch {
            repeat(600) {
                kotlinx.coroutines.delay(1000)
                if(diagnosticVehicleProvider !== provider) return@launch
                updateVehicleDataStatus()
            }
            if(diagnosticVehicleProvider===provider) { stopVehicleDiagnostics(); vehicleProfileMessage=tr("settings.vehicle.profile.diagnostic_finished") }
        }
    }
    private var currentGpsProvider: VehicleLocationProvider? = null
    private var currentWheelProvider: com.shilapi.xcertplay.transport.VehicleSpeedLocationProvider? = null
    private var vehicleDataStatusText by mutableStateOf("")
    private var lastVehicleDataDiagnostics: String? = null
    private var vehicleDataConfig by mutableStateOf(VehicleDataConfig())
    private var locationReportingEnabled by mutableStateOf(false)
    private var locationPermissionAvailable = false
    private var microphoneAvailable = false
    private var homeMicPermissionGranted by mutableStateOf(true)
    private var homeOverlayPermissionGranted by mutableStateOf(true)
    private var microphonePermissionResolved = false
    private var awaitingMicrophonePermission = false
    private var allowConnectWithoutMicrophoneThisSession = false
    private var micPromptDismissedUntilUserConnect = false
    private var awaitingMicPermissionFromSettings = false
    private var lastMicRequestLaunchedAtMs = 0L
    private var lastMicRationaleBeforeLaunch = false
    private var micPermissionDialog: android.app.AlertDialog? = null
    private var microphoneGainPercent by mutableIntStateOf(MicrophoneGain.DEFAULT_PERCENT)
    private var wirelessEnabled by mutableStateOf(false)
    private var wifiHighPerformanceEnabled by mutableStateOf(true)
    private var mfiTarget by mutableStateOf(MfiTarget.USB_CH341)
    private var mfiI2cPath by mutableStateOf(AirPlayPersistence.DEFAULT_MFI_I2C_PATH)
    private var remoteMfiServer by mutableStateOf("")
    private var remoteMfiToken by mutableStateOf("")
    private var localMfiCertificateUri by mutableStateOf("")
    private var localMfiPrivateKeyUri by mutableStateOf("")
    private var wirelessPermissionsReady = false
    private var wirelessHotspotMode by mutableStateOf(WirelessHotspotMode.WIFI_P2P)
    private var manualHotspotSsid by mutableStateOf("")
    private var manualHotspotUserConfigured by mutableStateOf(false)
    private var manualHotspotPassphrase by mutableStateOf("")
    private var manualHotspotBand by mutableStateOf(ManualHotspotBand.AUTO)
    private var manualHotspotChannel = 0
    private var manualHotspotSecurity by mutableStateOf(ManualHotspotSecurity.OPEN)
    private var awaitingVpnConsent = false
    private var awaitingWirelessPermissions = false
    private var awaitingLocationPermission = false
    private var vpnReady = false
    private var hotspotStatus by mutableStateOf(HotspotStatus(state = "off"))
    private var menuOpen by mutableStateOf(false)
    /** 打开设置时的偏好快照：参照实现语义——未保存关闭不改持久化。 */
    private var prefsSnapshot: Map<String, Map<String, *>>? = null
    private val snapshotPrefFiles: List<String> = SettingsRollback.FILES
    private var settingsCategory by mutableStateOf<SettingsCategory?>(null)
    private var hongqiSettingsTab by mutableStateOf(HongqiSettingsTab.CONNECTION)
    private var settingsTwoPane = false
    private var darkMode by mutableStateOf(false)
    private var nightModeNudgeGen = 0
    private var nightModeNudgeRunnable: Runnable? = null
    private var hs5TransportMode by mutableStateOf(Hs5DevicePolicy.TRANSPORT_AUTO)
    private var hs5AutoApEnabled by mutableStateOf(false)
    private var hs5AutoApError by mutableStateOf<String?>(null)
    private var hs5AutoConnectOnOpen by mutableStateOf(true)
    private var hs5WiredCurrentMa by mutableIntStateOf(500)
    private var hs5UltraSessionActive by mutableStateOf(false)
    private var hs5UltraNegotiatedRounds by mutableIntStateOf(0)
    private var hs5ClusterEnabled by mutableStateOf(false)
    private var clusterMirrorMain by mutableStateOf(false)
    private var hs5ClusterFps by mutableIntStateOf(60)
    private var hs5ClusterSizeOverride by mutableStateOf("")
    private var hs5ClusterSafeInsets by mutableStateOf("")
    private var hs5ClusterViewInsets by mutableStateOf("")
    private var usbAutoConfirmEnabled by mutableStateOf(false)

    /** 打开「自动确认 USB 权限」前先弹三按钮说明对话框。 */
    private var usbAutoConfirmDialogVisible by mutableStateOf(false)
    private var usbAutoConfirmToast: Toast? = null
    private var multiIphoneFallbackRunnable: Runnable? = null
    private var hs5KeepAliveEnabled by mutableStateOf(false)
    private var hs5ReturnBallEnabled by mutableStateOf(true)
    private var hs5HudForwardingEnabled by mutableStateOf(true)
    private var hs5HudCallForwardingEnabled by mutableStateOf(true)
    private var hs5ScreenOffGraceSec by mutableIntStateOf(1)
    /** 参照实现 ia.java:2847「仪表主题」：当前 Ultra 主题布局·调色板标签，设置页入口展示。 */
    private var hs5ClusterThemeLabel by mutableStateOf("")
    /** 当前主题是否含主屏布局（参照实现 y74.a() 决定「主屏背景」按钮可见），随 [readClusterThemeLabel] 一起刷新。 */
    private var hs5ClusterThemeHasCenter by mutableStateOf(false)
    private var hs5BtAutoToggle by mutableStateOf(true)
    private var hs5AppearanceMode by mutableStateOf("light")
    private var hs5AutoNightMode by mutableStateOf(false)
    private var hs5AudioDuckEnabled by mutableStateOf(true)
    private var hs5AudioDuckPercent by mutableIntStateOf(80)
    private var hs5NavTrimDb by mutableIntStateOf(0)
    private var hs5SpeechTrimDb by mutableIntStateOf(-3)
    private var hs5MusicClockCorrection by mutableStateOf(true)
    private var wiredMusicBufferMs by mutableIntStateOf(500)
    private var wirelessMusicBufferMs by mutableIntStateOf(500)
    private var videoPlaybackEnabled by mutableStateOf(false)
    private var ultraEntConfig by mutableStateOf(UltraEntertainmentConfig.defaults())
    private var hs5PreferredBtMac by mutableStateOf("")
    private var inAppBtPairingOpen by mutableStateOf(false)
    private var openBtPairingAfterPermission = false
    private var btEnablePollRunnable: Runnable? = null
    private var hs5FirmwareLabel by mutableStateOf("红旗 HS5")
    private var hs5IsSosCapable by mutableStateOf(false)
    private var hasUsbHost by mutableStateOf(true)
    private var detectedUsbIphoneName by mutableStateOf<String?>(null)
    private var bondedIphones by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var userCancelledConnect by mutableStateOf(false)
    private var userInitiatedConnect by mutableStateOf(false)
    /** 点击「连接」后的即时反馈标志（重活开始前先让按钮变成连接中，避免看起来没响应）。 */
    private var connectStarting by mutableStateOf(false)
    private var hs5ClusterSurface: Surface? = null
    private var usbReceiverRegistered = false
    private var btEventReceiverRegistered = false
    private var hotspotStateReceiverRegistered = false
    // 参照实现 CarPlayHostActivity 唯一的蓝牙接收器 m4（h00，字节码 951-991）在 ACL_CONNECTED 下只做：
    // k4=true，若 j4（开机直拉 5s 宽限）则在位则取消 l4 退后台。它从不 startCarPlay；
    // 唯一启动入口 G()（CarPlayHostActivity.java:1034）只由 onResume/onWindowFocusChanged/
    // 权限回调/电源恢复调用。广播里绝不拉起控制器（修“无线连不上”中的重复 Starting CarPlay controller）。
    private val btWakeupRunnable = Runnable {
        if (shuttingDown.get() || isFinishing || isDestroyed) return@Runnable
        // 参照实现 h00（字节码 951-991） / nz case 0：广播只刷新清单；开机宽限到点退后台由
        // Hs5VehicleLifecycleGuard 自身判定，此处绝不 maybeStartCarPlay/restartCarPlay。
        if (ZeroConfigConnectionPolicy.shouldStartCarPlayFromBluetoothBroadcast()) {
            maybeStartCarPlay()
        }
        refreshDeviceInventory()
    }
    private val bluetoothEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                // 参照实现 CarPlayHostActivity（字节码 11284-11292）过滤器只有 ACL_CONNECTED + ACL_DISCONNECTED；
                // h00（字节码 951-993）只在 ACL_CONNECTED 时置 k4 并取消开机宽限退后台，DISCONNECTED 不动作。
                // 不注册 adapter STATE_CHANGED / BOND_STATE_CHANGED。
                BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                }
                else -> return
            }
            refreshDeviceInventory()
            // 提速：ACL 变化立即唤醒控制器里在等「BT/配对 iPhone」的连接线程（ConnectWakeup），不死等 1s 轮询
            com.carup.car.wireless.ConnectWakeup.signalBluetoothChanged()
            mainHandler.removeCallbacks(btWakeupRunnable)
            mainHandler.postDelayed(btWakeupRunnable, 600L)
        }
    }
    private val managedHotspotStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != com.carup.car.wireless.CarUpManagedHotspotProvider.ACTION_HOTSPOT_STATE_CHANGED) {
                return
            }
            val managed = intent.getBooleanExtra(com.carup.car.wireless.CarUpManagedHotspotProvider.EXTRA_MANAGED, false)
            val ready = intent.getBooleanExtra(com.carup.car.wireless.CarUpManagedHotspotProvider.EXTRA_READY, false)
            val ssid = intent.getStringExtra(com.carup.car.wireless.CarUpManagedHotspotProvider.EXTRA_SSID).orEmpty()
            val channel = intent.getIntExtra(com.carup.car.wireless.CarUpManagedHotspotProvider.EXTRA_CHANNEL, 0)
            val error = intent.getStringExtra(com.carup.car.wireless.CarUpManagedHotspotProvider.EXTRA_ERROR)
            if (ready) {
                hs5AutoApError = null
                // 用户反馈「手动输入的热点名字没有变」：MANUAL 模式且自启 AP 关闭时，内存值必须保持用户填写的值，
                // 不能被热点 ready 广播（系统/旧 AP 的实际凭据）冲掉；只在非 MANUAL 或自启 AP 开启时才跟随广播。
                val followApCredentials = wirelessHotspotMode != WirelessHotspotMode.MANUAL || hs5AutoApEnabled
                if (followApCredentials && ssid.isNotBlank()) manualHotspotSsid = ssid
                if (channel > 0) {
                    manualHotspotChannel = channel
                    manualHotspotChannelText = channel.toString()
                }
                hotspotStatus = HotspotStatus(
                    state = "Ready",
                    ssid = ssid.ifBlank { manualHotspotSsid },
                    band = if (channel in 1..14) "2.4 GHz" else "5 GHz",
                    channel = channel,
                    backend = "HS5-Managed",
                )
                if (ZeroConfigConnectionPolicy.shouldStartCarPlayFromHotspotBroadcast()) {
                    maybeStartCarPlay()
                }
            } else {
                if (!error.isNullOrBlank()) hs5AutoApError = error
                hotspotStatus = HotspotStatus(state = if (managed) "Starting" else "stopped")
            }
        }
    }
    private var usbDetachDebounceRunnable: Runnable? = null
    private var usbDetachPollRunnable: Runnable? = null
    /** 参照实现 ay.h：重新枚举宽限的截止时刻，只增不减；缺位计时按 max(缺位起点 + 2500, 它) 判定。 */
    private var usbReEnumGraceUntilMs = 0L
    /** 参照实现 ay.g：USB iPhone 开始缺位的时刻（0=在位）。 */
    private var usbDetachAtMs = 0L
    /** 本次缺位计时的判定时刻 max(usbDetachAtMs + 2500, usbReEnumGraceUntilMs)。 */
    private var usbDetachFireAtMs = 0L
    private var activeAirPlaySession: AirPlaySession? = null
    private var activeScreenStreamTypes = mutableSetOf<Int>()
    private var mainStreamActive by mutableStateOf(false)
    private var hadLivePicture by mutableStateOf(false)
    private var userLeftReconnectToHome by mutableStateOf(false)
    private var handshakeResetInProgress by mutableStateOf(false)
    private var startAfterHandshakeReset = false
    private var homeBluetoothEnabled by mutableStateOf(true)
    private var settingsExpandHotspotOnOpen by mutableStateOf(false)
    private var settingsOpenHotspotEditorOnOpen by mutableStateOf(false)
    private var settingsPermissionReturnGate: HostLifecyclePolicy.ConnectPermissionGate? = null
    private var pendingSwitchIphoneTarget by mutableStateOf<Pair<String, String>?>(null)
    private var pendingReconnectAfterMenu = false
    private var restartGeneration = 0
    private var reconnectScheduled = false
    private var reconnectAttempts = 0
    private var reconnectAttemptCount by mutableIntStateOf(0)
    /** Automatic retries ran out; the home screen offers a manual reconnect instead. */
    private var reconnectExhausted by mutableStateOf(false)
    private var screenLogs by mutableStateOf<List<ScreenLogLine>>(emptyList())
    private val sessionLog get() = CarPlayBackgroundSession.log
    private val gestures by lazy {
        CarPlayGestures(
            CarPlayGestures.Metrics(
                topZonePx = dp(80).toFloat(),
                edgePx = dp(24).toFloat(),
                swipePx = dp(64).toFloat(),
                threeFingerSwipePx = dp(56).coerceAtLeast(48).toFloat(),
                pinchPx = dp(30).toFloat(),
                slopPx = ViewConfiguration.get(this).scaledTouchSlop.toFloat(),
            ),
        )
    }
    private val heldTouches = ArrayList<List<com.shilapi.xcertplay.airplay.AirPlayContact>>()
    private val gestureTimer = Runnable {
        if (shuttingDown.get() || menuOpen || safeAreaEditorActive) return@Runnable
        gestures.onTimer(SystemClock.uptimeMillis())?.let { decision ->
            applyGesture(decision, null)
        }
        scheduleGestureTimer()
    }
    private val threeFingerDetector by lazy {
        CarPlayThreeFingerDetector(
            swipeDistancePx = dp(56).coerceAtLeast(48).toFloat(),
            onCancelChildTouches = { controller?.sendTouch(emptyList()) },
            onSwipeDown = ::onThreeFingerSwipeDown,
            onSwipeUp = ::onThreeFingerSwipeUp,
        )
    }
    private var edgeSettingsGestureEligible = false
    private val shuttingDown = AtomicBoolean(false)
    private var mainFirstFrameReceived = false
    private var wirelessHandoffCompleted = false
    private val mainStreamBtDisableFallback = Runnable {
        maybeTriggerMainStreamBtDisable(allowFallbackWithoutWirelessActive = true)
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reapplyImmersiveRunnable = Runnable {
        if (!isFinishing && !isDestroyed && hasWindowFocus()) {
            applyFullscreenMode()
        }
    }
    private var dayNightMonitoringStarted = false
    private val dayNightDebounceRunnable = Runnable {
        if (!shuttingDown.get() && !isFinishing && !isDestroyed) {
            applyResolvedAppearance()
        }
    }
    private val dayNightPollRunnable = object : Runnable {
        override fun run() {
            if (shuttingDown.get() || isFinishing || isDestroyed) return
            runCatching { applyResolvedAppearance() }
            mainHandler.postDelayed(this, DAY_NIGHT_POLL_INTERVAL_MILLIS)
        }
    }
    private val uiNightModeObserver = object : android.database.ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            scheduleDayNightRefresh()
        }
    }
    private val appConfigCallbacks = object : android.content.ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            scheduleDayNightRefresh(newConfig.uiMode)
        }

        override fun onLowMemory() = Unit
    }
    private val executorLock = Any()
    // Only exitApplication shuts these down permanently; sleep/screen-off pauses keep them reusable.
    private var teardownExecutor: ExecutorService = idleRetiringSingleThreadExecutor()
    private var airPlayCommandExecutor: ExecutorService = idleRetiringSingleThreadExecutor()

    private fun idleRetiringSingleThreadExecutor(): ExecutorService =
        java.util.concurrent.ThreadPoolExecutor(
            1, 1, IDLE_WORKER_KEEP_ALIVE_SECONDS, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.LinkedBlockingQueue(),
        ).apply { allowCoreThreadTimeOut(true) }

    private fun executeTeardown(task: () -> Unit) {
        synchronized(executorLock) {
            if (teardownExecutor.isShutdown || teardownExecutor.isTerminated) {
                teardownExecutor = idleRetiringSingleThreadExecutor()
            }
            teardownExecutor.execute(task)
        }
    }

    private fun executeAirPlayCommand(task: () -> Unit) {
        synchronized(executorLock) {
            if (airPlayCommandExecutor.isShutdown || airPlayCommandExecutor.isTerminated) {
                airPlayCommandExecutor = idleRetiringSingleThreadExecutor()
            }
            airPlayCommandExecutor.execute(task)
        }
    }
    private val logLines = ScreenLogBuffer(MAX_SCREEN_LOG_LINES)
    // Log receipt and log display are decoupled: any thread only queues records, and the UI
    // takes them in one batch per LOG_FRAME_MILLIS, however fast the session logs.
    private val pendingScreenLogs = ArrayDeque<PendingLog>()
    private val pendingHandshakeLogs = ArrayDeque<PendingRecord>()
    private val pendingScreenLogsLock = Any()
    private var logFrameScheduled = false
    @Volatile private var lastLogFrameAt = 0L
    private var lastTimelinePublishAt = 0L
    private var inLogFrame = false
    private var screenLogsDirty = false
    private val logFrame = Runnable {
        val (handshake, screen) = synchronized(pendingScreenLogsLock) {
            logFrameScheduled = false
            (pendingHandshakeLogs.toList() to pendingScreenLogs.toList()).also {
                pendingHandshakeLogs.clear()
                pendingScreenLogs.clear()
            }
        }
        val now = SystemClock.uptimeMillis()
        lastLogFrameAt = now
        inLogFrame = true
        try {
            handshake.forEach { recordHandshake(it.generation, it.record, it.timestampMillis) }
            if (debugLogsEnabled && !menuOpen) {
                screen.forEach { entry ->
                    if (entry.generation == restartGeneration) {
                        appendScreenLog(entry.timestampMillis, entry.message)
                    }
                }
            }
        } finally {
            inLogFrame = false
        }
        if (timelineDirty) {
            timelineDirty = false
            timelineRevision++
            lastTimelinePublishAt = now
        }
        if (screenLogsDirty) {
            screenLogsDirty = false
            refreshLogView(System.currentTimeMillis())
        }
    }
    private val expireOldLogLines = Runnable { refreshLogView(System.currentTimeMillis()) }
    private var mainStreamReadyAt = 0L
    private val revealMainStream = Runnable { maybeRevealMainStream() }
    private val applyDisplaySize = Runnable {
        val size = pendingDisplaySize ?: return@Runnable
        pendingDisplaySize = null
        applyDisplaySize(size)
    }

    // The holder owns the surface; it is only handed to the decoder, never released here.
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val surface = holder.surface
            currentSurface = surface
            val refreshHz = window.decorView.display?.refreshRate
            appendLog("Video surface created refreshRate=${refreshHz ?: "unknown"}Hz")
            attachSurface(surface)
            val activeSink = sink
            if (activeSink != null) {
                executeAirPlayCommand {
                    activeSink.requestKeyFrame(SCREEN_TYPE_MAIN)
                }
            }
            updateWebDisplayPreviews()
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            // 参照实现 j00.java:27-33 在主画面 surfaceChanged 时调 W(w, h) 重估
            // 显示尺寸。尺寸沿用 mainFrame（与布局监听、配置变化同一来源）：视频 SurfaceView 在画面区
            // 裁剪布局下可能比 mainFrame 小，直接用 surface 像素会协商出另一套分辨率并触发全栈重建。
            val frame = mainFrame ?: return
            scheduleDisplaySize(frame.width, frame.height)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            currentSurface?.let { detachSurface(SCREEN_TYPE_MAIN, it) }
            currentSurface = null
            appendLog("Video surface destroyed")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 开屏提速：onCreate 各段耗时打点（xcertplay-boot），用于决定哪些初始化可挪到 overlay 之后/后台。
        val bootT0 = android.os.SystemClock.uptimeMillis()
        var bootMark = bootT0
        val bootLap = { label: String ->
            val now = android.os.SystemClock.uptimeMillis()
            Log.i("xcertplay-boot", "$label +${now - bootMark}ms (total +${now - bootT0}ms)")
            bootMark = now
        }
        super.onCreate(savedInstanceState)
        Hs5DevicePolicy.remember(applicationContext)
        if (com.carup.car.panel.HdDisplaySwitcher.isPendingGuardTriggered(this)) {
            val appCtx = applicationContext
            Thread({
                com.carup.car.panel.HdDisplaySwitcher.reconcilePendingOnBoot(appCtx, null)
            }, "CarUp-HdReconcile").apply {
                isDaemon = true
                start()
            }
        }
        bootLap("pre(super+policy)")
        // 开屏前移（用户反馈「开屏动画不是一开始就显示」）：窗口一 attach 就把 overlay 挂到 decorView，
        // 后面 ~750ms 的同步初始化全部在 overlay 底下跑；setContentView 之后再 bringToFront 保证不被 content 盖住。
        prepareEdgeToEdgeWindow()
        bootLap("prepareEdgeToEdgeWindow")
        if (CarPlayBackgroundSession.snapshot() == null) {
            HongqiSplashOverlay.showIfNeeded(this)
        }
        bootLap("SplashOverlay.showIfNeeded(early)")
        initializeSessionLog()
        if (HongqiSplashOverlay.isShowing()) {
            I18n.preloadAsync(this)
        } else {
            I18n.init(this)
        }
        val ultraTextResolver = com.carup.car.ultra.UltraVehicleSettings.TextResolver { key ->
            I18n.text(key)
        }
        com.carup.car.ultra.UltraVehicleSettings.setTextResolver(ultraTextResolver)
        com.carup.car.ultra.UltraEapBridge.setTextResolver(ultraTextResolver)
        bootLap("I18n.init")
        HongqiBrandDefault.ensureApplied(this)
        bootLap("HongqiBrandDefault.ensureApplied")
        // 可延后到开屏结束的初始化：图标预加载、日夜监控、HUD/方控、Phase4 Qisi 桥、定时夜间模式
        HongqiSplashOverlay.runAfterSplash {
            IconVectors.preload(applicationContext.resources, HOME_SCREEN_ICONS)
            startDayNightMonitoring()
            FawHudCallBridge.start(this)
            FawClusterKeyController.startForCarPlay(this)
            startHs5Phase4Bridges()
            HongqiHomePage.applyScheduledNightModeIfEnabled(this)
            Log.i("xcertplay-boot", "deferred init done")
        }
        com.carup.car.wireless.AudioRouteSelector.init(this)
        // 保活服务启动会在主线程建前台服务并拉起 1×1 保活页，实测让开屏落位动画停 0.12s。
        // 冷启动首次开屏期间等开屏结束再启动（进程此刻在前台，不受影响；没有开屏在播则立即启动）。
        HongqiSplashOverlay.runAfterSplash { CarUpKeepAliveService.start(this) }
        Hs5VehicleLifecycleGuard.attach(this)
        Hs5VehicleLifecycleGuard.scheduleBootGraceIfNeeded(this)
        bootLap("services(non-deferred)")
        HongqiSplashOverlay.runAfterSplash {
            if (!isFinishing && !isDestroyed) {
                UltraClusterWindow.prepare(this)
            }
        }
        bootLap("UltraClusterWindow.prepare")
        registerUsbDeviceReceiver()
        registerBluetoothEventReceiver()
        registerManagedHotspotStateReceiver()
        bootLap("receivers")
        Hs5SessionState.setHostCallbacks(
            object : Hs5SessionState.HostCallbacks {
                override fun onRestartCarPlay(reason: String) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        shuttingDown.set(false)
                        if ((reason.contains("wake", ignoreCase = true) ||
                                reason.contains("resume", ignoreCase = true)
                            ) && (mainStreamActive || activeAirPlaySession != null)
                        ) {
                            appendLog("Ignoring redundant wake restart ($reason); CarPlay session is active")
                            return@runOnUiThread
                        }
                        if (!menuOpen && !handshakeResetInProgress) {
                            restartCarPlay(reason)
                        }
                    }
                }

                override fun onShutdownCarPlay(reason: String) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        shutdown(terminateProcess = false, reason = reason)
                    }
                }

                override fun onRefreshAppearance() {
                    runOnUiThread {
                        applyResolvedAppearance()
                    }
                }

                override fun onWheelSiriRequested(down: Boolean) {
                    controller?.requestSiri(if (down) 2 else 3)
                }

                override fun onWheelMediaKey(keyCode: Int) {
                    controller?.sendMediaKey(keyCode)
                }

                override fun onClusterSurfaceChanged(surface: Surface?) {
                    runOnUiThread {
                        val prev = hs5ClusterSurface
                        hs5ClusterSurface = surface
                        // 参照实现 j00.java:45-59 先 a1.o(111, 新) 再 a1.d(111, 旧)，
                        // 画面连续；clearSurface 按实例比对，迟到的旧面清除不会误伤新面。
                        if (surface != null && surface.isValid) {
                            attachDisplaySurface(SCREEN_TYPE_ALT, surface)
                            // 参照实现没有这一步；换面后先要一张关键帧，避免新面要等到下一个随机访问点才出画。
                            val activeSink = sink
                            if (activeSink != null) {
                                executeAirPlayCommand {
                                    activeSink.requestKeyFrame(SCREEN_TYPE_ALT)
                                }
                            }
                        }
                        if (prev != null && prev !== surface) {
                            detachSurface(SCREEN_TYPE_ALT, prev)
                        }
                    }
                }

                override fun onExitToHeadUnit(reason: String) {
                    runOnUiThread {
                        Hs5VehicleLifecycleGuard.exitToHeadUnit(this@CarPlayHostActivity)
                    }
                }
            },
        )
        val appCtxForShutdown = applicationContext
        Hs5SessionState.setBackgroundShutdownFallback { reason ->
            val snap = CarPlayBackgroundSession.snapshot()
            CarPlayBackgroundSession.clear(snap?.controller)
            Hs5SessionState.setConnecting(false)
            Hs5SessionState.setSessionStored(false)
            Hs5SessionState.setSessionActive(false)
            runCatching { com.carup.car.panel.CarUpReturnBall.refreshSessionIndicator() }
            Hs5SessionState.setWiredActive(false)
            runCatching { com.carup.car.cluster.HqViewFocusHold.release(appCtxForShutdown) }
            runCatching { Hs5VehicleLifecycleGuard.reEnableBtForWireless(appCtxForShutdown, "background-shutdown") }
            runCatching {
                com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(
                    appCtxForShutdown,
                    "background-shutdown",
                    false,
                )
            }
            runCatching { UltraEapBridge.onConnectionStop() }
            runCatching { UltraClusterWindow.hide() }
            val t = Thread({
                try {
                    snap?.controller?.close()
                    snap?.controller?.awaitClosed(CONTROLLER_CLOSE_TIMEOUT_MILLIS)
                    snap?.sink?.close()
                } finally {
                    Hs5PowerApController.notifyCarPlayTeardownDone()
                    Log.i(TAG, "background session shutdown complete reason=$reason pkg=${appCtxForShutdown.packageName}")
                }
            }, "carplay-bg-shutdown")
            t.isDaemon = true
            t.start()
        }
        Hs5LocalApCoordinator.setApReadyListener(
            object : Hs5LocalApCoordinator.ApReadyListener {
                override fun onLocalApReady(ssid: String, password: String, channel: Int) {
                    runOnUiThread {
                        if (wirelessHotspotMode == WirelessHotspotMode.TBOX) {
                            Log.i(TAG, "ignoring local AP callback while TBOX mode is selected")
                            return@runOnUiThread
                        }
                        if (ssid.isBlank() || password.length !in 8..63) {
                            onLocalApFailed("热点凭据无效，请重试")
                            return@runOnUiThread
                        }
                        if (wirelessHotspotMode == WirelessHotspotMode.MANUAL && !hs5AutoApEnabled) {
                            // 同 L723：MANUAL 且自启 AP 关闭时，用户填写的热点凭据优先，不被本地 AP 回调覆盖。
                            Log.i(TAG, "ignoring local AP callback while MANUAL hotspot is selected and auto-AP is off")
                            return@runOnUiThread
                        }
                        val displayCh = if (channel > 0) channel else (if (ApInfoBridge.isLocalApUp()) 149 else 0)
                        val prevSsid = manualHotspotSsid
                        val prevPass = manualHotspotPassphrase
                        val prevCh = manualHotspotChannel
                        val prevMode = wirelessHotspotMode
                        hs5AutoApError = null
                        manualHotspotSsid = ssid
                        manualHotspotPassphrase = password
                        manualHotspotBand = ManualHotspotBand.GHZ_5
                        manualHotspotChannel = displayCh
                        manualHotspotChannelText = displayCh.toString()
                        manualHotspotSecurity = ManualHotspotSecurity.WPA2
                        val targetMode = if (hs5AutoApEnabled) WirelessHotspotMode.EXISTING else wirelessHotspotMode
                        wirelessHotspotMode = targetMode
                        AirPlayPersistence.saveWirelessHotspotMode(this@CarPlayHostActivity, targetMode)
                        AirPlayPersistence.saveManualHotspotSsid(this@CarPlayHostActivity, ssid)
                        AirPlayPersistence.saveManualHotspotPassphrase(this@CarPlayHostActivity, password)
                        AirPlayPersistence.saveManualHotspotBand(this@CarPlayHostActivity, ManualHotspotBand.GHZ_5)
                        AirPlayPersistence.saveManualHotspotChannel(this@CarPlayHostActivity, displayCh)
                        AirPlayPersistence.saveManualHotspotSecurity(this@CarPlayHostActivity, ManualHotspotSecurity.WPA2)
                        hotspotStatus = HotspotStatus(
                            state = "Ready",
                            ssid = ssid,
                            band = "5 GHz",
                            channel = displayCh,
                            backend = "HS5-5GHz",
                        )
                        val credsChanged = prevMode != targetMode ||
                            prevSsid != ssid ||
                            prevPass != password ||
                            prevCh != displayCh
                        if (!menuOpen && !mainStreamActive && activeAirPlaySession == null &&
                            !userCancelledConnect && !shuttingDown.get() && wirelessEnabled
                        ) {
                            if (controller == null) {
                                maybeStartCarPlay()
                            } else if (credsChanged) {
                                restartCarPlay("HS5 5GHz local AP ready")
                            }
                        }
                    }
                }

                override fun onLocalApFailed(error: String) {
                    runOnUiThread {
                        val hs5Exclusive = Hs5DevicePolicy.isHs5ExclusiveApDevice(this@CarPlayHostActivity)
                        if (!hs5Exclusive) {
                            hs5AutoApEnabled = false
                            Hs5DevicePolicy.setAutoApEnabled(this@CarPlayHostActivity, false)
                        }
                        hs5AutoApError = error
                        val friendlyErr = com.shilapi.xcertplay.ui.home.CarUpConnectionErrorMapper.mapAutoApError(error)
                        Toast.makeText(
                            this@CarPlayHostActivity,
                            if (hs5Exclusive) "车机热点暂未就绪，将自动重试：$friendlyErr" else "热点启动失败，自启 AP 已关闭：$friendlyErr",
                            Toast.LENGTH_LONG,
                        ).show()
                        if (!menuOpen && !mainStreamActive && wirelessEnabled && controller == null) {
                            setConnectionStage(friendlyErr)
                        }
                    }
                }
            },
        )
        bootLap("callbacks wiring")
        advancedAudioChannelMappingSupported =
            resources.getBoolean(R.bool.config_advanced_audio_channel_mapping)
        airPlayIdentity = AirPlayPersistence.loadIdentity(this)
        Hs5DevicePolicy.applyOneTimeV603DefaultsMigration(this)
        loadPersistedSettings()
        bootLap("loadPersistedSettings#1")
        // 自愈旧版因偶发冷启动失败自动关闭的自启 AP：3090/3092/3110 在默认 EXISTING 模式下自起 AP 是唯一无线通路
        if (Hs5DevicePolicy.isHs5ExclusiveApDevice(this) &&
            wirelessHotspotMode == WirelessHotspotMode.EXISTING &&
            !ClusterManagedHotspotProvider.isAvailable(this) &&
            !Hs5DevicePolicy.isAutoApEnabled(this)
        ) {
            Hs5DevicePolicy.setAutoApEnabled(this, true)
            hs5AutoApEnabled = true
        }
        if (HotspotCredentialBootstrap.ensure(this)) {
            loadPersistedSettings()
            bootLap("loadPersistedSettings#2(bootstrap)")
        }
        if (wirelessHotspotMode != WirelessHotspotMode.TBOX &&
            Hs5DevicePolicy.isAutoApEnabled(this)
        ) {
            // 自启热点初始检查/拉起放后台线程，避免 onCreate 主线程卡顿影响开屏动画
            Thread({
                runCatching { Hs5LocalApCoordinator.autoStartLocalApOnce(applicationContext) }
            }, "carup-ap-boot").apply { isDaemon = true; start() }
        }
        locationPermissionAvailable = hasFineLocationPermission()
        bootLap("misc(identity/migration/bootstrap)")
        setContentView(buildContentView())
        // overlay 先于 content 挂到 decorView，content 后加会盖在它上面：提回最前
        HongqiSplashOverlay.bringToFront()
        bootLap("setContentView(buildContentView)+bringToFront")
        // 参照实现 CarPlayHostActivity.java:2925 在 onCreate 投递 u6(18) 到后台装内置主题包。
        // ensureBundledInstalled 是 static synchronized，UltraEapBridge.java:280 连接开始时的那次会等这里装完，
        // 再看到 identity 已有直接返回；方法内部 catch (Throwable)。装完（首次安装）后回主线程刷新「仪表主题」当前值标签。
        Thread({
            val installed = com.carup.car.ultra.UltraThemePackage.ensureBundledInstalled(applicationContext)
            if (installed) mainHandler.post {
                hs5ClusterThemeLabel = runCatching { readClusterThemeLabel() }.getOrDefault(hs5ClusterThemeLabel)
            }
        }, "carup-ultra-theme-install").apply { isDaemon = true }.start()
        applyFullscreenMode()
        window.decorView.post { applyFullscreenMode() }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            window.decorView.setOnSystemUiVisibilityChangeListener { visibility ->
                val missingTop = hideTopBar && (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) == 0
                val missingBottom = hideBottomBar && (visibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0
                if (missingTop || missingBottom) {
                    mainHandler.removeCallbacks(reapplyImmersiveRunnable)
                    mainHandler.postDelayed(reapplyImmersiveRunnable, 180L)
                }
            }
        }
        bootLap("fullscreen/receivers tail")
        HongqiSplashOverlay.bringToFront()
        Log.i("xcertplay-boot", "onCreate end total +${android.os.SystemClock.uptimeMillis() - bootT0}ms")
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (menuOpen) {
                        when {
                            diagnosticLogViewerOpen -> diagnosticLogViewerOpen = false
                            safeAreaEditorActive -> closeSafeAreaEditor()
                            audioQualityOpen -> audioQualityOpen = false
                            settingsCategory != null && !settingsTwoPane -> settingsCategory = null
                            else -> closeSettingsMenu()
                        }
                    } else {
                        // 参照实现 u6.java：视频播放中的返回键转成 CarPlay 通知 videoPlayerBackButtonEvent
                        val videoConsumed = runCatching {
                            activeAirPlaySession?.sendVideoPlayerBackButtonEvent() == true
                        }.getOrDefault(false)
                        if (videoConsumed) return
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            },
        )

        appendLog(
            "Host started; MFI target=${mfiTargetLabel(mfiTarget)}; " +
                "transport=${if (wirelessEnabled) "wireless" else "wired"}",
        )
        // 参照实现 onCreate:3209-3217：没有悬浮窗权限时启动即显示引导面板；开屏动画播放期间延后到动画结束再显示。
        // 两个引导弹窗串行衔接（悬浮窗关闭后再检查连接权限），避免首次安装双弹窗叠压。
        val runStartupGuides = {
            if (!showStartupOverlayPermissionGuide { showStartupPermissionGuideIfNeeded() }) {
                showStartupPermissionGuideIfNeeded()
            }
        }
        if (HongqiSplashOverlay.isShowing()) {
            HongqiSplashOverlay.runAfterSplash { runStartupGuides() }
        } else {
            runStartupGuides()
        }
        runCatching {
            com.carup.car.cluster.IncidentArchiveManager.recordEvent(
                com.carup.car.cluster.IncidentArchiveManager.CAT_SYSTEM,
                "CarPlayHostActivity started transport=${if (wirelessEnabled) "wireless" else "wired"}",
            )
        }
        val reusedBackgroundSession = adoptBackgroundSession()
        microphoneAvailable = hasMicrophonePermission()
        homeMicPermissionGranted = microphoneAvailable
        homeOverlayPermissionGranted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)
        microphonePermissionResolved = microphoneAvailable
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
        if (!wirelessEnabled && !vpnReady) {
            vpnReady = CarPlayVpnService.prepare(this) == null
        }
        locationPermissionAvailable = hasFineLocationPermission()
        if (reusedBackgroundSession) {
            updateDebugOverlays()
        } else if (
            HostLifecyclePolicy.canAutoConnect(
                microphoneGranted = microphoneAvailable,
                wirelessEnabled = wirelessEnabled,
                wirelessPermissionsGranted = wirelessPermissionsReady,
                vpnReady = vpnReady,
                locationReportingEnabled = locationReportingEnabled,
                locationGranted = locationPermissionAvailable,
            )
        ) {
            requestStartupPrerequisites()
        } else {
            // 权限缺失或残缺时不触发自动连接、不在启动时强弹系统权限框，留在首页明确提示，等用户点连接时现场授权。
            val gate = HostLifecyclePolicy.evaluateConnectPermissions(
                microphoneGranted = microphoneAvailable,
                allowConnectWithoutMicrophone = false,
                wirelessEnabled = wirelessEnabled,
                wirelessPermissionsGranted = wirelessPermissionsReady,
                vpnReady = vpnReady,
                locationReportingEnabled = locationReportingEnabled,
                locationGranted = locationPermissionAvailable,
            )
            setConnectionStage(HostLifecyclePolicy.missingPermissionStatusHint(gate))
        }
    }

    /** 参照实现 e3：引导面板每个 Activity 实例只显示一次，不持久化（冷启动每次都弹）。 */
    private var overlayGuideShownThisInstance = false
    private var startupPermissionGuideShownThisInstance = false

    /** 参照实现 f3：点了「去开启」，回到前台后（onResume）提示授权结果。 */
    private var overlayPermissionRequested = false

    /** 启动阶段若连接所需权限（麦克风/无线蓝牙/VPN/定位）残缺，禁止自动连接并主动弹出引导框引导去开启，每个实例只弹一次。 */
    private fun showStartupPermissionGuideIfNeeded() {
        if (isFinishing || isDestroyed || menuOpen) return
        if (controller != null || mainStreamActive) return
        microphoneAvailable = hasMicrophonePermission()
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
        if (!wirelessEnabled && !vpnReady) {
            vpnReady = CarPlayVpnService.prepare(this) == null
        }
        locationPermissionAvailable = hasFineLocationPermission()
        val gate = HostLifecyclePolicy.evaluateConnectPermissions(
            microphoneGranted = microphoneAvailable,
            allowConnectWithoutMicrophone = false,
            wirelessEnabled = wirelessEnabled,
            wirelessPermissionsGranted = wirelessPermissionsReady,
            vpnReady = vpnReady,
            locationReportingEnabled = locationReportingEnabled,
            locationGranted = locationPermissionAvailable,
        )
        val canAuto = gate == HostLifecyclePolicy.ConnectPermissionGate.READY
        if (!HostLifecyclePolicy.shouldShowStartupPermissionGuide(canAuto, startupPermissionGuideShownThisInstance)) {
            return
        }
        startupPermissionGuideShownThisInstance = true
        setConnectionStage(HostLifecyclePolicy.missingPermissionStatusHint(gate))
        when (gate) {
            HostLifecyclePolicy.ConnectPermissionGate.NEED_MICROPHONE -> {
                val requestedBefore = getSharedPreferences("carup_ui_hints", Context.MODE_PRIVATE)
                    .getBoolean("mic_perm_requested", false)
                val permanentlyDenied = requestedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                showMicrophonePermissionDialog(permanentlyDenied)
            }
            HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS -> showMissingWirelessPermissionDialog()
            HostLifecyclePolicy.ConnectPermissionGate.NEED_VPN -> showMissingVpnPermissionDialog()
            HostLifecyclePolicy.ConnectPermissionGate.NEED_LOCATION -> showMissingLocationPermissionDialog()
            HostLifecyclePolicy.ConnectPermissionGate.READY -> Unit
        }
    }

    /** 参照实现 onCreate:3209-3217：没有悬浮窗权限时启动即显示引导面板，每个 Activity 实例一次；返回 true 表示已弹出。 */
    private fun showStartupOverlayPermissionGuide(onDismissed: (() -> Unit)? = null): Boolean {
        if (isFinishing || isDestroyed) return false
        if (!HostLifecyclePolicy.showStartupOverlayGuide(
                Settings.canDrawOverlays(this), overlayGuideShownThisInstance)
        ) {
            return false
        }
        overlayGuideShownThisInstance = true
        return showOverlayPermissionGuide(onDismissed)
    }

    /** 悬浮窗权限引导面板（参照实现 d3，文案取参照实现原文）：启动时自动显示，设置入口也可手动打开。 */
    private fun showOverlayPermissionGuide(onDismissed: (() -> Unit)? = null): Boolean {
        if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)) return false
        return try {
            var openedSettings = false
            android.app.AlertDialog.Builder(this)
                .setTitle("还差一步：允许“显示在其他应用上层”")
                .setMessage("开机后自动把 CarPlay 界面拉到前台、以及 CarPlay 里的“红旗”返回悬浮球，在 Android 9 上只对拿到这个权限的应用放行。\n没有它：开机只有提示，主界面不会自己弹出来。\n\n点「去开启」会跳到系统设置里的这个开关，打开即可 —— 不需要连电脑。")
                .setPositiveButton("去开启") { _, _ ->
                    openedSettings = true
                    overlayPermissionRequested = true
                    openOverlayPermissionSettings()
                }
                .setNegativeButton("暂不", null)
                .setOnDismissListener {
                    if (!openedSettings && !isFinishing && !isDestroyed) {
                        onDismissed?.invoke()
                    }
                }
                .show()
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * 悬浮窗授权页（参照实现 sz.java:54-70）：依次试 4 个候选，
     * 成功写「已打开系统授权页：<action>」；全失败写日志并 Toast，不再点了没反应。
     */
    private fun openOverlayPermissionSettings() {
        val pages = HostSettingsLauncher.overlayPermissionPages(packageName)
        val index = HostSettingsLauncher.launchFirst(pages.size) { i ->
            val page = pages[i]
            val intent = Intent(page.action)
            page.data?.let { intent.data = Uri.parse(it) }
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        if (index >= 0) {
            appendLog(HostSettingsLauncher.openedLog(pages[index]))
            return
        }
        appendLog(HostSettingsLauncher.overlayMissingLog(packageName))
        Toast.makeText(this, tr("settings.toast.overlay_page_missing"), Toast.LENGTH_LONG).show()
    }


    private fun loadPersistedSettings() {
        mainWebDisplay = AirPlayPersistence.loadWebDisplay(this, SCREEN_TYPE_MAIN)
        clusterWebDisplay = AirPlayPersistence.loadWebDisplay(this, SCREEN_TYPE_ALT)
        displayScaleTenths = AirPlayPersistence.loadDisplayScaleTenths(this)
        hevcEnabled = AirPlayPersistence.loadHevcEnabled(this)
        hevcSoftwareDecoderEnabled =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                AirPlayPersistence.loadHevcSoftwareDecoderEnabled(this)
        advancedAudioChannelMapping =
            advancedAudioChannelMappingSupported &&
                AirPlayPersistence.loadAdvancedAudioChannelMapping(this)
        audioFocusEnabled = AirPlayPersistence.loadAudioFocusEnabled(this)
        getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE)
            .edit().putBoolean("audio_focus_enabled_v1", audioFocusEnabled).apply()
        audioQuality = AirPlayPersistence.loadAudioQuality(this)
        mainMediaAudioBufferDurationMs =
            AirPlayPersistence.loadMainMediaAudioBufferDurationMs(this)
        microphoneGainPercent = AirPlayPersistence.loadMicrophoneGainPercent(this)
        debugLogsEnabled = AirPlayPersistence.loadDebugLogsEnabled(this)
        diagnosticLoggingEnabled = AirPlayPersistence.loadDiagnosticLoggingEnabled(this)
        // 参照实现 xk(28).a() → vr0.b：麦克风诊断行直接读「诊断日志」开关值
        syncMicrophoneDiagnosticSwitch()
        videoFrameLogsEnabled = AirPlayPersistence.loadVideoFrameLogsEnabled(this)
        sessionLog.videoFramesEnabled = videoFrameLogsEnabled
        mediaMetricsEnabled = AirPlayPersistence.loadMediaMetricsEnabled(this)
        audioPacketCaptureEnabled = AirPlayPersistence.loadAudioPacketCaptureEnabled(this)
        moreGesturesToSettings = AirPlayPersistence.loadMoreGesturesToSettings(this)
        autoStartOnBoot = AirPlayPersistence.loadAutoStartOnBoot(this)
        manufacturer = AirPlayPersistence.loadManufacturer(this)
        model = AirPlayPersistence.loadModel(this)
        oemLabel = AirPlayPersistence.loadOemLabel(this)
        fps = AirPlayPersistence.loadFps(this)
        widthPhysicalMm = AirPlayPersistence.loadWidthPhysicalMm(this)
        physicalSizeBasis = AirPlayPersistence.loadPhysicalSizeBasis(this)
        AirPlayPersistence.loadMaximumDetectedDisplay(this).let { (width, height) ->
            maximumDetectedWidthPixels = width
            maximumDetectedHeightPixels = height
        }
        rightHandDrive = AirPlayPersistence.loadRightHandDrive(this)
        hideTopBar = AirPlayPersistence.loadHideTopBar(this)
        hideBottomBar = AirPlayPersistence.loadHideBottomBar(this)
        safeAreaDrawOutside = AirPlayPersistence.loadSafeAreaDrawOutside(this)
        if (HongqiSplashOverlay.isShowing() && vehicleProfileJson.isBlank()) {
            val appCtx = applicationContext
            Thread({
                val selection = runCatching { VehicleProfileRepository(appCtx).load() }.getOrNull()
                if (selection != null) {
                    runOnUiThread {
                        if (!isDestroyed && vehicleProfileJson.isBlank()) {
                            vehicleProfileJson = selection.text
                            vehicleProfileSource = selection.source
                            vehicleProfileMessage = selection.message.orEmpty()
                        }
                    }
                }
            }, "CarUp-VehicleProfilePreload").apply {
                isDaemon = true
                start()
            }
        } else {
            loadVehicleProfile()
        }
        vehicleDataConfig = AirPlayPersistence.loadVehicleDataConfig(this)
        locationReportingEnabled = AirPlayPersistence.loadLocationReportingEnabled(this)
        locationPermissionAvailable = hasFineLocationPermission()
        wifiHighPerformanceEnabled = AirPlayPersistence.loadWifiHighPerformanceEnabled(this)
        mfiTarget = AirPlayPersistence.loadMfiTarget(this)
        mfiI2cPath = AirPlayPersistence.loadMfiI2cPath(this)
        remoteMfiServer = AirPlayPersistence.loadRemoteMfiServer(this)
        remoteMfiToken = AirPlayPersistence.loadRemoteMfiToken(this)
        localMfiCertificateUri = AirPlayPersistence.loadLocalMfiCertificateUri(this)
        localMfiPrivateKeyUri = AirPlayPersistence.loadLocalMfiPrivateKeyUri(this)
        wirelessHotspotMode = AirPlayPersistence.loadWirelessHotspotMode(this)
        manualHotspotUserConfigured = AirPlayPersistence.hasSavedManualHotspotSsid(this)
        manualHotspotSsid = AirPlayPersistence.loadManualHotspotSsid(this)
        manualHotspotPassphrase = AirPlayPersistence.loadManualHotspotPassphrase(this)
        manualHotspotBand = AirPlayPersistence.loadManualHotspotBand(this)
        manualHotspotChannel = AirPlayPersistence.loadManualHotspotChannel(this)
        manualHotspotSecurity = AirPlayPersistence.loadManualHotspotSecurity(this)
        if (Hs5DevicePolicy.isAutoApEnabled(this)) {
            if (wirelessHotspotMode != WirelessHotspotMode.TBOX) {
                wirelessHotspotMode = WirelessHotspotMode.EXISTING
            }
            ApInfoBridge.resolveLocalApSnapshot(this)?.let { snap ->
                if (snap.size >= 2 && snap[0].isNotBlank() && snap[1].length >= 8) {
                    manualHotspotSsid = snap[0]
                    manualHotspotPassphrase = snap[1]
                    manualHotspotBand = ManualHotspotBand.GHZ_5
                    if (ApInfoBridge.isLocalApUp()) {
                        manualHotspotChannel = ApInfoBridge.cachedChannelOr(manualHotspotChannel)
                            .let { if (it > 0) it else 149 }
                    }
                    manualHotspotSecurity = ManualHotspotSecurity.WPA2
                }
            }
        }
        manualHotspotChannelText = manualHotspotChannel.toString()
        hs5TransportMode = Hs5DevicePolicy.readTransportMode(this)
        // 单读取点：transport_mode 为准（参照实现 hz.c0 hz.java:1489-1539 单后端分支；
        // CarPlayHostActivity.java:913 的 wireless_enabled 只在 auto 关闭时读）。AUTO 时按 USB 库存
        // 决定（参照实现 yx.b）；仅当旧安装从未写过 carup_transport_mode 时用 wireless_enabled 一次性迁移。
        wirelessEnabled = AirPlayPersistence.loadWirelessEnabledResolved(this, hs5TransportMode) {
            resolveEffectiveWireless(hs5TransportMode)
        }
        hs5AutoApEnabled = Hs5DevicePolicy.isAutoApEnabled(this)
        hs5AutoConnectOnOpen = Hs5DevicePolicy.isAutoConnectOnOpen(this)
        hs5WiredCurrentMa = Hs5DevicePolicy.readWiredChargeCurrentMa(this)
        hs5UltraSessionActive = UltraClusterGate.isSessionUltra()
        hs5UltraNegotiatedRounds = UltraClusterGate.negotiatedRounds(this)
        hs5ClusterEnabled = Hs5DevicePolicy.isClusterEnabled(this)
        clusterMirrorMain = Hs5DevicePolicy.isClusterMirrorMain(this)
        hs5ClusterFps = Hs5DevicePolicy.readClusterFps(this)
        hs5ClusterSizeOverride = Hs5DevicePolicy.readClusterSizeOverrideRaw(this)
        hs5ClusterSafeInsets = Hs5DevicePolicy.readClusterSafeInsetsRaw(this)
        hs5ClusterViewInsets = Hs5DevicePolicy.readClusterViewInsetsRaw(this)
        usbAutoConfirmEnabled = isUsbAutoConfirmEnabled()
        hs5KeepAliveEnabled = KeepAliveBoot.isKeepAliveOn(this)
        hs5ReturnBallEnabled = Hs5DevicePolicy.isReturnBallEnabled(this)
        hs5HudForwardingEnabled = Hs5DevicePolicy.isHudForwardingEnabled(this)
        hs5HudCallForwardingEnabled = Hs5DevicePolicy.isHudCallForwardingEnabled(this)
        hs5ScreenOffGraceSec = Hs5DevicePolicy.readScreenOffGraceSeconds(this)
        if (HongqiSplashOverlay.isShowing() && hs5ClusterThemeLabel.isBlank()) {
            val appCtx = applicationContext
            Thread({
                val theme = runCatching { com.carup.car.ultra.UltraThemePackage.loadTheme(appCtx) }.getOrNull()
                val hasCenter = theme != null && theme.centerLayouts.isNotEmpty()
                val label = if (theme != null) {
                    val sel = runCatching { com.carup.car.ultra.UltraThemePackage.currentSelection(appCtx, theme) }.getOrNull()
                    if (sel != null) {
                        val layout = theme.clusterLayouts.firstOrNull { it.id == sel.layoutId }
                        (layout?.name ?: sel.layoutId) + " · " + sel.paletteId
                    } else ""
                } else ""
                runOnUiThread {
                    if (!isDestroyed) {
                        hs5ClusterThemeHasCenter = hasCenter
                        if (label.isNotBlank()) hs5ClusterThemeLabel = label
                    }
                }
            }, "CarUp-ThemeLabelPreload").apply {
                isDaemon = true
                start()
            }
        } else {
            hs5ClusterThemeLabel = runCatching { readClusterThemeLabel() }.getOrDefault("")
        }
        hs5BtAutoToggle = Hs5DevicePolicy.isBtAutoToggleEnabled(this)
        if (!hs5BtAutoToggle) {
            runCatching {
                com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(
                    applicationContext,
                    "startup-bt-auto-toggle-off",
                    false,
                )
            }
        }
        hs5AppearanceMode = Hs5DevicePolicy.readAppearanceMode(this)
        hs5AutoNightMode = getSharedPreferences(Hs5DevicePolicy.PREFS_DIPLAY, MODE_PRIVATE)
            .getBoolean(HongqiHomePage.KEY_AUTO_NIGHT, false)
        getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE).let { hs5AudioPrefs ->
            hs5AudioDuckEnabled = hs5AudioPrefs.getBoolean("audio_duck_enabled_v1", true)
            hs5AudioDuckPercent = hs5AudioPrefs.getInt("audio_duck_percent_v1", 80).coerceIn(0, 100)
            hs5NavTrimDb = hs5AudioPrefs.getInt("hs5_navigation_trim_db", 0).coerceIn(-20, 0)
            hs5SpeechTrimDb = hs5AudioPrefs.getInt("speech_output_trim_db_v1", -3).coerceIn(-12, 0)
            hs5MusicClockCorrection = hs5AudioPrefs.getBoolean("hs5_music_clock_correction", true)
        }
        hs5PreferredBtMac = Hs5DevicePolicy.readPreferredBtMac(this)
        wiredMusicBufferMs = AirPlayPersistence.loadWiredMusicBufferMs(this)
        wirelessMusicBufferMs = AirPlayPersistence.loadWirelessMusicBufferMs(this)
        videoPlaybackEnabled = AirPlayPersistence.loadVideoPlaybackEnabled(this)
        ultraEntConfig = UltraEntertainmentConfig.load(this)
        AmbientRhythmController.get().attach(applicationContext)
        hasUsbHost = packageManager?.hasSystemFeature(PackageManager.FEATURE_USB_HOST) == true &&
            getSystemService(UsbManager::class.java) != null
        applyResolvedAppearance()
        refreshDeviceInventory()
        if (hs5TransportMode.equals(Hs5DevicePolicy.TRANSPORT_AUTO, ignoreCase = true) &&
            wirelessEnabled != resolveEffectiveWireless(hs5TransportMode)
        ) {
            // AUTO 的实时派生（USB 库存变化）回写到派生键，供 KeepAlive 等非 Activity 读取方使用。
            wirelessEnabled = resolveEffectiveWireless(hs5TransportMode)
            AirPlayPersistence.saveWirelessEnabled(this, wirelessEnabled)
        }
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
        Thread({
            val fw = runCatching { Hs5FirmwareCheck.detect(applicationContext) }.getOrNull()
            if (fw != null) {
                runOnUiThread {
                    if (!fw.versionLabel.isNullOrBlank()) hs5FirmwareLabel = fw.versionLabel
                    // 设置页 HS5 分支与运行时口径统一——运行时 isHs5ExclusiveApDevice 含 /system/xbin/dropbear 兜底，
                    // dropbear 存在但固件未识别的机器也按 HS5 处理，避免 UI 显示平板三项而运行时按 HS5 独占 AP。
                    hs5IsSosCapable = fw.isHs5SosCapable || Hs5DevicePolicy.isHs5ExclusiveApDevice(applicationContext)
                }
            }
        }, "CarUp-FwDetect").apply {
            isDaemon = true
            start()
        }
    }

    private fun hasMicrophonePermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * 每次发起连接 / 重连前实时核查所需权限（优先核查麦克风权限，避免缺麦静默建链导致 iPhone 声音全走手机、Siri 失效）。
     * @return true 表示全部连接前置权限已就绪，可立即进入建链；false 表示已发起权限弹窗或引导，本次暂缓建链。
     */
    private fun ensureConnectPermissionsReady(fromUserClick: Boolean): Boolean {
        if (fromUserClick) {
            allowConnectWithoutMicrophoneThisSession = false
            micPromptDismissedUntilUserConnect = false
        }
        microphoneAvailable = hasMicrophonePermission()
        if (microphoneAvailable) {
            microphonePermissionResolved = true
            allowConnectWithoutMicrophoneThisSession = false
            micPermissionDialog?.dismiss()
            micPermissionDialog = null
        }
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
        if (!wirelessEnabled && !vpnReady) {
            vpnReady = CarPlayVpnService.prepare(this) == null
        }
        locationPermissionAvailable = hasFineLocationPermission()

        val gate = HostLifecyclePolicy.evaluateConnectPermissions(
            microphoneGranted = microphoneAvailable,
            allowConnectWithoutMicrophone = allowConnectWithoutMicrophoneThisSession,
            wirelessEnabled = wirelessEnabled,
            wirelessPermissionsGranted = wirelessPermissionsReady,
            vpnReady = vpnReady,
            locationReportingEnabled = locationReportingEnabled,
            locationGranted = locationPermissionAvailable,
        )
        if (gate == HostLifecyclePolicy.ConnectPermissionGate.READY) {
            microphonePermissionResolved = true
            // 无线手动模式下核查热点凭据完整性，未填写时主动引导，避免空跑失败
            if (wirelessEnabled &&
                wirelessHotspotMode == WirelessHotspotMode.MANUAL &&
                !hs5AutoApEnabled &&
                !AirPlayPersistence.isManualHotspotConfigValid(
                    ssid = manualHotspotSsid,
                    passphrase = manualHotspotPassphrase,
                    band = manualHotspotBand,
                    channel = manualHotspotChannel,
                    security = manualHotspotSecurity,
                )
            ) {
                connectStarting = false
                setConnectionStage("请先配置热点名称与密码，或开启车机自启热点")
                if (fromUserClick && !isFinishing && !isDestroyed) {
                    showMissingHotspotConfigDialog()
                }
                return false
            }
            // 无线连接前若蓝牙关闭，自动打开车机蓝牙并延迟继续建链
            if (wirelessEnabled && !ensureBluetoothEnabledForWirelessConnect(fromUserClick)) {
                return false
            }
            return true
        }
        connectStarting = false
        // 自动连接路径遇到权限缺失/残缺：一律拦下不自动连接也不强弹权限框，留在首页提示用户点击连接授权。
        if (!fromUserClick) {
            setConnectionStage(HostLifecyclePolicy.missingPermissionStatusHint(gate))
            return false
        }
        return when (gate) {
            HostLifecyclePolicy.ConnectPermissionGate.READY -> true
            HostLifecyclePolicy.ConnectPermissionGate.NEED_MICROPHONE -> {
                if (!HongqiSplashOverlay.isShowing()) {
                    requestMicrophonePermissionForConnect()
                }
                false
            }
            HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS -> {
                if (!awaitingWirelessPermissions && !HongqiSplashOverlay.isShowing()) {
                    requestWirelessPermissions()
                }
                false
            }
            HostLifecyclePolicy.ConnectPermissionGate.NEED_VPN -> {
                if (!awaitingVpnConsent && !HongqiSplashOverlay.isShowing()) {
                    requestVpnConsent()
                }
                false
            }
            HostLifecyclePolicy.ConnectPermissionGate.NEED_LOCATION -> {
                if (!awaitingLocationPermission && !HongqiSplashOverlay.isShowing()) {
                    requestLocationPermission()
                }
                false
            }
        }
    }

    private fun requestMicrophonePermissionForConnect() {
        if (isFinishing || isDestroyed) return
        if (hasMicrophonePermission()) {
            microphoneAvailable = true
            microphonePermissionResolved = true
            maybeStartCarPlay()
            return
        }
        if (awaitingMicrophonePermission || micPermissionDialog?.isShowing == true) return
        lastMicRationaleBeforeLaunch = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        lastMicRequestLaunchedAtMs = SystemClock.elapsedRealtime()
        runCatching {
            getSharedPreferences("carup_ui_hints", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("mic_perm_requested", true)
                .apply()
        }
        awaitingMicrophonePermission = true
        setConnectionStage("等待授予麦克风权限…")
        microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun showMicrophonePermissionDialog(permanentlyDenied: Boolean) {
        if (isFinishing || isDestroyed || hasMicrophonePermission()) return
        if (micPermissionDialog?.isShowing == true) return
        try {
            val builder = android.app.AlertDialog.Builder(this)
                .setTitle("需要麦克风权限才能通过车机播放声音")
                .setMessage(
                    "检测到未开启麦克风权限。iPhone 在 CarPlay 握手时若缺少麦克风能力，会导致全部声音回退到手机播放且无法唤醒 Siri。\n\n" +
                        if (permanentlyDenied) {
                            "系统已记住拒绝状态，请点「前往权限设置」开启麦克风后返回，系统将自动继续连接。"
                        } else {
                            "请点「立即授权」并选择允许；若车机未弹出系统框，也可点「前往权限设置」手动开启。"
                        },
                )
                .setNegativeButton("仅画面继续") { _, _ ->
                    allowConnectWithoutMicrophoneThisSession = true
                    microphonePermissionResolved = true
                    micPromptDismissedUntilUserConnect = false
                    appendLog("User chose to connect without microphone permission (audio may stay on iPhone)")
                    requestStartupPrerequisites()
                    maybeStartCarPlay()
                }
                .setOnCancelListener {
                    micPromptDismissedUntilUserConnect = true
                    connectStarting = false
                    setConnectionStage("未开启麦克风权限，点击连接可重新授权")
                }
            if (permanentlyDenied) {
                builder.setPositiveButton("前往权限设置") { _, _ ->
                    openAppPermissionSettings(HostLifecyclePolicy.ConnectPermissionGate.NEED_MICROPHONE)
                }
                builder.setNeutralButton("稍后再说") { _, _ ->
                    micPromptDismissedUntilUserConnect = true
                    connectStarting = false
                    setConnectionStage("缺少麦克风权限，请点击「连接 CarPlay」完成授权")
                }
            } else {
                builder.setPositiveButton("立即授权") { _, _ ->
                    requestMicrophonePermissionForConnect()
                }
                builder.setNeutralButton("前往权限设置") { _, _ ->
                    openAppPermissionSettings(HostLifecyclePolicy.ConnectPermissionGate.NEED_MICROPHONE)
                }
            }
            micPermissionDialog = builder.show()
        } catch (error: Throwable) {
            Log.w(TAG, "showMicrophonePermissionDialog failed", error)
            micPromptDismissedUntilUserConnect = true
        }
    }

    private fun showMissingWirelessPermissionDialog() {
        if (isFinishing || isDestroyed || hasRequiredWirelessPermissions()) return
        if (micPermissionDialog?.isShowing == true) return
        try {
            val requestedBefore = getSharedPreferences("carup_ui_hints", Context.MODE_PRIVATE)
                .getBoolean("wireless_perm_requested", false)
            val builder = android.app.AlertDialog.Builder(this)
                .setTitle("需要蓝牙与附近设备权限")
                .setMessage(
                    "无线连接 CarPlay 需要蓝牙与附近设备/定位权限。\n\n" +
                        if (requestedBefore) {
                            "请点击「前往权限设置」开启对应权限后返回，系统将自动继续连接。"
                        } else {
                            "请点击「立即授权」并选择允许；若系统未弹窗，也可点「前往权限设置」手动开启。"
                        },
                )
                .setNegativeButton("暂不", null)
            if (requestedBefore) {
                builder.setPositiveButton("前往权限设置") { _, _ ->
                    openAppPermissionSettings(HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS)
                }
            } else {
                builder.setPositiveButton("立即授权") { _, _ ->
                    runCatching {
                        getSharedPreferences("carup_ui_hints", Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean("wireless_perm_requested", true)
                            .apply()
                    }
                    requestWirelessPermissions()
                }
                builder.setNeutralButton("前往权限设置") { _, _ ->
                    openAppPermissionSettings(HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS)
                }
            }
            micPermissionDialog = builder.show()
        } catch (error: Throwable) {
            Log.w(TAG, "showMissingWirelessPermissionDialog failed", error)
        }
    }

    private fun showMissingVpnPermissionDialog() {
        if (isFinishing || isDestroyed || vpnReady) return
        if (micPermissionDialog?.isShowing == true) return
        try {
            micPermissionDialog = android.app.AlertDialog.Builder(this)
                .setTitle("需要有线 CarPlay 网络隧道授权")
                .setMessage("有线连接 CarPlay 需要系统 VPN 网络隧道权限。请点击「立即授权」并在系统弹窗中允许。")
                .setPositiveButton("立即授权") { _, _ ->
                    requestVpnConsent()
                }
                .setNegativeButton("暂不", null)
                .show()
        } catch (error: Throwable) {
            Log.w(TAG, "showMissingVpnPermissionDialog failed", error)
        }
    }

    private fun showMissingLocationPermissionDialog() {
        if (isFinishing || isDestroyed || hasFineLocationPermission()) return
        if (micPermissionDialog?.isShowing == true) return
        try {
            val requestedBefore = getSharedPreferences("carup_ui_hints", Context.MODE_PRIVATE)
                .getBoolean("location_perm_requested", false)
            val builder = android.app.AlertDialog.Builder(this)
                .setTitle("需要定位权限")
                .setMessage("当前已开启位置上报，需要定位权限；若不需要向 CarPlay 上报车机定位，可直接点「关闭位置上报」。")
                .setNegativeButton("关闭位置上报") { _, _ ->
                    locationReportingEnabled = false
                    AirPlayPersistence.saveLocationReportingEnabled(this, false)
                    Toast.makeText(this, "已关闭位置上报，可直接连接 CarPlay", Toast.LENGTH_SHORT).show()
                    if (userInitiatedConnect && ensureConnectPermissionsReady(fromUserClick = true)) {
                        maybeStartCarPlay()
                    }
                }
            if (requestedBefore) {
                builder.setPositiveButton("前往权限设置") { _, _ ->
                    openAppPermissionSettings(HostLifecyclePolicy.ConnectPermissionGate.NEED_LOCATION)
                }
                builder.setNeutralButton("暂不", null)
            } else {
                builder.setPositiveButton("立即授权") { _, _ ->
                    runCatching {
                        getSharedPreferences("carup_ui_hints", Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean("location_perm_requested", true)
                            .apply()
                    }
                    requestLocationPermission()
                }
                builder.setNeutralButton("前往权限设置") { _, _ ->
                    openAppPermissionSettings(HostLifecyclePolicy.ConnectPermissionGate.NEED_LOCATION)
                }
            }
            micPermissionDialog = builder.show()
        } catch (error: Throwable) {
            Log.w(TAG, "showMissingLocationPermissionDialog failed", error)
        }
    }

    private fun showMissingHotspotConfigDialog() {
        if (isFinishing || isDestroyed) return
        if (micPermissionDialog?.isShowing == true) return
        try {
            val builder = android.app.AlertDialog.Builder(this)
                .setTitle("缺少热点连接信息")
                .setMessage("当前为手动热点模式但尚未填写完整的热点名称与密码。请开启车机自启热点，或前往连接设置填写热点信息。")
                .setPositiveButton("填写热点信息") { _, _ ->
                    settingsExpandHotspotOnOpen = true
                    settingsOpenHotspotEditorOnOpen = true
                    openSettingsMenu()
                    hongqiSettingsTab = HongqiSettingsTab.CONNECTION
                }
                .setNegativeButton("暂不", null)
            if (Hs5DevicePolicy.isHs5ExclusiveApDevice(this)) {
                builder.setNeutralButton("开启自启热点") { _, _ ->
                    retryHs5LocalApManually()
                }
            }
            micPermissionDialog = builder.show()
        } catch (error: Throwable) {
            Log.w(TAG, "showMissingHotspotConfigDialog failed", error)
        }
    }

    /** 无线连接前检查车机蓝牙开关；若关闭则自动打开并用 300ms 轮询（最长 10 秒）等到 STATE_ON 自动续连，杜绝单次超时卡死。 */
    @Suppress("DEPRECATION")
    private fun ensureBluetoothEnabledForWirelessConnect(fromUserClick: Boolean): Boolean {
        val adapter = runCatching {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
            bm?.adapter ?: android.bluetooth.BluetoothAdapter.getDefaultAdapter()
        }.getOrNull() ?: return true
        if (adapter.isEnabled) {
            btEnablePollRunnable?.let { mainHandler.removeCallbacks(it) }
            btEnablePollRunnable = null
            return true
        }
        val state = runCatching { adapter.state }.getOrDefault(android.bluetooth.BluetoothAdapter.STATE_OFF)
        val turningOn = state == android.bluetooth.BluetoothAdapter.STATE_TURNING_ON
        val enabled = turningOn || runCatching { adapter.enable() }.getOrDefault(false)
        if (enabled) {
            setConnectionStage("正在自动开启车机蓝牙…")
            appendLog("Bluetooth was OFF/TURNING_ON before wireless connect; waiting for STATE_ON")
            btEnablePollRunnable?.let { mainHandler.removeCallbacks(it) }
            val deadlineMs = SystemClock.elapsedRealtime() + 10_000L
            val poll = object : Runnable {
                override fun run() {
                    if (shuttingDown.get() || isFinishing || isDestroyed || menuOpen || mainStreamActive || controller != null) {
                        btEnablePollRunnable = null
                        return
                    }
                    if (adapter.isEnabled) {
                        btEnablePollRunnable = null
                        maybeStartCarPlay()
                        return
                    }
                    if (SystemClock.elapsedRealtime() >= deadlineMs) {
                        btEnablePollRunnable = null
                        connectStarting = false
                        setConnectionStage("车机蓝牙开启超时，请重试连接")
                        return
                    }
                    mainHandler.postDelayed(this, 300L)
                }
            }
            btEnablePollRunnable = poll
            mainHandler.postDelayed(poll, 300L)
            return false
        }
        connectStarting = false
        setConnectionStage("请先开启车机蓝牙")
        if (fromUserClick) {
            val asked = runCatching {
                startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
                true
            }.getOrDefault(false)
            if (!asked) {
                openSystemBluetoothSettings()
            }
        }
        return false
    }

    /** 打开 App 内蓝牙配对弹窗（先检蓝牙权限，拒绝则引导去系统权限页），无需跳转系统设置。 */
    private fun openInAppBluetoothPairing() {
        if (!hasRequiredWirelessPermissions()) {
            openBtPairingAfterPermission = true
            requestWirelessPermissions()
            return
        }
        inAppBtPairingOpen = true
    }

    /** 统一处理指定首选 iPhone：未连主屏直接发起连接；已连主屏切到另一台手机时弹出确认框；仅数据线模式给明确提示。 */
    private fun selectPreferredBluetoothDevice(mac: String, closeMenuIfConnecting: Boolean) {
        if (mac.isNotBlank() && mainStreamActive && !mac.equals(hs5PreferredBtMac, ignoreCase = true) && !shuttingDown.get()) {
            val targetName = bondedIphones.firstOrNull { (_, m) -> m.equals(mac, ignoreCase = true) }?.first ?: mac
            pendingSwitchIphoneTarget = targetName to mac
            return
        }
        applyPreferredBluetoothDevice(mac, closeMenuIfConnecting, forceSwitchActiveSession = false)
    }

    private fun applyPreferredBluetoothDevice(
        mac: String,
        closeMenuIfConnecting: Boolean,
        forceSwitchActiveSession: Boolean,
    ) {
        hs5PreferredBtMac = mac
        Hs5DevicePolicy.savePreferredBtMac(this, mac)
        CarPlayController.clearWirelessHandshakeCooldown(mac)
        refreshDeviceInventory()
        if (mac.isBlank() || shuttingDown.get()) return
        if (!wirelessEnabled) {
            Toast.makeText(
                this,
                "已设为首选无线 iPhone，切回「自动连接」或「仅无线」后生效",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        if (mainStreamActive && !forceSwitchActiveSession) {
            return
        }
        if (closeMenuIfConnecting && menuOpen) {
            closeSettingsMenu()
        }
        userCancelledConnect = false
        Hs5SessionState.setUserStopped(false)
        reconnectExhausted = false
        userLeftReconnectToHome = false
        reconnectAttempts = 0
        reconnectAttemptCount = 0
        userInitiatedConnect = true
        if (ensureConnectPermissionsReady(fromUserClick = true)) {
            if (handshakeResetInProgress) {
                startAfterHandshakeReset = true
            } else if (controller == null) {
                maybeStartCarPlay()
            } else {
                restartCarPlay("Switched preferred phone")
            }
        }
    }

    private fun openAppPermissionSettings(
        gate: HostLifecyclePolicy.ConnectPermissionGate = HostLifecyclePolicy.ConnectPermissionGate.NEED_MICROPHONE,
    ) {
        awaitingMicPermissionFromSettings = true
        settingsPermissionReturnGate = gate
        val launched = runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrElse {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true
            }.getOrDefault(false)
        }
        if (!launched) {
            awaitingMicPermissionFromSettings = false
            settingsPermissionReturnGate = null
            val permName = when (gate) {
                HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS -> "蓝牙/附近设备"
                HostLifecyclePolicy.ConnectPermissionGate.NEED_LOCATION -> "定位"
                else -> "麦克风"
            }
            Toast.makeText(this, "无法打开系统应用权限页，请在车机设置→应用管理中为红旗车联开启${permName}权限", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestStartupPrerequisites() {
        microphoneAvailable = hasMicrophonePermission()
        if (!microphoneAvailable && !allowConnectWithoutMicrophoneThisSession) {
            if (!HongqiSplashOverlay.isShowing() && !micPromptDismissedUntilUserConnect) {
                requestMicrophonePermissionForConnect()
            }
            return
        }
        if (locationReportingEnabled && !locationPermissionAvailable) {
            requestLocationPermission()
            return
        }
        if (vehicleDataConfig.isEnabled(VehicleDataFeature.WHEEL_SPEED) && !vehicleSpeedPermissionAttempted &&
            canRequestVehicleSpeedPermission() && checkSelfPermission("android.car.permission.CAR_SPEED") != PackageManager.PERMISSION_GRANTED) {
            requestVehicleSpeedPermission()
            return
        }
        if (wirelessEnabled) {
            requestWirelessPermissions()
        } else {
            requestVpnConsent()
        }
    }

    private fun requestLocationPermission() {
        if (locationPermissionAvailable || awaitingLocationPermission) return
        awaitingLocationPermission = true
        locationPermission.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
    }

    private fun hasFineLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestVpnConsent() {
        val consent = CarPlayVpnService.prepare(this)
        if (consent == null) {
            vpnReady = true
            maybeStartCarPlay()
        } else {
            awaitingVpnConsent = true
            try {
                vpnConsent.launch(consent)
            } catch (error: ActivityNotFoundException) {
                // 参照实现 P():1346-1349：固件缺少 com.android.vpndialogs，不崩，提示 adb 授权并弹 Toast
                awaitingVpnConsent = false
                appendLog("VPN 授权窗口不可用：adb shell appops set ${packageName} ACTIVATE_VPN allow")
                Toast.makeText(
                    this,
                    HostLifecyclePolicy.vpnConsentFailureToast(HostLifecyclePolicy.VpnConsentFailure.MISSING_DIALOG),
                    Toast.LENGTH_LONG,
                ).show()
            } catch (error: SecurityException) {
                // 参照实现 P():1350-1353：授权框启动被拒
                awaitingVpnConsent = false
                appendLog("VPN 授权框启动被拒绝: ${error.message}")
                Toast.makeText(
                    this,
                    HostLifecyclePolicy.vpnConsentFailureToast(HostLifecyclePolicy.VpnConsentFailure.LAUNCH_REJECTED),
                    Toast.LENGTH_LONG,
                ).show()
            } catch (error: Exception) {
                // v2 自有兜底：其余异常不崩，提示 adb 授权
                awaitingVpnConsent = false
                appendLog("VPN 授权窗口不可用：adb shell appops set ${packageName} ACTIVATE_VPN allow")
            }
        }
    }

    private fun requestWirelessPermissions() {
        val permissions = requiredWirelessPermissions()
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            wirelessPermissionsReady = true
            updateHotspotStatusBlock()
            if (wirelessPermissionsReady && !menuOpen && (!userInitiatedConnect || ensureConnectPermissionsReady(fromUserClick = true))) {
                maybeStartCarPlay()
            }
            return
        }
        wirelessPermissionsReady = false
        updateHotspotStatusBlock()
        awaitingWirelessPermissions = true
        wirelessPermissions.launch(permissions.toTypedArray())
    }

    private fun hasRequiredWirelessPermissions(): Boolean =
        requiredWirelessPermissions().all {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }

    private fun requiredWirelessPermissions(): List<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.NEARBY_WIFI_DEVICES,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> listOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
        else -> listOf(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
    }

    override fun onResume() {
        super.onResume()
        // 参照实现 onResume:3458-3466：引导面板点了「去开启」后回到前台，提示悬浮窗授权结果
        if (overlayPermissionRequested) {
            overlayPermissionRequested = false
            val overlayGranted = Settings.canDrawOverlays(this)
            appendLog(
                if (overlayGranted) {
                    "Overlay permission granted; CarPlay UI can be raised to front after boot"
                } else {
                    "Overlay permission still missing; boot auto-start will not raise the UI"
                },
            )
            Toast.makeText(
                this,
                HostLifecyclePolicy.overlayRequestResultToast(overlayGranted),
                Toast.LENGTH_LONG,
            ).show()
        }
        com.carup.car.panel.CarUpReturnBall.onForeground(this)
        Hs5VehicleLifecycleGuard.onHostResume(this)
        if (SCREEN_TYPE_MAIN in activeScreenStreamTypes && Hs5SessionState.isSessionActive()) {
            runCatching { com.carup.car.cluster.HqViewFocusHold.ensureHeld(applicationContext) }
        }
        hs5UltraSessionActive = UltraClusterGate.isSessionUltra()
        hs5UltraNegotiatedRounds = UltraClusterGate.negotiatedRounds(this)
        hs5AutoNightMode = getSharedPreferences(Hs5DevicePolicy.PREFS_DIPLAY, MODE_PRIVATE)
            .getBoolean(HongqiHomePage.KEY_AUTO_NIGHT, false)
        usbAutoConfirmEnabled = isUsbAutoConfirmEnabled()
        refreshDeviceInventory()
        applyResolvedAppearance()
        CarPlayBackgroundSession.snapshot()?.sink?.setAudioFocusEnabled(audioFocusEnabled)
        val previousMic = microphoneAvailable
        val micGranted = hasMicrophonePermission()
        homeMicPermissionGranted = micGranted
        homeOverlayPermissionGranted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)
        if (micGranted) {
            microphoneAvailable = true
            microphonePermissionResolved = true
            allowConnectWithoutMicrophoneThisSession = false
            micPromptDismissedUntilUserConnect = false
            micPermissionDialog?.dismiss()
            micPermissionDialog = null
        } else {
            microphoneAvailable = false
            if (!allowConnectWithoutMicrophoneThisSession) {
                microphonePermissionResolved = false
            }
        }
        val returnedFromMicSettings = awaitingMicPermissionFromSettings
        val returnedGate = settingsPermissionReturnGate
        var returnedGateGranted = false
        if (returnedFromMicSettings) {
            awaitingMicPermissionFromSettings = false
            settingsPermissionReturnGate = null
            val wirelessReadyNow = !wirelessEnabled || hasRequiredWirelessPermissions()
            val vpnReadyNow = wirelessEnabled || vpnReady || CarPlayVpnService.prepare(this) == null
            val locReadyNow = !locationReportingEnabled || hasFineLocationPermission()
            returnedGateGranted = when (returnedGate) {
                HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS -> wirelessReadyNow
                HostLifecyclePolicy.ConnectPermissionGate.NEED_LOCATION -> locReadyNow
                HostLifecyclePolicy.ConnectPermissionGate.NEED_VPN -> vpnReadyNow
                else -> micGranted
            }
            val allReadyNow = HostLifecyclePolicy.canAutoConnect(
                microphoneGranted = micGranted,
                wirelessEnabled = wirelessEnabled,
                wirelessPermissionsGranted = wirelessReadyNow,
                vpnReady = vpnReadyNow,
                locationReportingEnabled = locationReportingEnabled,
                locationGranted = hasFineLocationPermission(),
            )
            if (allReadyNow) {
                appendLog("Required permissions granted via system settings")
                Toast.makeText(this, "权限已开启，正在继续连接 CarPlay", Toast.LENGTH_SHORT).show()
                userInitiatedConnect = true
                userCancelledConnect = false
            } else if (!returnedGateGranted) {
                if (returnedGate == HostLifecyclePolicy.ConnectPermissionGate.NEED_MICROPHONE || returnedGate == null) {
                    micPromptDismissedUntilUserConnect = true
                }
                val permName = when (returnedGate) {
                    HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS -> "蓝牙与附近设备"
                    HostLifecyclePolicy.ConnectPermissionGate.NEED_LOCATION -> "定位"
                    else -> "麦克风"
                }
                Toast.makeText(this, "仍未开启${permName}权限，点击连接可重新授权", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "当前权限已开启，继续完成剩余授权…", Toast.LENGTH_SHORT).show()
            }
        }
        val restartForMicGrant = HostLifecyclePolicy.shouldRestartSessionAfterMicrophoneGrant(
            previousMicrophoneGranted = previousMic,
            currentMicrophoneGranted = micGranted,
            hasActiveController = controller != null && !menuOpen && !handshakeResetInProgress,
        )
        locationPermissionAvailable = hasFineLocationPermission()
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
        if (!wirelessEnabled && !vpnReady) {
            vpnReady = CarPlayVpnService.prepare(this) == null
        }
        // 开屏动画播放期间不启动重初始化，避免和动画抢主线程（动画结束后再自动连接）。
        // 2026-12-23 曾改成 onResume 直接启动，依据是「连接都在后台线程」——实测不成立：startCarPlay
        // 在主线程建媒体引擎/MediaSession/控制器并触发首页整页重组，首帧后主线程连续忙约 1s，
        // 开屏动画定格 0.3s + 0.25s、落位段只画出 7 帧。保留的提速是候选设备排序（上次成功优先）。
        if (restartForMicGrant) {
            appendLog("Microphone permission granted while session running; restarting CarPlay to restore car audio & Siri")
            restartCarPlay("Microphone permission granted")
        } else if (HongqiSplashOverlay.isShowing()) {
            // 开屏期间首页 content 为 GONE，先延迟探一次稳定横屏窗口尺寸并在后台线程并行建链；
            // 若权限未就绪或尺寸未稳定，仍由开屏结束后的兜底回调接管。
            scheduleEarlySplashConnect(attempt = 0)
            HongqiSplashOverlay.runAfterSplash {
                if (!isFinishing && !isDestroyed) maybeStartCarPlay()
            }
        } else if (returnedFromMicSettings && returnedGateGranted) {
            if (ensureConnectPermissionsReady(fromUserClick = true)) {
                maybeStartCarPlay()
            }
        } else {
            maybeStartCarPlay()
        }
        applyFullscreenMode()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreenMode()
            if (mainStreamActive) {
                com.carup.car.cluster.HqViewFocusHold.ensureHeld(this)
            }
        } else {
            threeFingerDetector.reset()
            resetHostGestures()
        }
    }

    override fun onStop() {
        Hs5VehicleLifecycleGuard.onHostStop(this)
        threeFingerDetector.reset()
        resetHostGestures()
        stopMicrophoneGainTest()
        if (menuOpen) {
            runCatching {
                persistMenuSettings()
                VehicleProfileRepository(this).save(VehicleProfileRepository.Selection(vehicleProfileJson, vehicleProfileSource))
            }
        }
        // The controller, USB/iAP2 link, and VPN attachment intentionally outlive the UI.
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Only reached for language changes if `locale` is ever added to configChanges;
        // otherwise the system recreates the activity and onCreate reloads the strings.
        I18n.refresh(this)
        applyResolvedAppearance(newConfig.uiMode)
        applyFullscreenMode()
        mainFrame?.post {
            val frame = mainFrame ?: return@post
            scheduleDisplaySize(frame.width, frame.height)
        }
    }

    private fun resolveEffectiveWireless(mode: String): Boolean = when (mode.uppercase(Locale.ROOT)) {
        Hs5DevicePolicy.TRANSPORT_WIRED -> false
        Hs5DevicePolicy.TRANSPORT_WIRELESS -> true
        else -> !hasUsbHost || Hs5DevicePolicy.detectUsbIphone(this) == null
    }

    private fun readSystemNightModeOverride(): Boolean? {
        val sysMode = runCatching {
            Settings.System.getInt(contentResolver, "ui_night_mode", -1)
        }.getOrDefault(-1)
        // 参照实现 yz case 8 只认 1（日）/ 2（夜），其余值不覆盖，交给配置回调路径
        return HostNightModePolicy.systemNightOverride(sysMode)
    }

    private fun scheduleDayNightRefresh(uiMode: Int = resources.configuration.uiMode) {
        mainHandler.removeCallbacks(dayNightDebounceRunnable)
        mainHandler.postDelayed(dayNightDebounceRunnable, DAY_NIGHT_DEBOUNCE_MILLIS)
    }

    private fun startDayNightMonitoring() {
        if (dayNightMonitoringStarted) return
        dayNightMonitoringStarted = true
        runCatching { application?.registerComponentCallbacks(appConfigCallbacks) }
        runCatching {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor("ui_night_mode"),
                false,
                uiNightModeObserver,
            )
        }
        mainHandler.removeCallbacks(dayNightPollRunnable)
        mainHandler.postDelayed(dayNightPollRunnable, DAY_NIGHT_POLL_INTERVAL_MILLIS)
    }

    private fun stopDayNightMonitoring() {
        if (!dayNightMonitoringStarted) return
        dayNightMonitoringStarted = false
        mainHandler.removeCallbacks(dayNightDebounceRunnable)
        mainHandler.removeCallbacks(dayNightPollRunnable)
        runCatching { application?.unregisterComponentCallbacks(appConfigCallbacks) }
        runCatching { contentResolver.unregisterContentObserver(uiNightModeObserver) }
    }

    private fun applyResolvedAppearance(uiMode: Int = resources.configuration.uiMode) {
        if (hs5AutoNightMode) {
            HongqiHomePage.applyScheduledNightModeIfEnabled(this)
            hs5AppearanceMode = Hs5DevicePolicy.readAppearanceMode(this)
        }
        val nextDark = when (hs5AppearanceMode.lowercase(Locale.ROOT)) {
            "dark" -> true
            "light" -> false
            "system" -> readSystemNightModeOverride() ?: Hs5VehicleLifecycleGuard.resolveDarkMode(this)
            else -> readSystemNightModeOverride() ?: Hs5VehicleLifecycleGuard.resolveDarkMode(this)
        }
        if (nextDark != darkMode) {
            darkMode = nextDark
            // 只有日夜真的变了才在发成后微触地图（参照实现 m(src, z)：h3 != z 才置 o3）
            syncAirPlayDarkMode(nudgeMap = true)
            styleClusterPreviewControls()
        }
    }

    private val inventoryExecutor: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "carup-inventory").apply { isDaemon = true }
        }
    private val inventoryGeneration = java.util.concurrent.atomic.AtomicInteger(0)

    /** USB/BT 查询（bondedDevices/alias 是 binder 调用）放后台线程，避免点击/onResume 卡主线程。 */
    private fun refreshDeviceInventory() {
        val app = applicationContext
        val hasUsb = hasUsbHost
        val preferredMac = hs5PreferredBtMac
        val gen = inventoryGeneration.incrementAndGet()
        runCatching {
            inventoryExecutor.execute {
                val usbName = if (hasUsb) {
                    Hs5DevicePolicy.detectUsbIphone(app)?.let { Hs5DevicePolicy.formatUsbIphoneName(it) }
                } else null
                val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
                val btOn = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
                val paired = runCatching {
                    adapter?.bondedDevices
                        ?.filter { dev ->
                            dev.bluetoothClass?.deviceClass == BluetoothClass.Device.PHONE_SMART ||
                                com.shilapi.xcertplay.ui.settings.InAppBluetoothPairingLogic.hasAppleUuid(
                                    runCatching { dev.uuids?.map { it.uuid.toString() }.orEmpty() }.getOrDefault(emptyList()),
                                )
                        }
                        ?.map { dev ->
                            val displayName = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                runCatching { dev.alias }.getOrNull()
                            } else {
                                null
                            })?.takeIf { it.isNotBlank() }
                                ?: dev.name?.takeIf { it.isNotBlank() }
                                ?: dev.address
                            displayName to dev.address
                        }
                        ?.sortedByDescending { (_, mac) ->
                            preferredMac.isNotEmpty() && mac.equals(preferredMac, ignoreCase = true)
                        }
                        .orEmpty()
                }.getOrDefault(emptyList())
                mainHandler.post {
                    if (isDestroyed || gen != inventoryGeneration.get()) return@post
                    homeBluetoothEnabled = btOn
                    detectedUsbIphoneName = usbName
                    if (btOn || paired.isNotEmpty()) {
                        bondedIphones = paired
                    }
                }
            }
        }
    }

    /**
     * 取消缺位计时（参照实现 ay.b 的「USB 上有 Apple 设备」分支：g = null、removeCallbacks）。
     * 重枚举宽限不再跟着清——参照实现只在正在计时中、或宽限已过期时才清 h（ay.java:73-81）。
     */
    private fun cancelUsbDetachGrace() {
        usbDetachDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        usbDetachDebounceRunnable = null
        usbDetachPollRunnable?.let { mainHandler.removeCallbacks(it) }
        usbDetachPollRunnable = null
        usbReEnumGraceUntilMs = UsbAutoSwitchPolicy.graceAfterReconnected(
            usbDetachAtMs, usbReEnumGraceUntilMs, android.os.SystemClock.elapsedRealtime(),
        )
        usbDetachAtMs = 0L
        usbDetachFireAtMs = 0L
    }

    /** 缺位计时与重枚举宽限一起清零（参照实现到点切换 ay.java:108 的 g = null、h = 0；zx.close() 注销时同）。 */
    private fun clearUsbDetachState() {
        cancelUsbDetachGrace()
        usbReEnumGraceUntilMs = 0L
    }

    private fun finalizeUsbDetachSwitch() {
        clearUsbDetachState()
        refreshDeviceInventory()
        // 参照实现 CarPlayHostActivity.H(z)：自动切换无"主画面活跃"门槛（只在菜单/关机/重连中/电源挂起时跳过）
        if (hs5TransportMode.equals(Hs5DevicePolicy.TRANSPORT_AUTO, ignoreCase = true) &&
            !menuOpen && !shuttingDown.get() &&
            !handshakeResetInProgress && !Hs5VehicleLifecycleGuard.isPowerSuspended()
        ) {
            val wantWireless = resolveEffectiveWireless(hs5TransportMode)
            if (wantWireless && !wirelessEnabled) {
                switchTransportRuntime(
                    wantWireless = true,
                    reason = "USB iPhone detached",
                )
            }
        }
    }

    // USB can arrive through either the foreground intent or the registered receiver.
    private fun handleUsbIphoneAttached() {
        if (!hasUsbHost || Hs5DevicePolicy.detectUsbIphone(this) == null) return
        cancelUsbDetachGrace()
        val action = ZeroConfigConnectionPolicy.usbAttachAction(
            modeAllowsWired = hs5TransportMode.equals(Hs5DevicePolicy.TRANSPORT_AUTO, true) ||
                hs5TransportMode.equals(Hs5DevicePolicy.TRANSPORT_WIRED, true),
            blocked = menuOpen || shuttingDown.get() || handshakeResetInProgress ||
                Hs5VehicleLifecycleGuard.isPowerSuspended(),
            wireless = wirelessEnabled,
            hasController = controller != null,
            retryPending = reconnectScheduled,
        )
        if (action == ZeroConfigConnectionPolicy.UsbAction.IGNORE) return
        reconnectExhausted = false
        userCancelledConnect = false
        userInitiatedConnect = true
        Hs5SessionState.setUserStopped(false)
        when (action) {
            ZeroConfigConnectionPolicy.UsbAction.SWITCH -> switchTransportRuntime(false, "USB iPhone attached")
            ZeroConfigConnectionPolicy.UsbAction.START -> maybeStartCarPlay()
            ZeroConfigConnectionPolicy.UsbAction.RETRY -> restartCarPlay("USB iPhone attached")
            ZeroConfigConnectionPolicy.UsbAction.IGNORE -> Unit
        }
    }

    private val usbDeviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action != UsbManager.ACTION_USB_DEVICE_ATTACHED &&
                action != UsbManager.ACTION_USB_DEVICE_DETACHED
            ) {
                return
            }
            refreshDeviceInventory()
            if (action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
                handleUsbIphoneAttached()
                return
            }
            if (menuOpen || shuttingDown.get() || handshakeResetInProgress ||
                Hs5VehicleLifecycleGuard.isPowerSuspended()
            ) {
                return
            }
            startUsbDetachGrace()
        }
    }

    /** 收到 DETACHED、或 1 秒轮询发现 iPhone 缺位后的入口：自动模式且该走无线、当前却是有线，才开始缺位计时。 */
    private fun startUsbDetachGrace() {
        if (!hs5TransportMode.equals(Hs5DevicePolicy.TRANSPORT_AUTO, ignoreCase = true)) return
        if (!resolveEffectiveWireless(hs5TransportMode) || wirelessEnabled) return
        scheduleUsbDetachSwitch()
    }

    /**
     * 参照实现 ay.b 的缺位计时：g = 首次缺位时刻，已在计时中不重置，
     * 任何设备的 DETACHED 都不会让计时重新从零算；切换判定排在 max(g + 2500, h)。
     * h 是重枚举宽限，只由状态回调延长（createStatusReporter），到点切换或宿主销毁时清零。只在界面线程调用。
     */
    private fun scheduleUsbDetachSwitch() {
        usbDetachDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        usbDetachPollRunnable?.let { mainHandler.removeCallbacks(it) }
        val now = android.os.SystemClock.elapsedRealtime()
        usbDetachAtMs = UsbAutoSwitchPolicy.firstMissingAt(usbDetachAtMs, now)
        val fireAt = UsbAutoSwitchPolicy.fireAt(usbDetachAtMs, usbReEnumGraceUntilMs)
        usbDetachFireAtMs = fireAt
        val poll = object : Runnable {
            override fun run() {
                if (shuttingDown.get()) {
                    clearUsbDetachState()
                    return
                }
                refreshDeviceInventory()
                if (Hs5DevicePolicy.detectUsbIphone(this@CarPlayHostActivity) != null) {
                    cancelUsbDetachGrace()
                    return
                }
                if (android.os.SystemClock.elapsedRealtime() < usbDetachFireAtMs) {
                    mainHandler.postDelayed(this, 1_000L)
                }
            }
        }
        val debounce = Runnable {
            if (shuttingDown.get()) return@Runnable
            refreshDeviceInventory()
            if (Hs5DevicePolicy.detectUsbIphone(this@CarPlayHostActivity) != null) {
                cancelUsbDetachGrace()
                return@Runnable
            }
            if (!UsbAutoSwitchPolicy.isDue(usbDetachAtMs, usbReEnumGraceUntilMs, android.os.SystemClock.elapsedRealtime())) {
                // 宽限在计时期间被状态回调延长：还没到新的判定时刻，重排
                scheduleUsbDetachSwitch()
                return@Runnable
            }
            finalizeUsbDetachSwitch()
        }
        usbDetachPollRunnable = poll
        usbDetachDebounceRunnable = debounce
        mainHandler.postDelayed(poll, 1_000L)
        mainHandler.postDelayed(debounce, (fireAt - now).coerceAtLeast(0L))
    }

    /**
     * 参照实现 yx 注册 USB 后的 1000ms 轮询（t9 case 1）：每次都重新判断 Apple 设备在不在位，广播漏报时 1 秒内自愈。
     * 改前轮询只刷新清单，缺位计时只能靠 DETACHED 广播启动；插回的取消已有两条路径（ATTACHED 广播、计时中的每秒复查），
     * 这里只补「漏报的拔出」：自动模式、当前走有线、还没在计时中才查一次 USB，其余情况不查询。
     */
    private fun evaluateUsbAutoSwitch() {
        if (!UsbAutoSwitchPolicy.shouldStartDetachTimer(
                autoTransport = hs5TransportMode.equals(Hs5DevicePolicy.TRANSPORT_AUTO, ignoreCase = true),
                wirelessActive = wirelessEnabled,
                timerRunning = usbDetachAtMs > 0L,
            )
        ) {
            return
        }
        if (shuttingDown.get() || !hasUsbHost) return
        if (Hs5DevicePolicy.detectUsbIphone(this) == null) startUsbDetachGrace()
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    // 参照实现 yx.a()（yx.java:14-56）+ t9 case 1：不论 USB 广播注册成败，宿主在位时常驻每 1000ms 刷新一次
    // USB 设备清单兜底（车机广播漏报或被节流时 1 秒内自愈）；宿主销毁时随 unregisterUsbDeviceReceiver() 停掉。
    private val usbInventoryPollRunnable = object : Runnable {
        override fun run() {
            if (!HostLifecyclePolicy.usbInventoryPollContinues(isDestroyed)) return
            refreshDeviceInventory()
            // 参照实现 t9 case 1——轮询不只刷新清单，还要重估有线 / 无线自动切换
            evaluateUsbAutoSwitch()
            mainHandler.postDelayed(this, HostLifecyclePolicy.USB_INVENTORY_POLL_MS)
        }
    }

    private fun registerUsbDeviceReceiver() {
        if (usbReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                // 参照实现 rp1.e()：USB ATTACHED/DETACHED 用 RECEIVER_EXPORTED（与 IphoneUsbHost 同）
                registerReceiver(usbDeviceReceiver, filter, RECEIVER_EXPORTED)
            } else {
                registerReceiver(usbDeviceReceiver, filter)
            }
            usbReceiverRegistered = true
        }
        // 常驻清单轮询：参照实现不看广播注册成败，这里一样（注册失败时更需要轮询兜底）
        mainHandler.removeCallbacks(usbInventoryPollRunnable)
        mainHandler.postDelayed(usbInventoryPollRunnable, HostLifecyclePolicy.USB_INVENTORY_POLL_MS)
    }

    private fun unregisterUsbDeviceReceiver() {
        mainHandler.removeCallbacks(usbInventoryPollRunnable)
        // 参照实现 zx.close()——最后一个监听者离开时清 g / h、取消切换判定与轮询
        clearUsbDetachState()
        if (!usbReceiverRegistered) return
        usbReceiverRegistered = false
        runCatching { unregisterReceiver(usbDeviceReceiver) }
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerBluetoothEventReceiver() {
        if (btEventReceiverRegistered) return
        // 参照实现 CarPlayHostActivity（字节码 11284-11292）：仅 ACL_CONNECTED + ACL_DISCONNECTED
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(bluetoothEventReceiver, filter, RECEIVER_EXPORTED)
            } else {
                registerReceiver(bluetoothEventReceiver, filter)
            }
            btEventReceiverRegistered = true
        }
    }

    private fun unregisterBluetoothEventReceiver() {
        if (!btEventReceiverRegistered) return
        btEventReceiverRegistered = false
        runCatching { unregisterReceiver(bluetoothEventReceiver) }
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerManagedHotspotStateReceiver() {
        if (hotspotStateReceiverRegistered) return
        val filter = IntentFilter(com.carup.car.wireless.CarUpManagedHotspotProvider.ACTION_HOTSPOT_STATE_CHANGED)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(managedHotspotStateReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(managedHotspotStateReceiver, filter)
            }
            hotspotStateReceiverRegistered = true
        }
    }

    private fun unregisterManagedHotspotStateReceiver() {
        if (!hotspotStateReceiverRegistered) return
        hotspotStateReceiverRegistered = false
        runCatching { unregisterReceiver(managedHotspotStateReceiver) }
    }

    private fun switchTransportRuntime(wantWireless: Boolean, reason: String) {
        wirelessEnabled = wantWireless
        AirPlayPersistence.saveWirelessEnabled(this, wantWireless)
        if (wantWireless) {
            wirelessPermissionsReady = hasRequiredWirelessPermissions()
            if (controller != null) {
                restartCarPlay(reason)
            } else if (!wirelessPermissionsReady) {
                requestWirelessPermissions()
            } else {
                maybeStartCarPlay()
            }
        } else {
            val consent = CarPlayVpnService.prepare(this)
            if (consent == null) {
                vpnReady = true
                if (controller != null) restartCarPlay(reason) else maybeStartCarPlay()
            } else if (Hs5DevicePolicy.isHs5ExclusiveApDevice(this)) {
                GuestSoftApLauncher.grantHs5VpnConsentAsync(applicationContext) {
                    runOnUiThread {
                        vpnReady = CarPlayVpnService.prepare(this) == null
                        if (vpnReady) {
                            if (controller != null) restartCarPlay(reason) else maybeStartCarPlay()
                        } else {
                            requestVpnConsent()
                        }
                    }
                }
            } else {
                requestVpnConsent()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Hs5VehicleLifecycleGuard.scheduleBootGraceIfNeeded(this)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            refreshDeviceInventory()
            handleUsbIphoneAttached()
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        refreshDisplaySizeAfterLayout()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        return when (threeFingerDetector.onDispatchTouchEvent(ev)) {
            CarPlayThreeFingerDetector.DispatchResult.PASSTHROUGH -> super.dispatchTouchEvent(ev)
            CarPlayThreeFingerDetector.DispatchResult.CANCEL_CHILDREN_AND_CONSUME -> {
                appendLog("Three-finger swipe tracking started")
                resetHostGestures()
                val cancel = MotionEvent.obtain(ev)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                true
            }
            CarPlayThreeFingerDetector.DispatchResult.CONSUMED -> true
        }
    }

    private fun onThreeFingerSwipeDown() {
        if (safeAreaEditorActive) return
        if (menuOpen) {
            closeSettingsMenu()
        } else {
            appendLog("Three-finger swipe down: opening settings")
            openSettingsMenu()
        }
    }

    private fun onThreeFingerSwipeUp() {
        if (safeAreaEditorActive) return
        if (menuOpen) {
            closeSettingsMenu()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (FawClusterKeyController.shouldSuppressSecondaryKey(event)) {
            return true
        }
        // 参照实现 x10.a：所有来源（Activity / HVCtrlService / 广播）共用同一去重环；
        // Activity 路径也要记录，避免同一物理键再从 HVCtrlService/广播来一遍时被二次处理。
        if (event.repeatCount == 0 &&
            FawClusterKeyController.recordKeyDedup(
                event.keyCode, event.action, event.downTime, event.eventTime, SystemClock.uptimeMillis(),
            )
        ) {
            return true
        }
        val activeController = controller
        val ready = mainStreamActive && !menuOpen && !safeAreaEditorActive && activeController != null
        // 参照实现 l00（字节码 2801-2900）的 NEXT / PREV 去抖。画面未就绪或被取消的
        // 按下记下 downTime；抬起时记下的值对不上同一次按下就吞掉，不带记录的孤立抬起不会切歌。
        if (event.repeatCount == 0 && HostKeyPolicy.isTrackKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (HostKeyPolicy.rememberTrackDown(ready, event.isCanceled)) {
                    mediaPressDownTimes[event.keyCode] = event.downTime
                } else {
                    mediaPressDownTimes.remove(event.keyCode)
                }
            } else if (ready &&
                HostKeyPolicy.isOrphanTrackUp(mediaPressDownTimes.remove(event.keyCode), event.downTime)
            ) {
                appendLog("Ignoring media key up without its own press code=${event.keyCode}")
                return true
            }
        }
        if (ready) {
            val handled = handleCarPlayHardwareKey(activeController, event)
            if (handled) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** 参照实现 L3 —— 画面未就绪或被取消的 NEXT / PREV 按下所记的 downTime，只在主线程读写。 */
    private val mediaPressDownTimes = HashMap<Int, Long>()

    private fun handleCarPlayHardwareKey(
        activeController: CarPlayController,
        event: KeyEvent,
    ): Boolean {
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return false
        }
        // 参照实现 l00（字节码 2913-2930）被取消的事件，属于宿主处理的键就吞掉。
        if (event.isCanceled) {
            return event.keyCode in HostKeyPolicy.HANDLED_KEYS
        }
        val code = event.keyCode
        val up = action == KeyEvent.ACTION_UP
        return when (code) {
            // 参照实现媒体键集合 mz.a 没有 KEYCODE_MEDIA_STOP，入口移除后交回系统。
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            -> {
                if (event.repeatCount != 0) return true
                if (up) activeController.sendMediaKey(code)
                true
            }
            231, // KeyEvent.KEYCODE_VOICE_ASSIST
            219, // KeyEvent.KEYCODE_ASSIST
            -> {
                if (event.repeatCount != 0) return true
                // 参照实现 l00（字节码 3525-3552）只在抬起时发一次，
                // i4.java:109-114 连发 siriAction 2 与 3；按下只吞。
                HostKeyPolicy.siriSequence(up)?.forEach { activeController.requestSiri(it) }
                true
            }
            KeyEvent.KEYCODE_CALL,
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_ENDCALL,
            -> {
                if (event.repeatCount != 0) return true
                // 参照实现 l00（字节码 2947-3162）只在抬起且未被取消时发报文，按下只吞。
                // 振铃：长按 >= 600ms 发 3、短按发 1；去电 / 通话中 / 保持发 3；空闲发 1；ENDCALL 恒发 3。
                // 通话态取自 iAP2 通话状态桥（与 hs5 方控同一来源），桥不可用时按空闲处理。
                val callState = runCatching { FawHudCallBridge.primaryCallState() }.getOrDefault(0)
                HostKeyPolicy.phoneAction(code, up, event.isCanceled, callState, event.eventTime - event.downTime)
                    ?.let { activeController.sendTelephony(it) }
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (up) activeController.sendKnob(AirPlayKnobState(y = -1))
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (up) activeController.sendKnob(AirPlayKnobState(y = 1))
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (up) activeController.sendKnob(AirPlayKnobState(x = -1))
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (up) activeController.sendKnob(AirPlayKnobState(x = 1))
                true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (event.repeatCount == 0 && up) activeController.sendKnob(AirPlayKnobState(back = true))
                true
            }
            KeyEvent.KEYCODE_HOME -> {
                if (event.repeatCount == 0 && up) activeController.sendKnob(AirPlayKnobState(home = true))
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            -> {
                if (event.repeatCount != 0) return true
                // 参照实现 l00（字节码 3578-3622）只在抬起时连发 U(true)、U(false)。
                HostKeyPolicy.selectSequence(up)?.forEach { activeController.sendKnobSelect(it) }
                true
            }
            else -> false
        }
    }

    override fun onDestroy() {
        // 参照实现 CarPlayHostActivity.onDestroy（:3301-3410）只做释放：关 USB 订阅、注销接收器、移除回调、
        // 解绑 surface、停各桥，不关 AirPlay 会话与 USB 链路。系统返回键 finish 后会话由进程级
        // CarPlayBackgroundSession 继续持有，下次进页面由 adoptBackgroundSession() 接管（参照实现 k()）；
        // 拆会话只由「退出应用」exitApplication() 负责（那时 shuttingDown 已置位，会话在上一步已拆）。
        if (isFinishing && HostLifecyclePolicy.keepSessionOnHostDestroyed(shuttingDown.get())) {
            // 参照实现 :3354-3362「界面正在关闭」：无线 且 bt_auto_toggle_v1 且 非电源挂起 → 恢复蓝牙
            Hs5VehicleLifecycleGuard.onHostFinishing(this, wirelessEnabled)
        }
        micPermissionDialog?.dismiss()
        micPermissionDialog = null
        mainHandler.removeCallbacks(usbInventoryPollRunnable)
        mainHandler.removeCallbacks(a11yPollRunnable)
        threeFingerDetector.reset()
        resetHostGestures()
        stopDayNightMonitoring()
        cancelMultiIphoneFallback()
        updateKeepScreenOn(false)
        unregisterUsbDeviceReceiver()
        unregisterBluetoothEventReceiver()
        unregisterManagedHotspotStateReceiver()
        mainHandler.removeCallbacks(btWakeupRunnable)
        cancelUsbDetachGrace()
        Hs5SessionState.setHostCallbacks(null)
        Hs5LocalApCoordinator.setApReadyListener(null)
        runCatching { UltraEapBridge.setRuntimeFailureListener(null) }
        Hs5VehicleLifecycleGuard.detach(this)
        FawClusterKeyController.stopForCarPlay()
        FawHudCallBridge.stop()
        stopHs5Phase4Bridges()
        // 参照实现 MainActivity.onDestroy（MainActivity.java:734-736）与进程启动（IntegrityApplication:41）只在 isFinishing 时
        // 复位两个实验开关（D0.d）；页面因配置变化销毁重建时不动——显示尺寸切换就会触发重建，改前会把刚打开的开关关掉。
        if (isFinishing) {
            runCatching {
                val autoMapOn = applicationContext
                    .getSharedPreferences(AutoNaviLinkService.PREFS, Context.MODE_PRIVATE)
                    .getBoolean(AutoNaviLinkService.KEY_ENABLED, false)
                if (autoMapOn) {
                    AutoNaviLinkService.setEnabled(applicationContext, false)
                } else {
                    applicationContext
                        .getSharedPreferences(AutoNaviLinkService.PREFS, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(AutoNaviLinkService.KEY_ENABLED, false)
                        .apply()
                    stopService(Intent(applicationContext, AutoNaviLinkService::class.java))
                }
            }
            // 实验服务退出重置：只读服务关闭并停服务（automap 在上方已处理）
            runCatching {
                com.carup.car.cluster.VehicleReadOnlyService.setEnabled(applicationContext, false)
            }
        }
        runCatching { AmbientRhythmController.get().shutdown() }
        stopVehicleDiagnostics()
        CarPlayBackgroundSession.audioFocus(this).release(this)
        stopMicrophoneGainTest()
        mainHandler.removeCallbacks(applyDisplaySize)
        mainHandler.removeCallbacks(reapplyImmersiveRunnable)
        nightModeNudgeRunnable?.let { mainHandler.removeCallbacks(it) }
        nightModeNudgeRunnable = null
        btEnablePollRunnable?.let { mainHandler.removeCallbacks(it) }
        btEnablePollRunnable = null
        clusterPreviewSurface?.let { detachSurface(SCREEN_TYPE_ALT, it); it.release() }
        clusterPreviewSurface = null
        mainHandler.removeCallbacks(expireOldLogLines)
        mainHandler.removeCallbacks(logFrame)
        mainHandler.removeCallbacks(revealMainStream)
        currentSurface?.let { detachSurface(SCREEN_TYPE_MAIN, it) }
        currentSurface = null
        sessionLog.append("Activity destroyed; background session and log remain active")
        super.onDestroy()
    }

    private fun startHs5Phase4Bridges() {
        val ctx = applicationContext
        runCatching { FawNavigationBridge.start(ctx) }
        runCatching { QisiMediaBridge.start(ctx) }
        runCatching { QisiClusterBridge.start(ctx) }
        runCatching { QisiHudBridge.start(ctx) }
        runCatching { QisiClimateBridge.start(ctx) }
        runCatching { HqClimateBridge.start(ctx) }
        runCatching { com.carup.car.cluster.HqRadioBridge.get().start(ctx) }
        runCatching { QisiSystemBridge.start(ctx) }
        runCatching { QisiCapabilityBridge.start(ctx) }
        runCatching { QisiConfigBridge.start(ctx) }
    }

    private fun stopHs5Phase4Bridges() {
        runCatching { UltraEapBridge.onConnectionStop() }
        runCatching { UltraClusterWindow.hide() }
        runCatching { FawNavigationBridge.stop() }
        runCatching { QisiMediaBridge.stop() }
        runCatching { QisiClusterBridge.stop() }
        runCatching { QisiHudBridge.stop() }
        runCatching { QisiClimateBridge.stop() }
        runCatching { HqClimateBridge.stop() }
        runCatching { com.carup.car.cluster.HqRadioBridge.get().stop() }
        runCatching { QisiThemeBridge.stop() }
        runCatching { QisiSystemBridge.stop() }
        runCatching { QisiCapabilityBridge.stop() }
        runCatching { QisiConfigBridge.stop() }
    }

    /**
     * View layers keep the video plumbing (video surfaces, touch forwarding, overlays drawn over
     * video); everything else is one Compose layer on top. The window is edge-to-edge: the video
     * is padded by the system bars and display cutout, Compose content by `safeDrawing`.
     */
    private fun buildContentView(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(NO_VIDEO_BACKGROUND)
        }
        contentRoot = root
        val video = SurfaceView(this).apply {
            holder.addCallback(surfaceCallback)
        }
        // Spans the active area; the video inside spans the whole stream and is clipped to it.
        val area = FrameLayout(this).apply {
            addView(video, fullFrameParams())
        }
        val gestureLayer = View(this).apply {
            isClickable = true
            setOnTouchListener { view, event -> onHostTouch(view, event) }
        }
        val frame = FrameLayout(this).apply { addView(area, fullFrameParams()) }
        frame.addView(
            gestureLayer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        frame.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                updateMediaMetricsOverlayLayout(right - left, bottom - top)
                updateWebDisplayPreviews()
                scheduleDisplaySize(right - left, bottom - top)
            }
        }
        mainFrame = frame
        // 与参照实现一致：不再创建“本地预览”TextureView。它会在仪表窗口之后接管 111 的 Surface，
        // 导致仪表地图区拿不到画面（表现为全黑）。111 只交给仪表副屏窗口。
        val displays = FrameLayout(this).apply {
            addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        displaysContainer = displays
        padForSystemBars(displays)
        root.addView(displays, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val editor = buildSafeAreaEditor().apply { visibility = View.GONE }
        root.addView(
            editor,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        // Areas without a composable underneath pass touches through to the layers below.
        val compose = ComposeView(this).apply {
            setContent {
                XcertplayTheme(darkTheme = darkMode, scaled = false) {
                    HostOverlay()
                    if (usbAutoConfirmDialogVisible) {
                        UsbAutoConfirmGuideDialog(
                            onDismiss = { usbAutoConfirmDialogVisible = false },
                            onOpenSettings = {
                                usbAutoConfirmDialogVisible = false
                                openAccessibilitySettings()
                            },
                            onApplyViaAdb = {
                                usbAutoConfirmDialogVisible = false
                                toggleUsbAutoConfirmViaLocalAdb(true)
                            },
                        )
                    }
                }
            }
        }
        root.addView(
            compose,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                updateWebDisplayPreviews()
            }
        }
        videoView = video
        videoArea = area
        gestureOverlay = gestureLayer
        safeAreaEditor = editor
        handshakeTimeline = HandshakeTimeline(wirelessEnabled, System.currentTimeMillis())
        timelineRevision++
        updateWebDisplayPreviews()
        updateDebugOverlays()
        return root
    }

    /**
     * The main display always fills the screen; the instrument preview floats over it as a
     * draggable picture-in-picture window that can be tucked into a handle on the left edge.
     */
    private fun buildClusterPreviewWindow(container: FrameLayout, cluster: TextureView) {
        val minimize = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_ms_arrow_back)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            contentDescription = I18n.text("settings.web.instrument")
            setOnClickListener { setClusterPreviewCollapsed(true) }
        }
        val window = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            elevation = dp(6).toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
                }
            }
            clipToOutline = true
            setBackgroundColor(Color.BLACK)
            addView(cluster, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(minimize, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(8), dp(8), 0, 0)
            })
            setOnTouchListener(clusterWindowDragListener())
        }
        val handle = android.widget.ImageView(this).apply {
            visibility = View.GONE
            setImageResource(R.drawable.ic_ms_chevron_right)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            elevation = dp(3).toFloat()
            contentDescription = I18n.text("settings.web.instrument")
            setOnClickListener { setClusterPreviewCollapsed(false) }
        }
        container.addView(window, FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START))
        container.addView(handle, FrameLayout.LayoutParams(dp(24), dp(64), Gravity.TOP or Gravity.START).apply {
            topMargin = dp(16)
        })
        clusterPreviewWindow = window
        clusterPreviewMinimize = minimize
        clusterPreviewHandle = handle
        clusterPreviewContainer = container
        clusterWindowX = dp(16).toFloat()
        clusterWindowY = dp(16).toFloat()
        styleClusterPreviewControls()
        var area = 0 to 0
        container.addOnLayoutChangeListener { view, left, top, right, bottom, _, _, _, _ ->
            val next = (right - left - view.paddingLeft - view.paddingRight) to (bottom - top - view.paddingTop - view.paddingBottom)
            if (next != area) {
                area = next
                view.post { updateWebDisplayPreviews() }
            }
        }
    }

    /** Lavender roles for the preview controls; reapplied when the system switches light/dark. */
    private fun styleClusterPreviewControls() {
        val scheme = if (darkMode) LavenderDark else LavenderLight
        val container = scheme.surfaceContainerHigh.toArgb()
        val content = android.content.res.ColorStateList.valueOf(scheme.onSurface.toArgb())
        clusterPreviewMinimize?.apply {
            imageTintList = content
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(container)
            }
        }
        clusterPreviewHandle?.apply {
            imageTintList = content
            background = android.graphics.drawable.GradientDrawable().apply {
                val r = dp(16).toFloat()
                cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                setColor(container)
                setStroke(dp(1), scheme.outlineVariant.toArgb())
            }
        }
    }

    /**
     * One finger drags the preview window past the touch slop; two fingers pinch it around its
     * centre. A gesture that pinched does not drag afterwards, so lifting one finger cannot jump.
     */
    private fun clusterWindowDragListener() = object : View.OnTouchListener {
        private val slop = android.view.ViewConfiguration.get(this@CarPlayHostActivity).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0f
        private var startY = 0f
        private var dragging = false
        private var pinched = false
        private val pinch = android.view.ScaleGestureDetector(
            this@CarPlayHostActivity,
            object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                    val params = clusterPreviewWindow?.layoutParams ?: return false
                    val centerX = clusterWindowX + params.width / 2f
                    val centerY = clusterWindowY + params.height / 2f
                    clusterWindowScale *= detector.scaleFactor
                    layoutClusterWindow()
                    moveClusterWindow(centerX - params.width / 2f, centerY - params.height / 2f)
                    return true
                }
            },
        )

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            pinch.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = clusterWindowX; startY = clusterWindowY
                    dragging = false
                    pinched = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> { pinched = true; dragging = false }
                MotionEvent.ACTION_MOVE -> {
                    if (pinched) return true
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && dx * dx + dy * dy > slop * slop) dragging = true
                    if (dragging) moveClusterWindow(startX + dx, startY + dy)
                }
            }
            return true
        }
    }

    /**
     * Sizes the preview window: a default fit inside the safe area times the pinch
     * [clusterWindowScale], from [CLUSTER_WINDOW_MIN_WIDTH_DP] wide up to filling the safe area.
     */
    private fun layoutClusterWindow() {
        val window = clusterPreviewWindow ?: return
        val container = clusterPreviewContainer ?: return
        val availableWidth = container.width - container.paddingLeft - container.paddingRight
        val availableHeight = container.height - container.paddingTop - container.paddingBottom
        if (availableWidth <= 0 || availableHeight <= 0) return
        val fit = minOf(availableWidth.toDouble() / clusterWebDisplay.width, availableHeight.toDouble() / clusterWebDisplay.height)
        val default = minOf(
            availableWidth * CLUSTER_WINDOW_MAX_WIDTH_FRACTION / clusterWebDisplay.width,
            availableHeight * CLUSTER_WINDOW_MAX_HEIGHT_FRACTION / clusterWebDisplay.height,
        )
        val min = minOf(dp(CLUSTER_WINDOW_MIN_WIDTH_DP).toDouble() / clusterWebDisplay.width, default)
        clusterWindowScale = clusterWindowScale.coerceIn((min / default).toFloat(), (fit / default).toFloat())
        val scale = default * clusterWindowScale
        val params = window.layoutParams
        val width = (clusterWebDisplay.width * scale).toInt().coerceAtLeast(1)
        val height = (clusterWebDisplay.height * scale).toInt().coerceAtLeast(1)
        if (params.width != width || params.height != height) { params.width = width; params.height = height; window.layoutParams = params }
        moveClusterWindow(clusterWindowX, clusterWindowY)
    }

    /** Places the preview window at ([x], [y]) inside the safe area, clamped to stay fully visible. */
    private fun moveClusterWindow(x: Float, y: Float) {
        val window = clusterPreviewWindow ?: return
        val container = clusterPreviewContainer ?: return
        val maxX = container.width - container.paddingLeft - container.paddingRight - window.layoutParams.width
        val maxY = container.height - container.paddingTop - container.paddingBottom - window.layoutParams.height
        clusterWindowX = x.coerceIn(0f, maxOf(0, maxX).toFloat())
        clusterWindowY = y.coerceIn(0f, maxOf(0, maxY).toFloat())
        window.translationX = clusterWindowX
        window.translationY = clusterWindowY
    }

    /** Keeps [view]'s content clear of ONLY system bars that the user chose to keep visible. */
    private fun padForSystemBars(view: View) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { target, insets ->
            if (hideTopBar && hideBottomBar) {
                target.setPadding(0, 0, 0, 0)
            } else {
                val top = if (hideTopBar) {
                    0
                } else {
                    insets.getInsets(
                        WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.captionBar(),
                    ).top
                }
                val bottom = if (hideBottomBar) {
                    0
                } else {
                    insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                }
                val side = insets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout(),
                )
                val left = if (hideBottomBar) 0 else side.left
                val right = if (hideBottomBar) 0 else side.right
                target.setPadding(left, top, right, bottom)
            }
            insets
        }
    }

    /** Transparent system bars over our own surfaces; layout runs into the cutout area. */
    private fun prepareEdgeToEdgeWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun persistMenuSettings() {
        AirPlayPersistence.saveWebDisplay(this, SCREEN_TYPE_MAIN, mainWebDisplay)
        AirPlayPersistence.saveWebDisplay(this, SCREEN_TYPE_ALT, clusterWebDisplay)
        AirPlayPersistence.saveWirelessEnabled(this, wirelessEnabled)
        AirPlayPersistence.saveWifiHighPerformanceEnabled(this, wifiHighPerformanceEnabled)
        AirPlayPersistence.saveMfiTarget(this, mfiTarget)
        AirPlayPersistence.saveMfiI2cPath(this, mfiI2cPath)
        AirPlayPersistence.saveRemoteMfiServer(this, remoteMfiServer)
        AirPlayPersistence.saveRemoteMfiToken(this, remoteMfiToken)
        AirPlayPersistence.saveLocalMfiCertificateUri(this, localMfiCertificateUri)
        AirPlayPersistence.saveLocalMfiPrivateKeyUri(this, localMfiPrivateKeyUri)
        AirPlayPersistence.saveWirelessHotspotMode(this, wirelessHotspotMode)
        AirPlayPersistence.saveManualHotspotSsid(this, manualHotspotSsid)
        AirPlayPersistence.saveManualHotspotPassphrase(this, manualHotspotPassphrase)
        AirPlayPersistence.saveManualHotspotBand(this, manualHotspotBand)
        AirPlayPersistence.saveManualHotspotChannel(this, manualHotspotChannel)
        AirPlayPersistence.saveManualHotspotSecurity(this, manualHotspotSecurity)
        AirPlayPersistence.saveLocationReportingEnabled(this, locationReportingEnabled)
        AirPlayPersistence.saveVehicleDataConfig(this, vehicleDataConfig)
        AirPlayPersistence.saveAutoStartOnBoot(this, autoStartOnBoot)
        AirPlayPersistence.saveAdvancedAudioChannelMapping(this, advancedAudioChannelMapping)
        AirPlayPersistence.saveAudioFocusEnabled(this, audioFocusEnabled)
        AirPlayPersistence.saveAudioQuality(this, audioQuality)
        AirPlayPersistence.saveMainMediaAudioBufferDurationMs(
            this,
            mainMediaAudioBufferDurationMs,
        )
        AirPlayPersistence.saveWiredMusicBufferMs(this, wiredMusicBufferMs)
        AirPlayPersistence.saveWirelessMusicBufferMs(this, wirelessMusicBufferMs)
        AirPlayPersistence.saveVideoPlaybackEnabled(this, videoPlaybackEnabled)
        UltraEntertainmentConfig.save(this, ultraEntConfig)
        AirPlayPersistence.saveMicrophoneGainPercent(this, microphoneGainPercent)
        AirPlayPersistence.saveDisplayScaleTenths(this, displayScaleTenths)
        AirPlayPersistence.saveFps(this, fps)
        AirPlayPersistence.saveWidthPhysicalMm(this, widthPhysicalMm)
        AirPlayPersistence.savePhysicalSizeBasis(this, physicalSizeBasis)
        AirPlayPersistence.saveHevcEnabled(this, hevcEnabled)
        AirPlayPersistence.saveHevcSoftwareDecoderEnabled(this, hevcSoftwareDecoderEnabled)
        AirPlayPersistence.saveManufacturer(this, manufacturer)
        AirPlayPersistence.saveModel(this, model)
        AirPlayPersistence.saveOemLabel(this, oemLabel)
        AirPlayPersistence.saveDebugLogsEnabled(this, debugLogsEnabled)
        AirPlayPersistence.saveVideoFrameLogsEnabled(this, videoFrameLogsEnabled)
        AirPlayPersistence.saveMediaMetricsEnabled(this, mediaMetricsEnabled)
        AirPlayPersistence.saveAudioPacketCaptureEnabled(this, audioPacketCaptureEnabled)
        AirPlayPersistence.saveMoreGesturesToSettings(this, moreGesturesToSettings)
        AirPlayPersistence.saveRightHandDrive(this, rightHandDrive)
        AirPlayPersistence.saveHideTopBar(this, hideTopBar)
        AirPlayPersistence.saveHideBottomBar(this, hideBottomBar)
        AirPlayPersistence.saveSafeAreaDrawOutside(this, safeAreaDrawOutside)
    }

    private fun captureSettingsBaseline(): SettingsBaseline {
        val safeAreaSize = currentActivitySize()
        val customIconBytes = try {
            AirPlayPersistence.loadCustomAirPlayIconFile(this)?.readBytes()
        } catch (error: Exception) {
            Log.w(TAG, "Could not read the current AirPlay icon for settings rollback", error)
            null
        }
        return SettingsBaseline(
            safeAreaSize = safeAreaSize,
            safeAreaRect = safeAreaSize?.let {
                AirPlayPersistence.loadSafeAreaRect(this, it.width, it.height)
            },
            customIconBytes = customIconBytes,
        )
    }

    /**
     * [refreshDisplaySize]：是否在回填后重新排一次显示尺寸。取消路径传 false——
     * refreshDisplaySizeAfterLayout() 投递的回调若发现尺寸与当前不同会走 applyDisplaySize 的全栈重建，
     * 而设置页里的设置项都不改变页面本身的像素尺寸，取消时不需要这一步。
     */
    private fun restoreSettingsBaseline(refreshDisplaySize: Boolean = true) {
        val baseline = settingsBaseline ?: return
        loadPersistedSettings()
        resetWebDisplayDrafts()
        updateWebDisplayPreviews()
        baseline.safeAreaSize?.let { size ->
            baseline.safeAreaRect?.let { rect ->
                AirPlayPersistence.saveSafeAreaRect(
                    this,
                    size.width,
                    size.height,
                    rect,
                    commit = true,
                )
            } ?: AirPlayPersistence.clearSafeAreaRect(
                this,
                size.width,
                size.height,
                commit = true,
            )
        }
        try {
            baseline.customIconBytes?.let { bytes ->
                AirPlayPersistence.saveCustomAirPlayIcon(this, bytes)
            } ?: AirPlayPersistence.clearCustomAirPlayIcon(this)
        } catch (error: Exception) {
            Log.w(TAG, "Could not restore the previous AirPlay icon", error)
        }
        settingsBaseline = null
        locationPermissionAvailable = hasFineLocationPermission()
        if (controller == null && Hs5DevicePolicy.apIfaceName() == null) {
            hotspotStatus = HotspotStatus(state = if (wirelessEnabled) "stopped" else "off")
        }
        syncMfiSettingsControls()
        syncMainMediaAudioBufferControls()
        syncMicrophoneGainControls()
        updateManualHotspotFields()
        updateAirPlayIconPreview()
        updateSafeAreaSummary()
        updateHotspotStatusBlock()
        updateResolutionMenu()
        updateDebugOverlays()
        applyFullscreenMode()
        if (refreshDisplaySize) refreshDisplaySizeAfterLayout()
    }

    private fun webDisplayConfig(type: Int) = if (type == SCREEN_TYPE_MAIN) mainWebDisplay else clusterWebDisplay

    private fun setWebDisplayConfig(type: Int, config: CarPlayWebDisplayConfig) {
        if (type == SCREEN_TYPE_MAIN) mainWebDisplay = config else clusterWebDisplay = config
        updateWebDisplayPreviews()
        updateResolutionMenu()
    }

    private fun updateWebDisplayAddresses() {
        // The interface the app's own hotspot runs on (null for a hotspot started in system settings).
        val hotspot = Hs5DevicePolicy.apIfaceName()
        webDisplayAddresses = listOf(SCREEN_TYPE_MAIN, SCREEN_TYPE_ALT).associateWith { type ->
            CarPlayWebDisplayFactory.urls(type, hotspot)
        }
    }

    private fun validateWebDisplaySettings(): Boolean {
        for (type in listOf(SCREEN_TYPE_MAIN, SCREEN_TYPE_ALT)) {
            val config = webDisplayConfig(type)
            if (!config.enabled) continue
            val draft = webDisplayDrafts[type] ?: continue
            val updated = runCatching {
                config.copy(width = draft.width.trim().toInt(), height = draft.height.trim().toInt())
            }.getOrElse {
                webDisplayDrafts[type] = draft.copy(error = true)
                settingsCategory = SettingsCategory.WEB
                return false
            }
            setWebDisplayConfig(type, updated)
        }
        return true
    }

    private fun updateMfiTargetFields() {
        mfiError = null
    }

    private fun localMfiDocumentLabel(value: String): String {
        if (value.isEmpty()) return "Not selected"
        val uri = try {
            Uri.parse(value)
        } catch (_: Exception) {
            return "Selection unavailable"
        }
        return try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0) cursor.getString(column) else null
            } ?: uri.lastPathSegment ?: "Selected document"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "Selected document"
        }
    }

    private fun retainDocumentReadPermission(uri: Uri, label: String): Boolean = try {
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (failure: SecurityException) {
        Log.e(TAG, "Could not retain local MFi $label document permission", failure)
        Toast.makeText(
            this,
            "Could not keep access to the selected $label",
            Toast.LENGTH_LONG,
        ).show()
        false
    }

    private fun syncMfiSettingsControls() {
        updateMfiTargetFields()
    }

    private fun mfiTargetLabel(target: MfiTarget): String = when (target) {
        MfiTarget.USB_CH341 -> "USB/CH341"
        MfiTarget.I2C -> "I2C"
        MfiTarget.REMOTE -> "Remote"
        MfiTarget.LOCAL_FILES -> "Local files"
    }

    private fun canRequestVehicleSpeedPermission(): Boolean = runCatching {
        val info = packageManager.getPermissionInfo("android.car.permission.CAR_SPEED", 0)
        val isCar = packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE) ||
            runCatching { Class.forName("android.car.Car") }.isSuccess
        isCar && (info.protection) ==
            android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
    }.getOrDefault(false)

    private fun requestVehicleSpeedPermission() {
        if (vehicleSpeedPermissionPending || !vehicleDataConfig.isEnabled(VehicleDataFeature.WHEEL_SPEED) ||
            !canRequestVehicleSpeedPermission() || checkSelfPermission("android.car.permission.CAR_SPEED") == PackageManager.PERMISSION_GRANTED) return
        vehicleSpeedPermissionAttempted = true
        vehicleSpeedPermissionPending = true
        vehicleSpeedPermission.launch("android.car.permission.CAR_SPEED")
    }

    private fun updateVehicleDataStatus() {
        val provider=diagnosticVehicleProvider ?: currentVehicleProvider
        if(provider==null) { vehicleDataStatusText=tr("settings.vehicle.diag.intro") + "\n" + (lastVehicleDataDiagnostics ?: tr("settings.vehicle.diag.no_samples"));return }
        vehicleDataStatusText=buildString {
            append(if(diagnosticVehicleProvider!=null) tr("settings.vehicle.diag.independent") else tr("settings.vehicle.diag.snapshot"))
            append("\n" + tr("settings.vehicle.diag.source", "name" to selectedVehicleDataEntry().displayName))
            append("\n").append(provider.diagnostics())
        }
    }

    private fun onLocationReportingChanged(checked: Boolean) {
        if (locationReportingEnabled == checked) return
        locationReportingEnabled = checked
        AirPlayPersistence.saveLocationReportingEnabled(this, checked)
        appendLog(
            "Location reporting ${if (locationReportingEnabled) "enabled" else "disabled"}; " +
                "applies on next connection",
        )
        updateResolutionMenu()
        // 参照实现 a10 case 2：未连接（b1 == null）且没权限才弹权限请求，
        // 已连接的等到下次连接再要，免得连着的时候突然弹系统权限框。
        if (locationReportingEnabled && !locationPermissionAvailable && controller == null) {
            requestLocationPermission()
        }
    }

    private fun mainMediaAudioBufferLabel(durationMs: Int): String =
        String.format(
            Locale.US,
            "%d ms",
            MainMediaAudioBuffer.sanitizeDurationMs(durationMs),
        )

    private fun microphoneGainLabel(percent: Int): String {
        val gain = MicrophoneGain.sanitize(percent)
        // Sub-unity steps are only ~0.06x apart, so one decimal would show duplicates.
        return String.format(Locale.US, if (gain < 100) "%.2fx" else "%.1fx", gain / 100.0)
    }

    private fun syncMainMediaAudioBufferControls() {
        mainMediaAudioBufferDurationMs = MainMediaAudioBuffer.sanitizeDurationMs(mainMediaAudioBufferDurationMs)
    }

    private fun syncMicrophoneGainControls() {
        microphoneGainPercent = MicrophoneGain.sanitize(microphoneGainPercent)
    }

    private fun startMicrophoneGainTest() {
        if (!menuOpen || handshakeResetInProgress || microphoneLevelMonitor != null) return
        // 参照实现 ia（字节码 2632-2700）：CarPlay 连接中（控制器非空闲）拒绝麦克风测试并 Toast
        if (mainStreamActive || activeAirPlaySession != null || controller != null ||
            Hs5SessionState.hasSession() || Hs5SessionState.isConnecting()
        ) {
            Toast.makeText(this, "请先断开 CarPlay，再测试麦克风", Toast.LENGTH_SHORT).show()
            return
        }
        if (!microphoneAvailable) {
            microphoneGainTestAfterPermission = true
            micLevelText = tr("settings.audio.permission_required")
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        lateinit var monitor: MicrophoneLevelMonitor
        monitor = MicrophoneLevelMonitor(
            context = applicationContext,
            gainPercent = { microphoneGainPercent },
            onPeakPercent = { peak ->
                runOnUiThread {
                    if (microphoneLevelMonitor !== monitor || !menuOpen || isDestroyed) {
                        return@runOnUiThread
                    }
                    micPeakPercent = peak
                    micLevelText = "$peak%"
                }
            },
            onStopped = { error ->
                runOnUiThread {
                    if (microphoneLevelMonitor !== monitor) return@runOnUiThread
                    microphoneLevelMonitor = null
                    micTestRunning = false
                    if (error != null) {
                        Log.e(TAG, "microphone gain test failed", error)
                        micPeakPercent = 0
                        micLevelText = error.message ?: tr("settings.audio.test_failed")
                    }
                }
            },
        )
        microphoneLevelMonitor = monitor
        micTestRunning = true
        micPeakPercent = 0
        micLevelText = tr("settings.audio.listening")
        if (!monitor.start()) {
            microphoneLevelMonitor = null
            micTestRunning = false
        }
    }

    private fun stopMicrophoneGainTest() {
        microphoneGainTestAfterPermission = false
        val monitor = microphoneLevelMonitor
        microphoneLevelMonitor = null
        monitor?.close()
        micTestRunning = false
        micPeakPercent = 0
        micLevelText = "0%"
    }

    private fun openSystemBluetoothSettings() {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (error: ActivityNotFoundException) {
            // （参照实现 sz.java:94-106）两种失败各一句原文，都走 i18n
            appendLog("系统蓝牙设置不可用：${error.message}")
            Toast.makeText(this, tr("settings.toast.bluetooth_unavailable"), Toast.LENGTH_LONG).show()
        } catch (error: SecurityException) {
            appendLog("无法打开系统蓝牙设置：${error.message}")
            Toast.makeText(this, tr("settings.toast.bluetooth_open_denied"), Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 系统 VPN 设置页（参照实现 MainActivity.j()）：VPN 设置页打不开就退到
     * 系统设置总页，再失败 Toast「无法打开系统设置」。首页有线授权失败时给的第二条出路。
     */
    private fun openVpnSettings() {
        val pages = HostSettingsLauncher.vpnSettingsPages
        val index = HostSettingsLauncher.launchFirst(pages.size) { i -> startActivity(Intent(pages[i].action)) }
        when (index) {
            0 -> Unit
            1 -> appendLog("系统 VPN 设置页打不开，已退到系统设置总页")
            else -> {
                appendLog("无法打开系统设置")
                Toast.makeText(this, tr("settings.toast.system_settings_unavailable"), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openSystemWifiSettings() {
        try {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        } catch (error: ActivityNotFoundException) {
            appendLog("System Wi-Fi settings are unavailable: ${error.message}")
            Toast.makeText(this, tr("settings.toast.wifi_unavailable"), Toast.LENGTH_LONG).show()
        } catch (error: SecurityException) {
            appendLog("Cannot open system Wi-Fi settings: ${error.message}")
            Toast.makeText(this, "Cannot open system Wi-Fi settings", Toast.LENGTH_LONG).show()
        }
    }

    /** Black backdrop and drag surface; its title and buttons are drawn by [SafeAreaEditorChrome]. */
    private fun buildSafeAreaEditor(): View {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
        }
        val editor = SafeAreaEditorView(this)
        overlay.addView(
            editor,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        padForSystemBars(overlay)
        safeAreaEditorView = editor
        return overlay
    }

    private fun updateManualHotspotFields() {
        if (wirelessHotspotMode != WirelessHotspotMode.MANUAL) manualHotspotError = null
    }

    private fun validateMfiSettings(): Boolean {
        val bundledLocal = BundledMfiProvider.available(this)
        if (mfiTarget == MfiTarget.LOCAL_FILES && bundledLocal) {
            // 内置证书（App 自带）可用时无需选择文件（HS5 车机没有文件管理）
            mfiError = null
            return true
        }
        val error = when {
            mfiTarget == MfiTarget.I2C && mfiI2cPath.isBlank() ->
                "请填写 I2C 设备路径"
            mfiTarget == MfiTarget.REMOTE && remoteMfiServer.isBlank() ->
                "请填写远程 MFi 服务器地址"
            mfiTarget == MfiTarget.REMOTE &&
                !remoteMfiServer.trim().startsWith("http://") &&
                !remoteMfiServer.trim().startsWith("https://") ->
                "远程 MFi 地址必须以 http:// 或 https:// 开头"
            mfiTarget == MfiTarget.LOCAL_FILES && localMfiCertificateUri.isBlank() ->
                "请选择本地 MFi 证书文件"
            mfiTarget == MfiTarget.LOCAL_FILES && localMfiPrivateKeyUri.isBlank() ->
                "请选择本地 MFi 私钥文件"
            '\u0000' in mfiI2cPath -> "I2C 设备路径包含非法空字符"
            '\u0000' in remoteMfiServer -> "远程服务器地址包含非法空字符"
            '\u0000' in remoteMfiToken -> "远程 Token 包含非法空字符"
            '\u0000' in localMfiCertificateUri -> "本地证书路径包含非法空字符"
            '\u0000' in localMfiPrivateKeyUri -> "本地私钥路径包含非法空字符"
            else -> null
        }
        mfiError = error
        if (error != null) {
            settingsCategory = SettingsCategory.CONNECTION
            hongqiSettingsTab = HongqiSettingsTab.ADVANCED
        }
        return error == null
    }

    private fun validateManualHotspotCandidate(
        ssid: String,
        passphrase: String,
        band: ManualHotspotBand,
        channel: Int,
        security: ManualHotspotSecurity,
    ): String? = when {
        ssid.isBlank() -> "请填写热点名称 (SSID)"
        ssid.encodeToByteArray().size > 32 -> "热点名称不能超过 32 字节"
        '\u0000' in ssid -> "热点名称包含非法空字符"
        channel !in 0..196 -> "信道必须为 0（自动）或 1～196"
        channel != 0 && !isManualHotspotChannelCompatible(band, channel) ->
            "当前信道与所选频段不匹配"
        '\u0000' in passphrase -> "热点密码包含非法空字符"
        security == ManualHotspotSecurity.OPEN && passphrase.isNotEmpty() ->
            "开放热点不能设置密码"
        security != ManualHotspotSecurity.OPEN && passphrase.length !in 8..63 ->
            "WPA2/WPA3 热点密码需为 8～63 位字符"
        else -> null
    }

    private fun resolvedWirelessHotspotMode(): WirelessHotspotMode {
        if (wirelessHotspotMode != WirelessHotspotMode.MANUAL) return wirelessHotspotMode
        val invalid = validateManualHotspotCandidate(
            ssid = manualHotspotSsid,
            passphrase = manualHotspotPassphrase,
            band = manualHotspotBand,
            channel = manualHotspotChannel,
            security = manualHotspotSecurity,
        )
        return if (invalid == null) {
            WirelessHotspotMode.MANUAL
        } else {
            Log.w(TAG, "Manual hotspot config incomplete ($invalid); falling back to default mode")
            AirPlayPersistence.defaultWirelessHotspotMode()
        }
    }

    private fun validateManualHotspotSettings(): Boolean {
        if (wirelessHotspotMode != WirelessHotspotMode.MANUAL) return true
        val error = validateManualHotspotCandidate(
            ssid = manualHotspotSsid,
            passphrase = manualHotspotPassphrase,
            band = manualHotspotBand,
            channel = manualHotspotChannel,
            security = manualHotspotSecurity,
        )
        manualHotspotError = error
        if (error != null) {
            settingsCategory = SettingsCategory.CONNECTION
            hongqiSettingsTab = HongqiSettingsTab.CONNECTION
        }
        return error == null
    }

    private fun hotspotModeLabel(mode: WirelessHotspotMode): String = when (mode) {
        WirelessHotspotMode.WIFI_P2P -> "Wi-Fi P2P (5 GHz)"
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> "LocalOnlyHotspot"
        WirelessHotspotMode.MANUAL -> "Manual hotspot"
        WirelessHotspotMode.EXISTING -> "仪表热点（自启 AP）"
        WirelessHotspotMode.TBOX -> "TBOX 热点"
    }

    private fun updateHotspotStatus(status: CarPlayStatus) {
        if (!wirelessEnabled) return
        hotspotStatus = when (status) {
            CarPlayStatus.StartingHotspot -> HotspotStatus(state = "Starting")
            is CarPlayStatus.HotspotReady -> HotspotStatus(
                state = "Ready",
                ssid = status.ssid,
                band = status.band,
                channel = status.channel,
                backend = status.backend,
            )
            CarPlayStatus.WaitingForPairedIphone ->
                hotspotStatus.copy(state = "Waiting for paired iPhone")
            CarPlayStatus.ConnectingBluetooth ->
                hotspotStatus.copy(state = "Connecting Bluetooth")
            CarPlayStatus.RunningWireless ->
                hotspotStatus.copy(state = "Running")
            CarPlayStatus.WirelessActive ->
                hotspotStatus.copy(state = "Active")
            CarPlayStatus.AttachingNetwork ->
                hotspotStatus.copy(state = "Starting AirPlay service")
            is CarPlayStatus.Failed -> hotspotStatus.copy(state = "Error")
            else -> return
        }
        updateHotspotStatusBlock()
    }

    /** The hotspot card reads [hotspotStatus] directly; kept as the single update hook. */
    private fun updateHotspotStatusBlock() = Unit

    private fun updateResolutionMenu() {
        val native = activeDisplaySize ?: currentActivitySize()
        val handshake = if (native == null) {
            tr("summary.waiting_display")
        } else {
            val negotiated = mainWebDisplay.override(CarPlayDisplayScale.apply(
                AirPlayDisplayConfig(
                    widthPixels = native.width,
                    heightPixels = native.height,
                    widthPhysicalMm = widthPhysicalMm,
                    fps = fps,
                ),
                displayScaleTenths,
            ))
            "${native.width} × ${native.height} → ${negotiated.widthPixels} × ${negotiated.heightPixels}"
        }
        val transport = if (!hevcEnabled) {
            "H.264"
        } else {
            tr(if (hevcSoftwareDecoderEnabled) "summary.video.hevc_software" else "summary.video.hevc_hardware")
        }
        configSummary = buildList {
            add(tr("summary.handshake") to handshake)
            add(tr("summary.scale") to CarPlayDisplayScale.label(displayScaleTenths))
            add(tr("summary.identity") to "${normalizedManufacturer()} / ${normalizedModel()}")
            add(tr("summary.oem_label") to oemLabel.ifBlank { tr("summary.empty") })
            add(tr("summary.frame_rate") to tr("unit.fps", "value" to fps))
            add(tr("summary.detected_max") to "$maximumDetectedWidthPixels × $maximumDetectedHeightPixels px")
            add(
                tr("summary.physical_reference") to tr(
                    when (physicalSizeBasis) {
                        AirPlayPhysicalSizeBasis.WIDTH -> "summary.physical_reference.width"
                        AirPlayPhysicalSizeBasis.HEIGHT -> "summary.physical_reference.height"
                    },
                    "value" to widthPhysicalMm,
                ),
            )
            native?.let { size ->
                val physical = resolvePhysicalSize(size)
                add(tr("summary.physical_size") to "${physical.widthMm} × ${physical.heightMm} mm")
            }
            add(
                tr("summary.driving_side") to
                    if (rightHandDrive) tr("settings.identity.driving_side.right") else tr("settings.identity.driving_side.left"),
            )
            add(
                tr("summary.system_bars") to tr(
                    "summary.system_bars.value",
                    "top" to tr(if (hideTopBar) "summary.hidden" else "summary.shown"),
                    "bottom" to tr(if (hideBottomBar) "summary.hidden" else "summary.shown"),
                ),
            )
            add(tr("summary.video") to transport)
            add(tr("summary.location") to tr(if (locationReportingEnabled) "summary.enabled" else "summary.disabled"))
            if (advancedAudioChannelMappingSupported) {
                add(
                    tr("summary.audio_mapping") to
                        tr(if (advancedAudioChannelMapping) "summary.audio_mapping.aaos" else "summary.audio_mapping.mobile"),
                )
            }
            add(tr("summary.safe_area") to safeAreaSummary())
        }
    }

    private fun createViewAreas(size: DisplaySize): CarPlayViewAreas? {
        if (mainWebDisplay.enabled) return null
        return CarPlayViewAreas.build(
            currentWidth = size.width,
            currentHeight = size.height,
            savedSizes = AirPlayPersistence.loadSafeAreaSizes(this),
            scaleTenths = displayScaleTenths,
        ) { width, height -> AirPlayPersistence.loadSafeAreaRect(this, width, height) }
    }

    private fun createAirPlayConfig(size: DisplaySize, areas: CarPlayViewAreas?): AirPlayConfig {
        val physical = resolvePhysicalSize(size)
        val display = if (areas != null) {
            // The display is the envelope of all areas; its physical size keeps the current
            // activity's pixel density.
            AirPlayDisplayConfig(
                widthPixels = areas.widthPixels,
                heightPixels = areas.heightPixels,
                widthPhysicalMm = Math.round(physical.widthMm * areas.activityWidthPixels.toDouble() / size.width).toInt(),
                heightPhysicalMm = Math.round(physical.heightMm * areas.activityHeightPixels.toDouble() / size.height).toInt(),
                fps = fps,
                safeAreaDrawOutside = safeAreaDrawOutside,
                viewAreas = areas.areas,
                initialViewArea = checkNotNull(areas.indexFor(size.width, size.height)),
            )
        } else {
            val baseDisplay = AirPlayDisplayConfig(
                widthPixels = size.width,
                heightPixels = size.height,
                widthPhysicalMm = physical.widthMm,
                heightPhysicalMm = physical.heightMm,
                fps = fps,
            )
            val scaledDisplay = CarPlayDisplayScale.apply(
                baseDisplay,
                displayScaleTenths,
            )
            mainWebDisplay.override(scaledDisplay.copy(
                safeArea = AirPlaySafeArea.toInsets(
                    mapping = AirPlayPersistence.loadSafeAreaRect(this, size.width, size.height),
                    activityWidthPixels = size.width,
                    activityHeightPixels = size.height,
                    displayWidthPixels = scaledDisplay.widthPixels,
                    displayHeightPixels = scaledDisplay.heightPixels,
                ),
                safeAreaDrawOutside = safeAreaDrawOutside,
            ))
        }
        val cluster = when {
            clusterWebDisplay.enabled -> clusterWebDisplay.override(
                AirPlayDisplayConfig(
                    clusterWebDisplay.width,
                    clusterWebDisplay.height,
                    widthPhysicalMm = widthPhysicalMm,
                    fps = fps,
                    primaryInputDevice = 1,
                ),
            )
            else -> {
                val ultraCluster = UltraClusterGate.stickyOrSession(this)
                val forcedClusterSz = UltraClusterGate.forcedClusterSize(this)
                // 无论是否在开屏期，只要当前检测到副屏（车机物理仪表或平板模拟副屏），就按其实际物理分辨率声明，
                // 避免开屏结束后 presentation 尚未就绪时落入 1920x720 固定兜底。
                val hasPhysicalCluster = UltraClusterWindow.hasClusterPresentation() ||
                    UltraClusterWindow.hasClusterDisplayCandidate(this)
                val isHs5Car = Hs5DevicePolicy.isHs5ExclusiveApDevice(this)
                val mirrorMain = Hs5DevicePolicy.isClusterMirrorMain(this)
                val clusterOn = Hs5DevicePolicy.isClusterEnabled(this) && !mirrorMain
                // 参照实现 t():3651-3702：必须已找到副屏（cluster_enabled && !mirror && l1!=null）
                val shouldDeclareCluster = clusterOn && (
                    hasPhysicalCluster ||
                        forcedClusterSz != null
                    )
                if (shouldDeclareCluster) {
                    val sz = when {
                        Hs5DevicePolicy.hasExplicitClusterSizeOverride(this) ->
                            Hs5DevicePolicy.resolveClusterSize(this, hasPhysicalCluster)
                        // 2026-12-27（地图不满窗，用户选定方案）：有物理仪表副屏时默认上报物理实际尺寸
                        // （未刷 V14 的车是 1030×508），让手机按真实宽高比出图；V14 车物理即 1920×720，不变。
                        // 注意商家默认是恒上报 1920×720（CarPlayHostActivity.java:3655-3660），这里默认不同；
                        // 写 cluster_size_override=1920x720 即回到商家默认。仪表窗口排版必须与这里用同一个值
                        // （UltraClusterWindow.declaredClusterSize），否则手机出的图会被本地按另一尺寸裁剪。
                        hasPhysicalCluster -> UltraClusterWindow.declaredClusterSize(this)
                        forcedClusterSz != null -> intArrayOf(forcedClusterSz.x, forcedClusterSz.y)
                        else -> Hs5DevicePolicy.resolveClusterSize(this, false)
                    }
                    // 3110 固件实证：wayland_vm 未刷 V14 硬限 12 FPS、刷 V14 硬限 30 FPS；
                    // 实车双路 60 FPS 会把 Broxton MediaSDK 硬解拖到 387ms 延迟，HS5 物理仪表统一封顶 30 FPS。
                    val clusterFps = if (hasPhysicalCluster || isHs5Car) {
                        val configured = Hs5DevicePolicy.readClusterFps(this)
                        if (isHs5Car) minOf(configured, 30) else configured
                    } else {
                        15
                    }
                    // 安全区 / 视区按 1920×720 坐标系填写（商家默认 100,100,250,250）；声明尺寸不是
                    // 1920×720 时（v2 在未刷 V14 的车上声明物理尺寸）按比例换算，相对位置保持不变。
                    val insets = scaleInsetsToDeclared(
                        clusterSafeAreaInsets(
                            Hs5DevicePolicy.resolveClusterSafeInsetsDeclared(this), ultraCluster,
                        ),
                        sz,
                    )
                    val viewInsets = scaleInsetsToDeclared(
                        Hs5DevicePolicy.resolveClusterViewInsets(this),
                        sz,
                    )
                    val clusterWidthMm = scaleClusterWidthPhysicalMm(
                        mainWidthPhysicalMm = display.widthPhysicalMm ?: physical.widthMm,
                        mainWidthPixels = size.width,
                        clusterWidthPixels = sz[0],
                    )
                    Log.i(
                        TAG,
                        "cluster /info declared=${sz[0]}x${sz[1]} phys=${clusterWidthMm}mm " +
                            "physical=$hasPhysicalCluster override=${Hs5DevicePolicy.hasExplicitClusterSizeOverride(this)}",
                    )
                    AirPlayDisplayConfig(
                        widthPixels = sz[0],
                        heightPixels = sz[1],
                        widthPhysicalMm = clusterWidthMm,
                        fps = clusterFps,
                        primaryInputDevice = 1,
                        viewArea = viewInsets?.let {
                            AirPlayInsets(top = it[0], bottom = it[1], left = it[2], right = it[3])
                        },
                        // null = 不声明安全区（参照实现 :3689 原样传 null）
                        safeArea = insets?.let {
                            AirPlayInsets(top = it[0], bottom = it[1], left = it[2], right = it[3])
                        },
                        initialUrl = if (ultraCluster) {
                            "maps:/car/instrumentcluster/map"
                        } else {
                            "maps:/car/instrumentcluster"
                        },
                    )
                } else {
                    null
                }
            }
        }
        return AirPlayConfig(
            deviceName = Hs5DevicePolicy.resolveCarPlayDeviceName(this),
            deviceId = "02:00:00:00:00:02",
            btMac = "02:00:00:00:00:01",
            sourceVersion = "950.7.1",
            main = display,
            cluster = cluster,
            rightHandDrive = rightHandDrive,
            hevc = hevcEnabled,
            microphone = microphoneAvailable,
            // 用进程级缓存而不是设置页状态：是否按实测收窄，不能取决于这次有没有点进音频质量页。
            // 本进程还没探测过时为 null，保持协议默认声明。
            audioQuality = effectiveAudioQuality(buildQualityOptions(AudioQualityCapabilities.cached())),
            audioSupportedFormats = AudioQualityCapabilities.cached()?.allowedFormatBits,
            manufacturer = normalizedManufacturer(),
            model = normalizedModel(),
            oemLabel = oemLabel,
            icons = listOf(loadAirPlayIcon()),
            videoPlayback = AirPlayVideoPlaybackConfig(enabled = videoPlaybackEnabled),
        )
    }

    private fun loadAirPlayIcon(): AirPlayIcon {
        val customBytes = try {
            AirPlayPersistence.loadCustomAirPlayIconFile(this)?.readBytes()
        } catch (_: Exception) {
            null
        }
        if (customBytes != null) {
            decodeAirPlayIcon(customBytes)?.let { return it }
            AirPlayPersistence.clearCustomAirPlayIcon(this)
        }
        return decodeAirPlayIcon(defaultAirPlayIconBytes())
            ?: throw IllegalStateException("Packaged AirPlay icon is invalid")
    }

    private fun decodeAirPlayIcon(encoded: ByteArray): AirPlayIcon? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth != bounds.outHeight
        ) {
            return null
        }
        return AirPlayIcon(bounds.outWidth, bounds.outHeight, encoded)
    }

    private fun defaultAirPlayIconBytes(): ByteArray =
        HongqiBrandDefault.loadSquareHongqiBytes(this)
            ?: resources.openRawResource(R.raw.placeholder_icon).use { it.readBytes() }

    private fun updateAirPlayIconPreview() {
        val app = applicationContext
        Thread({
            val custom = runCatching { AirPlayPersistence.loadCustomAirPlayIconFile(app) }.getOrNull()
            var customBitmap: Bitmap? = null
            if (custom != null) {
                customBitmap = runCatching { BitmapFactory.decodeFile(custom.absolutePath) }.getOrNull()
                if (customBitmap == null) {
                    runCatching { AirPlayPersistence.clearCustomAirPlayIcon(app) }
                }
            }
            val bitmap = customBitmap ?: run {
                val hqBytes = runCatching { HongqiBrandDefault.loadSquareHongqiBytes(app) }.getOrNull()
                if (hqBytes != null && hqBytes.isNotEmpty()) {
                    runCatching { BitmapFactory.decodeByteArray(hqBytes, 0, hqBytes.size) }.getOrNull()
                } else {
                    runCatching { BitmapFactory.decodeResource(app.resources, R.raw.placeholder_icon) }.getOrNull()
                }
            }
            val img = bitmap?.asImageBitmap()
            val isCustom = customBitmap != null
            runOnUiThread {
                if (!isDestroyed) {
                    airPlayIcon = img
                    airPlayIconCustom = isCustom
                }
            }
        }, "CarUp-IconPreview").apply {
            isDaemon = true
            start()
        }
    }

    private fun currentActivitySize(): DisplaySize? {
        val frame = mainFrame
        if (frame != null && frame.width > 0 && frame.height > 0) {
            return DisplaySize(frame.width, frame.height)
        }
        return activeDisplaySize
    }

    private fun resolvePhysicalSize(size: DisplaySize): AirPlayPhysicalSizeMm =
        AirPlayDisplaySettings.resolvePhysicalSizeMm(
            currentWidthPixels = size.width,
            currentHeightPixels = size.height,
            maximumWidthPixels = maxOf(maximumDetectedWidthPixels, size.width),
            maximumHeightPixels = maxOf(maximumDetectedHeightPixels, size.height),
            referenceMillimeters = widthPhysicalMm,
            basis = physicalSizeBasis,
        )

    private fun safeAreaSummary(): String {
        val size = currentActivitySize() ?: return tr("safe_area.waiting")
        val mapping = AirPlayPersistence.loadSafeAreaRect(this, size.width, size.height)
        return if (mapping == null) {
            tr("safe_area.full", "width" to size.width, "height" to size.height)
        } else {
            tr(
                "safe_area.custom",
                "rect_width" to mapping.width,
                "rect_height" to mapping.height,
                "left" to mapping.left,
                "top" to mapping.top,
                "width" to size.width,
                "height" to size.height,
            )
        }
    }

    private fun updateSafeAreaSummary() {
        safeAreaSummaryText = safeAreaSummary()
    }

    private fun openSafeAreaEditor() {
        val size = currentActivitySize()
        if (size == null) {
            appendLog("Safe area editor is unavailable before display layout")
            Toast.makeText(this, tr("safe_area.unavailable"), Toast.LENGTH_SHORT).show()
            return
        }
        val editorView = safeAreaEditorView ?: return
        val initial = AirPlayPersistence.loadSafeAreaRect(this, size.width, size.height)
            ?: AirPlaySafeArea.default(size.width, size.height)
        safeAreaEditSize = size
        safeAreaEditorActive = true
        // Keep the current activity size; changing system bars here would remap the safe area.
        safeAreaEditor?.visibility = View.VISIBLE
        editorView.setRect(initial, size.width, size.height)
        applySystemBarAppearance()
        appendLog(
            "Safe area editor opened for ${size.width}x${size.height}; " +
                "drag the four boundaries",
        )
    }

    private fun closeSafeAreaEditor() {
        if (!safeAreaEditorActive) return
        safeAreaEditorActive = false
        safeAreaEditSize = null
        safeAreaEditor?.visibility = View.GONE
        updateSafeAreaSummary()
        updateResolutionMenu()
        applySystemBarAppearance()
        appendLog("Safe area editor closed")
    }

    private fun saveSafeAreaEditor() {
        val size = safeAreaEditSize ?: currentActivitySize() ?: return
        val rect = safeAreaEditorView?.currentRectForSource() ?: return
        AirPlayPersistence.saveSafeAreaRect(this, size.width, size.height, rect)
        appendLog(
            "Safe area saved for ${size.width}x${size.height}: " +
                "${rect.width}x${rect.height} at (${rect.left}, ${rect.top})",
        )
        closeSafeAreaEditor()
    }

    private fun resetSafeAreaForCurrentSize() {
        val size = currentActivitySize()
        if (size == null) {
            appendLog("Safe area reset is unavailable before display layout")
            Toast.makeText(this, tr("safe_area.unavailable"), Toast.LENGTH_SHORT).show()
            return
        }
        AirPlayPersistence.clearSafeAreaRect(this, size.width, size.height)
        updateSafeAreaSummary()
        updateResolutionMenu()
        appendLog("Safe area reset to full screen for ${size.width}x${size.height}")
    }

    private fun refreshDisplaySizeAfterLayout() {
        mainFrame?.post {
            val frame = mainFrame ?: return@post
            scheduleDisplaySize(frame.width, frame.height)
        }
    }

    private fun normalizedManufacturer(): String =
        manufacturer.trim().ifBlank { AirPlayPersistence.DEFAULT_MANUFACTURER }

    private fun normalizedModel(): String =
        model.trim().ifBlank { AirPlayPersistence.DEFAULT_MODEL }

    private fun createMediaSink(
        airPlayConfig: AirPlayConfig,
        controllerGeneration: Int,
    ): AndroidMediaSink {
        val outputs = CarPlayWebDisplayFactory.create(
            context = applicationContext,
            configs = mapOf(SCREEN_TYPE_MAIN to mainWebDisplay, SCREEN_TYPE_ALT to clusterWebDisplay),
            sendTouch = { CarPlayBackgroundSession.snapshot()?.controller?.sendTouch(it) ?: false },
        )
        return try {
            AndroidMediaSink(
                context = applicationContext,
                videoWidth = airPlayConfig.main.widthPixels,
                videoHeight = airPlayConfig.main.heightPixels,
                videoSizes = buildMap {
                    put(SCREEN_TYPE_MAIN, airPlayConfig.main.widthPixels to airPlayConfig.main.heightPixels)
                    airPlayConfig.cluster?.let { put(SCREEN_TYPE_ALT, it.widthPixels to it.heightPixels) }
                },
                preferSoftwareHevcDecoder = hevcSoftwareDecoderEnabled,
                mirrorMainToCluster = clusterMirrorMain,
                advancedAudioChannelMapping = advancedAudioChannelMapping,
                mainMediaAudioBufferDurationMs = if (wirelessEnabled) wirelessMusicBufferMs else wiredMusicBufferMs,
                microphoneGainPercent = microphoneGainPercent,
                mediaMetricsMonitor = mediaMetricsMonitor,
                onClosed = { outputs?.close() },
                mediaTap = outputs,
                audioFocus = null,
                audioFocusEnabled = audioFocusEnabled,
                onScreenStreamActiveChanged = { type, active ->
                    onScreenStreamStateChanged(controllerGeneration, type, active)
                },
                onAudioRendererExhausted = { type, _ ->
                    if (AndroidMediaSink.shouldAbortSessionOnAudioExhausted(type)) {
                        activeAirPlaySession?.abort("audio renderer exhausted type=$type")
                    } else {
                        appendLog("audio stream type=$type exhausted; keeping CarPlay session alive")
                    }
                },
            ).also {
                outputs?.bind(it)
                it.setScreenFirstFrameListener { type ->
                    onScreenFirstFrame(controllerGeneration, type)
                }
            }
        } catch (error: Exception) { outputs?.close(); throw error }
    }

    private fun createMediaEngine(sink: AndroidMediaSink): CarPlayMediaEngine =
        CarPlayMediaEngine(
            sink = sink,
            microphoneEnabled = microphoneAvailable,
            audioCaptureDirectory = audioCaptureDirectory(),
            videoPacketLog = CarPlayBackgroundSession.log::appendVideoPacket,
        )

    /**
     * Ultra 运行期失败（native 建不出会话，或运行中报错）只通知一次。代际还是本次会话才动手：
     * 记日志、清掉本地的 Ultra 协商记忆（新栈的仪表安全区与 /info 都按普通形态装配），然后全栈重建，
     * 新会话协商时 uiSync 不再进支持集，落到普通 CarPlay。回调可能来自任意线程，所以先切主线程。
     */
    private fun registerUltraRuntimeFailureListener(controllerGeneration: Int) {
        UltraEapBridge.setRuntimeFailureListener { source, reason ->
            mainHandler.post {
                if (controllerGeneration != restartGeneration) return@post
                if (controller == null || shuttingDown.get()) return@post
                appendLog("CarPlay Ultra 协商运行失败；回退普通 CarPlay 会话")
                Log.i(
                    TAG,
                    "CarPlay Ultra runtime failure (source=$source): $reason; " +
                        "falling back to standard CarPlay for generation $controllerGeneration",
                )
                runCatching { UltraClusterGate.resetNegotiation(applicationContext) }
                restartCarPlay("CarPlay Ultra 协商运行失败")
            }
        }
    }

    private fun createSessionListener(controllerGeneration: Int): AirPlaySessionListener {
        registerUltraRuntimeFailureListener(controllerGeneration)
        return object : AirPlaySessionListener {
            override fun onSessionActive(session: AirPlaySession) {
                runOnUiThread {
                    if (controllerGeneration != restartGeneration) {
                        return@runOnUiThread
                    }
                    activeAirPlaySession = session
                    cancelMultiIphoneFallback()
                    reconnectAttempts = 0
                    reconnectAttemptCount = 0
                    reconnectExhausted = false
                    Hs5SessionState.setConnecting(false)
                    Hs5SessionState.setSessionActive(true)
                    runCatching { com.carup.car.panel.CarUpReturnBall.refreshSessionIndicator() }
                    runCatching { FawHudCallBridge.onSessionReset() }
                    runCatching { UltraEapBridge.onConnectionStart(applicationContext) }
                    hs5UltraSessionActive = UltraClusterGate.isSessionUltra()
                    hs5UltraNegotiatedRounds = UltraClusterGate.negotiatedRounds(this@CarPlayHostActivity)
                    // 方案 A：有线模式仍由 AudioProfileSuppressor 抑制 A2DP/HFP；
                    // 无线/自动模式不再在 RECORD 阶段盲等 10 秒，统一在收到 110 主屏流时 0 延迟立刻关蓝牙并启用语音焦点拦截。
                    if (!wirelessEnabled) {
                        AudioProfileSuppressor.onAirPlaySessionActive(applicationContext)
                    }
                    if (mainFirstFrameReceived) {
                        runCatching { com.carup.car.cluster.HqViewFocusHold.acquire(applicationContext) }
                        maybeTriggerMainStreamBtDisable(allowFallbackWithoutWirelessActive = false)
                    }
                    // 参照实现 f00 的 ia.G0(host)——换会话后麦克风音量测试不再继续跑
                    runCatching { stopMicrophoneGainTest() }
                    // 会话激活只发初始日夜，不微触地图
                    syncAirPlayDarkMode(nudgeMap = false)
                    if (menuOpen) return@runOnUiThread
                    appendLog("AirPlay session active")
                }
            }

            override fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {
                // 参照实现 zb2.java:428-440 只把 carplayUltra 交给界面线程（lc.java:91-238），
                // 那里先校验是当前代际的当前会话。音量 / 空调 / 电台已由 AirPlaySession.handleCommand 在回调之前
                // 执行过（电台命令不幂等），宿主只接主题类子类型，不重复下发。
                if (type != "carplayUltra") return
                runOnUiThread {
                    if (controllerGeneration != restartGeneration || activeAirPlaySession !== session) {
                        appendLog("Ignoring Ultra command from a stale session type=${params["type"]}")
                        return@runOnUiThread
                    }
                    val claimed = runCatching { UltraEapBridge.handleCarplayUltraThemeEvent(params) }.getOrDefault(false)
                    if (!claimed) return@runOnUiThread
                    appendLog("Ultra theme event from phone type=${params["type"]}")
                    // 参照实现 lc.java:221-229：外观偏好落盘后主题立即跟随；布局 / 配色后刷新设置页的当前主题标签。
                    hs5AppearanceMode = Hs5DevicePolicy.readAppearanceMode(this@CarPlayHostActivity)
                    applyResolvedAppearance()
                    hs5ClusterThemeLabel = runCatching { readClusterThemeLabel() }.getOrDefault("")
                }
            }

            override fun onHostUiRequested(session: AirPlaySession) {
                runOnUiThread {
                    if (controllerGeneration != restartGeneration) return@runOnUiThread
                    appendLog("CarPlay requestUI -> returning to head unit home")
                    if (hs5ReturnBallEnabled) {
                        com.carup.car.panel.CarUpReturnBall.onBackground(this@CarPlayHostActivity)
                    }
                    Hs5VehicleLifecycleGuard.exitToHeadUnit(this@CarPlayHostActivity)
                }
            }

            override fun onSessionEnded(session: AirPlaySession) {
                runOnUiThread {
                    // 代际守卫放在最前——旧会话的迟到回调整体忽略，不动任何状态
                    // （参照实现 f00.java:38-57）。三条停止路径自己做完收尾，见 releaseSessionState()。
                    if (HostSessionReleasePolicy.isStaleCallback(controllerGeneration, restartGeneration)) {
                        appendLog("Ignoring stale AirPlay session ended")
                        return@runOnUiThread
                    }
                    if (activeAirPlaySession != null && activeAirPlaySession !== session) {
                        appendLog("Ignoring stale AirPlay session ended")
                        return@runOnUiThread
                    }
                    releaseSessionState("session-ended")
                    if (menuOpen) {
                        activeScreenStreamTypes.clear()
                        pendingReconnectAfterMenu = true
                        return@runOnUiThread
                    }
                    activeScreenStreamTypes.clear()
                    failHandshake("CarPlay session ended", "iPhone closed the AirPlay session")
                    setConnectionStage(tr("status.stage.session_ended"))
                    appendLog("AirPlay session ended; reconnecting from scratch")
                    reconnectAfterLoss("AirPlay session ended")
                }
            }

            override fun onTransportError(message: String) {
                runOnUiThread {
                    // 同 onSessionEnded，过期回调直接返回（参照实现 c00.java:39-51）。
                    if (HostSessionReleasePolicy.isStaleCallback(controllerGeneration, restartGeneration)) {
                        appendLog("Ignoring stale AirPlay transport error: $message")
                        return@runOnUiThread
                    }
                    releaseSessionState("transport-error")
                    if (menuOpen) {
                        // 参照实现 CarPlayHostActivity.L()：菜单打开只把原因存进 c3，
                        // 界面文案仍写「传输错误；正在重新连接」。
                        activeScreenStreamTypes.clear()
                        pendingReconnectAfterMenu = true
                        setConnectionStage(tr("status.stage.transport_error"))
                        return@runOnUiThread
                    }
                    activeScreenStreamTypes.clear()
                    failHandshake("Transport error", message)
                    setConnectionStage(tr("status.stage.transport_error"))
                    appendLog("CarPlay transport error: $message; reconnecting from scratch")
                    reconnectAfterLoss("CarPlay transport error: $message")
                }
            }

            override fun onDebugLog(message: String) {
                val now = System.currentTimeMillis()
                appendFileLog(message, now)
                // Decoded here, on the session thread, so the log frame only updates the model.
                val handshake = if (HandshakeTimeline.isRelevant(message)) HandshakeTimeline.prepare(message) else null
                val summary = if (debugLogsEnabled) ScreenLogPolicy.summary(message) else null
                if (handshake == null && summary == null) return
                synchronized(pendingScreenLogsLock) {
                    if (handshake != null) pendingHandshakeLogs.addLast(PendingRecord(controllerGeneration, now, handshake))
                    if (summary != null && debugLogsEnabled) {
                        pendingScreenLogs.addLast(PendingLog(controllerGeneration, now, summary))
                        if (pendingScreenLogs.size > MAX_SCREEN_LOG_LINES) pendingScreenLogs.removeFirst()
                    }
                    scheduleLogFrameLocked()
                }
            }
        }
    }

    private fun createStatusReporter(
        controllerGeneration: Int,
    ): (CarPlayStatus) -> Unit = { status ->
        if (controllerGeneration == restartGeneration) {
            // 参照实现 b00 case0（b00.java:35-56）：状态到「选择配置 / 等待重新枚举」且 USB 上有 Apple 设备（!ay.f）时，
            // 重枚举宽限 h 滚动延长到 max(h, now+8000)；已经在缺位计时（g 非空）才把切换判定重排到 max(g+2500, h)。
            // 改前要求已在缺位计时中才记宽限，线还插着的那 8 秒不记；重排还带 500ms 下限。
            if ((status == CarPlayStatus.SelectingConfiguration ||
                        status == CarPlayStatus.WaitingForReenumeration) &&
                Hs5DevicePolicy.detectUsbIphone(this) != null
            ) {
                val now = android.os.SystemClock.elapsedRealtime()
                usbReEnumGraceUntilMs = UsbAutoSwitchPolicy.extendReenumGrace(usbReEnumGraceUntilMs, now)
                if (usbDetachAtMs > 0L) {
                    mainHandler.post { if (!shuttingDown.get()) scheduleUsbDetachSwitch() }
                }
            }
            // 参照实现 b00.java:57-67 在「CarPlay 控制运行中」(d30) 与
            // 「无线 CarPlay 已激活」(l30) 都排 10 秒关蓝牙，所以从控制通道跑起来起算；后者已在 onSessionActive 排过。
            if (status == CarPlayStatus.RunningControl) {
                runCatching { Hs5VehicleLifecycleGuard.onControlChannelRunning(applicationContext) }
            runCatching { Hs5LocalApCoordinator.onCarPlayConnected() }
            }
            if (status == CarPlayStatus.WirelessActive) {
                mainHandler.post {
                    if (controllerGeneration == restartGeneration && !shuttingDown.get()) {
                        wirelessHandoffCompleted = true
                        maybeTriggerMainStreamBtDisable(allowFallbackWithoutWirelessActive = false)
                    }
                }
            }
            if (status is CarPlayStatus.Failed) {
                cancelMultiIphoneFallback()
                Hs5SessionState.setConnecting(false)
                if (menuOpen) {
                    pendingReconnectAfterMenu = true
                } else {
                    updateHotspotStatus(status)
                    val description = status.describe()
                    setConnectionStage(description)
                    failHandshake("CarPlay failed", description)
                    reconnectAfterLoss(description)
                }
            } else if (!menuOpen) {
                updateHotspotStatus(status)
                setConnectionStage(status.describe())
            }
        }
    }

    private fun adoptBackgroundSession(): Boolean {
        val snapshot = CarPlayBackgroundSession.snapshot() ?: return false
        if (snapshot.controller.isClosed()) {
            CarPlayBackgroundSession.clear(snapshot.controller)
            return false
        }
        controller = snapshot.controller
        activeAirPlaySession = snapshot.controller.currentActiveSession()
        sink = snapshot.sink
        viewAreas = snapshot.viewAreas
        handshakeTimeline = snapshot.handshakeTimeline
        activeScreenStreamTypes = snapshot.activeScreenStreamTypes
        Hs5SessionState.setSessionStored(true)
        if (SCREEN_TYPE_MAIN in snapshot.activeScreenStreamTypes) {
            hadLivePicture = true
            userLeftReconnectToHome = false
            reconnectAttemptCount = 0
            mainFirstFrameReceived = true
            wirelessHandoffCompleted = true
            Hs5SessionState.setSessionActive(true)
            runCatching { Hs5VehicleLifecycleGuard.onMainStreamActive(applicationContext) }
            runCatching { Hs5LocalApCoordinator.onCarPlayConnected() }
            runCatching { com.carup.car.cluster.HqViewFocusHold.ensureHeld(applicationContext) }
        }
        timelineRevision++
        snapshot.sink.setMediaMetricsMonitor(mediaMetricsMonitor)
        if (snapshot.width > 0 && snapshot.height > 0) {
            val restored = snapshot.viewAreas?.activitySize(snapshot.controller.viewAreaIndex)
            activeDisplaySize = restored?.let { DisplaySize(it.first, it.second) }
                ?: DisplaySize(snapshot.width, snapshot.height)
            activeDisplayLayout = currentDisplayLayout()
        }
        val generation = restartGeneration
        snapshot.controller.attachUi(
            createSessionListener(generation),
            createStatusReporter(generation),
        )
        snapshot.sink.setScreenStreamActiveChangedListener { type, active ->
            onScreenStreamStateChanged(generation, type, active)
        }
        snapshot.sink.setScreenFirstFrameListener { type ->
            onScreenFirstFrame(generation, type)
        }
        currentSurface?.let(::attachSurface)
        clusterPreviewSurface?.let { attachDisplaySurface(SCREEN_TYPE_ALT, it) }
        (hs5ClusterSurface
            ?: Hs5SessionState.getClusterPresentationSurface()
            ?: UltraClusterWindow.surface(this))
            ?.takeIf { it.isValid }
            ?.let { attachDisplaySurface(SCREEN_TYPE_ALT, it) }
        updateWebDisplayPreviews()
        val serviceReused = snapshot.controller.hasActiveAirPlayAttachment()
        appendLog(
            if (serviceReused) {
                "Reusing existing background CarPlay service"
            } else {
                "Reusing existing background CarPlay session"
            },
        )
        setConnectionStage(
            if (serviceReused) {
                "CarPlay service already running"
            } else {
                "CarPlay session already running"
            },
        )
        updateDebugOverlays()
        // 参照实现 k():2626、:2660-2662：复用后台会话时，若仍有「下次连接生效」的待应用设置而后台已无 CarPlay 连接，
        // 立即应用已保存设置（重建）。重建要等界面尺寸与页面就绪，放到 maybeStartCarPlay() 里执行。
        applySavedSettingsAfterAdopt = true
        return true
    }

    private fun scheduleEarlySplashConnect(attempt: Int) {
        val delayMs = if (attempt == 0) 240L else 160L
        mainHandler.postDelayed({
            val autoConnectAllowed = HostLifecyclePolicy.canAutoConnect(
                microphoneGranted = hasMicrophonePermission(),
                wirelessEnabled = wirelessEnabled,
                wirelessPermissionsGranted = !wirelessEnabled || hasRequiredWirelessPermissions(),
                vpnReady = wirelessEnabled || vpnReady || CarPlayVpnService.prepare(this) == null,
                locationReportingEnabled = locationReportingEnabled,
                locationGranted = hasFineLocationPermission(),
            )
            if (isFinishing || isDestroyed || shuttingDown.get() || menuOpen ||
                handshakeResetInProgress || controller != null || connectStarting ||
                !HongqiSplashOverlay.isShowing() ||
                !autoConnectAllowed
            ) {
                return@postDelayed
            }
            if (!hideTopBar || !hideBottomBar) {
                return@postDelayed
            }
            val decor = window?.decorView
            val w = decor?.width ?: 0
            val h = decor?.height ?: 0
            // 仅在窗口已稳定为横屏尺寸后再提前建链，避开冷启动瞬态竖屏尺寸引发的重建
            if (w <= h || w < 640 || h < 360) {
                if (attempt < 3) scheduleEarlySplashConnect(attempt + 1)
                return@postDelayed
            }
            if (activeDisplaySize == null) {
                val earlySize = DisplaySize(w, h)
                activeDisplaySize = earlySize
                activeDisplayLayout = currentDisplayLayout()
                recordDetectedMaximum(earlySize)
                appendLog("Early display detected during splash: ${w}x${h}")
            }
            maybeStartCarPlay()
        }, delayMs)
    }

    @Volatile private var controllerAsyncBuildInFlight = false

    private fun startCarPlayAsync(size: DisplaySize, duringSplash: Boolean) {
        if (shuttingDown.get() || menuOpen || handshakeResetInProgress || controller != null || controllerAsyncBuildInFlight) return
        if (!duringSplash &&
            UltraClusterWindow.hasClusterDisplayCandidate(this) &&
            !UltraClusterWindow.hasClusterPresentation()
        ) {
            mainHandler.postDelayed({
                if (!isDestroyed && !shuttingDown.get() && !UltraClusterWindow.hasClusterPresentation()) {
                    UltraClusterWindow.prepare(this)
                }
            }, 32L)
        }
        controllerAsyncBuildInFlight = true
        connectStarting = true
        val controllerGeneration = restartGeneration
        val app = applicationContext
        val isWireless = wirelessEnabled
        val hotspotMode = wirelessHotspotMode
        val autoAp = hs5AutoApEnabled
        val needManualReload = hotspotMode == WirelessHotspotMode.MANUAL && !autoAp
        val dataSourceEntry = selectedVehicleDataEntry()
        val dataConfig = vehicleDataConfig
        val locationEnabled = locationReportingEnabled
        val wheelSpeedEnabled = vehicleDataConfig.isEnabled(VehicleDataFeature.WHEEL_SPEED)
        val scaleTenths = displayScaleTenths
        val hevcSw = hevcSoftwareDecoderEnabled
        val identity = airPlayIdentity
        if (needManualReload) {
            manualHotspotUserConfigured = AirPlayPersistence.hasSavedManualHotspotSsid(this)
            manualHotspotSsid = AirPlayPersistence.loadManualHotspotSsid(this)
            manualHotspotPassphrase = AirPlayPersistence.loadManualHotspotPassphrase(this)
            manualHotspotBand = AirPlayPersistence.loadManualHotspotBand(this)
            manualHotspotChannel = AirPlayPersistence.loadManualHotspotChannel(this)
            manualHotspotSecurity = AirPlayPersistence.loadManualHotspotSecurity(this)
        }
        val (config, areas, airPlayConfig) = try {
            val c = createRuntimeConfig()
            val a = createViewAreas(size)
            Triple(c, a, createAirPlayConfig(size, a))
        } catch (error: IllegalArgumentException) {
            controllerAsyncBuildInFlight = false
            connectStarting = false
            val detail = error.message ?: "Invalid configuration"
            Log.w(TAG, "Invalid CarPlay startup configuration: $detail", error)
            appendLog("Configuration error: $detail")
            failHandshake("Configuration invalid", detail)
            setConnectionStage(tr("status.stage.failed", "detail" to detail))
            return
        }
        stopVehicleDiagnostics()
        val statusReporter = createStatusReporter(controllerGeneration)
        val sessionListener = createSessionListener(controllerGeneration)
        val startedAtMs = System.currentTimeMillis()
        val prevFailure = lastAttemptFailure
        Thread({
            if (shuttingDown.get() || controllerGeneration != restartGeneration) {
                runOnUiThread {
                    if (controllerGeneration == restartGeneration) {
                        controllerAsyncBuildInFlight = false
                        connectStarting = false
                    }
                }
                return@Thread
            }
            runCatching { UltraEapBridge.onConnectionStart(app) }
            if (!isWireless && Hs5DevicePolicy.isHs5ExclusiveApDevice(app)) {
                GuestSoftApLauncher.releaseHs5OemUsbAsync(app, null)
                GuestSoftApLauncher.grantHs5VpnConsentAsync(app, null)
            }
            runCatching { HotspotCredentialBootstrap.ensure(app) }
            val vehicleProvider = dataSourceEntry.create(
                com.shilapi.xcertplay.vehicle.source.VehicleDataSourceRequest(app, dataConfig, false),
            ).also { it.start() }
            val gpsProvider: VehicleLocationProvider? =
                if (locationEnabled) {
                    VehicleLocationProvider(
                        AndroidCarPlayLocationProvider(app),
                        dataConfig,
                        android.os.SystemClock::elapsedRealtime,
                    )
                } else {
                    null
                }
            val locationProvider: Iap2LocationProvider? =
                if (wheelSpeedEnabled) {
                    com.shilapi.xcertplay.transport.VehicleSpeedLocationProvider(gpsProvider, vehicleProvider)
                } else {
                    gpsProvider
                }
            val renderer = try {
                createMediaSink(airPlayConfig, controllerGeneration)
            } catch (error: Exception) {
                vehicleProvider.close()
                runOnUiThread {
                    if (controllerGeneration == restartGeneration) {
                        controllerAsyncBuildInFlight = false
                        connectStarting = false
                        appendLog("Could not create web displays: ${error.message}")
                        failHandshake(
                            tr("status.stage.web_displays_failed"),
                            error.message ?: tr("status.stage.web_displays_hint"),
                        )
                        setConnectionStage(
                            tr("status.stage.web_displays_failed") + "；" + tr("status.stage.web_displays_hint"),
                        )
                    }
                }
                return@Thread
            }
            val media = createMediaEngine(renderer)
            val pairings = AirPlayPersistence.loadPairings(app) { id, key ->
                AirPlayPersistence.savePairing(app, id, key)
            }
            val next = CarPlayController(
                context = app,
                config = config,
                airPlayConfig = airPlayConfig,
                identity = identity,
                pairings = pairings,
                listener = sessionListener,
                media = media,
                reportStatus = statusReporter,
                loadPairRecord = { AirPlayPersistence.loadLockdownRecord(app) },
                savePairRecord = { record -> AirPlayPersistence.saveLockdownRecord(app, record) },
                clearPairRecord = { AirPlayPersistence.clearLockdownRecord(app) },
                locationProvider = locationProvider,
                vehicleStatusProvider = vehicleProvider,
                deferMediaSessionAttach = true,
            )
            val timeline = HandshakeTimeline(isWireless, startedAtMs, prevFailure)
            Log.i(
                TAG,
                "starting controller (${if (duringSplash) "splash-parallel" else "async-click"}) display=${size.width}x${size.height} " +
                    "negotiated=${airPlayConfig.main.widthPixels}x${airPlayConfig.main.heightPixels} " +
                    "scale=${CarPlayDisplayScale.label(scaleTenths)} " +
                    "hevc=${airPlayConfig.hevc} " +
                    "softwareHevc=${airPlayConfig.hevc && hevcSw} " +
                    "microphone=${airPlayConfig.microphone} " +
                    "location=${config.locationReportingEnabled} " +
                    "mfi=${config.mfiTarget}",
            )
            // 0 = pending, 1 = committed on main thread, 2 = aborted after timeout
            val commitState = java.util.concurrent.atomic.AtomicInteger(0)
            val commitLatch = java.util.concurrent.CountDownLatch(1)
            runOnUiThread {
                try {
                    val hostInvalid = isDestroyed || shuttingDown.get() || menuOpen ||
                        handshakeResetInProgress || controller != null ||
                        controllerGeneration != restartGeneration
                    if (hostInvalid || next.isClosed() || !commitState.compareAndSet(0, 1)) {
                        val timedOut = commitState.get() == 2
                        if (controllerGeneration == restartGeneration) {
                            controllerAsyncBuildInFlight = false
                            connectStarting = false
                        }
                        if (timedOut && !hostInvalid) {
                            maybeStartCarPlay()
                        }
                        return@runOnUiThread
                    }
                    handshakeTimeline = timeline
                    lastAttemptFailure = null
                    timelineRevision++
                    lastVehicleDataDiagnostics = null
                    currentVehicleProvider = vehicleProvider
                    currentGpsProvider = gpsProvider
                    currentWheelProvider = locationProvider as? com.shilapi.xcertplay.transport.VehicleSpeedLocationProvider
                    sink = renderer
                    controller = next
                    controllerAsyncBuildInFlight = false
                    connectStarting = false
                    userCancelledConnect = false
                    pendingNextConnectionSettings = false
                    Hs5SessionState.setUserStopped(false)
                    viewAreas = areas
                    currentSurface?.let(::attachSurface)
                    clusterPreviewSurface?.let { attachDisplaySurface(SCREEN_TYPE_ALT, it) }
                    (hs5ClusterSurface
                        ?: Hs5SessionState.getClusterPresentationSurface()
                        ?: UltraClusterWindow.surface(this))
                        ?.takeIf { it.isValid }
                        ?.let { attachDisplaySurface(SCREEN_TYPE_ALT, it) }
                    if (!duringSplash) {
                        updateWebDisplayPreviews()
                        updateDebugOverlays()
                    }
                    CarPlayBackgroundSession.store(
                        next, renderer, size.width, size.height,
                        timeline, activeScreenStreamTypes, areas,
                    )
                    Hs5SessionState.setConnecting(true)
                    Hs5SessionState.setSessionStored(true)
                    Hs5SessionState.setWiredActive(!isWireless)
                    cancelMultiIphoneFallback()
                    if (duringSplash) {
                        HongqiSplashOverlay.runAfterSplash {
                            if (controller === next && !next.isClosed()) {
                                next.ensureMediaSessionAttached()
                            }
                        }
                    } else {
                        mainHandler.postDelayed({
                            if (controller === next && !next.isClosed()) {
                                next.ensureMediaSessionAttached()
                            }
                        }, 220L)
                    }
                } finally {
                    commitLatch.countDown()
                }
            }
            runCatching { commitLatch.await(2000L, java.util.concurrent.TimeUnit.MILLISECONDS) }
            if (commitState.compareAndSet(0, 2) || commitState.get() != 1) {
                runCatching { next.close() }
                runCatching { renderer.close() }
                runCatching { vehicleProvider.close() }
                return@Thread
            }
            runCatching { next.start() }
                .onFailure { error ->
                    runOnUiThread {
                        if (controller === next) {
                            failHandshake("Controller start failed", error.message ?: error.javaClass.simpleName)
                        }
                    }
                }
        }, if (duringSplash) "carplay-splash-connect" else "carplay-async-connect").apply {
            isDaemon = true
            start()
        }
    }

    private fun startCarPlay(size: DisplaySize) {
        if (shuttingDown.get() || menuOpen || handshakeResetInProgress || controller != null) return
        startCarPlayAsync(size, duringSplash = HongqiSplashOverlay.isShowing())
    }

    /**
     * @param nudgeMap 这次发送是否由日夜真正变化触发（参照实现 o3，`m(src, z)` 里 `h3 != z` 才置真）。会话激活时的
     * 初始日夜传 false：参照实现只在日夜变了时微触地图。
     */
    private fun syncAirPlayDarkMode(nudgeMap: Boolean) {
        val night = darkMode
        runCatching { UltraEapBridge.syncDarkMode(night) }
        val session = activeAirPlaySession ?: return
        val gen = ++nightModeNudgeGen
        nightModeNudgeRunnable?.let { mainHandler.removeCallbacks(it) }
        val nudgeTask = Runnable {
            if (gen != nightModeNudgeGen || activeAirPlaySession !== session || shuttingDown.get()) {
                return@Runnable
            }
            executeAirPlayCommand {
                try {
                    if (gen != nightModeNudgeGen || activeAirPlaySession !== session || shuttingDown.get()) {
                        return@executeAirPlayCommand
                    }
                    fun nudgeTouch(x: Float, down: Boolean) {
                        session.sendTouch(
                            listOf(
                                com.shilapi.xcertplay.airplay.AirPlayContact(
                                    id = 0,
                                    x = x.toDouble(),
                                    y = 0.62,
                                    down = down,
                                ),
                            ),
                        )
                    }
                    nudgeTouch(0.400f, true)
                    Thread.sleep(20L)
                    nudgeTouch(0.404f, true)
                    Thread.sleep(20L)
                    nudgeTouch(0.408f, true)
                    Thread.sleep(20L)
                    nudgeTouch(0.408f, false)
                    Thread.sleep(140L)
                    nudgeTouch(0.408f, true)
                    Thread.sleep(20L)
                    nudgeTouch(0.404f, true)
                    Thread.sleep(20L)
                    nudgeTouch(0.400f, true)
                    Thread.sleep(20L)
                    nudgeTouch(0.400f, false)
                    runOnUiThread {
                        if (!shuttingDown.get() && !isDestroyed) {
                            appendLog("日夜切换：已发送地图重绘微触")
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (error: Throwable) {
                    Log.w(TAG, "map repaint nudge failed", error)
                }
            }
        }
        nightModeNudgeRunnable = nudgeTask
        // 参照实现 d00（d00，字节码 239-253）不看发送结果，发满 3 次才停，间隔取
        // t4[0] / t4[1]（1000 / 2000ms），首次在 300ms 后（yz case 0）。排期在界面线程，不再在命令线程里 sleep 占住通道。
        fun current() = gen == nightModeNudgeGen && activeAirPlaySession === session && !shuttingDown.get()
        var nudgePending = nudgeMap
        fun sendLater(attempt: Int, delayMs: Long) {
            mainHandler.postDelayed({
                if (!current()) return@postDelayed
                executeAirPlayCommand {
                    if (!current()) return@executeAirPlayCommand
                    val sent = try {
                        session.setNightMode(night)
                    } catch (error: Throwable) {
                        Log.w(TAG, "Could not send AirPlay dark mode update", error)
                        false
                    }
                    Log.i(
                        TAG,
                        "AirPlay dark mode=${if (night) "dark" else "light"} eventChannelReady=$sent retry=$attempt",
                    )
                    if (HostNightModePolicy.shouldNudgeMap(nudgePending, sent)) {
                        nudgePending = false
                        mainHandler.postDelayed(nudgeTask, HostNightModePolicy.NUDGE_DELAY_MS)
                    }
                    HostNightModePolicy.nextGapMs(attempt)?.let { sendLater(attempt + 1, it) }
                }
            }, delayMs)
        }
        sendLater(0, HostNightModePolicy.INITIAL_DELAY_MS)
    }

    private fun audioCaptureDirectory(): File? {
        if (!audioPacketCaptureEnabled) return null
        return File(filesDir, AUDIO_CAPTURE_DIRECTORY)
    }

    private fun scheduleDisplaySize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || shuttingDown.get()) return
        val size = DisplaySize(width, height)
        val layout = currentDisplayLayout()
        if (size == pendingDisplaySize && layout == pendingDisplayLayout) return
        val active = activeDisplaySize
        if (size == active && layout == activeDisplayLayout) {
            // Back to the shown size before the debounce fired: the change was transient.
            pendingDisplaySize = null
            mainHandler.removeCallbacks(applyDisplaySize)
            return
        }
        pendingDisplaySize = size
        pendingDisplayLayout = layout
        mainHandler.removeCallbacks(applyDisplaySize)
        // A rotation onto a declared area is only a view area switch, so it need not wait.
        mainHandler.postDelayed(
            applyDisplaySize,
            if (viewAreas?.turnsWithScreen == true) 0L else DISPLAY_CHANGE_DEBOUNCE_MILLIS,
        )
    }

    private fun applyDisplaySize(size: DisplaySize) {
        if (shuttingDown.get()) return
        val previous = activeDisplaySize
        val layout = currentDisplayLayout()
        val layoutChanged = activeDisplayLayout != null && layout != activeDisplayLayout
        activeDisplaySize = size
        activeDisplayLayout = layout
        recordDetectedMaximum(size)
        updateResolutionMenu()
        // 参照实现 nz case 15：尺寸未变静默返回；首次检测启动；菜单/握手重置中只记日志；
        // 其余一律全栈重建。不保留任何"保持会话"分支。
        if (size == previous && !layoutChanged) {
            return
        }
        if (previous == null) {
            appendLog("Display detected: ${size.width}x${size.height}")
            // 冷启动首检落在开屏动画里：连接启动要在主线程上建媒体引擎/会话并让首页整页重组，
            // 压在动画或淡出里画面都会定格，所以等开屏结束再启动（没有开屏在播则立即启动）。
            HongqiSplashOverlay.runAfterSplash { maybeStartCarPlay() }
        } else if (menuOpen || handshakeResetInProgress) {
            appendLog(
                "Display updated while handshake is reset: " +
                    "${previous.width}x${previous.height} -> ${size.width}x${size.height}",
            )
        } else if (controller == null) {
            HongqiSplashOverlay.runAfterSplash { maybeStartCarPlay() }
        } else {
            restartCarPlay(
                "Display changed ${previous.width}x${previous.height} -> ${size.width}x${size.height}",
            )
        }
    }

    private fun recordDetectedMaximum(size: DisplaySize) {
        val width = maxOf(maximumDetectedWidthPixels, size.width)
        val height = maxOf(maximumDetectedHeightPixels, size.height)
        if (width == maximumDetectedWidthPixels && height == maximumDetectedHeightPixels) return
        maximumDetectedWidthPixels = width
        maximumDetectedHeightPixels = height
        AirPlayPersistence.saveMaximumDetectedDisplay(this, width, height)
    }

    /** 参照实现 b3 并入本实例后、尚未处理的「立即应用已保存设置」请求（见 adoptBackgroundSession）。 */
    private var applySavedSettingsAfterAdopt = false

    private var powerSuspendRebuildBlockLogged = false

    /** 参照实现 k():2660-2662：复用后台会话时，有「下次连接生效」的设置且后台已无 CarPlay 连接 → 立即应用已保存设置（重建）。 */
    private fun applySavedSettingsAfterBackgroundAdopt() {
        if (!applySavedSettingsAfterAdopt || activeDisplaySize == null) return
        applySavedSettingsAfterAdopt = false
        val carPlayConnected = Hs5SessionState.isSessionActive()
        if (!HostLifecyclePolicy.shouldApplySavedSettingsOnAdopt(pendingNextConnectionSettings, carPlayConnected)) return
        appendLog("No CarPlay connected in background; applying saved settings now")
        setConnectionStage("No CarPlay connected in background; applying saved settings")
        restartCarPlay("Saved settings applied; background CarPlay was not connected")
    }

    private fun maybeStartCarPlay() {
        if (shuttingDown.get() || menuOpen || handshakeResetInProgress) return
        // 参照实现 G():1039-1046：电源挂起中（1 档息屏 / 2 档熄火）暂不重建 CarPlay 会话，解除挂起后再试。
        // 这道闸在接管后台会话之前（参照实现 G() 先于 k()），否则挂起期间回到宿主会把热点与会话重新拉起来。
        if (HostLifecyclePolicy.powerSuspendBlocksRebuild(Hs5VehicleLifecycleGuard.isPowerSuspended())) {
            if (!powerSuspendRebuildBlockLogged) {
                powerSuspendRebuildBlockLogged = true
                appendLog("Power suspended; CarPlay session rebuild deferred until power resumes")
            }
            return
        }
        powerSuspendRebuildBlockLogged = false
        // 用户点了「点击取消」后，返回首页/设置关闭/权限回调等都不能再自动拉起连接
        if (userCancelledConnect && !userInitiatedConnect) return
        if (controller == null && adoptBackgroundSession()) {
            applySavedSettingsAfterBackgroundAdopt()
            // 接管后台会话时如果正插着 USB iPhone，也要走一遍有线切换检查（内部自带判空与门控）。
            handleUsbIphoneAttached()
            return
        }
        if (applySavedSettingsAfterAdopt) applySavedSettingsAfterBackgroundAdopt()
        if (!hs5AutoConnectOnOpen && !userInitiatedConnect && controller == null) {
            setConnectionStage("红旗 HS5 已就绪")
            return
        }
        if (wirelessEnabled && wirelessHotspotMode != WirelessHotspotMode.TBOX && hs5AutoApEnabled &&
            Hs5LocalApCoordinator.isLocalApAutoRunning() &&
            Hs5DevicePolicy.activeLocalApIface(this) == null
        ) {
            setConnectionStage("正在开启车机 5GHz 热点…")
            return
        }
        val size = activeDisplaySize ?: return
        if (
            shuttingDown.get() ||
            menuOpen ||
            handshakeResetInProgress ||
            controller != null
        ) {
            return
        }
        if (!ensureConnectPermissionsReady(fromUserClick = false)) {
            return
        }
        startCarPlay(size)
    }

    private fun reconnectAfterLoss(reason: String) {
        if (shuttingDown.get() || handshakeResetInProgress) return
        runCatching { FawNavigationBridge.clearRoute() }
        if (menuOpen) return
        if (Hs5VehicleLifecycleGuard.isPowerSuspended()) {
            appendLog("$reason；电源挂起中：不重连，解除挂起后自动重试")
            return
        }
        if (reconnectScheduled || reconnectExhausted) return
        ReconnectBackoffPolicy.ensureBtForReconnect(this, !wirelessEnabled)
        reconnectAttempts++
        reconnectAttemptCount = reconnectAttempts
        if (wirelessEnabled &&
            wirelessHotspotMode != WirelessHotspotMode.TBOX &&
            hs5AutoApEnabled &&
            reconnectAttempts >= 3 &&
            Hs5DevicePolicy.isHs5ExclusiveApDevice(this) &&
            !Hs5LocalApCoordinator.isLocalApAutoRunning()
        ) {
            if (Hs5DevicePolicy.activeLocalApIface(this) == null) {
                hs5AutoApError = null
                Hs5LocalApCoordinator.forceRetryLocalAp(applicationContext)
            } else if (reason.contains("握手看门狗") || reason.contains("无 AirPlay 会话")) {
                // iAP2 已把热点凭据发给 iPhone 但连续多次无法连上 AirPlay（常见于 hostapd/dnsmasq 假死或密码失步），
                // 按 60 秒冷却自愈重拉一次本地 5GHz 热点。
                hs5AutoApError = null
                Hs5LocalApCoordinator.forceRestartLocalApIfStale(applicationContext, "watchdog-retry-$reconnectAttempts")
            }
        }
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        val screenOffOrLocked = (pm != null && !pm.isInteractive) || (km != null && km.isKeyguardLocked)
        val baseDelayMillis = ReconnectBackoffPolicy.delayMillis(
            wirelessEnabled,
            reconnectAttempts,
            reason,
            screenOffOrLocked,
        )
        val delayMillis = if (
            wirelessEnabled &&
            reason.contains(com.shilapi.xcertplay.orchestration.PRE_ACTIVE_TEARDOWN_FAST_RECOVER_MESSAGE)
        ) {
            val streak = CarPlayController.currentWirelessPreActiveTeardownStreak()
            maxOf(baseDelayMillis, CarPlayController.preActiveTeardownHostReconnectDelayMillis(streak))
        } else {
            baseDelayMillis
        }
        reconnectScheduled = true
        val generation = restartGeneration
        appendLog("$reason; retrying #$reconnectAttempts in ${delayMillis}ms")
        mainHandler.postDelayed(
            {
                if (generation != restartGeneration) return@postDelayed
                reconnectScheduled = false
                if (
                    shuttingDown.get() ||
                    menuOpen ||
                    handshakeResetInProgress ||
                    generation != restartGeneration
                ) {
                    return@postDelayed
                }
                restartCarPlay("Reconnecting after $reason")
            },
            delayMillis,
        )
    }

    /** The home screen's retry button: reconnects now, and that try opens a fresh retry budget. */
    private fun reconnectManually() {
        if (!reconnectExhausted || shuttingDown.get() || menuOpen || handshakeResetInProgress) return
        CarPlayController.clearWirelessHandshakeCooldown()
        reconnectExhausted = false
        userLeftReconnectToHome = false
        reconnectAttempts = 1
        reconnectAttemptCount = 1
        restartCarPlay("Manual reconnect")
    }

    /** Full-stack fallback when an AirPlay-only reconnect is unavailable. */
    private fun restartCarPlay(reason: String) {
        if (shuttingDown.get() || menuOpen) return
        if (handshakeResetInProgress) {
            startAfterHandshakeReset = true
            return
        }
        val size = activeDisplaySize ?: return
        appendLog(reason)
        activeScreenStreamTypes.clear()
        setConnectionStage(reason)
        Log.i(TAG, "$reason; rebuilding stack at ${size.width}x${size.height}")
        val generation = ++restartGeneration
        val oldController = controller
        val oldSink = sink
        // 收尾在这里做完，旧会话的迟到回调不再负责补做
        releaseSessionState("restart-$reason")
        CarPlayBackgroundSession.clear(oldController)
        controller = null
        controllerAsyncBuildInFlight = false
        viewAreas = null
        sink = null
        handshakeResetInProgress = true
        reconnectScheduled = false
        executeTeardown {
            try {
                oldController?.close()
                // 参照实现 wz case 0——旧控制器 4 秒没关完不再放弃，界面提示
                // 「等待旧 CarPlay 会话释放」后每秒再查，直到真的关完；只有关机 / 退出应用或线程被中断才放弃。
                val released = HostSessionReleasePolicy.awaitRelease(
                    shuttingDown = { shuttingDown.get() },
                    awaitOnce = { oldController?.awaitClosed(it) ?: true },
                    onWaiting = {
                        runOnUiThread {
                            if (!shuttingDown.get() && generation == restartGeneration) {
                                setConnectionStage(HostSessionReleasePolicy.WAITING_STATUS)
                                appendLog(HostSessionReleasePolicy.WAITING_LOG)
                            }
                        }
                    },
                )
                if (!released) Log.i(TAG, "gave up waiting for the previous controller; generation=$generation")
            } finally {
                try {
                    oldSink?.close()
                } finally {
                    runOnUiThread {
                        if (!shuttingDown.get() && generation == restartGeneration) {
                            handshakeResetInProgress = false
                            startAfterHandshakeReset = false
                            maybeStartCarPlay()
                        }
                    }
                }
            }
        }
    }

    /**
     * 会话停止时的收尾：restartCarPlay / cancelPendingConnect / shutdown 三条停止路径与
     * 会话自己结束的回调（onSessionEnded / onTransportError）共用同一份，旧会话的迟到回调被代际守卫拦下后不再负责补做。
     * [btReason] 非空且当前是无线时恢复蓝牙（参照实现 o34.H 的两个调用点：会话结束、传输错误、全栈重建）。
     * 只在界面线程调用（hs5Ultra* 是界面状态）。
     */
    private fun releaseSessionState(btReason: String?) {
        cancelMultiIphoneFallback()
        mainFirstFrameReceived = false
        wirelessHandoffCompleted = false
        mainHandler.removeCallbacks(mainStreamBtDisableFallback)
        activeAirPlaySession = null
        Hs5SessionState.setConnecting(false)
        Hs5SessionState.setSessionStored(false)
        Hs5SessionState.setSessionActive(false)
        runCatching { com.carup.car.panel.CarUpReturnBall.refreshSessionIndicator() }
        Hs5SessionState.setWiredActive(false)
        runCatching { com.carup.car.cluster.HqViewFocusHold.release(applicationContext) }
        runCatching { Hs5VehicleLifecycleGuard.cancelBtDisablePending() }
        runCatching { FawHudCallBridge.onSessionReset() }
        runCatching { com.carup.car.wireless.AudioProfileSuppressor.resetSessionState() }
        if (btReason != null) {
            Hs5VehicleLifecycleGuard.reEnableBtForWireless(applicationContext, btReason)
            runCatching {
                com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(
                    applicationContext,
                    btReason,
                    false,
                )
            }
        }
        runCatching { UltraEapBridge.onConnectionStop() }
        runCatching { UltraClusterWindow.hide() }
        hs5UltraSessionActive = UltraClusterGate.isSessionUltra()
        hs5UltraNegotiatedRounds = UltraClusterGate.negotiatedRounds(this)
    }

    private fun openSettingsMenu() {
        if (menuOpen || shuttingDown.get()) return
        menuOpen = true
        pendingReconnectAfterMenu = false
        stopMicrophoneGainTest()
        settingsBaseline = captureSettingsBaseline()
        prefsSnapshot = snapshotPrefFiles.associateWith { name ->
            getSharedPreferences(name, MODE_PRIVATE).all
        }
        updateVehicleDataStatus()
        lastVehicleDataDiagnostics = vehicleDataStatusText
        if (controller == null) {
            hotspotStatus = HotspotStatus(state = if (wirelessEnabled) "stopped" else "off")
        }
        controller?.sendTouch(emptyList())
        threeFingerDetector.reset()
        resetHostGestures()
        gestureOverlay?.visibility = View.GONE
        settingsCategory = null
        audioQualityOpen = false
        audioQualityCapabilities = null
        audioQualityChecking = false
        audioQualityProbeFailure = null
        audioQualityProbeJob?.cancel()
        audioQualityProbeJob = null
        mfiError = null
        manualHotspotError = null
        resetWebDisplayDrafts()
        syncMainMediaAudioBufferControls()
        updateAirPlayIconPreview()
        updateSafeAreaSummary()
        updateDebugOverlays()
        clearScreenLogs()
        appendLog(
            if (controller != null) {
                "Settings opened; keeping active CarPlay connection"
            } else {
                "Settings opened"
            },
        )
        updateResolutionMenu()
    }

    /** 参照实现 ia.java:2847：读 UltraThemePackage 当前选中布局·调色板，作为「仪表主题」入口的右侧值。 */
    private fun readClusterThemeLabel(): String {
        val theme = com.carup.car.ultra.UltraThemePackage.loadTheme(this)
        // 设置页折叠组据此决定「主屏背景」按钮是否显示（参照实现 y74.java:75-78）；没有主题包时为 false
        hs5ClusterThemeHasCenter = theme != null && theme.centerLayouts.isNotEmpty()
        if (theme == null) return ""
        val sel = com.carup.car.ultra.UltraThemePackage.currentSelection(this, theme) ?: return ""
        val layout = theme.clusterLayouts.firstOrNull { it.id == sel.layoutId }
        return (layout?.name ?: sel.layoutId) + " · " + sel.paletteId
    }

    /**
     * 设置页折叠组「仪表主题」里「款式 / 颜色 / 主屏背景」按钮的入口。
     * 直调现有的三个选择函数；没装主题包（或没有款式）时沿用 [showClusterThemeDialog] 的「未安装」提示（只留导入）。
     */
    private fun openClusterThemeChooser(
        choose: (com.carup.car.ultra.UltraThemePackage.Theme) -> Unit,
    ) {
        val theme = runCatching { com.carup.car.ultra.UltraThemePackage.loadTheme(this) }.getOrNull()
        if (theme == null || theme.clusterLayouts.isEmpty()) showClusterThemeDialog() else choose(theme)
    }

    private val clusterThemeImport = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                val bos = java.io.ByteArrayOutputStream()
                input.copyTo(bos)
                val id = com.carup.car.ultra.UltraThemePackage.importZip(this, bos.toByteArray())
                hs5ClusterThemeLabel = readClusterThemeLabel()
                Toast.makeText(this, if (id != null) "已导入主题包：$id" else "主题包导入失败", Toast.LENGTH_SHORT).show()
            }
        }.onFailure { Toast.makeText(this, "主题包导入失败：" + it.javaClass.simpleName, Toast.LENGTH_SHORT).show() }
    }

    /** 参照实现 ia.java:2847「仪表主题」→ sz(9)：按主题包 layout × palette 列出可选组合，选中即切换并持久化。 */
    /**
     * 参照实现 ia:2838-2866（y74）：「折叠卡片 + 内联按钮」——款式(layout) / 颜色(palette) / 主屏背景(centerLayout) / 背景颜色。
     * v2 原只有 layout×palette 单选，这里补「主屏背景」。
     * 主题列表来自 UltraThemePackage（参照实现 7.E() 读主题包）；选中即切换并持久化。
     * 按 y74.java:64-126 对齐可见条件与文案——「主屏背景」在主题含 centerLayouts 时就显示
     * （:77-78），当前 center_layout 找不到对应项时显示「跟随 iPhone」（:122），名为 Wallpaper 时显示「内置图案」（:117-119）。
     */
    private fun showClusterThemeDialog() {
        val theme = runCatching { com.carup.car.ultra.UltraThemePackage.loadTheme(this) }.getOrNull()
        val importMimes = arrayOf("application/zip", "application/octet-stream", "*/*")
        val builder = android.app.AlertDialog.Builder(this).setTitle("仪表主题")
        if (theme == null || theme.clusterLayouts.isEmpty()) {
            builder.setMessage("未安装 Ultra 主题包。可导入主题包 (.zip)，或在仪表工具中安装内置主题。")
                .setPositiveButton("导入主题包 (.zip)") { d, _ -> d.dismiss(); clusterThemeImport.launch(importMimes) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val curSel = com.carup.car.ultra.UltraThemePackage.currentSelection(this, theme)
        val curLayout = theme.clusterLayouts.firstOrNull { it.id == curSel?.layoutId }
        // y74.java:77-78：主题含主屏布局就显示「主屏背景」（不看有没有背景图）。
        val hasCenterLayouts = theme.centerLayouts.isNotEmpty()
        val usp = getSharedPreferences("hqplay_ultra", MODE_PRIVATE)
        val curCL = usp.getString("center_layout", "") ?: ""
        val curCenter = theme.centerLayouts.firstOrNull { it.id == curCL }
        // y74.java:116-122：当前主屏布局找不到 → 「跟随 iPhone」；名字是 Wallpaper → 「内置图案」。
        val curCLName = when {
            curCenter == null -> "跟随 iPhone"
            curCenter.name == "Wallpaper" -> "内置图案"
            else -> curCenter.name
        }
        // 参照实现 y74：款式：X / 颜色：Y / 主屏背景：Z
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        items.add("款式：" + (curLayout?.name ?: curSel?.layoutId.orEmpty().ifBlank { "未选择" }))
        actions.add { chooseClusterLayout(theme) }
        items.add("颜色：" + (curSel?.paletteId.orEmpty().ifBlank { "未选择" }))
        actions.add { chooseClusterPalette(theme) }
        if (hasCenterLayouts) {
            items.add("主屏背景：" + curCLName)
            actions.add { chooseCenterLayout(theme) }
        }
        items.add("导入主题包 (.zip)…")
        actions.add { clusterThemeImport.launch(importMimes) }
        builder.setItems(items.toTypedArray()) { d, which -> d.dismiss(); actions[which]() }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 参照实现 y74.chooseLayout：款式（clusterLayout）单选；含 MapsMedia 时仅保留全屏地图，防止误切黑屏双表盘。 */
    private fun chooseClusterLayout(theme: com.carup.car.ultra.UltraThemePackage.Theme) {
        val cur = com.carup.car.ultra.UltraThemePackage.currentSelection(this, theme)
        val fullMapOnly = theme.clusterLayouts.filter { layout ->
            layout.name.equals("MapsMedia", ignoreCase = true) ||
                layout.id.equals(com.carup.car.ultra.UltraThemePackage.FULL_MAP_LAYOUT_ID, ignoreCase = true)
        }
        val candidates = fullMapOnly.ifEmpty { theme.clusterLayouts }
        val labels = candidates.map { layout ->
            if (layout.name.equals("MapsMedia", ignoreCase = true) ||
                layout.id.equals(com.carup.car.ultra.UltraThemePackage.FULL_MAP_LAYOUT_ID, ignoreCase = true)
            ) {
                "${layout.name}（全屏地图 · 已锁定）"
            } else {
                layout.name
            }
        }.toTypedArray()
        val checked = candidates.indexOfFirst { it.id == cur?.layoutId }.coerceAtLeast(0)
        android.app.AlertDialog.Builder(this).setTitle("款式")
            .setSingleChoiceItems(labels, checked) { d, which ->
                val tl = candidates[which]
                val pid = cur?.paletteId?.takeIf { tl.palettes.isEmpty() || tl.palettes.contains(it) }
                    ?: tl.palettes.firstOrNull() ?: theme.palettes.keys.firstOrNull() ?: ""
                if (com.carup.car.ultra.UltraThemePackage.selectClusterLayout(this, tl.id, pid)) {
                    hs5ClusterThemeLabel = readClusterThemeLabel()
                    com.carup.car.ultra.UltraEapBridge.applySavedThemeToNative(this)
                    Toast.makeText(this, "款式已锁定为全屏地图：${tl.name}", Toast.LENGTH_SHORT).show()
                }
                d.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    /** 参照实现 y74.choosePalette：颜色（palette）单选，按当前款式可选范围。 */
    private fun chooseClusterPalette(theme: com.carup.car.ultra.UltraThemePackage.Theme) {
        val cur = com.carup.car.ultra.UltraThemePackage.currentSelection(this, theme) ?: return
        val tl = theme.clusterLayouts.firstOrNull { it.id == cur.layoutId } ?: return
        val paletteIds = theme.palettes.keys.filter { tl.palettes.isEmpty() || tl.palettes.contains(it) }.ifEmpty { tl.palettes }
        val labels = paletteIds.toTypedArray()
        val checked = paletteIds.indexOf(cur.paletteId).coerceAtLeast(0)
        android.app.AlertDialog.Builder(this).setTitle("颜色")
            .setSingleChoiceItems(labels, checked) { d, which ->
                if (com.carup.car.ultra.UltraThemePackage.selectClusterLayout(this, tl.id, paletteIds[which])) {
                    hs5ClusterThemeLabel = readClusterThemeLabel()
                    com.carup.car.ultra.UltraEapBridge.applySavedThemeToNative(this)
                    Toast.makeText(this, "颜色已切换：${paletteIds[which]}", Toast.LENGTH_SHORT).show()
                }
                d.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    /**
     * 参照实现 y74.chooseCenterLayout -> l9 / j10 case 1：主屏背景 =「跟随 iPhone」+ 当前主题每个 centerLayout 一项，
     * 不展开壁纸；名为 Wallpaper 时显示「内置图案」。点击时主题已被切走就忽略；写入后没有 Toast。
     * 改前按 centerLayout × wallpaper 展开且没有「跟随 iPhone」。
     */
    private fun chooseCenterLayout(theme: com.carup.car.ultra.UltraThemePackage.Theme) {
        val usp = getSharedPreferences("hqplay_ultra", MODE_PRIVATE)
        val layouts = theme.centerLayouts.map { it.id to it.name }
        val (options, checked) = CenterLayoutChooser.selection(layouts, usp.getString("center_layout", "")) ?: return
        android.app.AlertDialog.Builder(this).setTitle("主屏背景")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), checked) { d, which ->
                d.dismiss()
                val now = runCatching { com.carup.car.ultra.UltraThemePackage.loadTheme(this) }.getOrNull()
                when (CenterLayoutChooser.resolve(options, which, theme.id, now?.id, now?.centerLayouts?.map { it.id }.orEmpty())) {
                    CenterLayoutChooser.Choice.FollowIphone -> {
                        usp.edit().putString("center_layout", "").putString("center_layout_wallpaper", "").apply()
                        com.carup.car.ultra.UltraEapBridge.applySavedThemeToNative(this)
                    }
                    is CenterLayoutChooser.Choice.Layout -> {
                        val id = options[which].id
                        // 参照实现 p74.j(id, null)：换布局时配色交给主题按默认解析（hs5 selectCenterLayout 同款），不指定壁纸。
                        if (com.carup.car.ultra.UltraThemePackage.selectCenterLayout(this, id, null)) {
                            usp.edit().putString("center_layout_wallpaper", "").apply()
                            com.carup.car.ultra.UltraEapBridge.applySavedThemeToNative(this)
                        }
                    }
                    CenterLayoutChooser.Choice.Ignore -> appendLog("Center layout choice ignored: theme changed")
                }
            }.setNegativeButton("取消", null).show()
    }

    /**
     * 设置页「取消」= 参照实现 oz case 11（oz.java:139-145）→ ia.r0（ia.java:2602-2725）+ y()（CarPlayHostActivity.java:3817-3850）。
     * ① 用打开设置页时的快照（openSettingsMenu 的 prefsSnapshot）按定义表把偏好写回（v2 是切换即落盘，参照实现是草稿，这一步是 v2 特有的）；
     * ② restoreSettingsBaseline(refreshDisplaySize = false) 重读偏好并回填控件（= r0 的 F() + 重建 / 回填），日夜、全屏随之回到快照值；
     *    显示尺寸只回填字段、不触发重排（页面打开期间改的尺寸本来就没应用到当前会话，下次连接生效）；
     * ③ 切换时会立即触发动作的几项按重读后的值重新施加，只做值变了的；其中常驻开关（KeepAliveBoot.setKeepAlive）会连带写偏好，
     *    所以它的两个键在施加之后按快照再写一遍（SettingsRollback.lateRestores）；
     * ④ finishSettingsMenu(reconnect = false) 关页：有活动的 CarPlay 会话时只置「下次连接生效」标志并返回。
     * 本方法不调用重连 / 拆会话 / 改协商的方法，CarPlay 连接保持（SettingsCancelPathTest 对函数体做断言）。
     */
    private fun cancelSettingsMenu() {
        if (!menuOpen) return
        val snapshot = prefsSnapshot ?: return
        val before = runtimeSettingSwitches()
        val restores = SettingsRollback.plan(snapshot, SettingsRollback.snapshot(this, snapshotPrefFiles))
        SettingsRollback.apply(this, restores)
        restoreSettingsBaseline(refreshDisplaySize = false)
        val reapply = SettingsRollback.reapplyPlan(before, runtimeSettingSwitches())
        reapply.keepAliveTo?.let { KeepAliveBoot.setKeepAlive(this, it) }
        reapply.clusterWindowTo?.let { on ->
            runCatching { if (on) UltraClusterWindow.prepare(this) else UltraClusterWindow.hide() }
        }
        reapply.returnBallTo?.let { on ->
            runCatching {
                if (on) {
                    com.carup.car.panel.CarUpReturnBall.resetSuppressed()
                } else {
                    com.carup.car.panel.CarUpReturnBall.hide()
                }
            }
        }
        if (reapply.hudForwardingTo == false) {
            runCatching { FawNavigationBridge.onHudForwardingDisabled() }
        }
        reapply.hudCallForwardingTo?.let { on ->
            runCatching { FawHudCallBridge.onHudCallForwardingChanged(on) }
        }
        reapply.audioFocusTo?.let { on ->
            CarPlayBackgroundSession.audioFocus(this).setEnabled(on)
            CarPlayBackgroundSession.snapshot()?.sink?.setAudioFocusEnabled(on)
        }
        reapply.diagnosticLoggingTo?.let { on ->
            if (on) LogcatCaptureService.start(applicationContext) else LogcatCaptureService.stop()
            syncMicrophoneDiagnosticSwitch()
        }
        updateMediaMetricsOverlay()
        if (reapply.keepAliveTo != null) {
            // setKeepAlive 会连带把 user_disabled 写成 !enabled（KeepAliveBoot.java:183-186）：常驻开关的偏好按快照再写一遍；
            // 快照里用户没有手动关过时，守护服务按原样补启（KeepAliveBoot.java:163-178）
            SettingsRollback.apply(this, SettingsRollback.lateRestores(restores))
            runCatching { KeepAliveBoot.ensureGuardRunning(this) }
        }
        Toast.makeText(this, SettingsRollback.CANCEL_TOAST, Toast.LENGTH_LONG).show()
        finishSettingsMenu(SettingsRollback.CANCEL_TOAST, reconnect = false)
        prefsSnapshot = null
    }

    /** 取消回滚时需要重新施加运行时效果的那几个开关的当前值。 */
    private fun runtimeSettingSwitches() = SettingsRollback.RuntimeSwitches(
        keepAlive = hs5KeepAliveEnabled,
        clusterWindow = hs5ClusterEnabled || clusterMirrorMain,
        returnBall = hs5ReturnBallEnabled,
        hudForwarding = hs5HudForwardingEnabled,
        hudCallForwarding = hs5HudCallForwardingEnabled,
        audioFocus = audioFocusEnabled,
        diagnosticLogging = diagnosticLoggingEnabled,
    )

    private fun closeSettingsMenu() {
        if (!menuOpen) return
        stopVehicleDiagnostics()
        runCatching { persistMenuSettings() }
        val profileJson = vehicleProfileJson
        val profileSource = vehicleProfileSource
        if (profileJson.isNotBlank()) {
            val app = applicationContext
            Thread({
                runCatching {
                    VehicleProfileRepository(app).save(
                        VehicleProfileRepository.Selection(profileJson, profileSource),
                    )
                }
            }, "CarUp-SaveVehicleProfile").apply {
                isDaemon = true
                start()
            }
        }
        settingsBaseline = null
        prefsSnapshot = null
        finishSettingsMenu("设置已自动保存（下次连接生效）", reconnect = false)
    }

    private fun finishSettingsMenu(prefix: String, reconnect: Boolean) {
        if (!menuOpen) return
        stopMicrophoneGainTest()
        menuOpen = false
        threeFingerDetector.reset()
        resetHostGestures()
        settingsCategory = null
        audioQualityOpen = false
        audioQualityChecking = false
        audioQualityProbeJob?.cancel()
        audioQualityProbeJob = null
        gestureOverlay?.visibility = View.VISIBLE
        updateWebDisplayPreviews()
        updateDebugOverlays()
        clearScreenLogs()
        val needReconnect = reconnect || pendingReconnectAfterMenu
        pendingReconnectAfterMenu = false
        if (needReconnect) {
            userCancelledConnect = false
            userInitiatedConnect = true
            Hs5SessionState.setUserStopped(false)
            // 按钮状态同步：重连过程中立即显示「连接中 · 点击取消」
            connectStarting = true
            setConnectionStage("正在重新连接…")
        }
        val activeController = controller
        if (!needReconnect && activeController != null && !activeController.isClosed()) {
            // 参照实现 V():1574：CarPlay 保持连接期间保存的设置「下次连接生效」→ 置待应用标志（b3）。
            // 之后页面被返回键关掉又重新打开（会话由后台保留）而后台已无 CarPlay 连接时立即应用，见 adoptBackgroundSession()。
            pendingNextConnectionSettings = true
            appendLog("$prefix; resuming existing CarPlay session")
            if (prefix.contains("自动保存")) {
                Toast.makeText(this, "设置已保存，部分画质/音频改动将在下次连接生效", Toast.LENGTH_SHORT).show()
            }
            return
        }
        appendLog(
            "$prefix; starting a fresh handshake at " +
                "${CarPlayDisplayScale.label(displayScaleTenths)} with " +
                (if (hevcEnabled) "HEVC (H.265)" else "H.264") +
                ", MFI ${mfiTargetLabel(mfiTarget)}" +
                ", Wi-Fi session ${hotspotModeLabel(wirelessHotspotMode)}",
        )
        if (handshakeResetInProgress) {
            startAfterHandshakeReset = true
        } else if (activeController != null) {
            restartCarPlay(prefix)
        } else {
            maybeStartCarPlay()
        }
        if (needReconnect) {
            // 兜底：若条件不满足没有真正创建 controller，稍后恢复按钮（避免一直停在「连接中」）
            mainHandler.postDelayed({
                if (controller == null && !handshakeResetInProgress) connectStarting = false
            }, 4000L)
        }
    }

    private fun exitApplication() {
        if (shuttingDown.get()) return
        if (menuOpen) {
            runCatching {
                persistMenuSettings()
                VehicleProfileRepository(this).save(VehicleProfileRepository.Selection(vehicleProfileJson, vehicleProfileSource))
            }
        }
        runCatching { com.carup.car.cluster.HqViewFocusHold.release(applicationContext) }
        runCatching {
            Hs5VehicleLifecycleGuard.reEnableBtForWireless(applicationContext, "exit-application")
        }
        runCatching {
            com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(
                applicationContext,
                "exit-application",
                true,
            )
        }
        finishAndRemoveTask()
        shutdown(terminateProcess = true, reason = "settings exit application")
    }

    private fun shutdown(terminateProcess: Boolean, reason: String) {
        if (!shuttingDown.compareAndSet(false, true)) return
        userInitiatedConnect = false
        controllerAsyncBuildInFlight = false
        connectStarting = false
        stopMicrophoneGainTest()
        restartGeneration += 1
        mainHandler.removeCallbacks(applyDisplaySize)
        nightModeNudgeRunnable?.let { mainHandler.removeCallbacks(it) }
        nightModeNudgeRunnable = null
        btEnablePollRunnable?.let { mainHandler.removeCallbacks(it) }
        btEnablePollRunnable = null
        val oldController = controller
        val oldSink = sink
        // 收尾在这里做完（补上 activeAirPlaySession、HUD 电话复位与 Ultra 会话态），
        // 旧会话的迟到回调被代际守卫拦下后不再负责补做。
        releaseSessionState(null)
        clearUsbDetachState()
        CarPlayBackgroundSession.clear(oldController)
        controller = null
        viewAreas = null
        sink = null
        Log.i(TAG, "shutdown reason=$reason terminateProcess=$terminateProcess")
        executeTeardown {
            oldController?.close()
            val clean = oldController?.awaitClosed(CONTROLLER_CLOSE_TIMEOUT_MILLIS) ?: true
            oldSink?.close()
            Hs5PowerApController.notifyCarPlayTeardownDone()
            sessionLog.append("CarPlay stopped; clean=$clean")
            if (terminateProcess) {
                runCatching { com.carup.car.panel.CarUpReturnBall.onAppExit() }
                airPlayCommandExecutor.shutdown()
                applicationContext.stopService(Intent(applicationContext, CarPlayVpnService::class.java))
                LogcatCaptureService.stop()
                // 保活服务是 START_STICKY，不停掉会被系统重启，
                // 传输切换轮询 3 秒内就把宿主拉回前台。必须在 killProcess 之前调用。
                runCatching { com.carup.car.keepalive.CarUpKeepAliveService.stopForHostShutdown(applicationContext) }
                sessionLog.close()
                Log.i(TAG, "shutdown complete clean=$clean")
                teardownExecutor.shutdown()
                Process.killProcess(Process.myPid())
            } else {
                Log.i(TAG, "suspend complete clean=$clean")
            }
        }
    }

    private fun attachSurface(surface: Surface) = attachDisplaySurface(SCREEN_TYPE_MAIN, surface)

    private fun attachDisplaySurface(type: Int, surface: Surface) {
        val outputs = CarPlayWebDisplayFactory.find(sink)
        if (outputs?.owns(type) == true) outputs.preview(type, surface) else sink?.setSurface(type, surface)
    }

    private fun detachSurface(type: Int, surface: Surface) {
        val outputs = CarPlayWebDisplayFactory.find(sink)
        if (outputs?.owns(type) == true) outputs.releasePreview(type, surface) else sink?.clearSurface(type, surface)
    }

    private fun updateWebDisplayPreviews() {
        val view = videoView
        view?.visibility = if (!mainWebDisplay.enabled || mainWebDisplay.preview) View.VISIBLE else View.INVISIBLE
        val area = videoArea
        val placement = mainFrame?.let { mainAreaPlacement(it.width, it.height) }
        if (view != null && area != null) {
            // The decoder output fills the SurfaceView, so the view spans the whole stream while
            // its parent spans the active area. The parent clips the hole the view punches in the
            // opaque window, which hides the rest of the stream.
            if (placement == null) {
                placeView(area, 0, 0, MATCH_PARENT, MATCH_PARENT)
                placeView(view, 0, 0, MATCH_PARENT, MATCH_PARENT)
            } else {
                val (rect, share) = placement
                placeView(area, rect[0].roundToInt(), rect[1].roundToInt(), rect[2].roundToInt(), rect[3].roundToInt())
                placeView(view, 0, 0, (rect[2] / share[0]).roundToInt(), (rect[3] / share[1]).roundToInt())
            }
        }
        clusterPreviewWindow?.let { window ->
            val shown = clusterWebDisplay.enabled && clusterWebDisplay.preview
            window.visibility = if (shown && !clusterPreviewCollapsed) View.VISIBLE else View.GONE
            clusterPreviewHandle?.visibility = if (shown && clusterPreviewCollapsed) View.VISIBLE else View.GONE
            layoutClusterWindow()
        }
        currentSurface?.let { webDisplays?.preview(SCREEN_TYPE_MAIN, it) }
        clusterPreviewSurface?.let { webDisplays?.preview(SCREEN_TYPE_ALT, it) }
    }

    private fun fullFrameParams() = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.TOP or Gravity.LEFT)

    /** Moves a child of a FrameLayout, requesting layout only when its placement changes. */
    private fun placeView(view: View, left: Int, top: Int, width: Int, height: Int) {
        val params = view.layoutParams as FrameLayout.LayoutParams
        if (params.leftMargin == left && params.topMargin == top && params.width == width && params.height == height) return
        params.leftMargin = left
        params.topMargin = top
        params.width = width
        params.height = height
        view.layoutParams = params
    }

    /**
     * Where the main stream's active area is drawn in a view of this size, as
     * [left, top, width, height], plus the area's [width, height] share of the stream. Null when
     * the stream simply fills the view.
     */
    private fun mainAreaPlacement(viewWidth: Int, viewHeight: Int): Pair<DoubleArray, DoubleArray>? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        if (mainWebDisplay.enabled) {
            return CarPlayTouchMapper.contentRect(viewWidth, viewHeight, mainWebDisplay.width, mainWebDisplay.height) to
                doubleArrayOf(1.0, 1.0)
        }
        val areas = viewAreas ?: return null
        val index = controller?.viewAreaIndex?.takeIf { it in 0 until areas.size } ?: return null
        val area = areas.areas[index]
        val share = doubleArrayOf(
            area.widthPixels.toDouble() / areas.widthPixels,
            area.heightPixels.toDouble() / areas.heightPixels,
        )
        // The area's own activity size fills the view; any other size (inside the envelope) is
        // letterboxed so the phone's layout keeps its aspect ratio.
        val rect = if (areas.activitySize(index) == (viewWidth to viewHeight)) {
            doubleArrayOf(0.0, 0.0, viewWidth.toDouble(), viewHeight.toDouble())
        } else {
            CarPlayTouchMapper.contentRect(viewWidth, viewHeight, area.widthPixels, area.heightPixels)
        }
        return rect to share
    }

    private fun setClusterPreviewCollapsed(collapsed: Boolean) {
        clusterPreviewCollapsed = collapsed
        updateWebDisplayPreviews()
    }

    private fun resetHostGestures() {
        mainHandler.removeCallbacks(gestureTimer)
        gestures.reset()
        heldTouches.clear()
        edgeSettingsGestureEligible = false
    }

    private fun scheduleGestureTimer() {
        mainHandler.removeCallbacks(gestureTimer)
        val next = gestures.nextDeadlineMs() ?: return
        val delay = (next - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        mainHandler.postDelayed(gestureTimer, delay)
    }

    private fun sendCarPlayContacts(contacts: List<com.shilapi.xcertplay.airplay.AirPlayContact>): Boolean {
        if (mainWebDisplay.enabled && !mainWebDisplay.preview) return false
        return controller?.sendTouch(contacts) ?: false
    }

    private fun flushHeldTouches(): Boolean {
        if (heldTouches.isEmpty()) return false
        val last = heldTouches.lastOrNull()
        heldTouches.clear()
        if (last == null) return false
        return sendCarPlayContacts(last)
    }

    private fun applyGesture(
        decision: CarPlayGestures.Decision,
        contacts: List<com.shilapi.xcertplay.airplay.AirPlayContact>?,
    ): Boolean {
        return when (decision.action) {
            CarPlayGestures.Action.OPEN_MENU -> {
                heldTouches.clear()
                appendLog("${decision.why ?: "Gesture"}: opening settings")
                openSettingsMenu()
                false
            }
            CarPlayGestures.Action.RELEASE_CARPLAY -> {
                heldTouches.clear()
                appendLog("Three-finger swipe tracking started")
                sendCarPlayContacts(emptyList())
            }
            CarPlayGestures.Action.DROP -> {
                heldTouches.clear()
                false
            }
            CarPlayGestures.Action.HOLD -> {
                if (contacts != null) heldTouches.add(contacts)
                false
            }
            CarPlayGestures.Action.FLUSH -> flushHeldTouches()
            CarPlayGestures.Action.FLUSH_AND_FORWARD -> {
                val flushed = flushHeldTouches()
                val forwarded = if (contacts != null) sendCarPlayContacts(contacts) else false
                forwarded || flushed
            }
            CarPlayGestures.Action.FORWARD -> {
                if (contacts != null) sendCarPlayContacts(contacts) else false
            }
        }
    }

    private fun mapHostTouchContacts(
        view: View,
        event: MotionEvent,
    ): List<com.shilapi.xcertplay.airplay.AirPlayContact> {
        if (mainWebDisplay.enabled && !mainWebDisplay.preview) {
            return emptyList()
        }
        val placement = mainAreaPlacement(view.width, view.height)
        return if (placement == null) {
            CarPlayTouchMapper.contacts(event, view.width, view.height)
        } else {
            // Touch is normalized to the active area, then to the whole declared display.
            val (rect, share) = placement
            CarPlayTouchMapper.contacts(event, rect)
                .map { it.copy(x = it.x * share[0], y = it.y * share[1]) }
        }
    }

    private fun onHostTouch(view: View, event: MotionEvent): Boolean {
        if (menuOpen) return true
        // 参照实现 rz.onTouch（rz，字节码 98-108）：b1 != null && b1.D()（视频播放态）→ return true（屏蔽触摸，不转发 iPhone）
        if (controller?.isVideoPlaybackActive() == true) return true

        val phase = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestures.metrics = CarPlayGestures.Metrics(
                    topZonePx = (view.height / 6f).coerceAtLeast(1f),
                    edgePx = dp(24).toFloat(),
                    swipePx = dp(64).toFloat(),
                    threeFingerSwipePx = dp(56).coerceAtLeast(48).toFloat(),
                    pinchPx = dp(30).toFloat(),
                    slopPx = ViewConfiguration.get(this).scaledTouchSlop.toFloat(),
                )
                heldTouches.clear()
                edgeSettingsGestureEligible = shouldCaptureLeftEdgeSettingsGesture(
                    moreGesturesEnabled = moreGesturesToSettings,
                    x = event.x,
                    y = event.y,
                    width = view.width,
                    height = view.height,
                )
                CarPlayGestures.Phase.DOWN
            }
            MotionEvent.ACTION_UP -> CarPlayGestures.Phase.UP
            MotionEvent.ACTION_MOVE -> CarPlayGestures.Phase.MOVE
            MotionEvent.ACTION_CANCEL -> CarPlayGestures.Phase.CANCEL
            MotionEvent.ACTION_POINTER_DOWN -> CarPlayGestures.Phase.POINTER_DOWN
            MotionEvent.ACTION_POINTER_UP -> CarPlayGestures.Phase.POINTER_UP
            else -> return true
        }

        val contacts = mapHostTouchContacts(view, event)

        var openSettingsFromLeftEdge = false
        if (edgeSettingsGestureEligible) {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    edgeSettingsGestureEligible = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount != 1 || event.x !in 0f..(view.width / 8f)) {
                        edgeSettingsGestureEligible = false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    openSettingsFromLeftEdge = shouldOpenMenuOnLeftEdgeUp(
                        eligible = edgeSettingsGestureEligible,
                        x = event.x,
                        y = event.y,
                        width = view.width,
                        height = view.height,
                    )
                    edgeSettingsGestureEligible = false
                }
            }
        }

        val fingers = ArrayList<CarPlayGestures.Finger>(event.pointerCount)
        for (i in 0 until event.pointerCount) {
            fingers.add(CarPlayGestures.Finger(event.getPointerId(i), event.getX(i), event.getY(i)))
        }
        val decision = gestures.decide(phase, fingers, event.eventTime)

        val queued = applyGesture(decision, contacts)
        scheduleGestureTimer()
        if (openSettingsFromLeftEdge) {
            openSettingsMenu()
        }
        if (phase != CarPlayGestures.Phase.MOVE) {
            val why = decision.why?.let { " ($it)" } ?: ""
            Log.i(
                TAG,
                "touch action=${MotionEvent.actionToString(event.actionMasked)} " +
                    "pointers=${event.pointerCount} decision=${decision.action}$why queued=$queued",
            )
        }
        return true
    }

    private fun onScreenStreamStateChanged(generation: Int, type: Int, active: Boolean) {
        runOnUiThread {
            if (shuttingDown.get() || generation != restartGeneration) return@runOnUiThread
            if (active) {
                activeScreenStreamTypes.add(type)
            } else {
                activeScreenStreamTypes.remove(type)
            }
            // （参照实现 xz.java:38-61）流开始 / 停止各写一行，110 开始再记界面已连接与尺寸
            appendLog(
                HostStreamStateLog.streamState(
                    started = active,
                    type = type,
                    mainSurfaceValid = currentSurface?.isValid == true,
                    clusterSurfaceValid = hs5ClusterSurface?.isValid == true,
                ),
            )
            if (active && type == SCREEN_TYPE_MAIN) {
                activeDisplaySize?.let { size -> appendLog(HostStreamStateLog.mainConnected(size.width, size.height)) }
                // 注意：RTSP SETUP(110) 成功时视频首帧尚未到达、无线 RFCOMM 可能仍在收尾；
                // 关蓝牙与占语音焦点统一下沉到 onScreenFirstFrame(110) + WirelessActive（含 1.5s 直连兜底）。
                if (mainFirstFrameReceived) {
                    runCatching { com.carup.car.cluster.HqViewFocusHold.acquire(applicationContext) }
                    maybeTriggerMainStreamBtDisable(allowFallbackWithoutWirelessActive = false)
                }
            } else if (!active && type == SCREEN_TYPE_MAIN) {
                mainFirstFrameReceived = false
                mainHandler.removeCallbacks(mainStreamBtDisableFallback)
                runCatching { com.carup.car.cluster.HqViewFocusHold.release(applicationContext) }
            }
            if (!active && type == SCREEN_TYPE_ALT) {
                // 参照实现 xz.java:74-84：Ultra 会话且主屏流还在时清路线并保持仪表覆盖层，否则隐藏。
                // v2 的覆盖层显隐在 hs5 UltraMerchantPresentation 里按 111 流显隐，:common 这边只记下是哪个分支。
                appendLog(
                    HostStreamStateLog.clusterStoppedBranch(
                        ultraSession = hs5UltraSessionActive,
                        mainStreamActive = SCREEN_TYPE_MAIN in activeScreenStreamTypes,
                    ),
                )
            }
            if (type == SCREEN_TYPE_ALT) {
                // 与参照实现 F3.contains(111) 对齐：把 111 的推流状态发布给仪表窗口
                Hs5SessionState.setClusterStreamActive(active)
            }
            updateDebugOverlays()
        }
    }

    private fun onScreenFirstFrame(generation: Int, type: Int) {
        runOnUiThread {
            if (shuttingDown.get() || generation != restartGeneration) return@runOnUiThread
            if (type != SCREEN_TYPE_MAIN) return@runOnUiThread
            mainFirstFrameReceived = true
            runCatching { com.carup.car.cluster.HqViewFocusHold.acquire(applicationContext) }
            if (!maybeTriggerMainStreamBtDisable(allowFallbackWithoutWirelessActive = false)) {
                mainHandler.removeCallbacks(mainStreamBtDisableFallback)
                mainHandler.postDelayed(mainStreamBtDisableFallback, 1_500L)
            }
        }
    }

    private fun maybeTriggerMainStreamBtDisable(allowFallbackWithoutWirelessActive: Boolean): Boolean {
        if (shuttingDown.get() || !mainFirstFrameReceived) return false
        if (SCREEN_TYPE_MAIN !in activeScreenStreamTypes || !Hs5SessionState.isSessionActive()) return false
        val needsWirelessHandoff = wirelessEnabled && !Hs5SessionState.isWiredActive()
        if (needsWirelessHandoff && !wirelessHandoffCompleted && !allowFallbackWithoutWirelessActive) {
            return false
        }
        mainHandler.removeCallbacks(mainStreamBtDisableFallback)
        runCatching { Hs5VehicleLifecycleGuard.onMainStreamActive(applicationContext) }
        runCatching { Hs5LocalApCoordinator.onCarPlayConnected() }
        return true
    }

    private fun setStatus(message: String) {
        runOnUiThread {
            setConnectionStage(message)
            appendLog(message)
        }
    }

    private fun setConnectionStage(message: String) {
        connectionStatus = message
        updateDebugOverlays()
    }

    /** Re-derives what the overlay shows; the Compose layer reads the state set here. */
    private fun updateDebugOverlays() {
        if (SCREEN_TYPE_MAIN !in activeScreenStreamTypes) {
            mainHandler.removeCallbacks(revealMainStream)
            mainStreamReadyAt = 0L
            mainStreamActive = false
            updateKeepScreenOn(false)
        } else if (!mainStreamActive) {
            if (mainStreamReadyAt == 0L) mainStreamReadyAt = SystemClock.uptimeMillis()
            maybeRevealMainStream()
            return
        }
        if (mainStreamActive) {
            applyFullscreenMode()
        } else {
            applySystemBarAppearance()
        }
        updateMediaMetricsOverlay()
    }

    /**
     * Video replaces the home screen only once the handshake list has shown its last record for
     * LOG_FRAME_MILLIS, so the final step is seen; a session that never stops logging waits at
     * most MAIN_STREAM_REVEAL_MAX_WAIT_MILLIS.
     */
    private fun maybeRevealMainStream() {
        mainHandler.removeCallbacks(revealMainStream)
        if (mainStreamActive || SCREEN_TYPE_MAIN !in activeScreenStreamTypes) return
        if (debugLogsEnabled) {
            val now = SystemClock.uptimeMillis()
            val pending = synchronized(pendingScreenLogsLock) { pendingHandshakeLogs.isNotEmpty() }
            val settledAt = if (pending || timelineDirty) now + LOG_FRAME_MILLIS else lastTimelinePublishAt + LOG_FRAME_MILLIS
            val revealAt = minOf(settledAt, mainStreamReadyAt + MAIN_STREAM_REVEAL_MAX_WAIT_MILLIS)
            if (revealAt > now) {
                mainHandler.postDelayed(revealMainStream, revealAt - now)
                return
            }
        }
        mainStreamReadyAt = 0L
        mainStreamActive = true
        hadLivePicture = true
        userLeftReconnectToHome = false
        reconnectAttempts = 0
        reconnectAttemptCount = 0
        ReconnectBackoffPolicy.markConnectedOnce(applicationContext)
        updateKeepScreenOn(true)
        if (mainStreamActive) {
            applyFullscreenMode()
        } else {
            applySystemBarAppearance()
        }
        updateMediaMetricsOverlay()
    }

    private fun updateKeepScreenOn(keepOn: Boolean) {
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun cancelMultiIphoneFallback() {
        multiIphoneFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        multiIphoneFallbackRunnable = null
    }

    private fun isUsbAutoConfirmEnabled(): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull()
        // 参照实现 d10.java:49-51 按 : 拆开后与完整组件名全等，改前是短类名子串匹配。
        return UsbAutoConfirmPolicy.serviceEnabled(enabled, UsbAutoConfirmPolicy.component(packageName))
    }

    private fun showUsbAutoConfirmToast(text: String) {
        usbAutoConfirmToast?.cancel()
        usbAutoConfirmToast = Toast.makeText(this, text, Toast.LENGTH_LONG).also { it.show() }
    }

    /**
     * 参照实现 j10（字节码 166-180）先提示「正在通过车机本机 adb 启用…」，线程结束后
     * ye（字节码 1265-1329）按结果给文案；开启没生效时说「失败：<原因>——可再点开关选「前往系统设置」手动开启」，
     * 不自动跳系统设置。改前开启未生效也说成「已关闭 USB 自动确认」，出异常还会直接跳设置。
     */
    private fun toggleUsbAutoConfirmViaLocalAdb(enable: Boolean) {
        val component = UsbAutoConfirmPolicy.component(packageName)
        val wasEnabled = isUsbAutoConfirmEnabled()
        showUsbAutoConfirmToast(UsbAutoConfirmPolicy.progressNotice(enable))
        Thread(
            {
                var failure: String? = null
                try {
                    com.carup.car.usb.LocalAdbClient.setAccessibilityServiceEnabled(applicationContext, component, enable)
                } catch (error: Exception) {
                    failure = error.message ?: error.javaClass.simpleName
                }
                val refreshed = isUsbAutoConfirmEnabled()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    usbAutoConfirmEnabled = refreshed
                    val label = UsbAutoConfirmPolicy.resultNotice(enable, wasEnabled, refreshed, failure)
                    showUsbAutoConfirmToast(label)
                    appendLog(label)
                }
            },
            "carup-local-adb-a11y",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** 无障碍开启引导轮询状态（参照实现 p10：计数器 m33.X + 起点布尔值）。 */
    private var a11yPollBaseline = false
    private var a11yPollTries = 0
    private val a11yPollRunnable = object : Runnable {
        override fun run() {
            val enabled = isUsbAutoConfirmEnabled()
            if (HostLifecyclePolicy.a11yPollChanged(enabled, a11yPollBaseline)) {
                // 变化即回调：刷新「USB 自动确认」状态
                a11yPollBaseline = enabled
                usbAutoConfirmEnabled = enabled
                appendLog("USB auto confirm accessibility ${if (enabled) "enabled" else "disabled"}")
                return
            }
            a11yPollTries++
            if (!HostLifecyclePolicy.a11yPollContinues(a11yPollTries)) return
            mainHandler.postDelayed(this, HostLifecyclePolicy.A11Y_POLL_INTERVAL_MS)
        }
    }

    private fun openAccessibilitySettings() {
        val launched = runCatching {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            true
        }.getOrDefault(false)
        if (!launched) {
            Toast.makeText(this, HostLifecyclePolicy.ACCESSIBILITY_SETTINGS_MISSING_TOAST, Toast.LENGTH_SHORT).show()
            // 参照实现 i10 打不开设置页也读基线并起轮询，
            // 用户从别的入口手动打开服务后，开关不用等到下次进设置页才刷新。
        }
        // 参照实现 i10 + p10.java:24-42：跳设置后先等 1200ms，再每 600ms 读一次 enabled_accessibility_services，
        // 最多 100 次，变化即回调（v2 改前只在回到页面时读一次）。
        mainHandler.removeCallbacks(a11yPollRunnable)
        a11yPollBaseline = isUsbAutoConfirmEnabled()
        a11yPollTries = 0
        mainHandler.postDelayed(a11yPollRunnable, HostLifecyclePolicy.A11Y_POLL_FIRST_DELAY_MS)
    }

    private fun scheduleLogFrameLocked() {
        if (logFrameScheduled) return
        logFrameScheduled = true
        mainHandler.postAtTime(logFrame, maxOf(SystemClock.uptimeMillis(), lastLogFrameAt + LOG_FRAME_MILLIS))
    }

    /** Dark bar icons only over our own light surfaces; video and the safe-area editor are dark. */
    private fun applySystemBarAppearance() {
        val reconnectOverlayActive =
            hadLivePicture &&
                !mainStreamActive &&
                !menuOpen &&
                !safeAreaEditorActive &&
                !userCancelledConnect &&
                !userLeftReconnectToHome
        val overThemeSurface =
            !safeAreaEditorActive && !reconnectOverlayActive && (menuOpen || !mainStreamActive)
        val light = overThemeSurface && !darkMode
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun recordHandshake(controllerGeneration: Int, record: HandshakeTimeline.Prepared, atMillis: Long) {
        if (controllerGeneration != restartGeneration) return
        val timeline = handshakeTimeline ?: return
        if (timeline.accept(record, atMillis)) notifyTimelineChanged()
    }

    /** The next log frame publishes the change, together with whatever else arrived. */
    private fun notifyTimelineChanged() {
        timelineDirty = true
        if (!inLogFrame) synchronized(pendingScreenLogsLock) { scheduleLogFrameLocked() }
    }

    private fun failHandshake(title: String, detail: String) {
        val timeline = handshakeTimeline ?: return
        timeline.fail(title, detail, System.currentTimeMillis())
        lastAttemptFailure = timeline.failure?.let { "${it.title}: ${it.detail}" }
        notifyTimelineChanged()
    }

    private fun updateMediaMetricsOverlay() {
        val frame = mainFrame ?: return
        if (!mediaMetricsEnabled) {
            sink?.setMediaMetricsMonitor(null)
            mediaMetricsOverlay?.let(frame::removeView)
            mediaMetricsOverlay = null
            mediaMetricsMonitor = null
            return
        }
        val monitor = mediaMetricsMonitor ?: MediaMetricsMonitor().also {
            mediaMetricsMonitor = it
        }
        sink?.setMediaMetricsMonitor(monitor)
        // The frame-rate axis follows the configured target, which the settings menu can change
        // while the overlay stays alive.
        val overlay = mediaMetricsOverlay ?: MediaMetricsOverlayView(
            this,
            monitor,
            fpsAxisMax = { fps.toFloat() },
        ).also {
            mediaMetricsOverlay = it
            frame.addView(it, metricsLayoutParams(frame.width, frame.height))
        }
        overlay.visibility = if (!menuOpen && !safeAreaEditorActive) View.VISIBLE else View.GONE
        updateMediaMetricsOverlayLayout(frame.width, frame.height)
    }

    private fun updateMediaMetricsOverlayLayout(screenWidth: Int, screenHeight: Int) {
        val overlay = mediaMetricsOverlay ?: return
        val desired = metricsLayoutParams(screenWidth, screenHeight)
        val current = overlay.layoutParams
        if (current.width != desired.width || current.height != desired.height) {
            overlay.layoutParams = desired
        }
    }

    private fun metricsLayoutParams(width: Int, height: Int): FrameLayout.LayoutParams {
        val fallback = resources.displayMetrics
        val panelWidth = (width.takeIf { it > 0 } ?: fallback.widthPixels) / 3
        val panelHeight = (height.takeIf { it > 0 } ?: fallback.heightPixels) / 3
        return FrameLayout.LayoutParams(panelWidth, panelHeight, Gravity.TOP or Gravity.START)
    }

    private fun appendLog(message: String) {
        val now = System.currentTimeMillis()
        appendFileLog(message, now)
        if (debugLogsEnabled && !menuOpen) appendScreenLog(now, message)
    }

    private fun appendScreenLog(timestampMillis: Long, message: String) {
        val summary = ScreenLogPolicy.summary(message) ?: return
        logLines.add(timestampMillis, formattedLogLine(summary, timestampMillis))
        screenLogsDirty = true
        if (!inLogFrame) synchronized(pendingScreenLogsLock) { scheduleLogFrameLocked() }
    }

    private fun appendFileLog(message: String, timestampMillis: Long) =
        sessionLog.appendTimestamped(message, timestampMillis)

    private fun formattedLogLine(message: String, nowMillis: Long): String =
        "${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(nowMillis))}  $message"

    private fun initializeSessionLog() {
        val baseDirectory = getExternalFilesDir(null) ?: filesDir
        val logFile = File(File(baseDirectory, "logs"), "xcertplay.log")
        sessionLog.start(
            logFile,
            "xcertplay log started " +
                "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())} " +
                "pid=${Process.myPid()} path=${logFile.absolutePath}",
            onError = { Log.e(TAG, it) },
        )
        // Reference implementation `vr0.a(z)`: the switch only gates the background logcat capture / event ring;
        // the session file above keeps recording unconditionally. Read the persisted value here
        // because this runs before `loadPersistedSettings()` populates the Compose state.
        if (AirPlayPersistence.loadDiagnosticLoggingEnabled(this)) LogcatCaptureService.start(applicationContext)
        // 这里早于 loadPersistedSettings()，lambda 每次回调时才读落盘值
        syncMicrophoneDiagnosticSwitch()
    }

    private fun refreshLogView(nowMillis: Long) {
        if (!debugLogsEnabled || menuOpen) return
        val cutoff = nowMillis - LOG_RETENTION_MILLIS
        logLines.expireBefore(cutoff)
        screenLogs = logLines.snapshot()

        mainHandler.removeCallbacks(expireOldLogLines)
        logLines.firstTimestampMillis?.let { oldest ->
            val delay = (oldest + LOG_RETENTION_MILLIS - nowMillis + 1L)
                .coerceAtLeast(1L)
            mainHandler.postDelayed(expireOldLogLines, delay)
        }
    }

    private fun clearScreenLogs() {
        synchronized(pendingScreenLogsLock) {
            pendingScreenLogs.clear()
        }
        logLines.clear()
        mainHandler.removeCallbacks(expireOldLogLines)
        screenLogsDirty = false
        screenLogs = emptyList()
    }

    private fun applyFullscreenMode() {
        // Always edge-to-edge: hidden bars never pad the video; Compose pads by safeDrawing.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Update bar icon appearance before hiding bars so InsetsController doesn't re-show them.
        applySystemBarAppearance()
        if (hideTopBar) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val topTypes = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.captionBar()
        val bottomTypes = WindowInsetsCompat.Type.navigationBars()
        if (hideTopBar && hideBottomBar) {
            controller.hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.captionBar())
        } else {
            if (hideTopBar) {
                controller.hide(topTypes)
            } else {
                controller.show(topTypes)
            }
            if (hideBottomBar) {
                controller.hide(bottomTypes)
            } else {
                controller.show(bottomTypes)
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            if (hideTopBar) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_FULLSCREEN
            }
            if (hideBottomBar) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            }
            if (hideTopBar || hideBottomBar) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
        displaysContainer?.let { ViewCompat.requestApplyInsets(it) }
        safeAreaEditor?.let { ViewCompat.requestApplyInsets(it) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // -----------------------------------------------------------------------------------------
    // Compose UI: home, settings (two levels) and safe-area editor chrome
    // -----------------------------------------------------------------------------------------

    private enum class SettingsCategory(val key: String, @param:DrawableRes val icon: Int) {
        CONNECTION("connection", R.drawable.ic_ms_link),
        VEHICLE("vehicle", R.drawable.ic_ms_directions_car),
        AUDIO("audio", R.drawable.ic_ms_graphic_eq),
        DISPLAY("display", R.drawable.ic_ms_display_settings),
        WEB("web", R.drawable.ic_ms_cast),
        IDENTITY("identity", R.drawable.ic_ms_badge),
        WINDOW("window", R.drawable.ic_ms_fullscreen),
        DIAGNOSTICS("diagnostics", R.drawable.ic_ms_bug_report),
        ;

        val title: String get() = tr("settings.category.$key")
        val summary: String get() = tr("settings.category.$key.summary")
    }

    private data class WebDisplayDraft(val width: String, val height: String, val error: Boolean = false)

    @Composable
    private fun HostOverlay() {
        // The home screen stays composed while it fades out over the video already decoding below.
        val homeAlpha = remember { Animatable(if (mainStreamActive) 0f else 1f) }
        LaunchedEffect(mainStreamActive) {
            if (mainStreamActive) {
                homeAlpha.animateTo(0f, tween(STREAM_REVEAL_FADE_MILLIS, easing = LinearEasing))
            } else {
                homeAlpha.snapTo(1f)
            }
        }
        val homeVisible = !mainStreamActive || homeAlpha.targetValue != 0f || homeAlpha.isRunning
        var homeLocalApIfaceLive by remember { mutableStateOf(Hs5DevicePolicy.apIfaceName() != null) }
        LaunchedEffect(hotspotStatus.state, hs5AutoApEnabled, hs5AutoApError, homeVisible) {
            if (!homeVisible) return@LaunchedEffect
            val appCtx = applicationContext
            homeLocalApIfaceLive = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                Hs5DevicePolicy.activeLocalApIface(appCtx) != null
            }
        }
        Box(Modifier.fillMaxSize()) {
            if (safeAreaEditorActive) {
                SafeAreaEditorChrome()
            } else {
                if (homeVisible) {
                    val hotspotLive = hotspotStatus.state in setOf(
                        "Ready",
                        "Running",
                        "Active",
                        "Waiting for paired iPhone",
                        "Starting AirPlay service",
                    ) || homeLocalApIfaceLive
                    HongqiHomeScreen(
                        darkMode = darkMode,
                        timeline = handshakeTimeline,
                        revision = timelineRevision,
                        statusText = connectionStatus,
                        isConnecting = !mainStreamActive && !userCancelledConnect && !reconnectExhausted && (controller != null || connectStarting),
                        isResetting = handshakeResetInProgress,
                        btEnabled = homeBluetoothEnabled,
                        isSessionActive = mainStreamActive,
                        reconnectExhausted = reconnectExhausted,
                        hasUsbHost = hasUsbHost,
                        transportMode = hs5TransportMode,
                        detectedUsbIphoneName = detectedUsbIphoneName,
                        bondedIphones = bondedIphones,
                        preferredBtMac = hs5PreferredBtMac,
                        autoApEnabled = hs5AutoApEnabled,
                        autoApReady = hotspotLive,
                        autoApStarting = wirelessHotspotMode != WirelessHotspotMode.TBOX &&
                            hs5AutoApEnabled &&
                            Hs5LocalApCoordinator.isLocalApAutoRunning() &&
                            !hotspotLive &&
                            hs5AutoApError == null,
                        autoApError = hs5AutoApError,
                        hotspotSsid = hotspotStatus.ssid ?: if (hs5AutoApEnabled || manualHotspotUserConfigured) manualHotspotSsid else "",
                        hotspotPassphrase = if (hs5AutoApEnabled || manualHotspotUserConfigured) manualHotspotPassphrase else "",
                        hotspotChannel = hotspotStatus.channel ?: manualHotspotChannelText.toIntOrNull() ?: manualHotspotChannel,
                        manualHotspotConfigured = manualHotspotUserConfigured,
                        videoBadge = "${fps}fps ${if (hevcEnabled) "H.265" else "H.264"}",
                        ultraSessionActive = hs5UltraSessionActive,
                        ultraNegotiatedRounds = hs5UltraNegotiatedRounds,
                        firmwareLabel = hs5FirmwareLabel,
                        isHs5SosCapable = hs5IsSosCapable,
                        logLines = screenLogs,
                        lastAttemptFailure = lastAttemptFailure,
                        wirelessHotspotMode = wirelessHotspotMode,
                        onEnableBluetooth = {
                            val adapter = runCatching {
                                getSystemService(BluetoothManager::class.java)?.adapter
                            }.getOrNull()
                            if (adapter?.isEnabled == true) {
                                homeBluetoothEnabled = true
                                refreshDeviceInventory()
                                timelineRevision++
                            } else if (!ReconnectBackoffPolicy.ensureBtForReconnect(this@CarPlayHostActivity, false)) {
                                openSystemBluetoothSettings()
                            } else {
                                setConnectionStage("正在自动开启车机蓝牙…")
                                val deadlineMs = SystemClock.elapsedRealtime() + 8_000L
                                val poll = object : Runnable {
                                    override fun run() {
                                        if (shuttingDown.get() || isFinishing || isDestroyed) return
                                        val nowOn = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
                                        if (nowOn) {
                                            homeBluetoothEnabled = true
                                            refreshDeviceInventory()
                                            timelineRevision++
                                            return
                                        }
                                        if (SystemClock.elapsedRealtime() < deadlineMs) {
                                            mainHandler.postDelayed(this, 300L)
                                        } else {
                                            openSystemBluetoothSettings()
                                        }
                                    }
                                }
                                mainHandler.postDelayed(poll, 300L)
                            }
                        },
                        onOpenAppPermissions = {
                            openAppPermissionSettings(
                                if (wirelessEnabled) HostLifecyclePolicy.ConnectPermissionGate.NEED_WIRELESS
                                else HostLifecyclePolicy.ConnectPermissionGate.NEED_MICROPHONE,
                            )
                        },
                        onOpenWifiSettings = ::openSystemWifiSettings,
                        onSelectTransport = { mode ->
                            val norm = mode.uppercase(Locale.ROOT)
                            // 选择连接模式只保存偏好并刷新状态，不主动发起连接/重连（连接只由主按钮触发）
                            if (!norm.equals(hs5TransportMode, ignoreCase = true)) {
                                hs5TransportMode = norm
                                Hs5DevicePolicy.saveTransportMode(this@CarPlayHostActivity, norm)
                                val wantWireless = resolveEffectiveWireless(norm)
                                if (wantWireless != wirelessEnabled) {
                                    wirelessEnabled = wantWireless
                                    AirPlayPersistence.saveWirelessEnabled(this@CarPlayHostActivity, wantWireless)
                                    hotspotStatus = HotspotStatus(state = if (wirelessEnabled) "stopped" else "off")
                                    wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
                                    if (!wirelessEnabled) {
                                        vpnReady = CarPlayVpnService.prepare(this@CarPlayHostActivity) == null
                                    }
                                }
                                appendLog("Transport mode set to $norm (applies on next connection)")
                            }
                        },
                        onPrimaryCtaClick = {
                            when {
                                mainStreamActive -> Unit
                                handshakeResetInProgress -> {
                                    startAfterHandshakeReset = true
                                    userCancelledConnect = false
                                    userInitiatedConnect = true
                                    connectStarting = true
                                    setConnectionStage("正在断开上次连接，稍后自动重连…")
                                }
                                !userCancelledConnect && !reconnectExhausted && (controller != null || connectStarting || controllerAsyncBuildInFlight) -> cancelPendingConnect()
                                else -> {
                                    val manualMissing = wirelessEnabled &&
                                        !hs5AutoApEnabled &&
                                        wirelessHotspotMode == WirelessHotspotMode.MANUAL &&
                                        (!manualHotspotUserConfigured ||
                                            manualHotspotSsid.isBlank() ||
                                            (manualHotspotSecurity != ManualHotspotSecurity.OPEN &&
                                                manualHotspotPassphrase.length !in 8..63))
                                    if (manualMissing) {
                                        Toast.makeText(
                                            this@CarPlayHostActivity,
                                            "请先在「无线热点」中保存热点名称和密码",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                        settingsExpandHotspotOnOpen = true
                                        settingsOpenHotspotEditorOnOpen = true
                                        openSettingsMenu()
                                        hongqiSettingsTab = HongqiSettingsTab.CONNECTION
                                    } else {
                                        CarPlayController.clearWirelessHandshakeCooldown()
                                        userInitiatedConnect = true
                                        userCancelledConnect = false
                                        userLeftReconnectToHome = false
                                        Hs5SessionState.setUserStopped(false)
                                        // 每次点击连接前先现场检查麦克风及连接方式权限，缺权立即弹窗/引导，避免无麦建链导致声音走手机
                                        if (ensureConnectPermissionsReady(fromUserClick = true)) {
                                            connectStarting = true
                                            // 立即清掉上一次失败的旧时间线，避免"连接中"时还顶着旧的 WL-01-FAIL 错误卡
                                            handshakeTimeline = null
                                            timelineRevision++
                                            setConnectionStage("正在启动 CarPlay…")
                                            // 先让首帧把「连接中」画出来，随后控制器/媒体/热点全部在后台线程启动，主线程零阻塞
                                            mainHandler.post {
                                                if (shuttingDown.get() || controller != null) {
                                                    connectStarting = false
                                                    return@post
                                                }
                                                if (wirelessEnabled &&
                                                    wirelessHotspotMode != WirelessHotspotMode.TBOX &&
                                                    hs5AutoApEnabled &&
                                                    !Hs5LocalApCoordinator.isLocalApAutoRunning() &&
                                                    Hs5DevicePolicy.activeLocalApIface(this@CarPlayHostActivity) == null &&
                                                    Hs5DevicePolicy.isHs5ExclusiveApDevice(this@CarPlayHostActivity)
                                                ) {
                                                    hs5AutoApError = null
                                                    val appCtx = applicationContext
                                                    Thread({
                                                        runCatching { Hs5LocalApCoordinator.autoStartLocalApOnce(appCtx) }
                                                    }, "carup-ap-manual-start").apply {
                                                        isDaemon = true
                                                        start()
                                                    }
                                                }
                                                when {
                                                    reconnectExhausted -> reconnectManually()
                                                    controller == null -> maybeStartCarPlay()
                                                    else -> restartCarPlay("Manual connect")
                                                }
                                                // 兜底：若上面的路径没有任何启动动作（条件不满足），1.2s 后恢复按钮
                                                mainHandler.postDelayed({
                                                    if (controller == null && !controllerAsyncBuildInFlight) connectStarting = false
                                                }, 1200L)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        onSelectPreferredIphone = { mac ->
                            selectPreferredBluetoothDevice(mac, closeMenuIfConnecting = false)
                        },
                        onOpenBluetoothSettings = ::openInAppBluetoothPairing,
                        // 有线 VPN 授权失败时错误卡上的第二条出路
                        onOpenVpnSettings = ::openVpnSettings,
                        onRetryAutoAp = ::retryHs5LocalApManually,
                        onOpenConnectionSettings = {
                            settingsExpandHotspotOnOpen = true
                            openSettingsMenu()
                            hongqiSettingsTab = HongqiSettingsTab.CONNECTION
                        },
                        onOpenDisplaySettings = {
                            openSettingsMenu()
                            hongqiSettingsTab = HongqiSettingsTab.DISPLAY
                        },
                        onOpenClusterTools = {
                            runCatching {
                                startActivity(Intent(this@CarPlayHostActivity, ClusterToolsActivity::class.java))
                            }
                        },
                        onOpenSettings = {
                            openSettingsMenu()
                            hongqiSettingsTab = HongqiSettingsTab.CONNECTION
                        },
                        missingMicrophonePermission = !homeMicPermissionGranted,
                        missingOverlayPermission = !homeOverlayPermissionGranted,
                        onRequestMicrophonePermission = ::requestMicrophonePermissionForConnect,
                        onRequestOverlayPermission = {
                            overlayPermissionRequested = true
                            openOverlayPermissionSettings()
                        },
                        // Read in the draw phase only: the fade redraws frames without recomposing.
                        modifier = Modifier.graphicsLayer { alpha = if (menuOpen) 0f else homeAlpha.value },
                    )
                }
                if (menuOpen) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        SettingsScreen()
                    }
                } else if (!homeVisible && debugLogsEnabled) {
                    StreamingLogOverlay(screenLogs, Modifier.align(Alignment.BottomStart))
                }
            }
            // Full-screen log viewer sits above the settings page; back / ← Back return to it.
            if (menuOpen && diagnosticLogViewerOpen) {
                DiagnosticLogScreen(
                    onBack = { diagnosticLogViewerOpen = false },
                    onCopied = {
                        Toast.makeText(this@CarPlayHostActivity, tr("settings.diagnostics.copied_toast"), Toast.LENGTH_SHORT).show()
                    },
                )
            }
            ImmersiveEntertainmentOverlay(
                sessionActive = mainStreamActive && !menuOpen && !safeAreaEditorActive,
                // 流停了才算会话结束、才清退在线歌词；开关菜单不算。
                sessionConnected = mainStreamActive,
            )
            val reconnectOverlayVisible =
                hadLivePicture &&
                    !mainStreamActive &&
                    !menuOpen &&
                    !safeAreaEditorActive &&
                    !userCancelledConnect &&
                    !userLeftReconnectToHome
            AnimatedVisibility(
                visible = reconnectOverlayVisible,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(220)),
            ) {
                val reconnectPhoneName = bondedIphones.firstOrNull { (_, mac) ->
                    hs5PreferredBtMac.isNotEmpty() && mac.equals(hs5PreferredBtMac, ignoreCase = true)
                }?.first ?: bondedIphones.firstOrNull()?.first ?: detectedUsbIphoneName ?: "iPhone"
                HongqiReconnectScreen(
                    phoneName = reconnectPhoneName,
                    statusText = connectionStatus,
                    hintText = lastAttemptFailure ?: if (wirelessEnabled) {
                        "请保持手机蓝牙与 CarPlay 热点畅通，正在自动重连…"
                    } else {
                        "请保持数据线连接稳定，正在自动重连…"
                    },
                    isWired = !wirelessEnabled,
                    reconnectAttemptCount = reconnectAttemptCount,
                    isHs5SosCapable = hs5IsSosCapable,
                    wifiConflictMessage = null,
                    onOpenWifiSettings = ::openSystemWifiSettings,
                    onBackHome = { userLeftReconnectToHome = true },
                    onRetryNow = {
                        CarPlayController.clearWirelessHandshakeCooldown()
                        reconnectExhausted = false
                        userLeftReconnectToHome = false
                        reconnectAttempts = 0
                        reconnectAttemptCount = 0
                        if (ensureConnectPermissionsReady(fromUserClick = true)) {
                            if (controller == null) maybeStartCarPlay() else restartCarPlay("Manual quick retry")
                        }
                    },
                    bondedIphones = bondedIphones,
                    preferredBtMac = hs5PreferredBtMac,
                    onSelectPreferredIphone = { mac ->
                        selectPreferredBluetoothDevice(mac, closeMenuIfConnecting = false)
                    },
                )
            }
            if (inAppBtPairingOpen) {
                com.shilapi.xcertplay.ui.settings.InAppBluetoothPairingDialog(
                    darkMode = darkMode,
                    preferredBtMac = hs5PreferredBtMac,
                    onSelectAndConnect = { mac ->
                        selectPreferredBluetoothDevice(mac, closeMenuIfConnecting = true)
                    },
                    onBondedListChanged = { refreshDeviceInventory() },
                    onOpenSystemBluetooth = ::openSystemBluetoothSettings,
                    onDismiss = { inAppBtPairingOpen = false },
                )
            }
            val switchTarget = pendingSwitchIphoneTarget
            if (switchTarget != null) {
                val (targetName, targetMac) = switchTarget
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { pendingSwitchIphoneTarget = null },
                    title = { Text("切换连接的 iPhone") },
                    text = {
                        Text("当前正在连接 CarPlay，是否断开当前手机并立即切换到「$targetName」？")
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                pendingSwitchIphoneTarget = null
                                applyPreferredBluetoothDevice(targetMac, closeMenuIfConnecting = false, forceSwitchActiveSession = false)
                                Toast.makeText(this@CarPlayHostActivity, "已将「$targetName」设为下次连接首选", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Text("仅设为下次首选")
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                pendingSwitchIphoneTarget = null
                                applyPreferredBluetoothDevice(targetMac, closeMenuIfConnecting = true, forceSwitchActiveSession = true)
                            },
                        ) {
                            Text("立即切换")
                        }
                    },
                )
            }
        }
    }

    @Composable
    private fun SettingsScreen() {
        var localApIfaceLive by remember { mutableStateOf(Hs5DevicePolicy.apIfaceName() != null) }
        LaunchedEffect(hotspotStatus.state, hs5AutoApEnabled, hs5AutoApError, menuOpen) {
            val appCtx = applicationContext
            localApIfaceLive = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                Hs5DevicePolicy.activeLocalApIface(appCtx) != null
            }
        }
        val hotspotLive = hotspotStatus.state in setOf(
            "Ready",
            "Running",
            "Active",
            "Waiting for paired iPhone",
            "Starting AirPlay service",
        ) || localApIfaceLive
        ProvideGroupColor(MaterialTheme.colorScheme.surfaceContainerHigh) {
            HongqiSettingsScreen(
                darkMode = darkMode,
                selectedTab = hongqiSettingsTab,
                initialExpandHotspot = settingsExpandHotspotOnOpen,
                initialOpenHotspotEditor = settingsOpenHotspotEditorOnOpen,
                onConsumedHotspotNavigation = {
                    settingsExpandHotspotOnOpen = false
                    settingsOpenHotspotEditorOnOpen = false
                },
                onSelectTab = { tab ->
                    hongqiSettingsTab = tab
                    if (tab != HongqiSettingsTab.AUDIO) audioQualityOpen = false
                },
                isHs5SosCapable = hs5IsSosCapable,
                firmwareLabel = hs5FirmwareLabel,
                bondedIphones = bondedIphones,
                preferredBtMac = hs5PreferredBtMac,
                onSelectPreferredBtMac = { mac ->
                    selectPreferredBluetoothDevice(mac, closeMenuIfConnecting = true)
                },
                onOpenSystemBluetooth = ::openInAppBluetoothPairing,
                onOpenHotspotSystemSettings = {
                    val launched = runCatching {
                        startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                        true
                    }.getOrElse {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                            true
                        }.getOrDefault(false)
                    }
                    if (!launched) {
                        Toast.makeText(this@CarPlayHostActivity, "系统网络设置不可用", Toast.LENGTH_SHORT).show()
                    }
                },
                autoApEnabled = hs5AutoApEnabled,
                onToggleAutoAp = { checked ->
                    hs5AutoApEnabled = checked
                    hs5AutoApError = null
                    Hs5DevicePolicy.setAutoApEnabled(this@CarPlayHostActivity, checked)
                    if (checked) {
                        wirelessHotspotMode = WirelessHotspotMode.EXISTING
                        AirPlayPersistence.saveWirelessHotspotMode(
                            this@CarPlayHostActivity,
                            WirelessHotspotMode.EXISTING,
                        )
                        val appCtx = applicationContext
                        Thread({
                            runCatching { Hs5LocalApCoordinator.autoStartLocalApOnce(appCtx) }
                        }, "carup-ap-toggle-start").apply {
                            isDaemon = true
                            start()
                        }
                    } else {
                        ApInfoBridge.unpinLocalAp()
                        DirectedBonjour.stop()
                        GuestSoftApLauncher.stopLocalApAsync()
                        Hs5LocalApCoordinator.notifyStopped(applicationContext)
                        if (wirelessHotspotMode == WirelessHotspotMode.EXISTING &&
                            !ClusterManagedHotspotProvider.isAvailable(this@CarPlayHostActivity)
                        ) {
                            val manualValid = AirPlayPersistence.isManualHotspotConfigValid(
                                ssid = manualHotspotSsid,
                                passphrase = manualHotspotPassphrase,
                                band = manualHotspotBand,
                                channel = manualHotspotChannel,
                                security = manualHotspotSecurity,
                            )
                            val fallbackMode = if (manualValid) {
                                WirelessHotspotMode.MANUAL
                            } else {
                                AirPlayPersistence.defaultWirelessHotspotMode()
                            }
                            wirelessHotspotMode = fallbackMode
                            AirPlayPersistence.saveWirelessHotspotMode(
                                this@CarPlayHostActivity,
                                fallbackMode,
                            )
                        }
                    }
                },
                autoApReady = hotspotLive,
                autoApStarting = wirelessHotspotMode != WirelessHotspotMode.TBOX &&
                    hs5AutoApEnabled &&
                    Hs5LocalApCoordinator.isLocalApAutoRunning() &&
                    !hotspotLive &&
                    hs5AutoApError == null,
                autoApError = hs5AutoApError,
                onRetryAutoAp = ::retryHs5LocalApManually,
                wirelessEnabled = wirelessEnabled,
                onToggleWireless = ::onWirelessChanged,
                wirelessHotspotMode = wirelessHotspotMode,
                onSelectHotspotMode = ::onHotspotModeSelected,
                wifiHighPerformance = wifiHighPerformanceEnabled,
                onToggleWifiHighPerformance = {
                    wifiHighPerformanceEnabled = it
                    AirPlayPersistence.saveWifiHighPerformanceEnabled(this@CarPlayHostActivity, it)
                },
                manualHotspotSsid = if (manualHotspotUserConfigured) manualHotspotSsid else "",
                manualHotspotPassphrase = if (manualHotspotUserConfigured) manualHotspotPassphrase else "",
                manualHotspotBand = manualHotspotBand,
                manualHotspotChannelText = manualHotspotChannelText,
                manualHotspotSecurity = manualHotspotSecurity,
                manualHotspotError = manualHotspotError,
                manualHotspotConfigured = manualHotspotUserConfigured,
                onSaveManualHotspot = { ssid, pass, band, channelText, sec ->
                    val trimmedSsid = ssid.trim()
                    val trimmedChannel = channelText.trim()
                    val parsedChannel = trimmedChannel.toIntOrNull() ?: -1
                    val err = validateManualHotspotCandidate(trimmedSsid, pass, band, parsedChannel, sec)
                    if (err != null) {
                        manualHotspotError = err
                        Toast.makeText(this@CarPlayHostActivity, err, Toast.LENGTH_SHORT).show()
                    } else {
                        manualHotspotSsid = trimmedSsid
                        manualHotspotUserConfigured = trimmedSsid.isNotEmpty()
                        manualHotspotPassphrase = pass
                        manualHotspotBand = band
                        manualHotspotChannelText = trimmedChannel
                        manualHotspotChannel = parsedChannel
                        manualHotspotSecurity = sec
                        wirelessHotspotMode = WirelessHotspotMode.MANUAL
                        manualHotspotError = null
                        if (hs5AutoApEnabled) {
                            hs5AutoApEnabled = false
                            Hs5DevicePolicy.setAutoApEnabled(this@CarPlayHostActivity, false)
                            ApInfoBridge.unpinLocalAp()
                            DirectedBonjour.stop()
                            Hs5LocalApCoordinator.notifyStopped(applicationContext)
                        }
                        AirPlayPersistence.saveWirelessHotspotMode(this@CarPlayHostActivity, WirelessHotspotMode.MANUAL)
                        AirPlayPersistence.saveManualHotspotSsid(this@CarPlayHostActivity, manualHotspotSsid)
                        AirPlayPersistence.saveManualHotspotPassphrase(this@CarPlayHostActivity, manualHotspotPassphrase)
                        AirPlayPersistence.saveManualHotspotBand(this@CarPlayHostActivity, manualHotspotBand)
                        AirPlayPersistence.saveManualHotspotChannel(this@CarPlayHostActivity, manualHotspotChannel)
                        AirPlayPersistence.saveManualHotspotSecurity(this@CarPlayHostActivity, manualHotspotSecurity)
                        updateManualHotspotFields()
                        appendLog("Saved manual hotspot SSID=$manualHotspotSsid ch=$manualHotspotChannel")
                    }
                },
                autoConnectOnOpen = hs5AutoConnectOnOpen,
                onToggleAutoConnectOnOpen = { checked ->
                    hs5AutoConnectOnOpen = checked
                    Hs5DevicePolicy.setAutoConnectOnOpen(this@CarPlayHostActivity, checked)
                },
                autoStartOnBoot = autoStartOnBoot,
                onToggleAutoStartOnBoot = { checked ->
                    autoStartOnBoot = checked
                    AirPlayPersistence.saveAutoStartOnBoot(this@CarPlayHostActivity, checked)
                    appendLog("Boot auto-start ${if (checked) "enabled" else "disabled"}")
                },
                wiredChargeCurrentMa = hs5WiredCurrentMa,
                onSelectWiredChargeCurrentMa = { ma ->
                    hs5WiredCurrentMa = ma
                    Hs5DevicePolicy.saveWiredChargeCurrentMa(this@CarPlayHostActivity, ma)
                },
                usbAutoConfirmEnabled = usbAutoConfirmEnabled,
                onOpenAccessibilitySettings = {
                    // 参照实现 d10.java:56-88——开启先弹三按钮说明对话框（去系统设置 / 本地 ADB 二选一），
                    // 关闭直接走本地 ADB；状态已经一致时不动。
                    if (usbAutoConfirmEnabled) {
                        toggleUsbAutoConfirmViaLocalAdb(false)
                    } else {
                        usbAutoConfirmDialogVisible = true
                    }
                },
                appearanceMode = hs5AppearanceMode,
                onSelectAppearanceMode = { mode ->
                    if (hs5AutoNightMode) {
                        hs5AutoNightMode = false
                        getSharedPreferences(Hs5DevicePolicy.PREFS_DIPLAY, MODE_PRIVATE)
                            .edit().putBoolean(HongqiHomePage.KEY_AUTO_NIGHT, false).apply()
                    }
                    hs5AppearanceMode = mode
                    Hs5DevicePolicy.saveAppearanceMode(this@CarPlayHostActivity, mode)
                    applyResolvedAppearance()
                },
                autoNightMode = hs5AutoNightMode,
                onToggleAutoNightMode = { enabled ->
                    hs5AutoNightMode = enabled
                    getSharedPreferences(Hs5DevicePolicy.PREFS_DIPLAY, MODE_PRIVATE)
                        .edit().putBoolean(HongqiHomePage.KEY_AUTO_NIGHT, enabled).apply()
                    applyResolvedAppearance()
                },
                clusterEnabled = hs5ClusterEnabled,
                onToggleClusterEnabled = { enabled ->
                    hs5ClusterEnabled = enabled
                    Hs5DevicePolicy.setClusterEnabled(this@CarPlayHostActivity, enabled)
                    if (enabled || clusterMirrorMain) {
                        UltraClusterWindow.prepare(this@CarPlayHostActivity)
                    } else {
                        UltraClusterWindow.hide()
                    }
                },
                clusterMirrorMain = clusterMirrorMain,
                onToggleClusterMirrorMain = { mirror ->
                    clusterMirrorMain = mirror
                    Hs5DevicePolicy.setClusterMirrorMain(this@CarPlayHostActivity, mirror)
                    if (mirror || hs5ClusterEnabled) {
                        UltraClusterWindow.prepare(this@CarPlayHostActivity)
                    } else {
                        UltraClusterWindow.hide()
                    }
                },
                ultraSessionActive = hs5UltraSessionActive,
                ultraNegotiatedRounds = hs5UltraNegotiatedRounds,
                onResetUltraNegotiation = {
                    UltraClusterGate.resetNegotiation(this@CarPlayHostActivity)
                    hs5UltraSessionActive = false
                    hs5UltraNegotiatedRounds = 0
                    Toast.makeText(this@CarPlayHostActivity, "已重置 Ultra 协商状态，下次连接将重新自动协商", Toast.LENGTH_SHORT).show()
                },
                clusterFps = hs5ClusterFps,
                onSelectClusterFps = { nextFps ->
                    hs5ClusterFps = nextFps
                    Hs5DevicePolicy.saveClusterFps(this@CarPlayHostActivity, nextFps)
                },
                clusterSizeOverride = hs5ClusterSizeOverride,
                clusterSafeInsets = hs5ClusterSafeInsets,
                clusterViewInsets = hs5ClusterViewInsets,
                onSaveClusterAdvancedInsets = { sizeOverride, safeInsets, viewInsets ->
                    hs5ClusterSizeOverride = sizeOverride
                    hs5ClusterSafeInsets = safeInsets
                    hs5ClusterViewInsets = viewInsets
                    Hs5DevicePolicy.saveClusterSizeOverride(this@CarPlayHostActivity, sizeOverride)
                    Hs5DevicePolicy.saveClusterSafeInsets(this@CarPlayHostActivity, safeInsets)
                    Hs5DevicePolicy.saveClusterViewInsets(this@CarPlayHostActivity, viewInsets)
                },
                keepAliveEnabled = hs5KeepAliveEnabled,
                onToggleKeepAlive = { checked ->
                    hs5KeepAliveEnabled = checked
                    KeepAliveBoot.setKeepAlive(this@CarPlayHostActivity, checked)
                },
                returnBallEnabled = hs5ReturnBallEnabled,
                onToggleReturnBall = { enabled ->
                    hs5ReturnBallEnabled = enabled
                    Hs5DevicePolicy.setReturnBallEnabled(this@CarPlayHostActivity, enabled)
                    if (!enabled) {
                        com.carup.car.panel.CarUpReturnBall.hide()
                    } else {
                        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this@CarPlayHostActivity)) {
                            showOverlayPermissionGuide()
                        }
                        com.carup.car.panel.CarUpReturnBall.resetSuppressed()
                    }
                },
                hudForwardingEnabled = hs5HudForwardingEnabled,
                onToggleHudForwarding = { enabled ->
                    hs5HudForwardingEnabled = enabled
                    Hs5DevicePolicy.setHudForwardingEnabled(this@CarPlayHostActivity, enabled)
                    if (!enabled) {
                        runCatching { FawNavigationBridge.onHudForwardingDisabled() }
                    }
                },
                hudCallForwardingEnabled = hs5HudCallForwardingEnabled,
                onToggleHudCallForwarding = { enabled ->
                    hs5HudCallForwardingEnabled = enabled
                    Hs5DevicePolicy.setHudCallForwardingEnabled(this@CarPlayHostActivity, enabled)
                    runCatching { FawHudCallBridge.onHudCallForwardingChanged(enabled) }
                },
                onTestHudCall = {
                    Toast.makeText(this@CarPlayHostActivity, "正在发送 3 秒 HUD 来电测试…", Toast.LENGTH_SHORT).show()
                    FawHudCallBridge.runHudCallTest(this@CarPlayHostActivity) { result ->
                        runOnUiThread {
                            Toast.makeText(this@CarPlayHostActivity, result, Toast.LENGTH_LONG).show()
                        }
                    }
                },
                screenOffGraceSeconds = hs5ScreenOffGraceSec,
                onSelectScreenOffGraceSeconds = { sec ->
                    hs5ScreenOffGraceSec = sec
                    Hs5DevicePolicy.saveScreenOffGraceSeconds(this@CarPlayHostActivity, sec)
                },
                btAutoToggle = hs5BtAutoToggle,
                onToggleBtAutoToggle = { enabled ->
                    hs5BtAutoToggle = enabled
                    Hs5DevicePolicy.setBtAutoToggleEnabled(this@CarPlayHostActivity, enabled)
                    if (!enabled) {
                        runCatching {
                            com.carup.car.wireless.CarBtAudioRoleGuard.restorePriorities(
                                applicationContext,
                                "bt-auto-toggle-off",
                                false,
                            )
                        }
                    }
                },
                onOpenClusterTools = {
                    runCatching {
                        startActivity(Intent(this@CarPlayHostActivity, ClusterToolsActivity::class.java))
                    }
                },
                clusterThemeLabel = hs5ClusterThemeLabel,
                onOpenClusterTheme = { showClusterThemeDialog() },
                // 折叠组内四个按钮直调现有的选择 / 导入入口
                clusterThemeHasCenter = hs5ClusterThemeHasCenter,
                onChooseClusterThemeLayout = { openClusterThemeChooser(::chooseClusterLayout) },
                onChooseClusterThemePalette = { openClusterThemeChooser(::chooseClusterPalette) },
                onChooseClusterThemeCenter = { openClusterThemeChooser(::chooseCenterLayout) },
                onImportClusterTheme = {
                    clusterThemeImport.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                },
                onOpenClusterNavPreview = {
                    // 参照实现 ia.java:2840 预览页：v2 暂无独立「导航与歌词」预览 View，先打开仪表工具（含 360/主题预览）。
                    runCatching {
                        startActivity(Intent(this@CarPlayHostActivity, ClusterToolsActivity::class.java))
                    }
                },
                onRestoreHongqiBrand = {
                    manufacturer = AirPlayPersistence.DEFAULT_MANUFACTURER
                    model = AirPlayPersistence.DEFAULT_MODEL
                    oemLabel = AirPlayPersistence.DEFAULT_OEM_LABEL
                    AirPlayPersistence.saveManufacturer(this@CarPlayHostActivity, manufacturer)
                    AirPlayPersistence.saveModel(this@CarPlayHostActivity, model)
                    AirPlayPersistence.saveOemLabel(this@CarPlayHostActivity, oemLabel)
                    updateResolutionMenu()
                    Toast.makeText(this@CarPlayHostActivity, "已恢复红旗默认品牌与图标", Toast.LENGTH_SHORT).show()
                    val appCtx = applicationContext
                    Thread({
                        runCatching { HongqiBrandDefault.applyHongqiLogoNow(appCtx) }
                        runOnUiThread {
                            if (!isDestroyed) updateAirPlayIconPreview()
                        }
                    }, "CarUp-RestoreBrand").apply {
                        isDaemon = true
                        start()
                    }
                },
                onResetPreset = {
                    Hs5DevicePolicy.forceResetHs5FixedPreset(this@CarPlayHostActivity)
                    loadPersistedSettings()
                    updateManualHotspotFields()
                    applyResolvedAppearance()
                    updateAirPlayIconPreview()
                    updateResolutionMenu()
                },
                audioQualityOpen = audioQualityOpen,
                onCloseAudioQuality = { audioQualityOpen = false },
                displayContent = { DisplaySettings() },
                displayUltraContent = { DisplayUltraSettings() },
                displayWindowContent = { WindowSettings() },
                audioContent = {
                    if (audioQualityOpen) AudioQualitySettingsContent() else AudioSettings()
                },
                identityExtrasContent = { IdentitySettings() },
                advancedContent = { MfiSettingsSection() },
                advancedWebContent = { WebDisplaySettings() },
                advancedVehicleContent = { VehicleSettings() },
                advancedDiagnosticsContent = { DiagnosticsSettings() },
                onBackHome = { closeSettingsMenu() },
                onCancel = { cancelSettingsMenu() },
                onExitApp = { exitApplication() },
            )
        }
    }

    private fun cancelPendingConnect() {
        userCancelledConnect = true
        userInitiatedConnect = false
        controllerAsyncBuildInFlight = false
        connectStarting = false
        btEnablePollRunnable?.let { mainHandler.removeCallbacks(it) }
        btEnablePollRunnable = null
        hadLivePicture = false
        userLeftReconnectToHome = false
        reconnectAttempts = 0
        reconnectAttemptCount = 0
        Hs5SessionState.setUserStopped(true)
        reconnectScheduled = false
        val generation = ++restartGeneration
        // 收尾在这里做完（补上 HUD 电话复位、Ultra EAP 停止、Ultra 仪表窗隐藏、恢复蓝牙与优先级）
        releaseSessionState("cancel-connect")
        val oldController = controller
        val oldSink = sink
        CarPlayBackgroundSession.clear(oldController)
        controller = null
        viewAreas = null
        sink = null
        activeScreenStreamTypes.clear()
        setConnectionStage("已取消连接")
        handshakeResetInProgress = true
        executeTeardown {
            try {
                oldController?.close()
                oldController?.awaitClosed(CONTROLLER_CLOSE_TIMEOUT_MILLIS)
            } finally {
                try {
                    oldSink?.close()
                } finally {
                    runOnUiThread {
                        if (!shuttingDown.get() && generation == restartGeneration) {
                            handshakeResetInProgress = false
                            if (startAfterHandshakeReset) {
                                startAfterHandshakeReset = false
                                maybeStartCarPlay()
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MfiSettingsSection() {
        SectionHeader(tr("settings.connection.mfi"))
        SettingsGroup {
            row {
                SelectRow(
                    title = tr("settings.mfi.target"),
                    options = listOf(
                        MfiTarget.USB_CH341 to tr("settings.mfi.target.ch341"),
                        MfiTarget.I2C to tr("settings.mfi.target.i2c"),
                        MfiTarget.REMOTE to tr("settings.mfi.target.remote"),
                        MfiTarget.LOCAL_FILES to tr("settings.mfi.target.local"),
                    ),
                    selected = mfiTarget,
                    onSelected = ::onMfiTargetSelected,
                )
            }
            when (mfiTarget) {
                MfiTarget.USB_CH341 -> row { HelpText(tr("settings.mfi.ch341_help")) }
                MfiTarget.I2C -> row {
                    FieldRow(
                        label = tr("settings.mfi.i2c_path"),
                        value = mfiI2cPath,
                        onValueChange = {
                            mfiI2cPath = it
                            mfiError = null
                        },
                        help = tr("settings.mfi.i2c_help"),
                        monospace = true,
                    )
                }
                MfiTarget.REMOTE -> {
                    row {
                        FieldRow(
                            label = tr("settings.mfi.server"),
                            value = remoteMfiServer,
                            onValueChange = {
                                remoteMfiServer = it
                                mfiError = null
                            },
                            monospace = true,
                        )
                    }
                    row {
                        FieldRow(
                            label = tr("settings.mfi.token"),
                            value = remoteMfiToken,
                            onValueChange = { remoteMfiToken = it },
                            password = true,
                            help = tr("settings.mfi.remote_help"),
                        )
                    }
                }
                MfiTarget.LOCAL_FILES -> {
                    val bundledMfi = BundledMfiProvider.available(this@CarPlayHostActivity)
                    if (bundledMfi) {
                        // 内置证书自动使用 App 自带文件（HS5 车机没有文件管理，无需也无法选文件）
                        row { HelpText("内置证书（自动使用 App 自带证书，无需选择文件）") }
                        row { DocumentRowReadOnly(tr("settings.mfi.certificate"), "内置 · certificate.p7b") }
                        row { DocumentRowReadOnly(tr("settings.mfi.private_key"), "内置 · identity.pk8") }
                    } else {
                        row {
                            DocumentRow(tr("settings.mfi.certificate"), localMfiCertificateUri) {
                                externalActivityInProgress = true
                                launchDocumentPicker(localMfiCertificatePicker, arrayOf("*/*")) {
                                    externalActivityInProgress = false; mfiError = "No document picker on this device: $it"
                                }
                            }
                        }
                        row {
                            DocumentRow(tr("settings.mfi.private_key"), localMfiPrivateKeyUri) {
                                externalActivityInProgress = true
                                launchDocumentPicker(localMfiPrivateKeyPicker, arrayOf("*/*")) {
                                    externalActivityInProgress = false; mfiError = "No document picker on this device: $it"
                                }
                            }
                        }
                        row { HelpText(tr("settings.mfi.local_help")) }
                    }
                }
            }
        }
        if (mfiError != null) {
            Spacer(Modifier.height(Space.s3))
            Banner(BannerKind.ERR, tr("settings.mfi.error_title"), body = mfiError!!)
        }
    }

    @Composable
    private fun DocumentRowReadOnly(label: String, value: String) {
        ListRow(
            headline = label,
            support = value,
            leadingIcon = R.drawable.ic_ms_description,
        )
    }

    @Composable
    private fun DocumentRow(label: String, uri: String, onChoose: () -> Unit) {
        val name = remember(uri) { localMfiDocumentLabel(uri) }
        ListRow(
            headline = label,
            support = name,
            leadingIcon = R.drawable.ic_ms_description,
            trailing = {
                FilledTonalButton(onClick = onChoose) {
                    Text(tr("common.choose"), style = MaterialTheme.typography.labelLarge)
                }
            },
        )
    }

    @Composable
    private fun VehicleSettings() {
        SectionHeader(tr("settings.vehicle.location"))
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.vehicle.report_location"),
                    support = tr("settings.vehicle.report_location.support"),
                    checked = locationReportingEnabled,
                    onCheckedChange = ::onLocationReportingChanged,
                )
            }
        }

        SectionHeader(tr("settings.vehicle.properties"))
        val profile = remember(vehicleProfileJson) { runCatching { selectedVehicleProfile() }.getOrNull() }
        val vehicleEntry = selectedVehicleDataEntry()
        SettingsGroup {
            if (vehicleDataEntries.size > 1) {
                row { ListRow(headline = tr("settings.vehicle.source"), support = vehicleEntry.displayName) }
                row { FlowButtons {
                    vehicleDataEntries.forEach { entry ->
                        val select = {
                            stopVehicleDiagnostics()
                            vehicleDataConfig = vehicleDataConfig.copy(sourceId = entry.id)
                            updateVehicleDataStatus()
                        }
                        if (entry.id == vehicleEntry.id) FilledTonalButton(onClick = select) { Text(entry.displayName) }
                        else OutlinedButton(onClick = select) { Text(entry.displayName) }
                    }
                } }
            }
            if (vehicleEntry is JsonProfileVehicleDataEntry) {
            row { ListRow(headline = tr("settings.vehicle.profile"), support = (profile?.name ?: tr("settings.vehicle.profile.none")) +
                if (vehicleProfileSource == VehicleProfileRepository.IMPORTED) " · " + tr("settings.vehicle.profile.imported") else "") }
            row { FlowButtons {
                OutlinedButton(onClick = {
                    launchDocumentPicker(vehicleProfileImport,
                        arrayOf("application/json", "text/*", "application/octet-stream")) { reason ->
                        importVehicleProfileFromDisk(reason)
                    }
                }) { Text(tr("settings.vehicle.profile.import")) }
                bundledProfileNames.forEach { (fileName, label) ->
                    val select = {
                        stopVehicleDiagnostics()
                        VehicleProfileRepository(this@CarPlayHostActivity).bundled(fileName)?.let {
                            vehicleProfileJson = it
                            vehicleProfileSource = VehicleProfileRepository.BUNDLED_PREFIX + fileName
                            vehicleProfileMessage = tr("settings.vehicle.profile.draft_selected", "name" to label)
                        }
                        Unit
                    }
                    if (vehicleProfileSource == VehicleProfileRepository.BUNDLED_PREFIX + fileName) FilledTonalButton(onClick = select) { Text(label) }
                    else OutlinedButton(onClick = select) { Text(label) }
                }
            } }
            // What the profile feeds; the feature switches below decide what is actually sent.
            profile?.signals?.filter { it.target != null }?.forEach { signal -> row {
                signal.target?.let { target ->
                    ListRow(headline = trOr("settings.vehicle.feature.${target.name}", target.label), support = "${signal.name} [${signal.id}]" +
                        (signal.unit?.let { " · $it" } ?: ""))
                }
            } }
            row { HelpText(vehicleProfileMessage) }
            }
            VehicleDataFeature.entries.forEach { feature ->
                row {
                    if (!vehicleEntry.canProvide(feature)) {
                        ListRow(
                            headline = trOr("settings.vehicle.feature.${feature.name}", feature.label),
                            support = tr("settings.vehicle.feature_unavailable", "reason" to trOr("settings.vehicle.feature.${feature.name}.support", feature.description)),
                            enabled = false,
                        )
                    } else {
                        SwitchRow(
                            title = trOr("settings.vehicle.feature.${feature.name}", feature.label),
                            support = trOr("settings.vehicle.feature.${feature.name}.support", feature.description),
                            checked = vehicleDataConfig.isEnabled(feature),
                            onCheckedChange = { onVehicleFeatureChanged(feature, it) },
                        )
                    }
                }
            }
        }
        HelpText(tr("settings.vehicle.applies_on_close"))

        SectionHeader(tr("settings.vehicle.diagnostics"))
        SettingsGroup {
            row {
                Text(
                    vehicleDataStatusText,
                    style = LavenderCode.medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().padding(Space.s4),
                )
            }
            row {
                FlowButtons {
                    FilledTonalButton(onClick = { startVehicleDiagnostics() }) {
                        LvIcon(R.drawable.ic_ms_refresh, size = 18.dp)
                        Spacer(Modifier.width(Space.s2))
                        Text(tr("settings.vehicle.start_live"), style = MaterialTheme.typography.labelLarge)
                    }
                    if (canRequestVehicleSpeedPermission()) {
                        OutlinedButton(onClick = { requestVehicleSpeedPermission() }) {
                            LvIcon(R.drawable.ic_ms_speed, size = 18.dp)
                            Spacer(Modifier.width(Space.s2))
                            Text(tr("settings.vehicle.grant_speed"), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        HelpText(tr("settings.vehicle.no_adapter"))
        HelpText(tr("settings.vehicle.requirements"))
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun FlowButtons(content: @Composable () -> Unit) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = Space.s4, vertical = Space.s3),
            horizontalArrangement = Arrangement.spacedBy(Space.s2),
            verticalArrangement = Arrangement.spacedBy(Space.s2),
        ) { content() }
    }

    @Composable
    private fun AudioSettings() {
        SectionHeader(tr("settings.audio.playback"))
        val wiredValues = MainMediaAudioBuffer.WIRED_OPTIONS
        val wirelessValues = MainMediaAudioBuffer.WIRELESS_OPTIONS
        SettingsGroup {
            row {
                SliderRow(
                    title = "有线媒体音频缓冲",
                    support = "仅在 USB 有线 CarPlay 连接时生效。",
                    valueLabel = mainMediaAudioBufferLabel(wiredMusicBufferMs),
                    index = wiredValues.indexOf(wiredMusicBufferMs).coerceAtLeast(0),
                    count = wiredValues.size,
                    onIndexChange = {
                        val next = wiredValues[it]
                        wiredMusicBufferMs = next
                        AirPlayPersistence.saveWiredMusicBufferMs(this@CarPlayHostActivity, next)
                        if (!wirelessEnabled) mainMediaAudioBufferDurationMs = next
                    },
                )
            }
            row {
                SliderRow(
                    title = "无线媒体音频缓冲",
                    support = "仅在无线 Wi-Fi CarPlay 连接时生效，适当增大可减少无线音频卡顿。",
                    valueLabel = mainMediaAudioBufferLabel(wirelessMusicBufferMs),
                    index = wirelessValues.indexOf(wirelessMusicBufferMs).coerceAtLeast(0),
                    count = wirelessValues.size,
                    onIndexChange = {
                        val next = wirelessValues[it]
                        wirelessMusicBufferMs = next
                        AirPlayPersistence.saveWirelessMusicBufferMs(this@CarPlayHostActivity, next)
                        if (wirelessEnabled) mainMediaAudioBufferDurationMs = next
                    },
                )
            }
            if (advancedAudioChannelMappingSupported) {
                row {
                    SwitchRow(
                        title = tr("settings.audio.channel_mapping"),
                        support = tr("settings.audio.channel_mapping.support"),
                        checked = advancedAudioChannelMapping,
                        onCheckedChange = ::onAdvancedAudioChannelMappingChanged,
                    )
                }
            }
            row {
                SwitchRow(
                    title = tr("settings.audio.focus"),
                    support = tr("settings.audio.focus.support"),
                    checked = audioFocusEnabled,
                    onCheckedChange = ::onAudioFocusEnabledChanged,
                )
            }
        }

        SectionHeader("红旗 HS5 音频精细调节")
        val duckSteps = remember { listOf(10, 25, 40, 60, 80, 100) }
        // 参照实现 ia.java:2900 导航额外衰减 -20..0，步 1（21 档）
    val navTrimSteps = remember { (-20..0).toList() }
        // 参照实现 ia.java:2924 X1 通话修正：-12..0，步进 3
        val speechTrimSteps = remember { (-12..0 step 3).toList() }
        SettingsGroup {
            row {
                SwitchRow(
                    title = "音频焦点闪避（Duck）",
                    support = "车机导航或语音触发 AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK 时自动压低音乐音量。",
                    checked = hs5AudioDuckEnabled,
                    onCheckedChange = { enabled ->
                        hs5AudioDuckEnabled = enabled
                        getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE)
                            .edit().putBoolean("audio_duck_enabled_v1", enabled).apply()
                    },
                )
            }
            if (hs5AudioDuckEnabled) {
                row {
                    SliderRow(
                        title = "闪避时音乐保留音量",
                        support = "建议 80%（即适度压低背景音乐，不完全静音）。",
                        valueLabel = "${hs5AudioDuckPercent}%",
                        index = duckSteps.indexOf(hs5AudioDuckPercent).let {
                            if (it >= 0) it else duckSteps.indexOf(80).coerceAtLeast(0)
                        },
                        count = duckSteps.size,
                        onIndexChange = { idx ->
                            val pct = duckSteps[idx]
                            hs5AudioDuckPercent = pct
                            getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE)
                                .edit().putInt("audio_duck_percent_v1", pct).apply()
                        },
                    )
                }
            }
            row {
                SliderRow(
                    title = "导航播报音量微调",
                    support = "平衡原车与 CarPlay 导航语音响度（范围 -20 到 0 dB）。",
                    valueLabel = "${hs5NavTrimDb} dB",
                    index = navTrimSteps.indexOf(hs5NavTrimDb).let {
                        if (it >= 0) it else navTrimSteps.lastIndex
                    },
                    count = navTrimSteps.size,
                    onIndexChange = { idx ->
                        val db = navTrimSteps[idx]
                        hs5NavTrimDb = db
                        getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE)
                            .edit().putInt("hs5_navigation_trim_db", db).apply()
                    },
                )
            }
            row {
                SliderRow(
                    title = "Siri 与语音提示音量微调",
                    support = "默认 -3 dB（与红旗总线输出曲线对齐，避免破音或过响）。",
                    valueLabel = "${hs5SpeechTrimDb} dB",
                    index = speechTrimSteps.indexOf(hs5SpeechTrimDb).let {
                        if (it >= 0) it else speechTrimSteps.indexOf(-3).coerceAtLeast(0)
                    },
                    count = speechTrimSteps.size,
                    onIndexChange = { idx ->
                        val db = speechTrimSteps[idx]
                        hs5SpeechTrimDb = db
                        getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE)
                            .edit().putInt("speech_output_trim_db_v1", db).apply()
                    },
                )
            }
            row {
                SwitchRow(
                    title = "音乐时钟防漂移校正",
                    support = "动态微调播放采样率抵消无线时钟漂移，消除长时间听歌卡顿或杂音。",
                    checked = hs5MusicClockCorrection,
                    onCheckedChange = { enabled ->
                        hs5MusicClockCorrection = enabled
                        getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE)
                            .edit().putBoolean("hs5_music_clock_correction", enabled).apply()
                    },
                )
            }
        }

        SectionHeader(tr("settings.audio.microphone"))
        SettingsGroup {
            row {
                SliderRow(
                    title = tr("settings.audio.mic_gain"),
                    support = tr("settings.audio.mic_gain.support"),
                    valueLabel = microphoneGainLabel(microphoneGainPercent),
                    index = MicrophoneGain.stepForPercent(microphoneGainPercent),
                    count = MicrophoneGain.STEP_COUNT,
                    onIndexChange = {
                        microphoneGainPercent = MicrophoneGain.percentForStep(it)
                        AirPlayPersistence.saveMicrophoneGainPercent(this@CarPlayHostActivity, microphoneGainPercent)
                    },
                )
            }
            row { MicrophoneTestRow() }
        }
    }

    private enum class QualityStream(val route: AudioQualityProfiles.Route, val key: String) {
        MUSIC(AudioQualityProfiles.Route.MUSIC, "music"),
        ASSISTANT(AudioQualityProfiles.Route.ASSISTANT, "assistant"),
        NAVIGATION(AudioQualityProfiles.Route.NAVIGATION, "navigation"),
        PHONE(AudioQualityProfiles.Route.PHONE, "phone"),
        MICROPHONE(AudioQualityProfiles.Route.MICROPHONE, "microphone"),
    }

    /** 每一路当前可选的声道与采样率：协议允许 ∩ 本机能力 ∩ 用户设置的上限。 */
    private class QualityOptions(private val byStream: Map<QualityStream, Map<Int, List<Int>>>) {
        // 预先算好，避免每次重组都过滤排序一遍。
        private val channelLists = byStream.mapValues { (_, byChannels) ->
            byChannels.filterValues { it.isNotEmpty() }.keys.sorted()
        }

        fun channels(stream: QualityStream): List<Int> = channelLists[stream].orEmpty()

        fun rates(stream: QualityStream, channels: Int): List<Int> =
            byStream[stream]?.get(channels).orEmpty()

        /** 用户设置是上限：在可用项里取不超过它的最大值。 */
        fun effective(stream: QualityStream, requested: AudioQualityLimit): AudioQualityLimit? {
            val channels = channels(stream).lastOrNull { it <= requested.channels } ?: return null
            val rate = rates(stream, channels).lastOrNull { it <= requested.sampleRate } ?: return null
            return AudioQualityLimit(rate, channels)
        }
    }

    private fun openAudioQualitySettings() {
        audioQualityOpen = true
        // 先渲染缓存结果，设备没变化时不会出现"检测中"跳变，也不会重复探测。
        audioQualityCapabilities = AudioQualityCapabilities.cached()
        requestAudioQualityProbe()
    }

    /**
     * 只在实际需要时探测。探测结果按音频设备指纹缓存在 [AudioQualityCapabilities] 里，
     * 设备不变时这次调用几乎立即返回，不会重复创建 AudioTrack / MediaCodec。
     */
    private fun requestAudioQualityProbe(force: Boolean = false) {
        audioQualityProbeJob?.cancel()
        audioQualityProbeFailure = null
        val known = AudioQualityCapabilities.cached()
        // 已有可用结果时不再显示"检测中"：设备没变化的话这轮只是校验指纹，
        // 让页面在这里闪一下再展开属实没必要。
        audioQualityChecking = known == null || known.failure != null
        audioQualityProbeJob = lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    Result.success(AudioQualityCapabilities.probe(applicationContext, force))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Result.failure(error)
                }
            }
            audioQualityChecking = false
            if (!audioQualityOpen) return@launch
            val result = outcome.getOrNull()
            // 命中缓存时返回的是同一个实例；跳过赋值可以省掉整页重组。
            if (result != null && result !== known) audioQualityCapabilities = result
            outcome.exceptionOrNull()?.let { error ->
                audioQualityProbeFailure = error.message ?: error.javaClass.simpleName
                Log.w(TAG, "音频能力检测失败", error)
            }
        }
    }

    private fun qualityLimit(stream: QualityStream): AudioQualityLimit = when (stream) {
        QualityStream.MUSIC -> audioQuality.music
        QualityStream.ASSISTANT -> audioQuality.assistant
        QualityStream.NAVIGATION -> audioQuality.navigation
        QualityStream.PHONE -> audioQuality.phone
        QualityStream.MICROPHONE -> audioQuality.microphone
    }

    private fun setQualityLimit(stream: QualityStream, limit: AudioQualityLimit) {
        audioQuality = when (stream) {
            QualityStream.MUSIC -> audioQuality.copy(music = limit)
            QualityStream.ASSISTANT -> audioQuality.copy(assistant = limit)
            QualityStream.NAVIGATION -> audioQuality.copy(navigation = limit)
            QualityStream.PHONE -> audioQuality.copy(phone = limit)
            QualityStream.MICROPHONE -> audioQuality.copy(microphone = limit)
        }
        AirPlayPersistence.saveAudioQuality(this, audioQuality)
    }

    private fun buildQualityOptions(
        caps: AudioQualityCapabilities.Result? = audioQualityCapabilities,
    ): QualityOptions {
        if (caps == null || caps.failure != null) return QualityOptions(emptyMap())
        val opus = audioQuality.opusEnabled
        return QualityOptions(
            QualityStream.entries.associateWith { stream ->
                AudioQualityProfiles.channels(stream.route, wirelessEnabled, opus).associateWith { channels ->
                    AudioQualityProfiles.rates(stream.route, wirelessEnabled, opus)
                        .filter { it in machineRates(caps, stream.route, channels, opus) }
                }
            },
        )
    }

    /** 某一路某种声道数下，本机真正能处理的采样率。 */
    private fun machineRates(
        caps: AudioQualityCapabilities.Result,
        route: AudioQualityProfiles.Route,
        channels: Int,
        opus: Boolean,
    ): List<Int> = when {
        // 无线且关闭 Opus 时，麦克风上行走 ELD 编码，由编码器实测结果决定。
        route == AudioQualityProfiles.Route.MICROPHONE && wirelessEnabled && !opus -> caps.eldMicrophoneRates
        route == AudioQualityProfiles.Route.MICROPHONE && !wirelessEnabled -> caps.microphoneCaptureRates
        else -> caps.rates(AudioQualityProfiles.codec(route, wirelessEnabled, opus), channels)
    }

    /**
     * 生成真正写进 /info 的上限。任何一路没有可用组合时退回该路的原始设置，
     * 而不是让整个配置构造失败：手机自己会再筛一遍。
     */
    private fun effectiveAudioQuality(options: QualityOptions): AudioQualitySettings {
        fun limit(stream: QualityStream): AudioQualityLimit =
            options.effective(stream, qualityLimit(stream)) ?: qualityLimit(stream)
        return audioQuality.copy(
            music = limit(QualityStream.MUSIC),
            assistant = limit(QualityStream.ASSISTANT),
            navigation = limit(QualityStream.NAVIGATION),
            phone = limit(QualityStream.PHONE),
            microphone = limit(QualityStream.MICROPHONE),
        )
    }

    @Composable
    private fun AudioQualitySettingsContent() {
        val caps = audioQualityCapabilities
        val options = remember(caps, audioQuality, wirelessEnabled) { buildQualityOptions() }
        HelpText(tr("settings.audio.quality.help"))
        val compatibleAvailable = caps?.compatibleModeAvailable == true
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.audio.quality.opus"),
                    support = tr("settings.audio.quality.opus.support"),
                    checked = audioQuality.opusEnabled,
                    // 关闭 Opus 需要本机真的能用 ELD 收和发；打开永远允许。
                    enabled = !audioQualityChecking && (!audioQuality.opusEnabled || compatibleAvailable),
                    onCheckedChange = {
                        audioQuality = audioQuality.copy(opusEnabled = it)
                        AirPlayPersistence.saveAudioQuality(this@CarPlayHostActivity, audioQuality)
                    },
                )
            }
        }
        // 有线 CarPlay 全部走 LPCM，这条只对无线有意义。
        if (!audioQualityChecking && wirelessEnabled && !compatibleAvailable) {
            HelpText(tr("settings.audio.quality.compatibility_unavailable"))
        }
        when {
            audioQualityChecking -> {
                HelpText(tr("settings.audio.quality.checking"))
                return
            }
            caps == null || caps.failure != null -> {
                HelpText(tr("settings.audio.quality.check_failed"))
                (caps?.failure ?: audioQualityProbeFailure)?.let {
                    HelpText(tr("settings.audio.quality.check_failed_reason", "reason" to it))
                }
                TextButton(onClick = { requestAudioQualityProbe(force = true) }) { Text(tr("settings.audio.quality.retry")) }
                return
            }
        }
        for (stream in QualityStream.entries) {
            val requested = qualityLimit(stream)
            val channels = options.channels(stream)
            val effective = options.effective(stream, requested)
            val selectedChannels = effective?.channels ?: channels.firstOrNull() ?: requested.channels
            SectionHeader(tr("settings.audio.quality.${stream.key}"))
            val rates = options.rates(stream, selectedChannels)
            SettingsGroup {
                row {
                    SelectRow(
                        title = tr("settings.audio.quality.sample_rate"),
                        options = rates.map { it to rateLabel(it) },
                        selected = effective?.sampleRate ?: requested.sampleRate,
                        support = if (effective == null) tr("settings.audio.quality.unsupported") else null,
                        enabled = rates.isNotEmpty(),
                        onSelected = { setQualityLimit(stream, requested.copy(sampleRate = it)) },
                    )
                }
                row {
                    SelectRow(
                        title = tr("settings.audio.quality.channels"),
                        options = channels.map {
                            it to tr(if (it == 1) "settings.audio.quality.mono" else "settings.audio.quality.stereo")
                        },
                        selected = selectedChannels,
                        enabled = channels.size > 1,
                        onSelected = { setQualityLimit(stream, requested.copy(channels = it)) },
                    )
                }
            }
        }
        SectionHeader(tr("settings.audio.quality.bitrate"))
        SettingsGroup { row { ListRow(headline = tr("settings.audio.quality.automatic")) } }
    }

    private fun rateLabel(rate: Int): String =
        if (rate % 1000 == 0) "${rate / 1000} kHz" else String.format(java.util.Locale.US, "%.1f kHz", rate / 1000.0)

    @Composable
    private fun MicrophoneTestRow() {
        val scheme = MaterialTheme.colorScheme
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.s4, vertical = Space.s3),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.s4),
        ) {
            LvIcon(R.drawable.ic_ms_mic, tint = if (micTestRunning) scheme.primary else scheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s2)) {
                Row {
                    Text(tr("settings.audio.peak_level"), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Spacer(Modifier.weight(1f))
                    Text(micLevelText, style = MaterialTheme.typography.labelMedium.tabular, color = scheme.onSurfaceVariant)
                }
                LinearMeter(micPeakPercent / 100f)
            }
            FilledTonalButton(
                onClick = { if (microphoneLevelMonitor?.isRunning == true) stopMicrophoneGainTest() else startMicrophoneGainTest() },
                enabled = menuOpen && !handshakeResetInProgress,
            ) {
                Text(
                    if (micTestRunning) tr("settings.audio.stop") else tr("settings.audio.test"),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

    @Composable
    private fun DisplaySettings() {
        SectionHeader(tr("settings.display.resolution"))
        val fpsValues = remember {
            (AirPlayDisplaySettings.MIN_FPS..AirPlayDisplaySettings.MAX_FPS step AirPlayDisplaySettings.FPS_STEP).toList()
        }
        val lengthValues = remember {
            (AirPlayDisplaySettings.MIN_WIDTH_PHYSICAL_MM..AirPlayDisplaySettings.MAX_WIDTH_PHYSICAL_MM step
                AirPlayDisplaySettings.WIDTH_PHYSICAL_MM_STEP).toList()
        }
        SettingsGroup {
            row {
                SliderRow(
                    title = tr("settings.display.scale"),
                    support = tr("settings.display.scale.support"),
                    valueLabel = CarPlayDisplayScale.label(displayScaleTenths),
                    index = displayScaleTenths - CarPlayDisplayScale.MIN_TENTHS,
                    count = CarPlayDisplayScale.MAX_TENTHS - CarPlayDisplayScale.MIN_TENTHS + 1,
                    onIndexChange = {
                        displayScaleTenths = CarPlayDisplayScale.sanitize(CarPlayDisplayScale.MIN_TENTHS + it)
                        AirPlayPersistence.saveDisplayScaleTenths(this@CarPlayHostActivity, displayScaleTenths)
                        updateResolutionMenu()
                    },
                    startLabel = CarPlayDisplayScale.label(CarPlayDisplayScale.MIN_TENTHS),
                    endLabel = CarPlayDisplayScale.label(CarPlayDisplayScale.MAX_TENTHS),
                )
            }
            row {
                SliderRow(
                    title = tr("settings.display.fps"),
                    valueLabel = tr("unit.fps", "value" to fps),
                    index = fpsValues.indexOf(fps).coerceAtLeast(0),
                    count = fpsValues.size,
                    onIndexChange = {
                        fps = fpsValues[it]
                        AirPlayPersistence.saveFps(this@CarPlayHostActivity, fps)
                        updateResolutionMenu()
                    },
                )
            }
            row {
                SegmentedRow(
                    title = tr("settings.display.physical_basis"),
                    options = listOf(
                        AirPlayPhysicalSizeBasis.WIDTH to tr("settings.display.physical_basis.width"),
                        AirPlayPhysicalSizeBasis.HEIGHT to tr("settings.display.physical_basis.height"),
                    ),
                    selected = physicalSizeBasis,
                    onSelected = {
                        physicalSizeBasis = it
                        AirPlayPersistence.savePhysicalSizeBasis(this@CarPlayHostActivity, it)
                        updateResolutionMenu()
                    },
                )
            }
            row {
                SegmentedRow(
                    title = "CarPlay 尺寸预设 (v603 标准 300mm)",
                    options = listOf(
                        250 to "大图标 (250mm)",
                        300 to "标准 (300mm)",
                        350 to "小图标 (350mm)",
                    ),
                    selected = if (widthPhysicalMm in setOf(250, 300, 350)) widthPhysicalMm else 300,
                    onSelected = { presetMm ->
                        widthPhysicalMm = presetMm
                        AirPlayPersistence.saveWidthPhysicalMm(this@CarPlayHostActivity, presetMm)
                        updateResolutionMenu()
                    },
                )
            }
            row {
                SliderRow(
                    title = tr("settings.display.physical_length"),
                    valueLabel = tr("unit.mm", "value" to widthPhysicalMm),
                    index = lengthValues.indexOf(widthPhysicalMm).coerceAtLeast(0),
                    count = lengthValues.size,
                    onIndexChange = {
                        widthPhysicalMm = lengthValues[it]
                        AirPlayPersistence.saveWidthPhysicalMm(this@CarPlayHostActivity, widthPhysicalMm)
                        updateResolutionMenu()
                    },
                )
            }
        }

        SectionHeader(tr("settings.display.video"))
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.display.hevc"),
                    support = tr("settings.display.hevc.support"),
                    checked = hevcEnabled,
                    onCheckedChange = ::onHevcChanged,
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                row {
                    SwitchRow(
                        title = tr("settings.display.hevc_software"),
                        support = tr("settings.display.hevc_software.support"),
                        checked = hevcSoftwareDecoderEnabled,
                        enabled = hevcEnabled,
                        onCheckedChange = ::onHevcSoftwareDecoderChanged,
                    )
                }
            }
            row {
                SwitchRow(
                    title = "驻车视频播放增强 (Video Playback)",
                    support = "启用 AirPlay 视频投播与 HLS 播放能力（仅驻车安全场景使用，默认关闭，重连生效）。",
                    checked = videoPlaybackEnabled,
                    onCheckedChange = { enabled ->
                        videoPlaybackEnabled = enabled
                        AirPlayPersistence.saveVideoPlaybackEnabled(this@CarPlayHostActivity, enabled)
                    },
                )
            }
        }

        SectionHeader(tr("settings.display.safe_area"))
        SettingsGroup {
            row {
                ListRow(
                    headline = tr("settings.display.safe_area.current"),
                    support = safeAreaSummaryText,
                    leadingIcon = R.drawable.ic_ms_crop_free,
                )
            }
            row {
                FlowButtons {
                    FilledTonalButton(onClick = { openSafeAreaEditor() }) {
                        Text(tr("settings.display.safe_area.edit"), style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(onClick = { resetSafeAreaForCurrentSize() }) {
                        LvIcon(R.drawable.ic_ms_restart_alt, size = 18.dp)
                        Spacer(Modifier.width(Space.s2))
                        Text(tr("settings.display.safe_area.reset"), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            row {
                SwitchRow(
                    title = tr("settings.display.safe_area.draw_outside"),
                    support = tr("settings.display.safe_area.draw_outside.support"),
                    checked = safeAreaDrawOutside,
                    onCheckedChange = {
                        safeAreaDrawOutside = it
                        AirPlayPersistence.saveSafeAreaDrawOutside(this@CarPlayHostActivity, it)
                        updateResolutionMenu()
                    },
                )
            }
        }
    }

    @Composable
    private fun DisplayUltraSettings() {
        SectionHeader("Ultra 娱乐、歌词与氛围灯")
        val saveUltraEnt = { next: UltraEntertainmentConfig ->
            ultraEntConfig = next
            UltraEntertainmentConfig.save(this@CarPlayHostActivity, next)
        }
        val foliaOptions = remember {
            UltraEntertainmentConfig.FOLIA_EFFECT_NAMES.indices.map { idx ->
                idx to "${UltraEntertainmentConfig.FOLIA_EFFECT_NAMES[idx]} · ${UltraEntertainmentConfig.FOLIA_EFFECT_DESCS[idx]}"
            }
        }
        SettingsGroup {
            row {
                SwitchRow(
                    title = "启用 Ultra 娱乐与灯效总开关",
                    support = "开启后在驻车（P/N 挡）时显示沉浸音乐页、歌词与动态灯效，行车自动关闭。",
                    checked = ultraEntConfig.enabled,
                    onCheckedChange = { on ->
                        // 参照实现 l74 case 6 只改自己这一个键，不替用户补开其它项。
                        saveUltraEnt(ultraEntConfig.toBuilder().setEnabled(on).build())
                    },
                )
            }
            if (ultraEntConfig.enabled) {
                row {
                    UltraDualScreenPreviewCard(
                        config = ultraEntConfig,
                        onSelectFoliaEffect = { fx ->
                            saveUltraEnt(
                                ultraEntConfig.toBuilder()
                                    .setFoliaLyrics(true)
                                    .setFoliaEffect(fx)
                                    .build(),
                            )
                        },
                        modifier = Modifier.padding(Space.s3),
                        onSelectDemoMode = { idx ->
                            // 参照实现 k74 case 8 / 11，预览区的「沉浸歌词」「Folia 歌词」
                            // 点了就存成用户的歌词样式（两种互斥），与下面两个开关的规则一致。
                            val style = UltraSettingsGate.demoLyricsStyle(idx) ?: return@UltraDualScreenPreviewCard
                            saveUltraEnt(
                                ultraEntConfig.toBuilder()
                                    .setParkedLyrics(style.first)
                                    .setFoliaLyrics(style.second)
                                    .build(),
                            )
                        },
                    )
                }
                row {
                    SwitchRow(
                        title = "驻车沉浸音乐页",
                        support = "挂入下方允许的驻车挡位且未在导航时自动进入沉浸音乐页（双击临时退出）。",
                        checked = ultraEntConfig.parkedMusic,
                        onCheckedChange = { on ->
                            // 参照实现 l74 case 11 只改自己这一个键，不替用户补开 P 挡。
                            saveUltraEnt(ultraEntConfig.toBuilder().setParkedMusic(on).build())
                        },
                    )
                }
                // 参照实现 UltraSettingsActivity.m() 与 uo2.v 的联动启用态。
                // 歌词样式与专辑封面：停车音乐没开就不能改；P / N 挡与联动双屏：还要至少开一种歌词。
                val parkedMusic = ultraEntConfig.parkedMusic
                val anyLyrics = ultraEntConfig.parkedLyrics || ultraEntConfig.foliaLyrics
                val lyricRowsEnabled = UltraSettingsGate.lyricStyleEnabled(parkedMusic)
                val lyricGate = UltraSettingsGate.blockReason(
                    UltraSettingsGate.Key.PARKED_LYRICS, parkedMusic, ultraEntConfig.parkedLyrics, ultraEntConfig.foliaLyrics,
                )
                val immersiveRowsEnabled = UltraSettingsGate.immersiveEnabled(
                    parkedMusic, ultraEntConfig.parkedLyrics, ultraEntConfig.foliaLyrics,
                )
                val immersiveGate = UltraSettingsGate.blockReason(
                    UltraSettingsGate.Key.IMMERSIVE_P, parkedMusic, ultraEntConfig.parkedLyrics, ultraEntConfig.foliaLyrics,
                )
                if (ultraEntConfig.parkedMusic || ultraEntConfig.parkedLyrics || ultraEntConfig.foliaLyrics) {
                    row {
                        SwitchRow(
                            title = "允许 P 挡进入沉浸页",
                            support = UltraSettingsGate.supportWithGate(immersiveGate, "挂入 P 挡稳定 1 秒后自动展示沉浸页。"),
                            enabled = immersiveRowsEnabled,
                            checked = ultraEntConfig.immersiveP,
                            onCheckedChange = { saveUltraEnt(ultraEntConfig.toBuilder().setImmersiveP(it).build()) },
                        )
                    }
                    row {
                        SwitchRow(
                            title = "允许 N 挡进入沉浸页",
                            support = UltraSettingsGate.supportWithGate(immersiveGate, "等红灯挂入 N 挡稳定 1 秒后也自动展示沉浸页。"),
                            enabled = immersiveRowsEnabled,
                            checked = ultraEntConfig.immersiveN,
                            onCheckedChange = { saveUltraEnt(ultraEntConfig.toBuilder().setImmersiveN(it).build()) },
                        )
                    }
                }
                row {
                    SwitchRow(
                        title = "专辑封面大图展示",
                        support = UltraSettingsGate.supportWithGate(lyricGate, "在驻车音乐页显示高清专辑封面。"),
                        enabled = lyricRowsEnabled,
                        checked = ultraEntConfig.album,
                        onCheckedChange = { saveUltraEnt(ultraEntConfig.toBuilder().setAlbum(it).build()) },
                    )
                }
                row {
                    SwitchRow(
                        title = "驻车全屏歌词",
                        support = UltraSettingsGate.supportWithGate(lyricGate, "驻车沉浸页同步滚动当前歌曲歌词。"),
                        enabled = lyricRowsEnabled,
                        checked = ultraEntConfig.parkedLyrics,
                        onCheckedChange = { on ->
                            // 参照实现 l74 case 12/13：驻车歌词与 Folia 歌词互斥，开一个自动关另一个
                            saveUltraEnt(
                                ultraEntConfig.toBuilder()
                                    .setParkedLyrics(on)
                                    .setFoliaLyrics(if (on) false else ultraEntConfig.foliaLyrics)
                                    .build(),
                            )
                        },
                    )
                }
                row {
                    SwitchRow(
                        title = "Folia 逐字动效歌词",
                        support = UltraSettingsGate.supportWithGate(
                            lyricGate,
                            "逐字时间轴卡拉 OK 扫描，提供浮名、流光、心象、云阶、群唱、倾诉、镜台、时计 8 种动效。",
                        ),
                        enabled = lyricRowsEnabled,
                        checked = ultraEntConfig.foliaLyrics,
                        onCheckedChange = { on ->
                            saveUltraEnt(
                                ultraEntConfig.toBuilder()
                                    .setFoliaLyrics(on)
                                    .setParkedLyrics(if (on) false else ultraEntConfig.parkedLyrics)
                                    .build(),
                            )
                        },
                    )
                }
                // 参照实现 m()：Folia 效果选择区只在「停车音乐 + Folia 歌词」都开时可见。
                if (UltraSettingsGate.foliaEffectVisible(parkedMusic, ultraEntConfig.foliaLyrics)) {
                    row {
                        SelectRow(
                            title = "Folia 歌词动效样式",
                            options = foliaOptions,
                            selected = ultraEntConfig.foliaEffect,
                            onSelected = { saveUltraEnt(ultraEntConfig.toBuilder().setFoliaEffect(it).build()) },
                        )
                    }
                }
                row {
                    SwitchRow(
                        title = "联网自动匹配逐字歌词",
                        support = "依次从 酷狗 KRC → QQ → 网易云 YRC → LRCLIB 为曲目补全逐字/同步歌词。",
                        checked = ultraEntConfig.onlineLyrics,
                        onCheckedChange = { saveUltraEnt(ultraEntConfig.toBuilder().setOnlineLyrics(it).build()) },
                    )
                }
                row {
                    SwitchRow(
                        title = "双屏联动歌词与模糊背景",
                        support = UltraSettingsGate.supportWithGate(
                            immersiveGate,
                            "中控与仪表分屏映射模糊专辑背景，并同步逐字歌词到仪表副屏。",
                        ),
                        enabled = immersiveRowsEnabled,
                        checked = ultraEntConfig.linkedLyrics,
                        onCheckedChange = { saveUltraEnt(ultraEntConfig.toBuilder().setLinkedLyrics(it).build()) },
                    )
                }
                row {
                    // 参照实现 UltraSettingsActivity：氛围灯只给两个节奏按钮（智能节奏 / 低频起拍）。
                    // j74.f()/d()：点未激活的模式 → ambient_rhythm + night_ambient_rhythm + ambient_edge
                    // 三项一起开并切到该模式；再点已选模式 → 三项一起关。
                    Column(Modifier.fillMaxWidth().padding(horizontal = Space.s4, vertical = Space.s3)) {
                        Text("氛围灯", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "选一种节奏开启，再点已选模式关闭。开启后仅在驻车时联动氛围灯与屏幕边缘动效，行车自动恢复原车灯效。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(Space.s3))
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
                            listOf(
                                UltraEntertainmentConfig.RHYTHM_MODE_SMART to "智能节奏",
                                UltraEntertainmentConfig.RHYTHM_MODE_BASS to "低频起拍",
                            ).forEach { (mode, label) ->
                                val active = (ultraEntConfig.ambientRhythm || ultraEntConfig.exteriorLightRhythm) &&
                                    ultraEntConfig.ambientRhythmMode == mode
                                val onClick = {
                                    val b = ultraEntConfig.toBuilder()
                                    if (active) {
                                        saveUltraEnt(
                                            b.setAmbientRhythm(false)
                                                .setExteriorLightRhythm(false)
                                                .setAmbientEdge(false)
                                                .build(),
                                        )
                                    } else {
                                        saveUltraEnt(
                                            b.setAmbientRhythm(true)
                                                // 参照实现 j74.f 把 ambient_rhythm / night_ambient_rhythm /
                                                // ambient_edge 三项一起开，这里原先把「随车灯律动」置为关。
                                                .setExteriorLightRhythm(true)
                                                .setAmbientEdge(true)
                                                .setAmbientRhythmMode(mode)
                                                .build(),
                                        )
                                    }
                                }
                                if (active) {
                                    Button(onClick = onClick, modifier = Modifier.weight(1f)) {
                                        Text("$label\n已开启 · 再点关闭")
                                    }
                                } else {
                                    OutlinedButton(onClick = onClick, modifier = Modifier.weight(1f)) {
                                        Text("$label\n已关闭")
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(Space.s2))
                        Text(
                            "智能节奏：低频或全频起拍。低频起拍：只跟低频。关闭后恢复原车灯色和亮度。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                row {
                    SwitchRow(
                        title = "仪表导航条缩放与地图放大",
                        support = "自定义仪表地图顶部毛玻璃条比例（80%-150%）与地图裁切放大（100%-160%）。",
                        checked = ultraEntConfig.navigation,
                        onCheckedChange = { saveUltraEnt(ultraEntConfig.toBuilder().setNavigation(it).build()) },
                    )
                }
                if (ultraEntConfig.navigation) {
                    row {
                        SwitchRow(
                            title = "顶部导航条安全避让区",
                            support = "保留仪表顶端状态与转向灯安全避让边距。",
                            checked = ultraEntConfig.navSafeArea,
                            onCheckedChange = { saveUltraEnt(ultraEntConfig.toBuilder().setNavSafeArea(it).build()) },
                        )
                    }
                    val curGlassPct = Math.round(ultraEntConfig.navGlassScale * 100f)
                    row {
                        // 参照实现 UltraSettingsActivity.h()：80..150，连续 1% + ±5% 按钮
                        PercentSliderRow(
                            title = "导航信息大小",
                            percent = curGlassPct,
                            minPercent = 80,
                            maxPercent = 150,
                            onPercentChange = { pct ->
                                saveUltraEnt(ultraEntConfig.toBuilder().setNavGlassScale(pct / 100f).build())
                            },
                        )
                    }
                    val curZoomPct = Math.round(ultraEntConfig.navMapZoom * 100f)
                    row {
                        // 参照实现 UltraSettingsActivity.h()：100..160，连续 1% + ±5% 按钮
                        PercentSliderRow(
                            title = "全屏地图放大",
                            percent = curZoomPct,
                            minPercent = 100,
                            maxPercent = 160,
                            onPercentChange = { pct ->
                                saveUltraEnt(ultraEntConfig.toBuilder().setNavMapZoom(pct / 100f).build())
                            },
                        )
                    }
                }
            }
            // 参照实现 gs1.java:1077-1085 把「原车信息」放在 CarPlay Ultra 段最后，
            // 不受 Ultra 总开关影响；点开是 ox1 的 9 项车辆设置。
            row { LiviVehicleSettingsEntry() }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Spacer(Modifier.height(Space.s4))
            Banner(BannerKind.INFO, tr("settings.compat.title"), body = tr("settings.compat.hevc"))
        }
    }

    @Composable
    private fun WebDisplaySettings() {
        for (type in listOf(SCREEN_TYPE_MAIN, SCREEN_TYPE_ALT)) {
            val config = webDisplayConfig(type)
            val draft = webDisplayDrafts[type] ?: WebDisplayDraft(config.width.toString(), config.height.toString())
            SectionHeader(if (type == SCREEN_TYPE_MAIN) tr("settings.web.main") else tr("settings.web.instrument"))
            SettingsGroup {
                row {
                    SwitchRow(
                        title = tr("settings.web.enabled"),
                        support = tr("settings.web.enabled.support"),
                        checked = config.enabled,
                        onCheckedChange = { setWebDisplayConfig(type, webDisplayConfig(type).copy(enabled = it)) },
                    )
                }
                if (config.enabled) {
                    row {
                        Column {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                FieldRow(
                                    label = tr("settings.web.width"),
                                    value = draft.width,
                                    onValueChange = { webDisplayDrafts[type] = draft.copy(width = it, error = false) },
                                    numeric = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Text("×", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                FieldRow(
                                    label = tr("settings.web.height"),
                                    value = draft.height,
                                    onValueChange = { webDisplayDrafts[type] = draft.copy(height = it, error = false) },
                                    numeric = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Text(
                                if (draft.error) tr("settings.web.dimension_error") else tr("settings.web.dimension_help"),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (draft.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = Space.s8, end = Space.s4, bottom = Space.s3),
                            )
                        }
                    }
                    row {
                        SwitchRow(
                            title = tr("settings.web.preview"),
                            support = tr("settings.web.preview.support"),
                            checked = config.preview,
                            onCheckedChange = { setWebDisplayConfig(type, webDisplayConfig(type).copy(preview = it)) },
                        )
                    }
                    row {
                        Column(Modifier.fillMaxWidth().padding(Space.s4), verticalArrangement = Arrangement.spacedBy(Space.s1)) {
                            Text(
                                tr("settings.web.address"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val addresses = webDisplayAddresses[type].orEmpty()
                            if (addresses.isEmpty()) {
                                Text(
                                    tr("settings.web.no_network"),
                                    style = LavenderCode.large,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            // One line per network, labelled, so a browser picks the one it can reach.
                            addresses.forEach { address ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        if (address.hotspot) tr("settings.web.address.hotspot") else address.iface,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(end = Space.s4),
                                    )
                                    SelectionContainer {
                                        Text(
                                            address.url,
                                            style = LavenderCode.large,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        HelpText(tr("settings.web.https_note"), Modifier.padding(top = Space.s2))
        HelpText(tr("settings.web.apply_note"))
    }

    @Composable
    private fun IdentitySettings() {
        SectionHeader(tr("settings.identity.vehicle"))
        SettingsGroup {
            row {
                FieldRow(tr("settings.identity.manufacturer"), manufacturer, {
                    manufacturer = it
                    AirPlayPersistence.saveManufacturer(this@CarPlayHostActivity, it)
                    updateResolutionMenu()
                })
            }
            row {
                FieldRow(tr("settings.identity.model"), model, {
                    model = it
                    AirPlayPersistence.saveModel(this@CarPlayHostActivity, it)
                    updateResolutionMenu()
                })
            }
            row {
                FieldRow(tr("settings.identity.oem_label"), oemLabel, {
                    oemLabel = it
                    AirPlayPersistence.saveOemLabel(this@CarPlayHostActivity, it)
                    updateResolutionMenu()
                })
            }
        }

        SectionHeader(tr("settings.identity.appearance"))
        SettingsGroup {
            row { AirPlayIconRow() }
            row {
                SegmentedRow(
                    title = tr("settings.identity.driving_side"),
                    options = listOf(false to tr("settings.identity.driving_side.left"), true to tr("settings.identity.driving_side.right")),
                    selected = rightHandDrive,
                    onSelected = {
                        rightHandDrive = it
                        AirPlayPersistence.saveRightHandDrive(this@CarPlayHostActivity, it)
                        updateResolutionMenu()
                    },
                )
            }
        }
    }

    @Composable
    private fun AirPlayIconRow() {
        val scheme = MaterialTheme.colorScheme
        Row(
            Modifier.fillMaxWidth().padding(Space.s4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.s4),
        ) {
            Box(
                Modifier.size(72.dp).clip(RoundedCornerShape(Radius.md)).background(scheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val icon = airPlayIcon
                if (icon != null) {
                    Image(
                        bitmap = icon,
                        contentDescription = tr("settings.identity.icon"),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LvIcon(R.drawable.ic_ms_image, tint = scheme.onSurfaceVariant)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s2)) {
                Text(tr("settings.identity.icon"), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                Text(
                    if (airPlayIconCustom) tr("settings.identity.icon.custom") else tr("settings.identity.icon.default"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
                    FilledTonalButton(onClick = {
                        externalActivityInProgress = true
                        val intent = Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                        if (intent.resolveActivity(packageManager) == null) {
                            externalActivityInProgress = false
                            appendLog("No image picker on this device")
                        } else runCatching { imagePicker.launch("image/*") }.onFailure {
                            externalActivityInProgress = false
                            appendLog("Image picker failed: ${it.javaClass.simpleName}")
                        }
                    }) { Text(tr("settings.identity.icon.choose"), style = MaterialTheme.typography.labelLarge) }
                    TextButton(
                        onClick = {
                            HongqiBrandDefault.markIconClearedByUser(this@CarPlayHostActivity)
                            AirPlayPersistence.clearCustomAirPlayIcon(this@CarPlayHostActivity)
                            updateAirPlayIconPreview()
                        },
                        enabled = airPlayIconCustom,
                    ) { Text(tr("settings.identity.icon.reset"), style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }

    @Composable
    private fun WindowSettings() {
        SectionHeader(tr("settings.window.startup"))
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.window.auto_start"),
                    support = tr("settings.window.auto_start.support"),
                    checked = autoStartOnBoot,
                    onCheckedChange = {
                        autoStartOnBoot = it
                        AirPlayPersistence.saveAutoStartOnBoot(this@CarPlayHostActivity, it)
                        appendLog("Boot auto-start ${if (it) "enabled" else "disabled"}")
                    },
                )
            }
        }
        SectionHeader(tr("settings.window.fullscreen"))
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.window.hide_top"),
                    support = tr("settings.window.hide_top.support"),
                    checked = hideTopBar,
                    onCheckedChange = {
                        hideTopBar = it
                        AirPlayPersistence.saveHideTopBar(this@CarPlayHostActivity, it)
                        applyFullscreenMode()
                        refreshDisplaySizeAfterLayout()
                    },
                )
            }
            row {
                SwitchRow(
                    title = tr("settings.window.hide_bottom"),
                    support = tr("settings.window.hide_bottom.support"),
                    checked = hideBottomBar,
                    onCheckedChange = {
                        hideBottomBar = it
                        AirPlayPersistence.saveHideBottomBar(this@CarPlayHostActivity, it)
                        applyFullscreenMode()
                        refreshDisplaySizeAfterLayout()
                    },
                )
            }
        }
        SectionHeader(tr("settings.window.gestures"))
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.window.edge_gesture"),
                    support = tr("settings.window.edge_gesture.support"),
                    checked = moreGesturesToSettings,
                    onCheckedChange = {
                        moreGesturesToSettings = it
                        AirPlayPersistence.saveMoreGesturesToSettings(this@CarPlayHostActivity, it)
                    },
                )
            }
        }
        HelpText(tr("settings.window.three_finger_help"))
    }

    @Composable
    private fun DiagnosticsSettings() {
        SectionHeader(tr("settings.diagnostics.monitoring"))
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.diagnostics.latency"),
                    support = tr("settings.diagnostics.latency.support"),
                    checked = mediaMetricsEnabled,
                    onCheckedChange = ::onMediaMetricsChanged,
                )
            }
            row {
                SwitchRow(
                    title = tr("settings.diagnostics.debug_logs"),
                    support = tr("settings.diagnostics.debug_logs.support"),
                    checked = debugLogsEnabled,
                    onCheckedChange = ::onDebugLogsChanged,
                )
            }
            row {
                SwitchRow(
                    title = tr("settings.diagnostics.logging"),
                    support = tr("settings.diagnostics.logging.support"),
                    checked = diagnosticLoggingEnabled,
                    onCheckedChange = ::onDiagnosticLoggingChanged,
                )
            }
            // Reference implementation `ia.java:3166-3185`: live box only while the switch is on.
            if (diagnosticLoggingEnabled) {
                row {
                    Column(Modifier.fillMaxWidth().padding(horizontal = Space.s4, vertical = Space.s2)) {
                        LiveLogPanel()
                        ListRow(
                            headline = tr("settings.diagnostics.view_full"),
                            onClick = { diagnosticLogViewerOpen = true },
                            trailing = { LvIcon(R.drawable.ic_ms_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        )
                    }
                }
            }
        }
        SectionHeader(tr("settings.diagnostics.capture"))
        SettingsGroup {
            row {
                SwitchRow(
                    title = tr("settings.diagnostics.audio_capture"),
                    support = tr("settings.diagnostics.audio_capture.support"),
                    checked = audioPacketCaptureEnabled,
                    onCheckedChange = ::onAudioPacketCaptureChanged,
                )
            }
            row {
                SwitchRow(
                    title = tr("settings.diagnostics.raw_video"),
                    support = tr("settings.diagnostics.raw_video.support"),
                    checked = videoFrameLogsEnabled,
                    onCheckedChange = ::onVideoFrameLogsChanged,
                )
            }
        }
        SectionHeader(tr("settings.diagnostics.system"))
        SettingsGroup {
            row {
                ListRow(
                    headline = tr("settings.diagnostics.bluetooth"),
                    support = tr("settings.diagnostics.bluetooth.support"),
                    leadingIcon = R.drawable.ic_ms_bluetooth,
                    onClick = { openSystemBluetoothSettings() },
                    trailing = { LvIcon(R.drawable.ic_ms_open_in_new, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
            }
        }
        SectionHeader(tr("settings.diagnostics.summary"))
        SettingsGroup { row { KeyValueList(configSummary) } }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Spacer(Modifier.height(Space.s4))
            Banner(
                BannerKind.INFO,
                tr("settings.compat.title"),
                body = tr("settings.compat.p2p") + "\n" + tr("settings.compat.hevc"),
            )
        }
    }

    /** Title and Save/Cancel over the safe-area editor; the editor view below takes the drags. */
    @Composable
    private fun SafeAreaEditorChrome() {
        val scheme = MaterialTheme.colorScheme
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(Space.s4)) {
            M3Surface(
                modifier = Modifier.align(Alignment.TopStart),
                shape = RoundedCornerShape(Radius.lg),
                color = scheme.surfaceContainerHigh,
            ) {
                Column(Modifier.padding(horizontal = Space.s4, vertical = Space.s3)) {
                    Text(tr("safe_area.editor.title"), style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
                    Text(tr("safe_area.editor.help"), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            M3Surface(
                modifier = Modifier.align(Alignment.BottomCenter),
                shape = RoundedCornerShape(Radius.xl),
                color = scheme.surfaceContainerHigh,
            ) {
                Row(
                    Modifier.padding(Space.s3),
                    horizontalArrangement = Arrangement.spacedBy(Space.s3),
                ) {
                    TextButton(onClick = { closeSafeAreaEditor() }) {
                        Text(tr("common.cancel"), style = MaterialTheme.typography.labelLarge)
                    }
                    Button(onClick = { saveSafeAreaEditor() }) {
                        Text(tr("common.save"), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    // ----- Settings change handlers (formerly view listeners) --------------------------------

    private fun onWirelessChanged(checked: Boolean) {
        if (wirelessEnabled == checked) return
        wirelessEnabled = checked
        AirPlayPersistence.saveWirelessEnabled(this, checked)
        val syncedMode = if (checked) "AUTO" else "WIRED"
        hs5TransportMode = syncedMode
        Hs5DevicePolicy.saveTransportMode(this, syncedMode)
        wirelessPermissionsReady = !wirelessEnabled || hasRequiredWirelessPermissions()
        if (!wirelessEnabled) {
            vpnReady = CarPlayVpnService.prepare(this) == null
        }
        hotspotStatus = HotspotStatus(state = if (wirelessEnabled) "stopped" else "off")
        appendLog("Wireless CarPlay ${if (wirelessEnabled) "enabled" else "disabled"} (mode=$syncedMode); applies on next connection")
    }

    private fun onMfiTargetSelected(target: MfiTarget) {
        if (mfiTarget == target) return
        mfiTarget = target
        AirPlayPersistence.saveMfiTarget(this, target)
        updateMfiTargetFields()
        appendLog("MFI target: ${mfiTargetLabel(target)}; applies on next connection")
    }

    private fun retryHs5LocalApManually() {
        if (wirelessHotspotMode == WirelessHotspotMode.TBOX) return
        hs5AutoApError = null
        hs5AutoApEnabled = true
        Hs5DevicePolicy.setAutoApEnabled(this, true)
        Hs5LocalApCoordinator.forceRetryLocalAp(applicationContext)
    }

    private fun onHotspotModeSelected(mode: WirelessHotspotMode) {
        if (wirelessHotspotMode == mode) return
        wirelessHotspotMode = mode
        AirPlayPersistence.saveWirelessHotspotMode(this, mode)
        if (mode == WirelessHotspotMode.TBOX && hs5AutoApEnabled) {
            hs5AutoApEnabled = false
            Hs5DevicePolicy.setAutoApEnabled(this, false)
            ApInfoBridge.unpinLocalAp()
            DirectedBonjour.stop()
            GuestSoftApLauncher.stopLocalApAsync()
            Hs5LocalApCoordinator.notifyStopped(applicationContext)
        } else if (mode != WirelessHotspotMode.EXISTING && hs5AutoApEnabled) {
            hs5AutoApEnabled = false
            Hs5DevicePolicy.setAutoApEnabled(this, false)
            ApInfoBridge.unpinLocalAp()
            DirectedBonjour.stop()
            Hs5LocalApCoordinator.notifyStopped(applicationContext)
        }
        hotspotStatus = HotspotStatus(state = if (wirelessEnabled) "stopped" else "off")
        updateManualHotspotFields()
        appendLog("Wi-Fi session mode: ${hotspotModeLabel(wirelessHotspotMode)}; applies on next connection")
    }

    private fun onVehicleFeatureChanged(feature: VehicleDataFeature, checked: Boolean) {
        vehicleDataConfig = vehicleDataConfig.with(feature, checked)
        AirPlayPersistence.saveVehicleDataConfig(this, vehicleDataConfig)
        if (feature == VehicleDataFeature.WHEEL_SPEED && checked) requestVehicleSpeedPermission()
        updateVehicleDataStatus()
    }

    private fun onAdvancedAudioChannelMappingChanged(checked: Boolean) {
        advancedAudioChannelMapping = checked
        AirPlayPersistence.saveAdvancedAudioChannelMapping(this, checked)
        appendLog("Advanced audio channel mapping ${if (checked) "enabled" else "disabled"}; applies on next connection")
        updateResolutionMenu()
    }

    private fun onAudioFocusEnabledChanged(checked: Boolean) {
        if (audioFocusEnabled == checked) return
        audioFocusEnabled = checked
        AirPlayPersistence.saveAudioFocusEnabled(this, checked)
        getSharedPreferences(Hs5DevicePolicy.PREFS, MODE_PRIVATE)
            .edit().putBoolean("audio_focus_enabled_v1", checked).apply()
        CarPlayBackgroundSession.audioFocus(this).setEnabled(checked)
        CarPlayBackgroundSession.snapshot()?.sink?.setAudioFocusEnabled(checked)
        appendLog("Audio focus ${if (checked) "enabled" else "disabled"}")
    }

    private fun onHevcChanged(checked: Boolean) {
        if (hevcEnabled == checked) return
        hevcEnabled = checked
        AirPlayPersistence.saveHevcEnabled(this, checked)
        appendLog("HEVC (H.265) ${if (hevcEnabled) "enabled" else "disabled"}; applies on next connection")
        updateResolutionMenu()
    }

    private fun onHevcSoftwareDecoderChanged(checked: Boolean) {
        if (hevcSoftwareDecoderEnabled == checked) return
        hevcSoftwareDecoderEnabled = checked
        AirPlayPersistence.saveHevcSoftwareDecoderEnabled(this, checked)
        appendLog(
            "HEVC software decoder ${if (hevcSoftwareDecoderEnabled) "enabled" else "disabled"}; " +
                "applies on next connection",
        )
        updateResolutionMenu()
    }

    private fun onDebugLogsChanged(checked: Boolean) {
        debugLogsEnabled = checked
        AirPlayPersistence.saveDebugLogsEnabled(this, checked)
        if (!checked) clearScreenLogs()
        appendLog("Debug logs ${if (debugLogsEnabled) "enabled" else "disabled"}")
        updateDebugOverlays()
    }

    /** Reference implementation `uz.java:220` + `vr0.java:19-25`: on -> start logcat capture; off -> stop and clear the event ring. */
    private fun onDiagnosticLoggingChanged(checked: Boolean) {
        diagnosticLoggingEnabled = checked
        AirPlayPersistence.saveDiagnosticLoggingEnabled(this, checked)
        syncMicrophoneDiagnosticSwitch()
        if (checked) {
            LogcatCaptureService.start(applicationContext)
        } else {
            LogcatCaptureService.stop()
            IncidentArchiveManager.clearEvents()
        }
        appendLog("Diagnostic logging ${if (checked) "enabled" else "disabled"}")
    }

    /**
     * 参照实现 xk(28).a() → vr0.b：麦克风诊断行直接读「诊断日志」开关的落盘值，
     * 不再用「logcat 抓取是否在跑」作镜像（诊断日志开着但抓取没起来时参照实现照样输出）。
     * lambda 只捕获 application context：microphoneDiagnosticLogging 是进程级顶层属性，捕获 Activity 会让销毁后的实例回收不掉。
     * 每次回调时现读，四个开关落点（载入 / 取消回滚 / 启动 / 切换）各同步一次。
     */
    private fun syncMicrophoneDiagnosticSwitch() {
        val appCtx = applicationContext
        microphoneDiagnosticLogging = { AirPlayPersistence.loadDiagnosticLoggingEnabled(appCtx) }
    }

    private fun onVideoFrameLogsChanged(checked: Boolean) {
        videoFrameLogsEnabled = checked
        AirPlayPersistence.saveVideoFrameLogsEnabled(this, checked)
        sessionLog.videoFramesEnabled = checked
        appendLog("Raw video file logging ${if (checked) "enabled" else "disabled"}")
    }

    private fun onMediaMetricsChanged(checked: Boolean) {
        mediaMetricsEnabled = checked
        AirPlayPersistence.saveMediaMetricsEnabled(this, checked)
        appendLog("Media latency monitor ${if (checked) "enabled" else "disabled"}")
        updateMediaMetricsOverlay()
    }

    private fun onAudioPacketCaptureChanged(checked: Boolean) {
        audioPacketCaptureEnabled = checked
        AirPlayPersistence.saveAudioPacketCaptureEnabled(this, checked)
        appendLog("Audio diagnostic capture ${if (checked) "enabled" else "disabled"}; applies on next connection")
    }

    private fun resetWebDisplayDrafts() {
        webDisplayDrafts.clear()
        for (type in listOf(SCREEN_TYPE_MAIN, SCREEN_TYPE_ALT)) {
            val config = webDisplayConfig(type)
            webDisplayDrafts[type] = WebDisplayDraft(config.width.toString(), config.height.toString())
        }
        updateWebDisplayAddresses()
    }

    // 原样使用参照实现 b00.b:90-147 中文状态标签（24 状态一一对应）。
    private fun CarPlayStatus.describe(): String = when (this) {
        CarPlayStatus.DiscoveringMfi -> "正在准备 MFi 认证"
        CarPlayStatus.WaitingForMfi -> "等待 MFi 协处理器"
        CarPlayStatus.RequestingMfiPermission -> "正在请求 MFi USB 权限"
        CarPlayStatus.MfiReady -> "MFi 认证就绪"
        CarPlayStatus.StartingHotspot -> "正在启动无线热点"
        is CarPlayStatus.HotspotReady ->
            "热点就绪：$backend, $ssid, $band, " +
                "信道 ${if (channel == 0) "自动" else channel}"
        CarPlayStatus.WaitingForPairedIphone -> "等待已配对的 iPhone"
        CarPlayStatus.ConnectingBluetooth -> "正在连接蓝牙"
        CarPlayStatus.RunningWireless -> "无线 CarPlay 控制运行中"
        CarPlayStatus.WirelessActive -> "无线 CarPlay 已激活"
        CarPlayStatus.DiscoveringIphone -> "正在发现 iPhone"
        CarPlayStatus.WaitingForIphone -> "等待 iPhone 通过 USB 接入"
        CarPlayStatus.RequestingIphonePermission -> "正在请求 iPhone USB 权限"
        CarPlayStatus.WaitingForReenumeration -> "等待 iPhone 重新枚举"
        CarPlayStatus.SelectingConfiguration -> "正在选择 CarPlay 配置"
        CarPlayStatus.OpeningDataPaths -> "正在打开 USB 数据通道"
        CarPlayStatus.Pairing -> "正在与 iPhone 配对"
        CarPlayStatus.ConnectingControl -> "正在连接 iAP2 控制"
        CarPlayStatus.AttachingNetwork ->
            if (wirelessEnabled) "正在启动 AirPlay 服务" else "正在连接 NCM/AirPlay 网络"
        CarPlayStatus.RunningControl -> "CarPlay 控制运行中"
        CarPlayStatus.ControlEnded -> "CarPlay 控制已结束"
        is CarPlayStatus.Failed -> "失败：${message}"
    }

    private companion object {
        const val TAG = "xcertplay-usb"

        /** 参照实现 b3：CarPlay 保持连接期间保存的「下次连接生效」设置标志；进程级，宿主销毁后仍在。 */
        var pendingNextConnectionSettings = false
        const val SCREEN_TYPE_MAIN = 110
        const val SCREEN_TYPE_ALT = 111
        const val CLUSTER_WINDOW_MAX_WIDTH_FRACTION = 0.45
        const val CLUSTER_WINDOW_MAX_HEIGHT_FRACTION = 0.35
        const val CLUSTER_WINDOW_MIN_WIDTH_DP = 160
        const val LOG_RETENTION_MILLIS = 5 * 60_000L
        /** One UI refresh of the handshake list and screen log, however fast records arrive. */
        const val LOG_FRAME_MILLIS = 200L
        const val MAIN_STREAM_REVEAL_MAX_WAIT_MILLIS = 1_500L
        const val STREAM_REVEAL_FADE_MILLIS = 200
        const val IDLE_WORKER_KEEP_ALIVE_SECONDS = 30L
        const val MAX_SCREEN_LOG_LINES = 100
        const val DISPLAY_CHANGE_DEBOUNCE_MILLIS = 500L
        const val RECONNECT_DELAY_MILLIS = 2_000L
        const val RECONNECT_MAX_DELAY_MILLIS = 30_000L
        const val RECONNECT_MAX_SHIFT = 4
        const val MAX_WIRELESS_RECONNECT_ATTEMPTS = 20
        const val MAX_WIRED_RECONNECT_ATTEMPTS = 5
        const val IAP_TUNNEL_RECONNECT_DELAY_MILLIS = 15_000L
        const val MULTI_IPHONE_FALLBACK_DELAY_MILLIS = 30_000L
        const val CONTROLLER_CLOSE_TIMEOUT_MILLIS = 4_000L
        const val DAY_NIGHT_DEBOUNCE_MILLIS = 300L
        const val DAY_NIGHT_POLL_INTERVAL_MILLIS = 2_000L
        const val AUDIO_CAPTURE_DIRECTORY = "audio-captures"
        const val THREE_FINGER_COUNT = 3
        const val THREE_FINGER_SWIPE_DISTANCE_DP = 72
        const val THREE_FINGER_SWIPE_DIRECTION_RATIO = 1.15f
        val TWO_PANE_MIN_WIDTH = 720.dp
        val CATEGORY_PANE_WIDTH = 320.dp
        val NO_VIDEO_BACKGROUND = Color.BLACK
    }

    private data class DisplaySize(val width: Int, val height: Int)
    private data class PendingLog(
        val generation: Int,
        val timestampMillis: Long,
        val message: String,
    )
    private class PendingRecord(
        val generation: Int,
        val timestampMillis: Long,
        val record: HandshakeTimeline.Prepared,
    )
    private data class HotspotStatus(
        val state: String,
        val ssid: String? = null,
        val band: String? = null,
        val channel: Int? = null,
        val backend: String? = null,
    )
}

/**
 * 仪表安全区的声明值。
 * 参照实现 CarPlayHostActivity.java:3682-3692：`mn.P` 解析 `cluster_safe_insets`（键不存在用默认 "100,100,250,250"），
 * 结果为 null 就原样传给显示配置 = 不声明安全区；Ultra 纯地图再走 `y5.a(cfg, 0, 0, l6(0,0,0,0), TRUE, …/map, 0, 7231)`
 * （字节码 15061-15075，掩码 0x1c3f 的 bit7 未置）：`l6(0,0,0,0)` 覆盖的是 **safeArea** 那一层（bit6 未置 → viewArea 置 null），
 * 与用户填的值无关。
 *
 * [declared] 是 `Hs5DevicePolicy.resolveClusterSafeInsetsDeclared` 的结果（null = 留空 / 乱填 / 含负数）。
 * 返回 null 即握手配置里不带安全区。
 */
internal fun clusterSafeAreaInsets(declared: IntArray?, ultraCluster: Boolean): IntArray? =
    if (ultraCluster) intArrayOf(0, 0, 0, 0) else declared

/**
 * 把按 1920×720 填写的 [上, 下, 左, 右] 内边距换算到声明给手机的仪表尺寸；声明就是 1920×720 时原样返回
 * （商家只在这种默认尺寸下运行，换算是 v2 声明物理尺寸时为了保持相对位置不变而做的）。
 */
internal fun scaleInsetsToDeclared(insets: IntArray?, declared: IntArray): IntArray? {
    if (insets == null || insets.size < 4) return insets
    if (declared[0] == 1920 && declared[1] == 720) return insets
    val sx = declared[0] / 1920f
    val sy = declared[1] / 720f
    return intArrayOf(
        Math.round(insets[0] * sy),
        Math.round(insets[1] * sy),
        Math.round(insets[2] * sx),
        Math.round(insets[3] * sx),
    )
}

/**
 * 对齐商家 CarPlayHostActivity.java:3675-3688：按「仪表声明像素宽 / 主屏像素宽」等比折算仪表物理宽度（mm），
 * 使副屏保持与主屏一致的 DPI（如未刷 V14 1030×508 折算为 350×1030/1920≈188mm，保持 ~139 DPI @2x，
 * 避免直接传主屏 350mm 落到 ~75 DPI @1x 导致导航地图缩小成大范围低清视角）；像素分辨率不变（仍 1:1 铺满）。
 */
internal fun scaleClusterWidthPhysicalMm(
    mainWidthPhysicalMm: Int,
    mainWidthPixels: Int,
    clusterWidthPixels: Int,
): Int {
    val baseMm = mainWidthPhysicalMm.coerceAtLeast(1)
    val scaled = if (mainWidthPixels > 0 && clusterWidthPixels > 0) {
        Math.round(baseMm.toDouble() * clusterWidthPixels.toDouble() / mainWidthPixels.toDouble()).toInt()
    } else {
        baseMm
    }
    return scaled.coerceIn(1, 2000)
}

/**
 * Collects the current size and every saved safe area size, or its swap, in the current orientation.
 * Areas share the display origin and fit inside its envelope; updateViewArea switches declared sizes.
 */
class CarPlayViewAreas private constructor(
    private val activitySizes: List<Pair<Int, Int>>,
    val areas: List<AirPlayViewArea>,
) {
    /** Envelope of all areas in negotiated display pixels. */
    val widthPixels: Int = areas.maxOf { it.widthPixels }
    val heightPixels: Int = areas.maxOf { it.heightPixels }

    /** Envelope of all areas in activity pixels. */
    val activityWidthPixels: Int = activitySizes.maxOf { it.first }
    val activityHeightPixels: Int = activitySizes.maxOf { it.second }

    /** Both orientations are declared, so rotating is an area switch rather than a reconnect. [build] never does this. */
    val turnsWithScreen: Boolean =
        activitySizes.any { (w, h) -> w > h } && activitySizes.any { (w, h) -> w < h }

    val size: Int get() = areas.size

    fun activitySize(index: Int): Pair<Int, Int> = activitySizes[index]

    var splitScreenRatio: Double? = null
        private set

    fun indexFor(width: Int, height: Int, splitScreen: Boolean = false, portrait: Boolean = height > width): Int? {
        if (splitScreen) {
            val fullWidth = if (portrait) minOf(activityWidthPixels, activityHeightPixels) else activityWidthPixels
            val fullHeight = if (portrait) activityHeightPixels else minOf(activityWidthPixels, activityHeightPixels)
            splitScreenRatio = minOf(width.toDouble() / fullWidth, height.toDouble() / fullHeight)
        }
        // Match only declared dimensions; unknown split-screen sizes require renegotiation.
        return activitySizes.indexOf(width to height).takeIf { it >= 0 }
    }

    /** Whether an activity of this size still fits inside the declared envelope. */
    fun contains(width: Int, height: Int): Boolean =
        width <= activityWidthPixels && height <= activityHeightPixels

    override fun toString(): String = activitySizes.mapIndexed { index, (w, h) ->
        val area = areas[index]
        "$index:${w}x$h->${area.widthPixels}x${area.heightPixels}"
    }.joinToString(prefix = "[", postfix = "] envelope=${widthPixels}x$heightPixels")

    companion object {
        fun build(
            currentWidth: Int,
            currentHeight: Int,
            savedSizes: List<Pair<Int, Int>>,
            scaleTenths: Int,
            safeArea: (width: Int, height: Int) -> SafeAreaRect?,
        ): CarPlayViewAreas {
            require(currentWidth > 0 && currentHeight > 0) { "Activity dimensions must be positive" }
            // Only the current orientation is declared: the envelope of a landscape and a portrait
            // area is a longest-edge square, and the phone encodes that whole square every frame.
            // Rotating therefore renegotiates instead of switching areas.
            val orientation = Integer.signum(currentWidth - currentHeight)
            val sizes = linkedSetOf<Pair<Int, Int>>()
            (listOf(currentWidth to currentHeight) + savedSizes).forEach { (w, h) ->
                if (w > 0 && h > 0) {
                    if (Integer.signum(w - h) == orientation) sizes += w to h
                    if (Integer.signum(h - w) == orientation) sizes += h to w
                }
            }
            val declared = sizes.toList()
            val areas = declared.map { (w, h) ->
                val scaled = CarPlayDisplayScale.apply(AirPlayDisplayConfig(w, h), scaleTenths)
                AirPlayViewArea(
                    widthPixels = scaled.widthPixels,
                    heightPixels = scaled.heightPixels,
                    // A swapped size without its own saved rectangle stays full screen: the
                    // rotation direction is unknown, so the other orientation's rectangle is not reused.
                    safeArea = AirPlaySafeArea.toInsets(
                        mapping = safeArea(w, h),
                        activityWidthPixels = w,
                        activityHeightPixels = h,
                        displayWidthPixels = scaled.widthPixels,
                        displayHeightPixels = scaled.heightPixels,
                    ),
                )
            }
            return CarPlayViewAreas(declared, areas)
        }
    }
}

/** Process-local hand-off for keeping the CarPlay session alive while no Activity is visible. */
private object CarPlayBackgroundSession {
    val log = SessionLog()
    private var audioFocusSession: AndroidMediaSink.AudioFocusSession? = null

    @Synchronized
    fun audioFocus(context: android.content.Context): AndroidMediaSink.AudioFocusSession =
        audioFocusSession ?: AndroidMediaSink.createAudioFocus(context).also { audioFocusSession = it }

    data class Snapshot(
        val controller: CarPlayController,
        val sink: AndroidMediaSink,
        val width: Int,
        val height: Int,
        val handshakeTimeline: HandshakeTimeline,
        val activeScreenStreamTypes: MutableSet<Int>,
        val viewAreas: CarPlayViewAreas?,
    )

    private var controller: CarPlayController? = null
    private var sink: AndroidMediaSink? = null
    private var width = 0
    private var height = 0
    private var handshakeTimeline: HandshakeTimeline? = null
    private var activeScreenStreamTypes = mutableSetOf<Int>()
    private var viewAreas: CarPlayViewAreas? = null

    @Synchronized
    fun snapshot(): Snapshot? {
        val currentController = controller ?: return null
        val currentSink = sink ?: return null
        val timeline = handshakeTimeline ?: return null
        return Snapshot(currentController, currentSink, width, height, timeline, activeScreenStreamTypes, viewAreas)
    }

    @Synchronized
    fun store(
        controller: CarPlayController,
        sink: AndroidMediaSink,
        width: Int,
        height: Int,
        handshakeTimeline: HandshakeTimeline,
        activeScreenStreamTypes: MutableSet<Int>,
        viewAreas: CarPlayViewAreas?,
    ) {
        this.viewAreas = viewAreas
        this.controller = controller
        this.sink = sink
        this.width = width
        this.height = height
        this.handshakeTimeline = handshakeTimeline
        this.activeScreenStreamTypes = activeScreenStreamTypes
    }

    @Synchronized
    fun clear(expected: CarPlayController? = null) {
        if (expected != null && controller !== expected) return
        controller = null
        sink = null
        width = 0
        height = 0
        handshakeTimeline = null
        activeScreenStreamTypes = mutableSetOf()
        viewAreas = null
    }
}
