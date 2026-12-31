package com.shilapi.xcertplay.orchestration

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import com.carup.car.cluster.FawHudCallBridge
import com.carup.car.cluster.FawNavigationBridge
import com.carup.car.cluster.IncidentArchiveManager
import com.carup.car.hs5.Hs5DevicePolicy
import com.carup.car.wireless.ConnectWakeup
import com.carup.car.media.QisiMediaBridge
import com.carup.car.ultra.UltraEapBridge
import com.carup.car.wireless.AlfusTboxCredentialSource
import com.carup.car.wireless.ApInfoBridge
import com.carup.car.wireless.AudioProfileSuppressor
import com.carup.car.wireless.ClusterManagedHotspotProvider
import com.carup.car.wireless.DirectedBonjour
import com.carup.car.wireless.GuestSoftApLauncher
import com.carup.car.wireless.Hs5LocalApCoordinator
import com.carup.car.wireless.QisiApPath
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayDeviceInfo
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import com.shilapi.xcertplay.airplay.AirPlayMediaHandler
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.iap2.message.Iap2HidMessages
import com.shilapi.xcertplay.iap2.message.Iap2MediaRemoteCommand
import com.shilapi.xcertplay.iap2.message.Iap2NowPlayingAccumulator
import com.shilapi.xcertplay.iap2.session.Iap2FileTransferReceiver
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.media.CarPlayMediaSessionBridge
import com.shilapi.xcertplay.mfi.Iap2MfiAuthenticationClient
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient
import com.shilapi.xcertplay.mfi.MfiAuthenticationClient
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import com.shilapi.xcertplay.mfi.RemoteMfiAuthenticationClient
import com.shilapi.xcertplay.network.CarPlayBonjour
import com.shilapi.xcertplay.network.CarPlayBonjourEndpoint
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.network.ExistingNetworkHotspotManager
import com.shilapi.xcertplay.network.isDiagnosticLoggingEnabled
import com.shilapi.xcertplay.network.LocalOnlyHotspotManager
import com.shilapi.xcertplay.network.TboxControlDiscovery
import com.shilapi.xcertplay.network.TboxEth1SocketBinder
import com.shilapi.xcertplay.network.TboxHotspotManager
import com.shilapi.xcertplay.network.ManualHotspotManager
import com.shilapi.xcertplay.network.WifiP2pCredentials
import com.shilapi.xcertplay.network.WifiP2pGroupManager
import com.shilapi.xcertplay.network.WirelessHotspotBackend
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import com.shilapi.xcertplay.network.WirelessHotspotManager
import com.shilapi.xcertplay.network.WirelessPerformanceLock
import com.shilapi.xcertplay.network.mfiCertificateWifiP2pCredentials
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import com.shilapi.xcertplay.transport.BluetoothRfcommDuplexStream
import com.shilapi.xcertplay.transport.Ch341DeviceMatcher
import com.shilapi.xcertplay.transport.Ch341I2cTransport
import com.shilapi.xcertplay.transport.Ch341UsbHost
import com.shilapi.xcertplay.transport.Ch341UsbSession
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.Iap2UsbMuxHost
import com.shilapi.xcertplay.transport.Iap2UsbSession
import com.shilapi.xcertplay.transport.Iap2WiredCarPlayEndpoint
import com.shilapi.xcertplay.transport.Iap2WiredControlClient
import com.shilapi.xcertplay.transport.Iap2WiredControlTerminal
import com.shilapi.xcertplay.transport.Iap2WirelessCarPlayEndpoint
import com.shilapi.xcertplay.transport.Iap2WirelessControlClient
import com.shilapi.xcertplay.transport.Iap2WirelessControlTerminal
import com.shilapi.xcertplay.transport.Iap2WirelessIdentification
import com.shilapi.xcertplay.transport.I2cTransport
import com.shilapi.xcertplay.transport.I2cTransportException
import com.shilapi.xcertplay.transport.IphoneCarPlayConfiguration
import com.shilapi.xcertplay.transport.IphoneUsbException
import com.shilapi.xcertplay.transport.IphoneUsbHost
import com.shilapi.xcertplay.transport.IphoneUsbMatcher
import com.shilapi.xcertplay.transport.LinuxI2cTransport
import com.shilapi.xcertplay.transport.LockdownCarKitClient
import com.shilapi.xcertplay.transport.LockdownPairingClient
import com.shilapi.xcertplay.transport.LockdownPairRecord
import com.shilapi.xcertplay.transport.NcmFunctionDiscovery
import com.shilapi.xcertplay.transport.NcmUsbBridge
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Inet6Address
import java.util.IdentityHashMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

sealed class CarPlayStatus {
    data object DiscoveringMfi : CarPlayStatus()
    data object WaitingForMfi : CarPlayStatus()
    data object RequestingMfiPermission : CarPlayStatus()
    data object MfiReady : CarPlayStatus()
    data object StartingHotspot : CarPlayStatus()
    data class HotspotReady(
        val ssid: String,
        val band: String,
        val channel: Int,
        val bssid: String,
        val address: String,
        val backend: String,
    ) : CarPlayStatus()
    data object WaitingForPairedIphone : CarPlayStatus()
    data object ConnectingBluetooth : CarPlayStatus()
    data object RunningWireless : CarPlayStatus()
    data object WirelessActive : CarPlayStatus()
    data object DiscoveringIphone : CarPlayStatus()
    data object WaitingForIphone : CarPlayStatus()
    data object RequestingIphonePermission : CarPlayStatus()
    data object WaitingForReenumeration : CarPlayStatus()
    data object SelectingConfiguration : CarPlayStatus()
    data object OpeningDataPaths : CarPlayStatus()
    data object Pairing : CarPlayStatus()
    data object ConnectingControl : CarPlayStatus()
    data object AttachingNetwork : CarPlayStatus()
    data object RunningControl : CarPlayStatus()
    data object ControlEnded : CarPlayStatus()
    data class Failed(val message: String) : CarPlayStatus()
}

/**
 * 参照实现 ny（字节码 1127-1180）：控制通道在隧道 iAP2 就绪前关闭时，只有
 * handoffRequested || tunnel(V0 != null) || session(L0 != null) 才算在 handoff；
 * v2 之前额外把 startSessionSent / airPlayPeerConnected 也算进去，会把握手期真实断线
 * 误判成 handoff（20s 内不报错、界面卡等待）。
 */
internal fun isWirelessHandoffInProgress(
    handoffRequested: Boolean,
    tunnelActive: Boolean,
    sessionActive: Boolean,
): Boolean = handoffRequested || tunnelActive || sessionActive

/**
 * Wires the complete wired or wireless CarPlay path: MFi coprocessor discovery, iPhone bring-up,
 * iAP2 control, transport setup, and the AirPlay media/input sessions.
 *
 * All blocking USB/I2C work runs on one worker executor. Status callbacks are delivered on the
 * main thread. This class is the integration seam only and is not evidence of hardware operation.
 */
class CarPlayController(
    context: Context,
    private val config: CarPlayRuntimeConfig,
    private val airPlayConfig: AirPlayConfig,
    private val identity: AirPlayIdentity,
    private val pairings: PairingStore,
    listener: AirPlaySessionListener,
    private val media: AirPlayMediaHandler,
    reportStatus: (CarPlayStatus) -> Unit,
    private val loadPairRecord: () -> LockdownPairRecord? = { null },
    private val savePairRecord: (LockdownPairRecord) -> Unit = {},
    private val clearPairRecord: () -> Unit = {},
    private val locationProvider: Iap2LocationProvider? = null,
    private val vehicleStatusProvider: com.shilapi.xcertplay.transport.VehicleStatusProvider? = null,
    private val deferMediaSessionAttach: Boolean = false,
) : Closeable {
    init {
        require(!config.locationReportingEnabled || locationProvider != null) {
            "A location provider is required when location reporting is enabled"
        }
    }

    private enum class Phase { IDLE, MFI, WIRELESS, IPHONE, REENUMERATION, DATAPATHS, CONTROL }

    private val appContext = context.applicationContext
    // A service fetched from an Activity holds it; the controller outlives the Activity.
    private val usbManager = appContext.getSystemService(UsbManager::class.java)
    private val bluetoothAdapter =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val iphoneHost = IphoneUsbHost(
        appContext,
        usbManager,
        if (config.iphoneDevices.isNotEmpty()) {
            IphoneUsbMatcher(config.iphoneDevices)
        } else {
            IphoneUsbMatcher.appleVendor()
        },
    )
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val touchExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val tunnelExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hostId = UUID.randomUUID().toString().uppercase(Locale.US)
    private val systemBuid = UUID.randomUUID().toString().uppercase(Locale.US)
    private val lifecycleLock = Any()
    private val performanceLockLifecycle = Any()
    private val wirelessPerformanceLock = WirelessPerformanceLock(appContext) { debugLog(it) }
    @Volatile private var uiListener: AirPlaySessionListener? = listener
    @Volatile private var uiStatusReporter: ((CarPlayStatus) -> Unit)? = reportStatus
    private val permissionGrant = AtomicBoolean(false)
    private val availabilityPollGeneration = AtomicInteger(0)
    private var permissionPollGeneration = 0
    private var reenumerationAttempts = 0
    private var lastReportedStatus: CarPlayStatus? = null
    private var mfiResetLogged = false

    @Volatile private var closed = false
    private val mediaSessionAttached = AtomicBoolean(false)
    @Volatile private var phase = Phase.IDLE
    @Volatile private var ch341Host: Ch341UsbHost? = null
    @Volatile private var mfiSession: MfiSession? = null
    @Volatile private var mux: Iap2UsbMuxHost? = null
    @Volatile private var csm: Iap2Session? = null
    @Volatile private var activeSession: AirPlaySession? = null
    /** Survives AirPlay reconnects so a new session is moved to the area the host is showing. */
    @Volatile var viewAreaIndex: Int = airPlayConfig.main.initialViewArea
        private set
    private val viewAreaGeneration = AtomicInteger(0)
    @Volatile private var hotspot: WirelessHotspotManager? = null
    @Volatile private var bonjour: CarPlayBonjour? = null
    @Volatile private var tboxDiscovery: TboxControlDiscovery? = null
    @Volatile private var bluetoothSocket: BluetoothSocket? = null
    @Volatile private var bluetoothStream: BluetoothRfcommDuplexStream? = null
    @Volatile private var wirelessRfcommPeerMac: String? = null
    @Volatile private var wirelessAirPlayPeerSeenMac: String? = null
    @Volatile private var strictWirelessPreferredMac: String? = null
    @Volatile private var wirelessTunnelChannel: Iap2Session? = null
    @Volatile private var activeMediaRemoteSession: Iap2Session? = null
    private val fileTransferReceivers = IdentityHashMap<Iap2Session, Iap2FileTransferReceiver>()
    @Volatile private var wirelessIdentification: Iap2IdentificationConfig? = null
    @Volatile private var wirelessAirPlayEndpoint: Iap2WirelessCarPlayEndpoint? = null
    @Volatile private var vpnService: CarPlayVpnService? = null
    @Volatile private var vpnBound = false
    private val wirelessHandoffRequested = AtomicBoolean(false)
    private val wirelessTunnelReady = AtomicBoolean(false)
    private val wirelessActiveReported = AtomicBoolean(false)
    private val wirelessGeneration = AtomicInteger(0)
    private val wirelessStartSessionSeq = AtomicInteger(0)
    /** 参照实现 hz.g1：本次外部连接内无线启动的内部自动重试计数（f0 入口清零，>1 即对外 Failed）。 */
    private val wirelessInternalRetry = AtomicInteger(0)
    private val wiredGeneration = AtomicInteger(0)
    private val wiredStartSessionSeq = AtomicInteger(0)
    private val nowPlaying = Iap2NowPlayingAccumulator()

    private var permissionCloseable: Closeable? = null
    private var attachCloseable: Closeable? = null
    private var detachCloseable: Closeable? = null
    private var ch341PermissionCloseable: Closeable? = null
    private var vpnLatch = CountDownLatch(1)
    private val teardownComplete = CountDownLatch(1)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            vpnService = (binder as CarPlayVpnService.LocalBinder).service
            vpnLatch.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            vpnService = null
            fail(IphoneUsbException.DeviceUnavailable("CarPlay VPN service disconnected"))
        }
    }

    private val sessionListener = object : AirPlaySessionListener {
        override fun shouldAcceptTcpPeer(remoteAddress: java.net.InetAddress?): Boolean {
            val current = activeSession
            val hasLiveMain = current != null && !current.isClosed() && current.hasMainScreenStream()
            return isAirPlayTcpPeerAccepted(
                hasOtherActiveLiveSession = hasLiveMain,
                activeRemoteIp = current?.peerInetAddress()?.hostAddress,
                candidateRemoteIp = remoteAddress?.hostAddress,
            )
        }

        override fun isPeerPairingAllowed(session: AirPlaySession): Boolean {
            val current = activeSession
            return current == null || current === session || current.isClosed()
        }

        override fun authorizePeer(
            session: AirPlaySession,
            controllerId: String?,
            deviceBtMac: String?,
            deviceName: String?,
            requireDeviceBtMac: Boolean,
        ): Boolean {
            val current = activeSession
            val hasOtherActive = current != null && current !== session && !current.isClosed()
            val strictPreferred = if (config.transport == CarPlayTransport.WIRELESS) {
                strictWirelessPreferredMac
            } else {
                null
            }
            val allowed = isAirPlayPeerAuthorized(
                hasOtherActiveSession = hasOtherActive,
                activeControllerId = current?.controllerId,
                activeDeviceBtMac = current?.deviceBtMac?.takeIf { it.isNotBlank() },
                activeRemoteIp = current?.peerInetAddress()?.hostAddress,
                candidateControllerId = controllerId,
                candidateDeviceBtMac = deviceBtMac,
                candidateRemoteIp = session.peerInetAddress()?.hostAddress,
                strictPreferredBtMac = strictPreferred,
                requireDeviceBtMac = requireDeviceBtMac,
            )
            if (!allowed) {
                debugLog(
                    "AirPlay peer rejected name=${deviceName ?: "unknown"} " +
                        "deviceId=${deviceBtMac ?: "unknown"} controller=${controllerId ?: "unknown"} " +
                        "peer=${session.host} hasOtherActive=$hasOtherActive strictPreferred=$strictPreferred",
                )
            }
            return allowed
        }

        override fun isSessionOwnerForCleanup(session: AirPlaySession): Boolean {
            val current = activeSession
            return current == null || current === session || current.isClosed()
        }

        override fun shouldReportSessionDebugLog(session: AirPlaySession): Boolean {
            val current = activeSession
            if (current != null && current !== session && !current.isClosed()) return false
            if (session.isPeerRejected()) return false
            val strict = if (config.transport == CarPlayTransport.WIRELESS) strictWirelessPreferredMac else null
            if (!strict.isNullOrEmpty() && session.deviceBtMac.isBlank()) return false
            return true
        }

        override fun onSessionActive(session: AirPlaySession) {
            synchronized(performanceLockLifecycle) {
                if (closed) return
                activeSession = session
                if (config.transport == CarPlayTransport.WIRELESS && config.wifiHighPerformanceEnabled) {
                    wirelessPerformanceLock.acquire()
                }
            }
            val area = viewAreaIndex
            val token = viewAreaGeneration.get()
            if (area != airPlayConfig.main.initialViewArea) {
                runCatching {
                    touchExecutor.execute {
                        if (!closed && activeSession === session && viewAreaGeneration.get() == token) {
                            session.showViewArea(area)
                        }
                    }
                }
            }
            // 回填对端 IP 给 DirectedBonjour（Android 14 SELinux 禁读 ARP 时的定向发现主力）
            session.peerInetAddress()?.hostAddress?.let { peerIp ->
                runCatching { com.carup.car.wireless.DirectedBonjour.notePeerIp(peerIp) }
            }
            if (config.transport == CarPlayTransport.WIRELESS) {
                clearWirelessHandshakeCooldown()
                val activePeerMac = session.deviceBtMac.takeIf { it.isNotBlank() } ?: wirelessRfcommPeerMac
                if (!activePeerMac.isNullOrBlank()) {
                    runCatching {
                        appContext.getSharedPreferences(PREFS_BT_PREF, Context.MODE_PRIVATE)
                            .edit()
                            .putString(KEY_LAST_CONNECTED_MAC, activePeerMac.trim().uppercase(java.util.Locale.ROOT))
                            .apply()
                    }
                }
            }
            debugLog(
                "AirPlay session active controller=${session.controllerId ?: "unknown"} " +
                    "peer=${session.host}",
            )
            ensureMediaSessionAttached()
            uiListener?.onSessionActive(session)
        }

        override fun onSessionEnded(session: AirPlaySession) {
            val wasActive: Boolean
            val hasOtherActive: Boolean
            synchronized(performanceLockLifecycle) {
                wasActive = activeSession === session
                hasOtherActive = activeSession != null && activeSession !== session
                if (wasActive) {
                    activeSession = null
                    wirelessPerformanceLock.close()
                }
            }
            if (hasOtherActive) {
                debugLog("Ignoring stale AirPlay session close peer=${session.host}")
                return
            }
            if (session.noMainScreenTimedOut && !closed) {
                val isWirelessSession = config.transport == CarPlayTransport.WIRELESS && phase == Phase.WIRELESS
                if (isWirelessSession) {
                    val timedOutMac = session.deviceBtMac.takeIf { it.isNotBlank() } ?: wirelessRfcommPeerMac
                    if (!timedOutMac.isNullOrBlank()) {
                        markWirelessHandshakeTimedOut(timedOutMac)
                    }
                }
                val peerLabel = session.peerDeviceName.takeIf { it.isNotBlank() }
                    ?: session.deviceBtMac.takeIf { it.isNotBlank() }
                    ?: session.host
                val code = if (isWirelessSession) "WL-37-NODATA" else "WD-23-NODATA"
                val msg = "$code: 已连上 $peerLabel 但 18 秒未收到 CarPlay 画面（请检查该 iPhone 是否开启 Siri 与锁屏 CarPlay）"
                debugLog(msg)
                com.carup.car.wireless.CarBtAudioRoleGuard.end(appContext)
                fail(IOException(msg))
                return
            }
            if (!wasActive && !closed) {
                if (shouldFastRecoverPreActiveTeardown(
                        isWireless = config.transport == CarPlayTransport.WIRELESS && phase == Phase.WIRELESS,
                        closed = closed,
                        wasActive = wasActive,
                        hasOtherActive = hasOtherActive,
                        rfcommPeerMac = wirelessRfcommPeerMac,
                        sessionDeviceBtMac = session.deviceBtMac,
                    )
                ) {
                    val gen = wirelessGeneration.get()
                    val peerMac = wirelessRfcommPeerMac
                    val streak = recordWirelessPreActiveTeardown(peerMac)
                    val delayMs = preActiveTeardownSilentRecoveryDelayMillis(streak)
                    val willSilentRestart = streak <= MAX_SILENT_PRE_ACTIVE_TEARDOWN_RETRIES
                    debugLog(
                        "Pre-active AirPlay SETUP teardown #$streak from current peer=$peerMac " +
                            "(${session.host}); scheduling ${delayMs}ms " +
                            if (willSilentRestart) "silent recovery" else "backoff escalation",
                    )
                    mainHandler.postDelayed(
                        {
                            if (!closed &&
                                phase == Phase.WIRELESS &&
                                gen == wirelessGeneration.get() &&
                                !hasActiveOrHandshakingAirPlaySession()
                            ) {
                                if (willSilentRestart) {
                                    debugLog(
                                        "Pre-active AirPlay teardown fast recovery #$streak/$MAX_SILENT_PRE_ACTIVE_TEARDOWN_RETRIES " +
                                            "silently restarting wireless handshake for peer=$peerMac",
                                    )
                                    restartWireless()
                                } else {
                                    val hostDelayMs = preActiveTeardownHostReconnectDelayMillis(streak)
                                    debugLog(
                                        "Pre-active AirPlay teardown streak #$streak exhausted for peer=$peerMac; " +
                                            "escalating reconnect (suggested host backoff ${hostDelayMs}ms)",
                                    )
                                    fail(IOException(PRE_ACTIVE_TEARDOWN_FAST_RECOVER_MESSAGE))
                                }
                            }
                        },
                        delayMs,
                    )
                    return
                }
                debugLog("Ignoring pre-active AirPlay probe close peer=${session.host}")
                return
            }
            debugLog("AirPlay session ended peer=${session.host}")
            com.carup.car.wireless.CarBtAudioRoleGuard.end(appContext)
            uiListener?.onSessionEnded(session)
        }

        override fun onTransportError(message: String) {
            debugLog("AirPlay transport error: $message")
            uiListener?.onTransportError(message)
        }

        override fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {
            debugLog(
                "AirPlay device info name=${info.name} deviceId=${info.deviceId} " +
                    "wifiMac=${info.wifiMac} model=${info.model}",
            )
            // 无论无线还是有线、无论是否开启自动关蓝牙，只要当前活跃 CarPlay 会话拿到了对端 iPhone 蓝牙 MAC，
            // 立即看守并断开本车对该手机的 A2DP Sink(11) 与 HFP Client(16)，防止原车蓝牙电话（com.faw.btphone）
            // 来电弹窗抢占 CarPlay 通话界面、或蓝牙音乐抢占 CarPlay 音频；仅针对当前 CarPlay 手机 MAC，不关整机蓝牙。
            if (!closed && info.deviceId.isNotBlank()) {
                wirelessAirPlayPeerSeenMac = info.deviceId.trim().uppercase(java.util.Locale.ROOT)
                // 对端已成功走到 AirPlay SETUP，证明其蓝牙与热点当前畅通；立即解除此前可能残留的 90s 看门狗降权，
                // 避免后续重连被误排到离线旁机之后（注意不清除 pre-active TEARDOWN 连续计数，防止退避被重置）。
                clearWirelessWatchdogCooldown(info.deviceId)
                com.carup.car.wireless.CarBtAudioRoleGuard.begin(appContext, info.deviceId)
            }
            uiListener?.onDeviceInfo(session, info)
        }

        override fun onHostUiRequested(session: AirPlaySession) {
            uiListener?.onHostUiRequested(session)
        }

        override fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {
            debugLog(
                "AirPlay command type=$type params=${params.keys.sorted().joinToString(",")}",
            )
            if (
                config.transport == CarPlayTransport.WIRELESS &&
                !closed &&
                activeSession === session &&
                isBluetoothHandoffCommand(type) &&
                wirelessHandoffRequested.compareAndSet(false, true)
            ) {
                debugLog(
                    "wireless CarPlay Bluetooth handoff requested; " +
                        "waiting for tunnel iAP2 readiness",
                )
                armWirelessHandoffWatchdog(wirelessGeneration.get())
                maybeCompleteWirelessHandoff()
            }
            uiListener?.onCommand(session, type, params)
        }

        override fun onDebugLog(message: String) {
            debugLog(message)
        }
    }

    fun attachUi(
        listener: AirPlaySessionListener,
        reportStatus: (CarPlayStatus) -> Unit,
    ) {
        uiListener = listener
        uiStatusReporter = reportStatus
        mainHandler.post {
            if (uiListener === listener) lastReportedStatus?.let(reportStatus)
        }
    }

    fun isClosed(): Boolean = closed

    fun currentActiveSession(): AirPlaySession? = activeSession

    fun hasActiveAirPlayAttachment(): Boolean = synchronized(lifecycleLock) {
        !closed && vpnService?.isAttached() == true
    }

    fun hasActiveOrHandshakingAirPlaySession(): Boolean {
        val strictLocked = config.transport == CarPlayTransport.WIRELESS && !strictWirelessPreferredMac.isNullOrEmpty()
        return !closed && (activeSession != null || vpnService?.hasAuthorizedSession(strictLocked) == true)
    }

    /** 幂等绑定媒体会话服务；开屏期间可延后调用，避免首帧动画阶段在主线程拉起 MediaSessionService。 */
    fun ensureMediaSessionAttached() {
        if (closed) return
        if (mediaSessionAttached.compareAndSet(false, true)) {
            try {
                CarPlayMediaSessionBridge.attach(appContext, this, ::sendMediaRemoteCommand)
            } catch (error: Throwable) {
                mediaSessionAttached.set(false)
                throw error
            }
            if (closed && mediaSessionAttached.compareAndSet(true, false)) {
                CarPlayMediaSessionBridge.detach(appContext, this)
            }
        }
    }

    fun start() {
        synchronized(this) {
            if (closed) return
        }
        if (!deferMediaSessionAttach) {
            ensureMediaSessionAttached()
        }
        if (config.transport == CarPlayTransport.WIRED) {
            permissionCloseable = iphoneHost.registerPermissionReceiver(::onIphonePermission)
            attachCloseable = iphoneHost.registerAttachReceiver(::onIphoneAttached)
            detachCloseable = iphoneHost.registerDetachReceiver(::onIphoneDetached)
            // 参照实现 hz.Y()：有线先进入 IPHONE/“正在发现 iPhone”2s 轮询，发现有 iPhone 且 MFi 未就绪才启动 MFi 发现
            // （未插 iPhone 时不提前弹 CH341 授权、不空等 MFi）
            startIphone()
        } else {
            // 参照实现 hz.f0()：每次外部无线启动把内部重试计数清零（g1.set(0)）
            wirelessInternalRetry.set(0)
            waitForWirelessIphoneBeforeMfi()
        }
    }

    private fun waitForWirelessIphoneBeforeMfi() {
        if (closed) return
        phase = Phase.WIRELESS
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            debugLog("wireless Bluetooth unavailable; deferring MFi discovery")
            onStatus(CarPlayStatus.WaitingForPairedIphone)
            scheduleAvailabilityPoll(Phase.WIRELESS, ::waitForWirelessIphoneBeforeMfi)
            return
        }
        val bonded = adapter.bondedDevices.orEmpty()
        val smartPhoneCount = bonded.count { it.bluetoothClass?.deviceClass == BluetoothClass.Device.PHONE_SMART }
        if (smartPhoneCount == 0) {
            debugLog("wireless Bluetooth not ready; deferring MFi discovery")
            onStatus(CarPlayStatus.WaitingForPairedIphone)
            scheduleAvailabilityPoll(Phase.WIRELESS, ::waitForWirelessIphoneBeforeMfi)
            return
        }
        if (mfiSession != null) {
            // 参照实现 hz.f0()：MFi 已就绪的重连 / 重启路径同样先等蓝牙可用，再开热点（hz.java:1739-1747）
            debugLog("wireless Bluetooth candidate count=$smartPhoneCount; restarting wireless bring-up")
            startWireless()
            return
        }
        debugLog("wireless Bluetooth candidate count=$smartPhoneCount; starting MFi discovery")
        startMfi()
    }

    /** Reopens the CH341/MFi path without restarting the app. */
    fun reconnectMfi() = synchronized(lifecycleLock) {
        if (closed) return
        // 参照实现 hz.f0()（hz.java:1724-1727）：每次外部启动无线都先把内部重试计数清零（g1.set(0)）；
        // 无线侧的 MFi 发现在参照实现只从 f0() 进入（hz.java:1747），所以外部重开 MFi 同样清零（F1 残余）。
        if (config.transport == CarPlayTransport.WIRELESS) wirelessInternalRetry.set(0)
        closeMfiSession()
        startMfi()
    }

    /** Re-runs iPhone discovery/bring-up using the already-open MFi session. */
    fun reconnectIphone() = synchronized(lifecycleLock) {
        if (closed) return
        if (config.transport == CarPlayTransport.WIRELESS) {
            // 参照实现 hz.f0()：外部无线启动 = 计数清零（g1.set(0)）+ 先等蓝牙可用再开热点，MFi 未就绪则等到后做 MFi 发现
            wirelessGeneration.incrementAndGet()
            wirelessInternalRetry.set(0)
            waitForWirelessIphoneBeforeMfi()
        } else if (mfiSession == null) {
            startMfi()
        } else {
            startIphone()
        }
    }

    /** The main display as declared to the phone, including its view areas. */
    val mainDisplay: AirPlayDisplayConfig get() = airPlayConfig.main

    /** Switches only after viewAreas negotiation; the token and session identity discard stale tasks. */
    fun showViewArea(index: Int): Boolean {
        if (closed || index !in airPlayConfig.main.viewAreas.indices) return false
        val session = activeSession ?: return false
        if (!session.acceptsViewAreas()) return false
        val token = viewAreaGeneration.incrementAndGet()
        viewAreaIndex = index
        return try {
            touchExecutor.execute {
                if (closed || activeSession !== session || viewAreaGeneration.get() != token) return@execute
                if (!session.showViewArea(index)) {
                    debugLog("AirPlay view area $index not accepted by session")
                    uiListener?.onTransportError("AirPlay view area switch rejected")
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendTouch(contacts: List<AirPlayContact>): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.sendTouch(contacts) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun notifyVehicleSpeed(speedKmh: Int) {
        if (closed) return
        activeSession?.notifyVehicleSpeed(speedKmh)
    }

    private fun onIap2Incoming(frame: Iap2Frame) {
        when (frame.messageId) {
            0x4155 -> {
                runCatching { FawHudCallBridge.onFrame(frame.messageId, frame.payload) }
                return
            }
            0x5201, 0x5202, 0x5204 -> {
                runCatching { FawNavigationBridge.onFrame(frame.messageId, frame.payload) }
                return
            }
            0x4C01, 0x4C04 -> {
                runCatching { QisiMediaBridge.onLibraryFrame(frame.payload) }
                return
            }
            in 0xEA00..0xEA04 -> {
                runCatching { UltraEapBridge.onFrame(frame.messageId, frame.payload) }
                return
            }
        }
        if (frame.messageId != NOW_PLAYING_UPDATE) return
        runCatching { QisiMediaBridge.onFrame(frame.messageId, frame.payload) }
        try {
            CarPlayMediaSessionBridge.publish(this, nowPlaying.update(frame))
        } catch (error: RuntimeException) {
            debugLog("Could not decode iAP2 NowPlayingUpdate", error)
        }
    }

    fun invokeSiri(): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.invokeSiri() }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun requestSiri(action: Int): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.requestSiri(action) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendMediaKey(keyCode: Int): Boolean {
        if (closed) return false
        val command = airPlayMediaCommand(keyCode) ?: return sendTelephonyKey(keyCode)
        // 参照实现 hz.V(int)：AirPlay 路由不可用（已关 / 无会话 / 入队被拒）时，PLAY / PAUSE / NEXT / PREVIOUS 改经 iAP2
        // 入队成功即算已处理，事后过期不再回落（参照实现 `||` 短路）。
        val session = activeSession ?: return sendMediaKeyViaIap2(keyCode)
        val enqueuedAtNanos = System.nanoTime()
        val enqueued = try {
            touchExecutor.execute {
                val elapsedMs = (System.nanoTime() - enqueuedAtNanos) / 1_000_000L
                if (isAirPlayMediaKeyExpired(elapsedMs)) {
                    // 参照实现 sy（字节码 51-80）：严格大于 350ms 才过期（此前 v2 是 >=）；过期写 keys 诊断事件，不发 HID
                    runCatching {
                        IncidentArchiveManager.recordEvent(
                            IncidentArchiveManager.CAT_KEYS,
                            "按键 decision=expired command=$command route=AirPlay",
                        )
                    }
                    debugLog("dropping expired media key code=$keyCode ageMs=$elapsedMs")
                    return@execute
                }
                if (closed || activeSession !== session) return@execute
                session.sendMedia(command)
            }
            true
        } catch (_: Exception) {
            false
        }
        return enqueued || sendMediaKeyViaIap2(keyCode)
    }

    /** 参照实现 hz.V(int) 末行 `y(...) || (kh1Var != null && S(kh1Var))` 的后半支：经 iAP2 HID 重发（hz.S → uy）。 */
    private fun sendMediaKeyViaIap2(keyCode: Int): Boolean =
        iap2MediaFallbackCommand(keyCode)?.let(::sendMediaRemoteCommand) ?: false

    /**
     * 电话键不是媒体键（参照实现 kh1 只有 PLAY / PAUSE / NEXT / PREVIOUS），只走 AirPlay 通话状态报文。
     * 不在映射里的键码（含 `KEYCODE_MEDIA_STOP`）返回 false 交回系统。
     */
    private fun sendTelephonyKey(keyCode: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_CALL && keyCode != KeyEvent.KEYCODE_ENDCALL) return false
        val session = activeSession ?: return false
        val enqueuedAtNanos = System.nanoTime()
        return try {
            touchExecutor.execute {
                val elapsedMs = (System.nanoTime() - enqueuedAtNanos) / 1_000_000L
                if (isAirPlayMediaKeyExpired(elapsedMs)) {
                    debugLog("dropping expired telephony key code=$keyCode ageMs=$elapsedMs")
                    return@execute
                }
                if (closed || activeSession !== session) return@execute
                when (keyCode) {
                    KeyEvent.KEYCODE_CALL -> session.sendTelephony(1)
                    KeyEvent.KEYCODE_ENDCALL -> session.sendTelephony(3)
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendKnob(state: AirPlayKnobState, momentary: Boolean = true): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.sendKnob(state, momentary) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendKnobSelect(down: Boolean): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.sendKnobSelect(down) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendTelephony(index: Int): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.sendTelephony(index) }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 参照实现 hz.D()：视频播放态。rz.onTouch（rz，字节码 98-108）b1.D()==true → return（不转发触摸给 iPhone）。 */
    fun isVideoPlaybackActive(): Boolean = activeSession?.isVideoPlaybackActive() == true

    private fun activateMediaRemote(session: Iap2Session) {
        ensureMediaSessionAttached()
        startFileTransferReceiver(session)
        activeMediaRemoteSession = session
        CarPlayMediaSessionBridge.setControlsAvailable(this, true)
    }

    private fun deactivateMediaRemote(session: Iap2Session) {
        stopFileTransferReceiver(session)
        if (activeMediaRemoteSession !== session) return
        activeMediaRemoteSession = null
        CarPlayMediaSessionBridge.setControlsAvailable(this, false)
    }

    private fun startFileTransferReceiver(session: Iap2Session) {
        val receiver = synchronized(fileTransferReceivers) {
            if (fileTransferReceivers.containsKey(session)) return
            Iap2FileTransferReceiver(
                session = session,
                isArtworkCached = { fileTransferId ->
                    CarPlayMediaSessionBridge.hasArtwork(this, fileTransferId)
                },
                onArtwork = { artwork ->
                    runCatching {
                        val bmp = QisiMediaBridge.decodeDownsampledCover(artwork.bytes, 384)
                        QisiMediaBridge.setCoverBitmap(bmp, artwork.bytes)
                    }
                    CarPlayMediaSessionBridge.publishArtwork(
                        this,
                        artwork.fileTransferId,
                        artwork.bytes,
                    )
                },
                onLog = ::debugLog,
            ).also { fileTransferReceivers[session] = it }
        }
        receiver.start()
    }

    private fun stopFileTransferReceiver(session: Iap2Session) {
        val receiver = synchronized(fileTransferReceivers) {
            fileTransferReceivers.remove(session)
        }
        receiver?.close()
    }

    private fun stopFileTransferReceivers() {
        val receivers = synchronized(fileTransferReceivers) {
            fileTransferReceivers.values.toList().also { fileTransferReceivers.clear() }
        }
        receivers.forEach { it.close() }
    }

    private fun sendMediaRemoteCommand(command: Iap2MediaRemoteCommand): Boolean {
        if (closed) return false
        val session = activeMediaRemoteSession ?: return false
        if (session.isClosed) return false
        val enqueuedAt = SystemClock.elapsedRealtime()
        return try {
            touchExecutor.execute {
                if (closed || activeMediaRemoteSession !== session || session.isClosed) return@execute
                if (isMediaKeyExpired(enqueuedAt, SystemClock.elapsedRealtime())) return@execute
                try {
                    try {
                        session.send(Iap2HidMessages.mediaReport(command), MEDIA_REMOTE_SEND_TIMEOUT_MILLIS)
                        // Consumer Control buttons are momentary: hold the press long enough for the
                        // phone to register the 0→1 edge before releasing, otherwise it may debounce
                        // the button as a glitch and never change track.
                        Thread.sleep(HID_REPORT_HOLD_MILLIS)
                    } finally {
                        if (!session.isClosed) {
                            session.send(
                                Iap2HidMessages.releaseMediaButtons(),
                                MEDIA_REMOTE_SEND_TIMEOUT_MILLIS,
                            )
                        }
                    }
                } catch (error: Exception) {
                    debugLog("Could not send iAP2 media command $command", error)
                    runCatching { session.close() }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        synchronized(performanceLockLifecycle) {
            wirelessPerformanceLock.close()
        }
        closeReceivers()
        stopFileTransferReceivers()
        availabilityPollGeneration.incrementAndGet()
        wirelessGeneration.incrementAndGet()
        wiredGeneration.incrementAndGet()
        wiredStartSessionSeq.incrementAndGet()
        permissionPollGeneration += 1
        activeMediaRemoteSession = null
        mediaSessionAttached.set(false)
        CarPlayMediaSessionBridge.detach(appContext, this)
        com.carup.car.wireless.CarBtAudioRoleGuard.end(appContext)
        val sessionToClose = activeSession
        activeSession = null
        val service = vpnService
        // 参照实现 hz.java:1660-1665：启动 teardown 线程之前不解绑 VPN；解绑（hz.d0）在 teardown 线程内做。
        Thread(
            {
                try {
                    closeBestEffort("AirPlay session") { sessionToClose?.shutdownGracefully() }
                    // 参照实现 oc.c() case7（oc，字节码 460-720）：关完会话才 q0.shutdownNow()，关会话之前不中断任何 worker。
                    // tunnelExecutor 对应 q0；touchExecutor 只跑会话命令、参照实现没有独立对应，按同一顺序随其后关闭。
                    // 两个池在 finally 里还会再 shutdownNow 一次兜底，保证下面的循环等待一定会结束。
                    tunnelExecutor.shutdownNow()
                    touchExecutor.shutdownNow()
                    if (config.transport == CarPlayTransport.WIRELESS) {
                        closeBestEffort("wireless stack") { closeWirelessStack(service) }
                    } else {
                        closeBestEffort("CSM") { csm?.close() }
                        csm = null
                    }
                    closeBestEffort("USBMUX") { mux?.close() }
                    mux = null
                    if (config.transport == CarPlayTransport.WIRED) {
                        closeBestEffort("VPN/NCM") { service?.detach() }
                    }
                    // 参照实现 oc（字节码 590-599）（oc.c() case7）：USBMUX → VPN/NCM → hz.d0() 解绑 → MFi → location，
                    // 之后才 o0.shutdownNow() 并循环 awaitTermination。解绑位置按字节码，不按工具输出的 try 嵌套。
                    unbindVpn()
                    closeBestEffort("MFi") { mfiSession?.close() }
                    mfiSession = null
                    wirelessIdentification = null
                    wirelessAirPlayEndpoint = null
                    closeBestEffort("location provider") { locationProvider?.close() }
                    closeBestEffort("vehicle data provider") { vehicleStatusProvider?.close() }
                } finally {
                    executor.shutdownNow()
                    tunnelExecutor.shutdownNow()
                    touchExecutor.shutdownNow()
                    // 参照实现 oc（字节码 664-728）：o0、q0 两个执行器各按 2000ms 轮询 awaitTermination，直到真正终止
                    // （首次超时各打一条 "Controller shutdown waiting for old ... workers to stop"），不是只等一次。
                    awaitExecutorTerminated(
                        EXECUTOR_CLOSE_TIMEOUT_MILLIS,
                        { millis -> executor.awaitTermination(millis, TimeUnit.MILLISECONDS) },
                    ) {
                        debugLog("Controller shutdown waiting for old workers to stop")
                    }
                    awaitExecutorTerminated(
                        EXECUTOR_CLOSE_TIMEOUT_MILLIS,
                        { millis -> tunnelExecutor.awaitTermination(millis, TimeUnit.MILLISECONDS) },
                    ) {
                        debugLog("Controller shutdown waiting for old tunnel workers to stop")
                    }
                    // 参照实现 oc.java case7：awaitTermination 后再次关闭（防 worker 在首次关闭后中途新建的 CSM/USBMUX/VPN/MFi 泄漏）
                    if (config.transport == CarPlayTransport.WIRELESS) {
                        closeBestEffort("late wireless stack") { closeWirelessStack(service) }
                    } else {
                        val lateCsm = csm
                        csm = null
                        closeBestEffort("late CSM") { lateCsm?.close() }
                        val lateMux = mux
                        mux = null
                        closeBestEffort("late USBMUX") { lateMux?.close() }
                        closeBestEffort("late VPN/NCM") { service?.detach() }
                    }
                    val lateMfi = mfiSession
                    mfiSession = null
                    closeBestEffort("late MFi") { lateMfi?.close() }
                    unbindVpn()
                    teardownComplete.countDown()
                }
            },
            "xcertplay-controller-teardown",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** Waits for USB, iAP2, MFi and VPN teardown; intended for a non-main lifecycle thread. */
    fun awaitClosed(timeoutMillis: Long): Boolean {
        require(timeoutMillis >= 0) { "timeoutMillis must not be negative" }
        return try {
            teardownComplete.await(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun startMfi() {
        availabilityPollGeneration.incrementAndGet()
        phase = Phase.MFI
        onStatus(CarPlayStatus.DiscoveringMfi)
        when (config.mfiTarget) {
            MfiTarget.USB_CH341 -> {
                debugLog("mfi discovery backend=CH341 devices=${config.ch341Devices}")
                val host = ch341Host ?: Ch341UsbHost(
                    appContext,
                    usbManager,
                    Ch341DeviceMatcher(config.ch341Devices),
                ).also {
                    ch341Host = it
                    ch341PermissionCloseable = it.registerPermissionReceiver(::onCh341Permission)
                }
                checkCh341Mfi(host)
            }
            MfiTarget.I2C -> {
                debugLog("mfi discovery backend=Linux I2C path=${config.linuxI2cPath}")
                openLinuxMfi()
            }
            MfiTarget.REMOTE -> {
                debugLog("mfi discovery backend=Remote server=${config.remoteMfiServer.orEmpty()}")
                openRemoteMfi()
            }
            MfiTarget.LOCAL_FILES -> {
                debugLog("mfi discovery backend=Local documents")
                openLocalMfi()
            }
        }
    }

    private fun openLocalMfi() {
        executor.execute {
            try {
                val pkg = appContext.packageName
                val bundledCert = "content://$pkg.bundled-mfi/certificate.p7b"
                val bundledKey = "content://$pkg.bundled-mfi/identity.pk8"
                val certUriStr = config.localMfiCertificateUri
                val keyUriStr = config.localMfiPrivateKeyUri
                // 内置证书自动签名：直接读 APK assets/op_mfi/，不再绕 ContentResolver
                // （Android 版本/provider 差异导致 openInputStream 失败时仍可用）。
                // v603 同款：LOCAL_FILES 永远优先内置 assets（HS5 无文件管理，不依赖用户选文件）
                val bundled = true
                val client = if (bundled) {
                    var assetError: Throwable? = null
                    var loaded: LocalMfiAuthenticationClient? = null
                    // 参照实现 22hs5/oy.java case2 同款：直接读 APK assets/offline-mfi（兼容 v2 的 op_mfi）
                    for (dir in arrayOf("offline-mfi", "op_mfi")) {
                        try {
                            appContext.assets.open("$dir/certificate.p7b").use { certIn ->
                                appContext.assets.open("$dir/identity.pk8").use { keyIn ->
                                    loaded = LocalMfiAuthenticationClient.load(certIn, keyIn)
                                }
                            }
                            if (loaded != null) {
                                debugLog("mfi local assets ready dir=$dir protocolMajor=${loaded!!.protocolMajor()}")
                                break
                            }
                        } catch (t: Throwable) {
                            assetError = t
                        }
                    }
                    if (loaded != null) {
                        loaded!!
                    } else if (certUriStr != null && certUriStr.isNotBlank() &&
                        keyUriStr != null && keyUriStr.isNotBlank()) {
                        // 内置 assets 失败再退回 ContentResolver
                        val resolver = appContext.contentResolver
                        resolver.openInputStream(Uri.parse(certUriStr))?.use { certificateInput ->
                            resolver.openInputStream(Uri.parse(keyUriStr))?.use { privateKeyInput ->
                                LocalMfiAuthenticationClient.load(certificateInput, privateKeyInput)
                            } ?: throw IOException("Could not open the selected local MFi private key")
                        } ?: throw IOException("Could not open the selected local MFi certificate")
                    } else {
                        throw IOException(
                            "Could not open the bundled local MFi certificate: " +
                                (assetError?.message ?: assetError?.javaClass?.simpleName ?: "missing"),
                            assetError,
                        )
                    }
                } else {
                    val resolver = appContext.contentResolver
                    val certificateUri = Uri.parse(checkNotNull(certUriStr))
                    val privateKeyUri = Uri.parse(checkNotNull(keyUriStr))
                    resolver.openInputStream(certificateUri)?.use { certificateInput ->
                        resolver.openInputStream(privateKeyUri)?.use { privateKeyInput ->
                            LocalMfiAuthenticationClient.load(certificateInput, privateKeyInput)
                        } ?: throw IOException("Could not open the selected local MFi private key")
                    } ?: throw IOException("Could not open the selected local MFi certificate")
                }
                val protocolMajor = client.protocolMajor()
                if (closed || phase != Phase.MFI) return@execute
                mfiSession = MfiSession(client, null)
                if (closed) {
                    closeMfiSession()
                    return@execute
                }
                debugLog("mfi local documents ready protocolMajor=$protocolMajor")
                onStatus(CarPlayStatus.MfiReady)
                startPhone()
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun openRemoteMfi() {
        executor.execute {
            try {
                val client = RemoteMfiAuthenticationClient(
                    serverAddress = checkNotNull(config.remoteMfiServer),
                    token = config.remoteMfiToken,
                )
                client.reset()
                val protocolMajor = client.protocolMajor()
                if (closed || phase != Phase.MFI) return@execute
                mfiSession = MfiSession(client, null)
                if (closed) {
                    closeMfiSession()
                    return@execute
                }
                debugLog(
                    "mfi remote service ready server=${config.remoteMfiServer} " +
                        "protocolMajor=$protocolMajor",
                )
                onStatus(CarPlayStatus.MfiReady)
                startPhone()
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun checkCh341Mfi(host: Ch341UsbHost) {
        if (closed || phase != Phase.MFI) return
        val device = host.discover().firstOrNull()
        if (device == null) {
            waitForMfi()
        } else {
            availabilityPollGeneration.incrementAndGet()
            requestCh341Permission(device)
        }
    }

    private fun openLinuxMfi() {
        executor.execute {
            try {
                val transport = LinuxI2cTransport.open(config.linuxI2cPath!!)
                try {
                    mfiSession = MfiSession(MfiRuntime.scan(transport), transport)
                    debugLog("mfi Linux I2C coprocessor ready path=${config.linuxI2cPath}")
                    onStatus(CarPlayStatus.MfiReady)
                    startPhone()
                } catch (error: Throwable) {
                    transport.close()
                    throw error
                }
            } catch (error: MfiCoprocessorNotFoundException) {
                debugLog("mfi Linux discovery failed: ${error.message}")
                waitForMfi()
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun requestCh341Permission(device: UsbDevice) {
        try {
            when (val request = ch341Host!!.requestPermission(device)) {
                is Ch341UsbHost.PermissionRequest.AlreadyGranted -> {
                    permissionGrant.set(false)
                    onCh341Permission(Ch341UsbHost.PermissionResult.Granted(request.device))
                }
                is Ch341UsbHost.PermissionRequest.Requested -> {
                    permissionGrant.set(false)
                    onStatus(CarPlayStatus.RequestingMfiPermission)
                    pollCh341Permission(device)
                }
            }
        } catch (error: Throwable) {
            fail(error)
        }
    }

    private fun onCh341Permission(result: Ch341UsbHost.PermissionResult) {
        if (closed || phase != Phase.MFI) return
        when (result) {
            is Ch341UsbHost.PermissionResult.Granted -> {
                // The system broadcast and CarUsbHandler's direct grant can both observe success.
                if (!permissionGrant.compareAndSet(false, true)) return
                permissionPollGeneration++
                openCh341(result.device)
            }
            is Ch341UsbHost.PermissionResult.Denied -> {
                permissionGrant.set(true)
                onStatus(CarPlayStatus.Failed("CH341 USB permission was denied"))
            }
        }
    }

    /** Some car systems grant USB access through CarUsbHandler without delivering a broadcast. */
    private fun pollCh341Permission(device: UsbDevice) {
        val generation = ++permissionPollGeneration
        val deadlineNanos = System.nanoTime() + PERMISSION_POLL_TIMEOUT_MILLIS * 1_000_000L
        val check = object : Runnable {
            override fun run() {
                if (closed || phase != Phase.MFI || generation != permissionPollGeneration) return
                if (usbManager.hasPermission(device)) {
                    onCh341Permission(Ch341UsbHost.PermissionResult.Granted(device))
                    return
                }
                if (System.nanoTime() >= deadlineNanos) {
                    if (permissionGrant.compareAndSet(false, true)) {
                        onStatus(
                            CarPlayStatus.Failed(
                                "MFi USB permission was not granted; reconnect the CH341 to retry",
                            ),
                        )
                    }
                    return
                }
                mainHandler.postDelayed(this, PERMISSION_POLL_INTERVAL_MILLIS)
            }
        }
        mainHandler.postDelayed(check, PERMISSION_POLL_INTERVAL_MILLIS)
    }

    private fun openCh341(device: UsbDevice) {
        ch341Host!!.openAsync(device, executor) { result ->
            when (result) {
                is Ch341UsbHost.OpenResult.Connected -> {
                    val session: Ch341UsbSession = result.session
                    if (closed || phase != Phase.MFI) {
                        session.close()
                        return@openAsync
                    }
                    try {
                        val transport = Ch341I2cTransport(session)
                        config.ch341MfiResetGpio?.let { gpio ->
                            transport.pulseActiveLowReset(gpio)
                            if (!mfiResetLogged) {
                                mfiResetLogged = true
                                debugLog("mfi reset pulse gpio=D$gpio mode=low/high-z")
                            }
                        }
                        val client = MfiRuntime.scan(transport)
                        val probes = mfiCandidateAddresses
                            .associateWith { address -> probeMfiCandidate(transport, address) }
                        for ((address, probe) in probes) {
                            debugLog("mfi probe address=0x${address.toString(16)} ${probe.describe()}")
                        }
                        val selected = preferCertificateBearingAddress(client, transport, probes)
                        debugLog(
                            "mfi coprocessor address=0x${selected.address7Bit.toString(16)} " +
                                "protocolMajor=${selected.protocolMajor()}",
                        )
                        mfiSession = MfiSession(selected, session)
                        debugLog("mfi CH341 session ready")
                        onStatus(CarPlayStatus.MfiReady)
                        startPhone()
                    } catch (error: MfiCoprocessorNotFoundException) {
                        debugLog("mfi CH341 discovery failed: ${error.message}")
                        Log.w(IphoneCarPlayConfiguration.TAG, error.message ?: "MFi discovery failed")
                        session.close()
                        waitForMfi()
                    } catch (error: Throwable) {
                        session.close()
                        fail(error)
                    }
                }
                is Ch341UsbHost.OpenResult.Failed -> when (result.error) {
                    is I2cTransportException.DeviceUnavailable -> waitForMfi()
                    else -> fail(result.error)
                }
            }
        }
    }

    private val mfiCandidateAddresses = listOf(0x10, 0x11)
    private val maxMfiCertificateBytes = 1280

    private data class MfiCandidateProbe(
        val deviceVersion: Int?,
        val firmwareVersion: Int?,
        val protocolMajor: Int?,
        val accessoryCertificateLength: Int?,
        val appleCertificateLength: Int?,
        val failure: String?,
    ) {
        val hasAccessoryCertificate: Boolean
            get() = (accessoryCertificateLength ?: 0) in 1..1280

        fun describe(): String {
            if (failure != null) return failure
            return "deviceVersion=" + hex(deviceVersion) +
                " firmwareVersion=" + hex(firmwareVersion) +
                " protocolMajor=" + hex(protocolMajor) +
                " accessoryCertificateLength=" + accessoryCertificateLength +
                " appleCertificateLength=" + appleCertificateLength
        }

        private fun hex(value: Int?): String =
            if (value == null) "?" else "0x" + value.toString(16).padStart(2, '0')
    }

    private fun probeMfiCandidate(transport: I2cTransport, address7Bit: Int): MfiCandidateProbe = try {
        MfiCandidateProbe(
            deviceVersion = readMfiRegister(transport, address7Bit, 0x00, 1),
            firmwareVersion = readMfiRegister(transport, address7Bit, 0x01, 1),
            protocolMajor = readMfiRegister(transport, address7Bit, 0x02, 1),
            accessoryCertificateLength = readMfiRegister(transport, address7Bit, 0x30, 2),
            appleCertificateLength = readMfiRegister(transport, address7Bit, 0x50, 2),
            failure = null,
        )
    } catch (error: Throwable) {
        MfiCandidateProbe(
            deviceVersion = null,
            firmwareVersion = null,
            protocolMajor = null,
            accessoryCertificateLength = null,
            appleCertificateLength = null,
            failure = "failed: " + error.javaClass.simpleName + ": " + error.message,
        )
    }

    private fun readMfiRegister(
        transport: I2cTransport,
        address7Bit: Int,
        register: Int,
        length: Int,
    ): Int {
        transport.transaction(address7Bit, byteArrayOf(register.toByte()), 0)
        var value = 0
        for (byte in transport.transaction(address7Bit, ByteArray(0), length)) {
            value = (value shl 8) or (byte.toInt() and 0xff)
        }
        return value
    }

    private fun preferCertificateBearingAddress(
        client: MfiAuthenticationClient,
        transport: I2cTransport,
        probes: Map<Int, MfiCandidateProbe>,
    ): MfiAuthenticationClient {
        if (probes[client.address7Bit]?.hasAccessoryCertificate == true) return client
        val alternative = probes.entries.firstOrNull { (address, probe) ->
            address != client.address7Bit && probe.hasAccessoryCertificate
        } ?: return client
        debugLog(
            "mfi address override: 0x" + client.address7Bit.toString(16) +
                " has no accessory certificate; using 0x" + alternative.key.toString(16),
        )
        return MfiAuthenticationClient(transport, alternative.key)
    }

    private fun waitForMfi() {
        if (closed || phase != Phase.MFI) return
        onStatus(CarPlayStatus.WaitingForMfi)
        scheduleAvailabilityPoll(Phase.MFI) {
            when (config.mfiTarget) {
                MfiTarget.USB_CH341 -> ch341Host?.let(::checkCh341Mfi)
                MfiTarget.I2C -> openLinuxMfi()
                MfiTarget.REMOTE, MfiTarget.LOCAL_FILES -> Unit
            }
        }
    }

    private fun startPhone() {
        if (config.locationReportingEnabled) {
            val started = try {
                locationProvider?.prewarm() == true
            } catch (error: Throwable) {
                Log.w(
                    IphoneCarPlayConfiguration.TAG,
                    "Could not prewarm the Android location provider",
                    error,
                )
                false
            }
            debugLog("location provider prewarmed=$started")
        }
        if (config.transport == CarPlayTransport.WIRELESS) {
            startWireless()
        } else {
            startIphone()
        }
    }

    private fun startWireless() = startWirelessInternal()

    private fun startWirelessInternal() {
        availabilityPollGeneration.incrementAndGet()
        // 提速：新一轮无线启动前清掉上一轮残留的 ready/BT 唤醒信号，避免被陈旧 release 假唤醒
        ConnectWakeup.drain()
        phase = Phase.WIRELESS
        wirelessHandoffRequested.set(false)
        wirelessTunnelReady.set(false)
        wirelessActiveReported.set(false)
        onStatus(CarPlayStatus.StartingHotspot)
        val generation = wirelessGeneration.incrementAndGet()
        executor.execute {
            runWireless(generation)
        }
    }

    private fun restartWireless() {
        wirelessGeneration.incrementAndGet()
        Thread(
            {
                closeWirelessStack()
                if (closed) return@Thread
                // 参照实现 hz.f0()：先等蓝牙可用（2s 一轮、无超时）再开热点；MFi 已就绪时等到蓝牙即 startWireless()
                waitForWirelessIphoneBeforeMfi()
            },
            "xcertplay-wireless-restart",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun runWireless(generation: Int) {
        // 参照实现 ny.java:246-254 的 z2：只有 MFi client 可用之后的失败才允许内部重试
        var retryEligible = false
        try {
            debugLog("wireless bring-up generation=$generation starting")
            closeWirelessStack()
            if (
                closed ||
                phase != Phase.WIRELESS ||
                generation != wirelessGeneration.get()
            ) {
                return
            }

            val mfi = mfiSession?.client
                ?: throw IOException("MFi coprocessor client is unavailable")
            retryEligible = true
            val hotspotInfo = startWirelessHotspot(generation, mfi)
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack()
                return
            }
            val hostAddress = hotspotInfo.hostAddress
                ?: throw IOException(
                    "Wireless hotspot did not provide a usable host address",
                )
            if (
                hostAddress is Inet6Address &&
                (!hostAddress.isLinkLocalAddress || hostAddress.scopeId == 0)
            ) {
                throw IOException(
                    "Wireless hotspot link-local IPv6 address is not scoped",
                )
            }
            val hostAddressText = hostAddressText(hostAddress)
            val hotspotBssid = hotspotInfo.bssid
            // 严格对齐参照实现 ny.java:106,150,184 与 s5.java:47-51：
            // str2 = hzVar3.Y.b（即 airPlayConfig.deviceId，MAC 格式），s5.a(config, str2, strE, …, 1040377)
            // 与 bi1(…, str2, …) 使用同一个 deviceIdentifier，确保 Bonjour、/info 与 iAP2 0x4301 完全一致。
            val deviceIdentifier = airPlayConfig.deviceId
            val endpointDeviceIdentifier = airPlayConfig.deviceId
            debugLog(
                "wireless hotspot backend=${hotspotInfo.backend.label} " +
                    "iface=${hotspotInfo.interfaceName ?: "unknown"} " +
                    "host=$hostAddressText bssid=${hotspotBssid ?: "unavailable"} " +
                    "band=${hotspotInfo.bandLabel} channel=${hotspotInfo.channel} " +
                    "frequency=${hotspotInfo.frequencyMHz?.toString() ?: "unknown"}MHz",
            )
            onStatus(
                CarPlayStatus.HotspotReady(
                    ssid = hotspotInfo.ssid,
                    band = hotspotInfo.bandLabel,
                    channel = hotspotInfo.channel,
                    bssid = hotspotBssid ?: endpointDeviceIdentifier,
                    address = hostAddressText,
                    backend = hotspotInfo.backend.label,
                ),
            )
            onStatus(CarPlayStatus.WaitingForPairedIphone)

            val (adapter, devices) = awaitWirelessBluetoothReady(generation)
            val hostBluetoothMac = accessoryBluetoothMac(adapter)
            debugLog(
                "wireless Bluetooth PHONE_SMART candidates=${devices.size} " +
                    "localBt=$hostBluetoothMac",
            )
            val wirelessAirPlayConfig = airPlayConfig.copy(
                deviceId = deviceIdentifier,
                btMac = hostBluetoothMac,
                wirelessAudio = true,
            )

            onStatus(CarPlayStatus.AttachingNetwork)
            val service = awaitVpnService()
                ?: throw IOException("Could not bind the CarPlay AirPlay service")
            when (
                val result = service.attachWireless(
                    config = wirelessAirPlayConfig,
                    identity = identity,
                    pairings = pairings,
                    mfi = mfi,
                    listener = sessionListener,
                    media = media,
                    bindAddress = if (hotspotInfo.backend == WirelessHotspotBackend.TBOX) hostAddress else null,
                )
            ) {
                CarPlayVpnService.AttachResult.Started -> Unit
                CarPlayVpnService.AttachResult.AlreadyStarted ->
                    throw IOException("Wireless AirPlay transport is already attached")
                is CarPlayVpnService.AttachResult.Failed ->
                    throw IOException(result.message)
            }
            val boundPort = service.boundPort().takeIf { it in 1..65535 } ?: wirelessAirPlayConfig.port
            val activeAirPlayConfig = if (boundPort != wirelessAirPlayConfig.port) {
                wirelessAirPlayConfig.copy(port = boundPort)
            } else {
                wirelessAirPlayConfig
            }
            debugLog(
                "wireless AirPlay listener attached bind=:: advertised=$hostAddressText " +
                    "port=${activeAirPlayConfig.port}",
            )
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack()
                return
            }

            val tboxBinder = if (hotspotInfo.backend == WirelessHotspotBackend.TBOX) {
                TboxEth1SocketBinder(appContext, hostAddress) { msg ->
                    debugLog("tbox eth1: $msg")
                }
            } else {
                null
            }
            val tboxBackend = hotspotInfo.backend == WirelessHotspotBackend.TBOX
            val needsDirectedBonjour = hostAddressText == "192.168.77.1"
            val bonjourClient = CarPlayBonjour(
                context = appContext,
                config = activeAirPlayConfig,
                identity = identity,
                advertisedHost = hostAddress.hostAddress,
                // 参照实现 ny: (p20.q == TBOX) ? 1 : 0 —— 只有 TBOX 后端才只解析 IPv4
                ipv4Only = tboxBackend,
                // HS5 自起 AP (192.168.77.1) 同样依赖 DirectedBonjour 投递 _carplay-ctrl 定向探测
                acceptExternalProbes = tboxBackend || needsDirectedBonjour,
                // 活跃会话期间无论是否为 TBOX 后端一律停止探测与对外发 /ctrl-int/1/connect，
                // 避免车内第二台 iPhone 在手机 A 投屏放歌时被拉入端口 7000 抢屏花屏。
                shouldContinue = {
                    !isStaleWirelessRun(generation) && activeSession == null
                },
                onEvent = { event -> debugLog("wireless bonjour: $event") },
                socketBinder = tboxBinder?.let { it::bindTcp },
                shouldAcceptPeer = { bluetoothId ->
                    shouldAcceptBonjourBluetoothId(
                        bluetoothId = bluetoothId,
                        strictPreferredBtMac = strictWirelessPreferredMac,
                        activeRfcommPeerMac = wirelessRfcommPeerMac,
                    )
                },
            )
            val previousBonjour = bonjour
            bonjour = bonjourClient
            if (previousBonjour != null && previousBonjour !== bonjourClient) {
                closeBestEffort("STALE_BONJOUR") { previousBonjour.close() }
            }
            bonjourClient.start()
            DirectedBonjour.setControlEndpointListener { serviceName, address, port, bluetoothId ->
                if (activeSession != null) return@setControlEndpointListener
                if (!shouldAcceptBonjourBluetoothId(
                        bluetoothId = bluetoothId,
                        strictPreferredBtMac = strictWirelessPreferredMac,
                        activeRfcommPeerMac = wirelessRfcommPeerMac,
                    )
                ) {
                    debugLog("DirectedBonjour skipped non-target peer id=$bluetoothId host=${address.hostAddress}")
                    return@setControlEndpointListener
                }
                val host = address.hostAddress ?: return@setControlEndpointListener
                bonjourClient.probeExternalEndpoint(
                    CarPlayBonjourEndpoint(
                        serviceName = serviceName,
                        host = host,
                        port = port,
                        bluetoothId = bluetoothId,
                    ),
                    address,
                )
            }
            if (needsDirectedBonjour) {
                DirectedBonjour.start(appContext)
                DirectedBonjour.triggerImmediateBurst()
            } else {
                DirectedBonjour.stop()
            }
            debugLog("wireless Bonjour services started")
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack()
                return
            }

            val channel = connectWirelessBluetoothDevices(devices, generation)
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack()
                return
            }
            val isTboxHotspot = hotspotInfo.backend == WirelessHotspotBackend.TBOX
            val resolvedSsid = if (isTboxHotspot) {
                hotspotInfo.ssid
            } else {
                com.carup.car.wireless.HotspotCredentialGuard.resolveSsid(
                    appContext,
                    hotspotInfo.ssid,
                )
            }
            val resolvedPassphrase = if (isTboxHotspot) {
                hotspotInfo.passphrase
            } else if (hotspotInfo.passphrase.isBlank()) {
                com.carup.car.wireless.HotspotCredentialGuard.resolvePassphrase(
                    appContext,
                    hotspotInfo.passphrase,
                )
            } else {
                hotspotInfo.passphrase
            }
            val identification = config.identification.copy(
                wireless = Iap2WirelessIdentification(hostBluetoothMac, resolvedSsid),
            )
            val endpoint = Iap2WirelessCarPlayEndpoint(
                ssid = resolvedSsid,
                passphrase = resolvedPassphrase,
                channel = hotspotInfo.channel,
                security = hotspotInfo.security,
                ipAddresses = listOf(hostAddressText),
                airPlayPort = activeAirPlayConfig.port,
                deviceIdentifier = endpointDeviceIdentifier,
                publicKey = identity.publicKeyHex,
                sourceVersion = activeAirPlayConfig.sourceVersion,
            )
            wirelessIdentification = identification
            wirelessAirPlayEndpoint = endpoint
            media.setIapTunnelHandler(::startWirelessTunnelControl)
            if (tboxBinder != null) {
                val discovery = TboxControlDiscovery(
                    readStations = { AlfusTboxCredentialSource.readStationAddresses() },
                    bindUdp = tboxBinder::bindUdp,
                    onEndpoint = { ep, addr ->
                        bonjourClient.probeExternalEndpoint(ep, addr)
                    },
                    shouldStop = { isStaleWirelessRun(generation) || activeSession != null },
                    onLog = { msg -> debugLog("tbox discovery: $msg") },
                )
                tboxDiscovery = discovery
                if (isStaleWirelessRun(generation)) {
                    closeWirelessStack()
                    return
                }
                discovery.start()
            }

            onStatus(CarPlayStatus.RunningWireless)
            debugLog("wireless Bluetooth iAP2 control starting")
            val result = Iap2WirelessControlClient(
                session = channel,
                mfi = Iap2MfiAuthenticationClient(mfi),
            ).run(
                // 参照实现 ny（字节码 971-975）：无线同样按 location_reporting_enabled 声明定位组件
                identification = withUltraThemeAsset(identification.copy(vehicleStatusCapabilities = emptySet())),
                endpoint = endpoint,
                bringUpTimeoutMillis = CONTROL_BRING_UP_TIMEOUT_MILLIS,
                locationProvider = null,
                vehicleStatusProvider = null,
                onReady = { activateMediaRemote(channel) },
                onStopped = { deactivateMediaRemote(channel) },
                onIncoming = ::onIap2Incoming,
                onProgress = { msg ->
                    debugLog(msg)
                    onWirelessIap2Progress(generation, msg)
                },
            )
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack()
                return
            }
            when (result.terminal) {
                Iap2WirelessControlTerminal.CHANNEL_CLOSED -> {
                    debugLog(
                        "wireless RFCOMM EOF: iap2State=${result.stage} " +
                            "wirelessCarPlayAvailable=${result.wirelessCarPlayAvailableSeen} " +
                            "transportIdentifier=${result.transportNotificationSeen} " +
                            "carPlayStartSessions=${result.carPlayStartSessionsSent} " +
                            "postTransportConfigs=${result.postTransportWiFiConfigurationsSent} " +
                            "handoffRequested=${wirelessHandoffRequested.get()} " +
                            "tunnelReady=${wirelessTunnelReady.get()} " +
                            "wirelessActive=${wirelessActiveReported.get()}",
                    )
                    if (!wirelessActiveReported.get()) {
                        val handoffInProgress = isWirelessHandoffInProgress(
                            handoffRequested = wirelessHandoffRequested.get(),
                            tunnelActive = wirelessTunnelChannel != null,
                            sessionActive = activeSession != null,
                        )
                        if (!handoffInProgress) {
                            throw IOException(
                                "Wireless CarPlay control channel closed before tunnel iAP2 ready",
                            )
                        }
                        debugLog(
                            "wireless Bluetooth bootstrap closed during handoff; " +
                                "keeping the Wi-Fi AirPlay tunnel alive",
                        )
                    }
                }
            }
        } catch (error: Throwable) {
            if (closed || generation != wirelessGeneration.get()) {
                return
            }
            if (wirelessActiveReported.get() && error !is Error) {
                debugLog("wireless RFCOMM control ended after tunnel handoff: ${error.message}")
            } else if (
                shouldRetryWirelessBringUp(
                    error = error,
                    mfiAvailable = retryEligible,
                    tunnelHandoffActive = wirelessActiveReported.get(),
                    internalRetries = wirelessInternalRetry.get(),
                )
            ) {
                // 参照实现 ny.java:262-276 / ny（字节码 1338-1344）：隧道就绪前的 IOException 且是本次连接第 1 次 →
                // 不进 Failed：计数 +1，另起 xcertplay-wireless-restart 线程立即（0 延迟）重来一次；
                // 第 2 次才拆栈 + hz.z(Failed)，交给宿主 2s 重连。计数只在外部启动入口清零（hz.f0 g1.set(0)）。
                wirelessInternalRetry.incrementAndGet()
                debugLog(
                    "wireless bring-up failed before handoff; retrying automatically " +
                        "(${wirelessInternalRetry.get()}/1): ${error.message}",
                )
                restartWireless()
            } else {
                // Reference implementation ny（字节码 1400-1418）: "wireless bring-up failed" -> tear down -> report (hz.z) /
                // rethrow Errors.
                debugLog("wireless bring-up failed", error)
                closeWirelessStack()
                if (error is Error) throw error
                fail(error)
            }
        }
    }

    private fun startWirelessTunnelControl(stream: BlockingDuplexByteStream): Boolean {
        if (closed || config.transport != CarPlayTransport.WIRELESS) return false
        val identification = wirelessIdentification ?: return false
        val endpoint = wirelessAirPlayEndpoint ?: return false
        val mfi = mfiSession?.client ?: return false
        debugLog("wireless type-130 tunnel data stream accepted")
        val channel = try {
            Iap2Session.openTunnel(
                stream,
                traceContext = "wireless-tunnel",
                onTrace = ::debugLog,
            )
        } catch (error: Throwable) {
            debugLog("Could not open the tunneled iAP2 link", error)
            return false
        }
        wirelessTunnelChannel = channel
        val generation = wirelessGeneration.get()
        debugLog("wireless iAP2 tunnel control starting")
        return try {
            tunnelExecutor.execute {
                try {
                    val result = Iap2WirelessControlClient(
                        session = channel,
                        mfi = Iap2MfiAuthenticationClient(mfi),
                    ).run(
                        identification = withUltraThemeAsset(identification),
                        endpoint = endpoint,
                        bringUpTimeoutMillis = Iap2WirelessControlClient.NO_TIMEOUT_MILLIS,
                        locationProvider = locationProvider,
                        vehicleStatusProvider = vehicleStatusProvider,
                        onReady = {
                            activateMediaRemote(channel)
                            onWirelessTunnelReady(generation)
                        },
                        onStopped = { deactivateMediaRemote(channel) },
                        onIncoming = ::onIap2Incoming,
                        onProgress = { message -> debugLog("iAP tunnel $message") },
                    )
                    if (closed || generation != wirelessGeneration.get()) return@execute
                    when (result.terminal) {
                        Iap2WirelessControlTerminal.CHANNEL_CLOSED ->
                            handleWirelessTunnelTermination(
                                generation = generation,
                                channel = channel,
                                reason = "Wireless iAP2 tunnel closed",
                            )
                    }
                } catch (error: Throwable) {
                    if (!closed && generation == wirelessGeneration.get() && wirelessTunnelChannel === channel) {
                        debugLog("tunneled iAP2 control failed", error)
                        handleWirelessTunnelTermination(
                            generation = generation,
                            channel = channel,
                            reason = error.message ?: error.javaClass.simpleName,
                        )
                    }
                } finally {
                    if (wirelessTunnelChannel === channel) wirelessTunnelChannel = null
                }
            }
            true
        } catch (error: Throwable) {
            if (wirelessTunnelChannel === channel) wirelessTunnelChannel = null
            closeBestEffort("tunneled iAP2 link") { channel.close() }
            debugLog("iAP2 tunnel executor rejected the link", error)
            false
        }
    }

    private fun handleWirelessTunnelTermination(
        generation: Int,
        channel: Iap2Session,
        reason: String,
    ) {
        if (closed || generation != wirelessGeneration.get() || wirelessTunnelChannel !== channel) {
            return
        }
        if (activeSession != null) {
            debugLog("$reason while AirPlay session is still active; deferring failure check")
            mainHandler.postDelayed(
                {
                    if (!closed &&
                        phase == Phase.WIRELESS &&
                        generation == wirelessGeneration.get() &&
                        activeSession == null &&
                        wirelessTunnelChannel == null
                    ) {
                        onStatus(CarPlayStatus.Failed(reason))
                    }
                },
                TUNNEL_CLOSE_DEFER_MILLIS,
            )
        } else {
            onStatus(CarPlayStatus.Failed(reason))
        }
    }

    private fun onWirelessTunnelReady(generation: Int) {
        if (
            closed ||
            phase != Phase.WIRELESS ||
            generation != wirelessGeneration.get()
        ) {
            return
        }
        wirelessTunnelReady.set(true)
        debugLog(
            "wireless iAP2 tunnel ready; " +
                "handoffRequested=${wirelessHandoffRequested.get()}",
        )
        maybeCompleteWirelessHandoff()
    }

    private fun maybeCompleteWirelessHandoff() {
        if (!wirelessHandoffRequested.get() || !wirelessTunnelReady.get()) return
        if (!wirelessActiveReported.compareAndSet(false, true)) return
        val generation = wirelessGeneration.get()
        Thread(
            {
                if (
                    closed ||
                    phase != Phase.WIRELESS ||
                    generation != wirelessGeneration.get()
                ) {
                    return@Thread
                }
                val peerMac = wirelessRfcommPeerMac?.takeIf { it.isNotBlank() }
                    ?: activeSession?.deviceBtMac?.takeIf { it.isNotBlank() }
                debugLog("wireless handoff ready; closing Bluetooth bootstrap transport")
                closeBluetoothBootstrapTransport()
                if (!Hs5DevicePolicy.isBtAutoToggleEnabled(appContext)) {
                    debugLog("wireless BT handoff suppression skipped: bt_auto_toggle disabled")
                } else if (peerMac.isNullOrBlank()) {
                    // 参照实现 ny：RFCOMM 对端 U0 == null → 跳过（不断开全部已连接蓝牙 profile）
                    debugLog("wireless BT handoff suppression skipped: RFCOMM peer mac unavailable")
                } else {
                    try {
                        AudioProfileSuppressor.suppressWirelessHandoff(appContext, peerMac)
                    } catch (error: IllegalArgumentException) {
                        // 参照实现 ny.java case 1：只捕获 IllegalArgumentException 并打 Cannot resolve Bluetooth device（受 vr0.b 门控）
                        logWIfDiagnostic("Cannot resolve Bluetooth device $peerMac", error)
                    } catch (error: Throwable) {
                        // 参照实现不捕获这一类（异常逃逸，WirelessActive 不再上报）；v2 保留兜底，避免线程带着异常结束、状态卡住
                        debugLog("wireless BT handoff suppression failed", error)
                    }
                    // 商家那一步只认 profile 2/1，在本车蓝牙栈（A2DP sink / HFP client 角色）上空转。
                    // 这里把同一步（断开对端手机的 A2DP/HFP）补到本车角色；动作与时序都照商家，详见 CarBtAudioRoleGuard。
                    com.carup.car.wireless.CarBtAudioRoleGuard.releaseNow(appContext, peerMac, "handoff")
                }
                onStatus(CarPlayStatus.WirelessActive)
            },
            "xcertplay-wireless-handoff",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun onWirelessIap2Progress(generation: Int, message: String) {
        if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get()) return
        val isStartSession = message.contains("tx=0x4301 carplay-start-session")
        val isPostTransportWifi = message.contains("tx=0x5703 post-transport accessory-wifi-configuration")
        if (isStartSession || isPostTransportWifi) {
            // 下发 0x4301/0x5703 后清理 Bonjour 60s 去重缓存，防止握手前预探的旧端口屏蔽手机新发布的控制端口
            bonjour?.clearProbeDeduplication()
            if (ApInfoBridge.isLocalApUp()) {
                DirectedBonjour.triggerImmediateBurst()
            }
            val token = wirelessStartSessionSeq.incrementAndGet()
            mainHandler.postDelayed(
                {
                    if (!closed &&
                        phase == Phase.WIRELESS &&
                        generation == wirelessGeneration.get() &&
                        token == wirelessStartSessionSeq.get() &&
                        !hasActiveOrHandshakingAirPlaySession() &&
                        ApInfoBridge.isLocalApUp()
                    ) {
                        DirectedBonjour.triggerImmediateBurst()
                    }
                },
                WIRELESS_HANDOFF_REANNOUNCE_MILLIS,
            )
            if (isStartSession) {
                mainHandler.postDelayed(
                    {
                        if (!closed &&
                            phase == Phase.WIRELESS &&
                            generation == wirelessGeneration.get() &&
                            token == wirelessStartSessionSeq.get() &&
                            !hasActiveOrHandshakingAirPlaySession()
                        ) {
                            // 参照实现 hz.F()/wy.java:22-28：无线与有线是同一条看门狗路径，20s 无 AirPlay 会话即
                            // K(Failed)"握手看门狗：…"，由宿主失败重连退避（2s / iAP tunnel 15s）重建整栈。
                            // 若多台已配对 iPhone 中某台仅连上蓝牙 RFCOMM 却拒绝拉起 AirPlay，短暂降权该 MAC，
                            // 避免每轮 20s 看门狗重连永远死锁在同一台无响应设备上、饿死刚回到车内/桌面的主手机。
                            wirelessRfcommPeerMac?.takeIf { it.isNotBlank() }?.let { timedOutMac ->
                                if (shouldDemoteWirelessPeerOnWatchdog(timedOutMac, wirelessAirPlayPeerSeenMac)) {
                                    markWirelessHandshakeTimedOut(timedOutMac)
                                    debugLog(
                                        "wireless handshake watchdog: demoting peer=$timedOutMac for " +
                                            "${HANDSHAKE_TIMEOUT_PEER_COOLDOWN_MILLIS / 1_000L}s",
                                    )
                                } else {
                                    debugLog(
                                        "wireless handshake watchdog: keeping live AirPlay peer=$timedOutMac " +
                                            "(reached SETUP before peer teardown; skipping 90s demotion)",
                                    )
                                }
                            }
                            debugLog("wireless handshake watchdog: no AirPlay session 20s after tx=0x4301 carplay-start-session; forcing reconnect")
                            fail(IOException(HANDSHAKE_WATCHDOG_MESSAGE))
                        }
                    },
                    WIRELESS_HANDOFF_NO_SESSION_WATCHDOG_MILLIS,
                )
            }
        }
    }

    private fun armWirelessHandoffWatchdog(generation: Int) {
        mainHandler.postDelayed(
            {
                if (
                    closed ||
                    phase != Phase.WIRELESS ||
                    generation != wirelessGeneration.get() ||
                    !wirelessHandoffRequested.get() ||
                    wirelessActiveReported.get()
                ) {
                    return@postDelayed
                }
                debugLog(
                    "wireless handoff timed out waiting for tunnel iAP2 readiness; " +
                        "continuing with Bluetooth iAP2",
                )
            },
            WIRELESS_HANDOFF_TIMEOUT_MILLIS,
        )
    }

    private fun closeBluetoothBootstrapTransport() {
        val activeCsm = csm
        csm = null
        if (activeCsm != null) closeBestEffort("wireless CSM") { activeCsm.close() }

        val activeStream = bluetoothStream
        bluetoothStream = null
        if (activeStream != null) closeBestEffort("wireless RFCOMM stream") { activeStream.close() }

        val activeSocket = bluetoothSocket
        bluetoothSocket = null
        if (activeSocket != null) closeBestEffort("wireless Bluetooth socket") { activeSocket.close() }
    }

    private fun replaceBluetoothSocket(next: BluetoothSocket) {
        val prev = bluetoothSocket
        if (prev != null && prev !== next) {
            closeBestEffort("stale wireless Bluetooth socket") { prev.close() }
        }
        bluetoothSocket = next
    }

    private fun startIphone() {
        availabilityPollGeneration.incrementAndGet()
        phase = Phase.IPHONE
        reenumerationAttempts = 0
        onStatus(CarPlayStatus.DiscoveringIphone)
        checkIphoneAvailability()
    }

    private fun checkIphoneAvailability() {
        if (closed || phase != Phase.IPHONE) return
        val device = iphoneHost.discover().firstOrNull()
        if (device == null) {
            onStatus(CarPlayStatus.WaitingForIphone)
            scheduleAvailabilityPoll(Phase.IPHONE, ::checkIphoneAvailability)
        } else {
            debugLog(
                "wired iPhone discovered vid=0x${device.vendorId.toString(16)} " +
                    "pid=0x${device.productId.toString(16)}",
            )
            availabilityPollGeneration.incrementAndGet()
            if (mfiSession == null) {
                debugLog("wired iPhone present; starting MFi discovery")
                startMfi()
            } else {
                requestIphonePermission(device)
            }
        }
    }

    private fun requestIphonePermission(device: UsbDevice) {
        mainHandler.post { doRequestIphonePermission(device) }
    }

    private fun doRequestIphonePermission(device: UsbDevice) {
        if (closed) return
        try {
            when (val request = iphoneHost.requestPermission(device)) {
                is IphoneUsbHost.PermissionRequest.AlreadyGranted -> {
                    debugLog("wired iPhone USB permission already granted")
                    permissionGrant.set(false)
                    onIphonePermission(IphoneUsbHost.PermissionResult.Granted(request.device))
                }
                is IphoneUsbHost.PermissionRequest.Requested -> {
                    debugLog("wired iPhone USB permission requested")
                    permissionGrant.set(false)
                    onStatus(CarPlayStatus.RequestingIphonePermission)
                    pollIphonePermission(device)
                }
            }
        } catch (error: Throwable) {
            fail(error)
        }
    }

    private fun onIphonePermission(result: IphoneUsbHost.PermissionResult) {
        when (result) {
            is IphoneUsbHost.PermissionResult.Granted -> {
                // The system broadcast and the polling fallback can both observe the grant.
                if (!permissionGrant.compareAndSet(false, true)) return
                debugLog("wired iPhone USB permission granted")
                permissionPollGeneration++
                when (phase) {
                    Phase.REENUMERATION, Phase.IPHONE -> {
                        if (IphoneCarPlayConfiguration.find(result.device) != null) {
                            openDataPaths(result.device)
                        } else if (reenumerationAttempts < MAXIMUM_REENUMERATION_ATTEMPTS) {
                            beginReenumeration(result.device)
                        } else {
                            fail(
                                IphoneUsbException.Protocol(
                                    "iPhone did not expose a complete CarPlay USB configuration",
                                ),
                            )
                        }
                    }
                    else -> Unit
                }
            }
            is IphoneUsbHost.PermissionResult.Denied -> {
                permissionGrant.set(true)
                onStatus(CarPlayStatus.Failed("iPhone USB permission was denied"))
            }
        }
    }

    /** Some Android builds grant the dialog without delivering the permission broadcast. */
    private fun pollIphonePermission(device: UsbDevice) {
        val generation = ++permissionPollGeneration
        val deadlineNanos = System.nanoTime() + PERMISSION_POLL_TIMEOUT_MILLIS * 1_000_000L
        val check = object : Runnable {
            override fun run() {
                if (closed || generation != permissionPollGeneration) return
                if (usbManager.hasPermission(device)) {
                    onIphonePermission(IphoneUsbHost.PermissionResult.Granted(device))
                    return
                }
                if (System.nanoTime() >= deadlineNanos) {
                    if (permissionGrant.compareAndSet(false, true)) {
                        onStatus(
                            CarPlayStatus.Failed(
                                "iPhone USB permission was not granted; tap Reconnect iPhone to retry",
                            ),
                        )
                    }
                    return
                }
                mainHandler.postDelayed(this, PERMISSION_POLL_INTERVAL_MILLIS)
            }
        }
        mainHandler.postDelayed(check, PERMISSION_POLL_INTERVAL_MILLIS)
    }

    private fun beginReenumeration(device: UsbDevice) {
        phase = Phase.REENUMERATION
        reenumerationAttempts += 1
        onStatus(CarPlayStatus.SelectingConfiguration)
        iphoneHost.requestCarPlayReenumerationAsync(device, executor) { transition ->
            when (transition) {
                IphoneUsbHost.TransitionResult.ReenumerationRequested ->
                    onStatus(CarPlayStatus.WaitingForReenumeration)
                is IphoneUsbHost.TransitionResult.Failed -> fail(transition.error)
            }
        }
    }

    private fun onIphoneAttached(device: UsbDevice) {
        when (phase) {
            Phase.REENUMERATION, Phase.IPHONE -> {
                availabilityPollGeneration.incrementAndGet()
                if (mfiSession == null) {
                    debugLog("wired iPhone attached; starting MFi discovery")
                    startMfi()
                } else {
                    requestIphonePermission(device)
                }
            }
            Phase.DATAPATHS, Phase.CONTROL -> {
                debugLog("wired iPhone re-attached during active stack; restarting data paths")
                teardownWiredDataStack(reason = "wired iPhone re-attached during active stack")
                requestIphonePermission(device)
            }
            else -> Unit
        }
    }

    private fun onIphoneDetached(device: UsbDevice) {
        if (closed || config.transport != CarPlayTransport.WIRED) return
        debugLog("wired iPhone USB detached vid=0x${device.vendorId.toString(16)} pid=0x${device.productId.toString(16)}")
        when (phase) {
            Phase.IPHONE -> {
                availabilityPollGeneration.incrementAndGet()
                onStatus(CarPlayStatus.WaitingForIphone)
                scheduleAvailabilityPoll(Phase.IPHONE, ::checkIphoneAvailability)
            }
            Phase.REENUMERATION, Phase.DATAPATHS, Phase.CONTROL -> {
                teardownWiredDataStack(reason = "iPhone USB device detached")
            }
            else -> Unit
        }
    }

    private fun teardownWiredDataStack(reason: String) {
        if (closed || config.transport != CarPlayTransport.WIRED) return
        debugLog("tearing down wired CarPlay data stack: $reason")
        wiredGeneration.incrementAndGet()
        wiredStartSessionSeq.incrementAndGet()
        availabilityPollGeneration.incrementAndGet()
        permissionPollGeneration += 1
        permissionGrant.set(false)
        reenumerationAttempts = 0
        stopFileTransferReceivers()
        activeMediaRemoteSession = null
        CarPlayMediaSessionBridge.setControlsAvailable(this, false)
        val sessionToClose = activeSession
        activeSession = null
        synchronized(performanceLockLifecycle) {
            wirelessPerformanceLock.close()
        }
        val activeCsm = csm
        csm = null
        val activeMux = mux
        mux = null
        val service = vpnService
        Thread(
            {
                closeBestEffort("AirPlay session") { sessionToClose?.shutdownGracefully() }
                closeBestEffort("CSM") { activeCsm?.close() }
                closeBestEffort("USBMUX") { activeMux?.close() }
                closeBestEffort("VPN/NCM") { service?.detach() }
            },
            "xcertplay-wired-teardown",
        ).apply {
            isDaemon = true
            start()
        }
        phase = Phase.IPHONE
        onStatus(CarPlayStatus.WaitingForIphone)
        scheduleAvailabilityPoll(Phase.IPHONE, ::checkIphoneAvailability)
    }

    private fun onWiredIap2Progress(generation: Int, message: String) {
        if (closed || config.transport != CarPlayTransport.WIRED || generation != wiredGeneration.get()) return
        if (message.contains("tx=0x4301 carplay-start-session")) {
            val token = wiredStartSessionSeq.incrementAndGet()
            mainHandler.postDelayed(
                {
                    if (!closed &&
                        config.transport == CarPlayTransport.WIRED &&
                        generation == wiredGeneration.get() &&
                        token == wiredStartSessionSeq.get() &&
                        !hasActiveOrHandshakingAirPlaySession()
                    ) {
                        // 参照实现 hz.F()/wy.java：20s 无 AirPlay 会话 → K(Failed)"握手看门狗：carplay-start 后 20s 无 AirPlay 会话，重新握手"，
                        // 由宿主的失败重连退避（2s / iAP tunnel 15s）重建整栈，而不是在本控制器内静默拆栈循环。
                        debugLog("wired handshake watchdog: no AirPlay session 20s after tx=0x4301 carplay-start-session; forcing reconnect")
                        fail(IOException(HANDSHAKE_WATCHDOG_MESSAGE))
                    }
                },
                WIRED_HANDSHAKE_WATCHDOG_MILLIS,
            )
        }
    }

    private fun scheduleAvailabilityPoll(phase: Phase, check: () -> Unit) {
        val generation = availabilityPollGeneration.get()
        mainHandler.postDelayed(
            {
                if (
                    !closed &&
                    this.phase == phase &&
                    generation == availabilityPollGeneration.get()
                ) {
                    check()
                }
            },
            DEVICE_AVAILABILITY_POLL_INTERVAL_MILLIS,
        )
    }

    private fun openDataPaths(device: UsbDevice) {
        // 拆栈/拔出会在主线程递增 wiredGeneration；本流程全部在单线程 executor 上串行，
        // 任意一步发现代次已变都必须自行释放资源并退出，避免旧流程在拆栈后把 phase 重新置回 CONTROL。
        val wiredGen = wiredGeneration.incrementAndGet()
        phase = Phase.DATAPATHS
        debugLog("wired opening iPhone USB data paths")
        onStatus(CarPlayStatus.SelectingConfiguration)
        onStatus(CarPlayStatus.OpeningDataPaths)
        iphoneHost.openIap2UsbSessionAsync(device, executor) { result ->
            when (result) {
                is IphoneUsbHost.Iap2SessionResult.Connected -> {
                    if (closed || wiredGen != wiredGeneration.get() || phase != Phase.DATAPATHS) {
                        closeBestEffort("stale wired USBMUX session") { result.session.close() }
                        return@openIap2UsbSessionAsync
                    }
                    try {
                        val ncm = openNcm(device)
                        if (closed || wiredGen != wiredGeneration.get() || phase != Phase.DATAPATHS) {
                            closeBestEffort("stale wired NCM") { ncm.close() }
                            closeBestEffort("stale wired USBMUX session") { result.session.close() }
                            return@openIap2UsbSessionAsync
                        }
                        runStack(result.session, ncm, wiredGen)
                    } catch (error: Throwable) {
                        runCatching { result.session.close() }
                        if (closed || wiredGen != wiredGeneration.get() || phase != Phase.DATAPATHS) {
                            return@openIap2UsbSessionAsync
                        }
                        fail(error)
                    }
                }
                is IphoneUsbHost.Iap2SessionResult.Failed -> {
                    if (!closed && wiredGen == wiredGeneration.get() && phase == Phase.DATAPATHS) {
                        fail(result.error)
                    }
                }
            }
        }
    }

    private fun openNcm(device: UsbDevice): NcmUsbBridge {
        val configuration = IphoneCarPlayConfiguration.find(device)
            ?: throw IphoneUsbException.Protocol(
                "iPhone exposes no CarPlay configuration for NCM",
            )
        val function = NcmFunctionDiscovery.find(configuration)
            ?: throw IphoneUsbException.Protocol("iPhone configuration does not expose an NCM function")
        debugLog(
            "ncm config=${configuration.id} control=${function.control.id}/${function.control.alternateSetting}" +
                " data=${function.data.id}/${function.data.alternateSetting}" +
                " status=${function.statusIn?.address?.let { "0x${it.toString(16)}" } ?: "none"}" +
                " in=0x${function.bulkIn.address.toString(16)} out=0x${function.bulkOut.address.toString(16)}",
        )
        val connection = usbManager.openDevice(device)
            ?: throw IphoneUsbException.DeviceUnavailable("Could not open the iPhone NCM connection")
        return NcmUsbBridge.open(connection, function)
    }

    private fun isStaleWiredRun(wiredGen: Int): Boolean =
        closed || wiredGen != wiredGeneration.get() || phase != Phase.CONTROL

    private fun runStack(usbSession: Iap2UsbSession, ncm: NcmUsbBridge, wiredGen: Int) {
        if (closed || wiredGen != wiredGeneration.get()) {
            closeBestEffort("stale wired NCM") { ncm.close() }
            closeBestEffort("stale wired USBMUX session") { usbSession.close() }
            return
        }
        phase = Phase.CONTROL
        var ncmOwnedLocally = true
        var vpnAttachedLocally = false
        try {
            if (closed) return
            val mux = Iap2UsbMuxHost.open(usbSession)
            this.mux = mux
            if (isStaleWiredRun(wiredGen)) {
                if (this.mux === mux) this.mux = null
                closeBestEffort("stale wired USBMUX host") { mux.close() }
                return
            }
            debugLog("wired USBMUX host opened")
            onStatus(CarPlayStatus.Pairing)
            // 参照实现 vy1.f() 这条日志的开关 vr0.b = xcertplay_airplay/diagnostic_logging_enabled，默认关；
            // 每次打日志现读，设置页切换后立刻生效。
            val pairingClient = LockdownPairingClient(
                mux,
                diagnosticLoggingEnabled = {
                    appContext
                        .getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
                        .getBoolean("diagnostic_logging_enabled", false)
                },
            )
            val savedPairRecord = loadPairRecord()
            var pairRecord = savedPairRecord ?: pairNewRecord(pairingClient)
            debugLog(
                if (savedPairRecord != null) {
                    "wired using saved Lockdown pair record"
                } else {
                    "wired created a new Lockdown pair record"
                },
            )
            onStatus(CarPlayStatus.ConnectingControl)
            if (isStaleWiredRun(wiredGen)) return
            val carKitClient = LockdownCarKitClient(mux)
            val carkit = try {
                carKitClient.open(pairRecord, config.label)
            } catch (error: Throwable) {
                if (!isInvalidPairRecord(error)) throw error
                debugLog("saved Lockdown pair record rejected; pairing again")
                clearPairRecord()
                pairRecord = pairNewRecord(pairingClient)
                carKitClient.open(pairRecord, config.label)
            }
            if (isStaleWiredRun(wiredGen)) {
                closeBestEffort("stale carkit stream") { carkit.close() }
                return
            }
            debugLog("wired com.apple.carkit.service stream opened")
            val csm = Iap2Session.open(
                carkit,
                traceContext = "wired",
                onTrace = ::debugLog,
            )
            this.csm = csm
            if (isStaleWiredRun(wiredGen)) {
                if (this.csm === csm) this.csm = null
                closeBestEffort("stale wired CSM") { csm.close() }
                return
            }
            debugLog("wired iAP2 CSM channel opened")

            if (isStaleWiredRun(wiredGen)) return
            val ncmHostMac = ncm.hostMac ?: config.hostMac
            debugLog("ncm using hostMac=${ncmHostMac.macString()}")
            if (!attachVpn(ncm, ncmHostMac)) {
                throw IphoneUsbException.DeviceUnavailable("Could not attach the NCM/VPN AirPlay transport")
            }
            vpnAttachedLocally = true
            ncmOwnedLocally = false
            debugLog("wired NCM/VPN AirPlay transport attached")
            if (isStaleWiredRun(wiredGen)) {
                if (vpnAttachedLocally) closeBestEffort("stale wired VPN/NCM") { vpnService?.detach() }
                return
            }

            val mfi = mfiSession?.client
                ?: throw IphoneUsbException.DeviceUnavailable("MFi coprocessor client is unavailable")
            val endpoint = Iap2WiredCarPlayEndpoint(
                ipv6Addresses = listOf(config.linkLocal),
                airPlayPort = airPlayConfig.port,
                publicKey = identity.publicKeyHex,
                sourceVersion = airPlayConfig.sourceVersion,
                deviceIdentifier = ncmHostMac.macString(),
            )
            onStatus(CarPlayStatus.RunningControl)
            debugLog("wired iAP2 control starting")
            val result = Iap2WiredControlClient(csm, Iap2MfiAuthenticationClient(mfi)).run(
                identification = withUltraThemeAsset(config.identification),
                endpoint = endpoint,
                availableCurrentMilliAmps = config.availableCurrentMilliAmps,
                bringUpTimeoutMillis = CONTROL_BRING_UP_TIMEOUT_MILLIS,
                locationProvider = locationProvider,
                vehicleStatusProvider = vehicleStatusProvider,
                onReady = { activateMediaRemote(csm) },
                onStopped = { deactivateMediaRemote(csm) },
                onIncoming = ::onIap2Incoming,
                onProgress = { message ->
                    debugLog("wired $message")
                    onWiredIap2Progress(wiredGen, message)
                },
            )
            if (closed || wiredGen != wiredGeneration.get() || phase != Phase.CONTROL) {
                return
            }
            onStatus(
                when (result.terminal) {
                    Iap2WiredControlTerminal.CHANNEL_CLOSED ->
                        CarPlayStatus.Failed("CarPlay control channel closed")
                },
            )
        } catch (error: Throwable) {
            if (closed || wiredGen != wiredGeneration.get() || phase != Phase.CONTROL) {
                if (vpnAttachedLocally) closeBestEffort("stale wired VPN/NCM") { vpnService?.detach() }
                return
            }
            debugLog("wired bring-up failed", error)
            if (vpnAttachedLocally) vpnService?.detach()
            fail(error)
        } finally {
            if (ncmOwnedLocally) ncm.close()
        }
    }

    private fun pairNewRecord(client: LockdownPairingClient): LockdownPairRecord =
        client.pair(
            label = config.label,
            hostId = hostId,
            systemBuid = systemBuid,
            totalTimeoutMillis = PAIR_TIMEOUT_MILLIS,
            isCancelled = { closed },
        ).pairRecord.also(savePairRecord)

    private fun isInvalidPairRecord(error: Throwable): Boolean =
        isInvalidPairRecordError(error)

    private fun isBluetoothHandoffCommand(type: String): Boolean =
        type.equals("disableBluetooth", ignoreCase = true) ||
            type.equals("disable-bluetooth", ignoreCase = true)

    private fun startWirelessHotspot(
        generation: Int,
        mfi: MfiAuthenticator,
    ): WirelessHotspotInfo {
        if (config.wirelessHotspotMode != WirelessHotspotMode.TBOX &&
            Hs5DevicePolicy.isHs5ExclusiveApDevice(appContext) &&
            Hs5DevicePolicy.isAutoMode(appContext) &&
            Hs5DevicePolicy.activeLocalApIface(appContext) == null &&
            Hs5LocalApCoordinator.isLocalApAutoRunning()
        ) {
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15L)
            while (!isStaleWirelessRun(generation) &&
                Hs5LocalApCoordinator.isLocalApAutoRunning() &&
                Hs5DevicePolicy.activeLocalApIface(appContext) == null &&
                System.nanoTime() < deadlineNanos
            ) {
                // 提速：热点 ready 时由 ConnectWakeup 立即唤醒，否则 500ms 兜底再查（节奏与原 500ms 一致）
                ConnectWakeup.awaitApReady(500L)
            }
        }
        // 参照实现 hz.c0()：TBOX / EXISTING 是配置指定的单一后端（不做候选回退）
        if (config.wirelessHotspotMode == WirelessHotspotMode.TBOX) {
            val manager = TboxHotspotManager()
            hotspot = manager
            return manager.start(timeoutMillis = HOTSPOT_START_TIMEOUT_MILLIS)
        }
        if (config.wirelessHotspotMode == WirelessHotspotMode.EXISTING) {
            // 分支 A：已安装正式签名的仪表 App 且未开启本地自启 AP -> 1:1 走参照实现 v01 + ClusterManagedHotspotProvider
            if (ClusterManagedHotspotProvider.isExternalAvailable(appContext) &&
                !Hs5DevicePolicy.isAutoApEnabled(appContext)
            ) {
                val result = ClusterManagedHotspotProvider.readWithRetry(appContext)
                if (result == null || !result.ok) {
                    // 参照实现三种失败文案（my.java:36-37 / jn1.java:72-76 / hz.java:1509-1515），见 clusterHotspotFailureMessage
                    throw IOException(clusterHotspotFailureMessage(result?.providerPresent, result?.reason))
                }
                val manager = ExistingNetworkHotspotManager(
                    ssid = result.ssid,
                    passphrase = result.password,
                    channel = result.channel,
                    interfaceNames = listOf("wlan1"),
                )
                hotspot = manager
                try {
                    return manager.start(HOTSPOT_START_TIMEOUT_MILLIS)
                } catch (failure: Exception) {
                    if (hotspot === manager) hotspot = null
                    closeBestEffort("EXISTING") { manager.close() }
                    throw failure
                }
            }
            // 分支 B：本机自启 AP 模式（通过同 App ContentProvider getManagedHotspot 读取，原理与参照实现一致）
            if (Hs5DevicePolicy.activeLocalApIface(appContext) == null &&
                !Hs5LocalApCoordinator.isLocalApAutoRunning()
            ) {
                runCatching { Hs5LocalApCoordinator.autoStartLocalApOnce(appContext) }
            }
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(35L)
            var selfProviderResult: ClusterManagedHotspotProvider.Result? = null
            var liveIface: String? = null
            val hasSelfProvider = ClusterManagedHotspotProvider.isSelfAvailable(appContext)
            while (!isStaleWirelessRun(generation)) {
                if (hasSelfProvider && Hs5DevicePolicy.isAutoApEnabled(appContext)) {
                    val res = ClusterManagedHotspotProvider.readOnce(appContext)
                    if (res != null && res.ok && !res.iface.isNullOrBlank()) {
                        selfProviderResult = res
                        liveIface = res.iface
                        break
                    }
                }
                val allowQisiFallback = !com.carup.car.wireless.GuestSoftApLauncher.isLaunching() &&
                    !(Hs5DevicePolicy.isHs5ExclusiveApDevice(appContext) && Hs5DevicePolicy.isAutoApEnabled(appContext))
                liveIface = Hs5DevicePolicy.activeLocalApIface(appContext)
                    ?: if (allowQisiFallback) runCatching { QisiApPath.findAp()?.name }.getOrNull() else null
                if (liveIface != null && (!hasSelfProvider || !Hs5DevicePolicy.isAutoApEnabled(appContext))) break
                if (liveIface != null && selfProviderResult == null) break
                if (System.nanoTime() >= deadlineNanos) break
                // 提速：热点 ready 时由 ConnectWakeup 立即唤醒，否则 500ms 兜底再查
                ConnectWakeup.awaitApReady(500L)
            }
            if (liveIface == null) {
                throw IOException(
                    Hs5LocalApCoordinator.getLastError()
                        .ifBlank { "仪表热点尚未启用，请开启车机热点自启或安装仪表 App 后重试连接" },
                )
            }
            val manager = if (selfProviderResult != null) {
                ExistingNetworkHotspotManager(
                    ssid = selfProviderResult.ssid,
                    passphrase = selfProviderResult.password,
                    channel = selfProviderResult.channel,
                    interfaceNames = listOf(liveIface),
                )
            } else {
                runCatching { ApInfoBridge.refresh(appContext) }
                val snap = ApInfoBridge.resolveLocalApSnapshot(appContext)
                if (snap == null || snap.size < 2 || snap[0].isBlank() || snap[1].length !in 8..63) {
                    throw IOException("仪表热点凭据无效，请重试连接")
                }
                val activeCh = ApInfoBridge.cachedChannelOr(0).takeIf { it > 0 }
                    ?: GuestSoftApLauncher.getActiveChannel().takeIf { it > 0 && ApInfoBridge.isLocalApUp() }
                    ?: config.manualHotspotChannel.coerceIn(0, 196)
                ExistingNetworkHotspotManager(
                    ssid = snap[0],
                    passphrase = snap[1],
                    channel = activeCh,
                    interfaceNames = listOf(liveIface),
                )
            }
            hotspot = manager
            try {
                return manager.start(HOTSPOT_START_TIMEOUT_MILLIS)
            } catch (failure: Exception) {
                if (hotspot === manager) hotspot = null
                closeBestEffort("EXISTING") { manager.close() }
                throw failure
            }
        }
        if (config.wirelessHotspotMode == WirelessHotspotMode.MANUAL &&
            Hs5DevicePolicy.isAutoMode(appContext)
        ) {
            val liveIface = Hs5DevicePolicy.activeLocalApIface(appContext)
            if (liveIface != null) {
                runCatching { ApInfoBridge.refresh(appContext) }
                val snap = ApInfoBridge.resolveLocalApSnapshot(appContext)
                if (snap != null && snap.size >= 2 && snap[0].isNotBlank() && snap[1].length in 8..63) {
                    val activeCh = ApInfoBridge.cachedChannelOr(0).takeIf { it > 0 }
                        ?: GuestSoftApLauncher.getActiveChannel().takeIf { it > 0 && ApInfoBridge.isLocalApUp() }
                        ?: config.manualHotspotChannel.coerceIn(0, 196)
                    val manager = ExistingNetworkHotspotManager(
                        ssid = snap[0],
                        passphrase = snap[1],
                        channel = activeCh,
                        interfaceNames = listOf(liveIface),
                    )
                    hotspot = manager
                    try {
                        return manager.start(HOTSPOT_START_TIMEOUT_MILLIS)
                    } catch (failure: Exception) {
                        if (hotspot === manager) hotspot = null
                        closeBestEffort("HS5_SELF_AP") { manager.close() }
                        if (isStaleWirelessRun(generation)) throw failure
                        debugLog("HS5 self-start AP reuse failed (${failure.message}); falling through to hotspot candidates")
                    }
                }
            }
        }
        // 参照实现 hz.c0() 只启动选定后端；低于 Android 10 时 P2P 才映射为 LocalOnlyHotspot。
        val selectedMode = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            config.wirelessHotspotMode == WirelessHotspotMode.WIFI_P2P
        ) {
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT
        } else {
            config.wirelessHotspotMode
        }
        val candidates = listOf(selectedMode)
        var lastError: Exception? = null
        var lastMode = candidates.first()
        for ((index, hotspotMode) in candidates.withIndex()) {
            lastMode = hotspotMode
            var manager: WirelessHotspotManager? = null
            val timeoutMillis = if (hotspotMode == WirelessHotspotMode.WIFI_P2P) {
                WIFI_P2P_START_TIMEOUT_MILLIS
            } else {
                HOTSPOT_START_TIMEOUT_MILLIS
            }
            try {
                manager = when (hotspotMode) {
                    WirelessHotspotMode.WIFI_P2P -> {
                        // 参照实现 hz.c0() P2P 分支：证书不可用时记录日志并回退固定凭据 DIRECT-xcertplay0000 / xcertplay
                        val credentials = try {
                            mfiCertificateWifiP2pCredentials(mfi.readCertificate())
                        } catch (failure: Exception) {
                            debugLog(
                                "Wi-Fi P2P certificate unavailable (${failure.javaClass.simpleName}: " +
                                    "${failure.message ?: ""}); using fixed credentials: DIRECT-xcertplay0000",
                            )
                            WifiP2pCredentials("DIRECT-xcertplay0000", "xcertplay")
                        }
                        WifiP2pGroupManager(
                            context = appContext,
                            networkName = credentials.ssid,
                            passphrase = credentials.passphrase,
                        )
                    }
                    WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> LocalOnlyHotspotManager(appContext)
                    WirelessHotspotMode.MANUAL -> ManualHotspotManager(
                        context = appContext,
                        ssid = config.manualHotspotSsid
                            ?: throw IOException("Manual hotspot SSID is not configured"),
                        passphrase = config.manualHotspotPassphrase.orEmpty(),
                        band = config.manualHotspotBand,
                        channel = config.manualHotspotChannel,
                        security = config.manualHotspotSecurity,
                    )
                    // TBOX/EXISTING 由 startWirelessHotspot 前置单一后端分支处理，不会进入候选 when
                    WirelessHotspotMode.TBOX -> throw IOException("TBOX hotspot is handled before candidate selection")
                    WirelessHotspotMode.EXISTING -> throw IOException("Existing hotspot is handled before candidate selection")
                }
                hotspot = manager
                return manager.start(timeoutMillis)
            } catch (failure: Exception) {
                if (manager != null) {
                    if (hotspot === manager) hotspot = null
                    closeBestEffort(hotspotMode.name) { manager.close() }
                }
                if (isStaleWirelessRun(generation)) throw failure
                lastError = failure
                if (index < candidates.lastIndex) {
                    val nextMode = candidates[index + 1]
                    debugLog(
                        "wireless hotspot ${hotspotMode.name} failed (${failure.message}); " +
                            "falling back to ${nextMode.name}",
                    )
                }
            }
        }
        throw IOException(
            "Could not establish ${lastMode.name} hotspot: " +
                (lastError?.message ?: lastError?.javaClass?.simpleName ?: "unknown error"),
            lastError,
        )
    }

    private fun awaitWirelessBluetoothReady(generation: Int): Pair<BluetoothAdapter, List<BluetoothDevice>> {
        val adapter = bluetoothAdapter ?: throw IOException("Bluetooth adapter is unavailable")
        if (!adapter.isEnabled && Hs5DevicePolicy.isBtAutoToggleEnabled(appContext)) {
            val requested = runCatching {
                com.carup.car.wireless.ReconnectBackoffPolicy.ensureBtForReconnect(appContext, false)
            }.getOrDefault(false)
            if (requested) {
                debugLog("wireless Bluetooth off -> requested auto-enable")
            }
        }
        // 参照实现 hz.f0()/Q()/lc.java:53-61：等蓝牙可用没有超时（2s 一轮，阶段 / 代际变了才停）。
        // v2 原有 30s 上限是多出来的失败源（到点进 Failed → 宿主 2s 重连），去掉；退出只靠 isStaleWirelessRun。
        var loggedWait = false
        while (true) {
            if (isStaleWirelessRun(generation)) {
                throw IOException("Wireless Bluetooth connection was cancelled")
            }
            if (!adapter.isEnabled && Hs5DevicePolicy.isBtAutoToggleEnabled(appContext)) {
                val retried = runCatching {
                    com.carup.car.wireless.ReconnectBackoffPolicy.ensureBtForReconnect(appContext, false)
                }.getOrDefault(false)
                if (retried) {
                    debugLog("wireless Bluetooth still off -> retried auto-enable")
                }
            }
            if (adapter.isEnabled) {
                val bonded = selectWirelessBluetoothDevicesOrNull(adapter)
                if (!bonded.isNullOrEmpty()) {
                    // 连接 RFCOMM 之前即提前对首选 CarPlay iPhone 屏蔽 HFP-client(16)/A2DP-sink(11) 优先级，
                    // 防止「用户正打着电话上车连接 CarPlay」时原车蓝牙先抢连 HFP 弹出 com.faw.btphone。
                    val primaryMac = bonded.firstOrNull()?.address
                    if (!primaryMac.isNullOrBlank()) {
                        com.carup.car.wireless.CarBtAudioRoleGuard.suppressPeerPriority(
                            appContext,
                            primaryMac,
                            "pre-connect",
                        )
                    }
                    return adapter to bonded
                }
            }
            if (!loggedWait) {
                loggedWait = true
                onStatus(CarPlayStatus.WaitingForPairedIphone)
                debugLog("wireless Bluetooth waiting (1s poll + ACL broadcast wake, no timeout) for adapter & paired iPhone")
            }
            // 提速：参照实现 hz:1027 是一次性 postDelayed(2000)；v2 原为 2s 死等轮询。改为 ACL 广播立即唤醒 + 1s 兜底，
            // BT 开着且已配对 iPhone 时上方已立即返回，这里只影响「等用户开蓝牙/配对」的最坏响应时间。
            ConnectWakeup.awaitBluetooth(1_000L)
        }
    }

    private fun selectWirelessBluetoothDevicesOrNull(adapter: BluetoothAdapter): List<BluetoothDevice>? {
        val bonded = adapter.bondedDevices.orEmpty()
        val hasPhone = bonded.any { it.bluetoothClass?.deviceClass == BluetoothClass.Device.PHONE_SMART }
        return if (hasPhone) selectWirelessBluetoothDevices(adapter) else null
    }

    private fun isStaleWirelessRun(generation: Int): Boolean =
        closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get()

    private fun selectWirelessBluetoothDevices(adapter: BluetoothAdapter): List<BluetoothDevice> {
        val bonded = adapter.bondedDevices.orEmpty()
        val smartPhones = bonded.filter { device ->
            val bluetoothClass = device.bluetoothClass
            debugLog(
                "wireless Bluetooth bonded name=${device.name ?: "unknown"} " +
                    "address=${device.address} class=${bluetoothClass ?: "unknown"} " +
                    "deviceClass=${bluetoothClass?.deviceClass?.toString(16) ?: "unknown"}",
            )
            bluetoothClass?.deviceClass == BluetoothClass.Device.PHONE_SMART
        }
        if (smartPhones.isEmpty()) {
            strictWirelessPreferredMac = null
            throw IOException("No bonded PHONE_SMART devices found; pair an iPhone and retry")
        }
        val preferredMac = com.carup.car.hs5.Hs5DevicePolicy.readPreferredBtMac(appContext).orEmpty().trim()
        val filteredAddresses = filterPreferredWirelessBluetoothAddresses(
            addresses = smartPhones.map { it.address },
            preferredMac = preferredMac,
        )
        val filteredByAddress = smartPhones.associateBy { it.address }
        val candidates = filteredAddresses.mapNotNull(filteredByAddress::get)
        val strictLocked = preferredMac.isNotEmpty() &&
            candidates.size == 1 &&
            candidates[0].address.equals(preferredMac, ignoreCase = true)
        strictWirelessPreferredMac = if (strictLocked) {
            preferredMac.uppercase(java.util.Locale.ROOT)
        } else {
            null
        }
        if (strictLocked && smartPhones.size > 1) {
            debugLog("wireless Bluetooth strict preferred lock active mac=$strictWirelessPreferredMac (filtered ${smartPhones.size} -> 1)")
        }
        // 单台候选手机无需排序，跳过耗时的 BluetoothProfile(HEADSET/A2DP) 代理超时探测（最多可省 6s）。
        if (candidates.size == 1) {
            return candidates
        }
        val directlyConnectedSmartPhones = candidates.filter(::isBluetoothDeviceConnected)
        Log.i(
            IphoneCarPlayConfiguration.TAG,
            "wireless Bluetooth bondedSmartPhones=${candidates.size} " +
                "directlyConnected=${directlyConnectedSmartPhones.size}",
        )
        val connectedAddresses = if (directlyConnectedSmartPhones.isNotEmpty()) {
            directlyConnectedSmartPhones.mapTo(mutableSetOf()) { it.address }
        } else {
            connectedBluetoothDevices(adapter).mapTo(mutableSetOf()) {
                it.address
            }
        }
        // 候选排序：
        //   1) 未在 90s 握手超时降权期内的设备优先（仅当并非全部候选都超时，避免单手机场景受阻；防止旁机连上 RFCOMM 却不拉 AirPlay 时饿死主手机）；
        //   2) 用户明确选定的 preferredBtMac；
        //   3) 当前物理蓝牙已连接设备（connectedAddresses）；
        //   4) 上次真正完成 AirPlay 建链的设备（KEY_LAST_CONNECTED_MAC，仅在 onSessionActive 写入）；
        //   5) 蓝牙地址升序。
        val lastConnectedMac = runCatching {
            appContext.getSharedPreferences(PREFS_BT_PREF, Context.MODE_PRIVATE)
                .getString(KEY_LAST_CONNECTED_MAC, null)?.trim().orEmpty()
        }.getOrDefault("").orEmpty()
        val timedOutPeers = activeWirelessHandshakeTimedOutPeers()
        debugLog(
            "wireless RFCOMM candidate order preferred=$preferredMac lastConnected=$lastConnectedMac " +
                "connected=[${connectedAddresses.joinToString(",")}] " +
                "timedOut=[${timedOutPeers.joinToString(",")}]",
        )
        val orderedAddresses = orderWirelessBluetoothAddresses(
            addresses = candidates.map { it.address },
            connectedAddresses = connectedAddresses,
            preferredMac = preferredMac,
            lastConnectedMac = lastConnectedMac,
            timedOutAddresses = timedOutPeers,
        )
        val byAddress = candidates.associateBy { it.address }
        return orderedAddresses.mapNotNull(byAddress::get)
    }

    private fun connectWirelessBluetoothDevices(
        devices: List<BluetoothDevice>,
        generation: Int,
    ): Iap2Session {
        var lastFailure: Exception? = null
        // Reference implementation hz.s (hz.java:2021-2076): one pass over the candidates; each device gets exactly one
        // createRfcommSocketToServiceRecord + 15s bounded connect (hz.r :1988-2019); a failed attempt
        // closes the bootstrap transport and moves on; after the last candidate throw IOException
        // "Could not open iAP2 over Bluetooth with any of N bonded PHONE_SMART devices". There is no
        // insecure-RFCOMM second pass and no internal retry (ny，字节码 758 calls hz.s once).
        for ((index, device) in devices.withIndex()) {
            if (isStaleWirelessRun(generation)) {
                throw IOException("Wireless Bluetooth connection was cancelled")
            }
            onStatus(CarPlayStatus.ConnectingBluetooth)
            debugLog(
                "wireless RFCOMM attempt=${index + 1}/${devices.size} " +
                    "name=${device.name ?: "unknown"} address=${device.address} " +
                    "uuid=$IAP2_IPHONE_UUID",
            )
            try {
                val uuid = UUID.fromString(IAP2_IPHONE_UUID)
                val socket = runCatching { bluetoothAdapter?.cancelDiscovery() }
                    .let { device.createRfcommSocketToServiceRecord(uuid) }
                    .also(::replaceBluetoothSocket)
                    .also { connectBluetoothSocket(it, device.address) }
                if (isStaleWirelessRun(generation)) {
                    throw IOException("Wireless Bluetooth connection was cancelled")
                }
                wirelessRfcommPeerMac = device.address
                wirelessAirPlayPeerSeenMac = null
                debugLog("wireless RFCOMM connected address=${device.address}")
                // 本车蓝牙栈角色的看守（CarBtAudioRoleGuard，商家 ny case 1 的本车落地）：对端手机地址已知即开始，
                // 原厂蓝牙栈在会话建立前就自行连手机 A2DP 时立刻断开。门控与商家同款抑制一致（bt_auto_toggle）。
                if (Hs5DevicePolicy.isBtAutoToggleEnabled(appContext)) {
                    com.carup.car.wireless.CarBtAudioRoleGuard.begin(appContext, device.address)
                }
                val stream = BluetoothRfcommDuplexStream(socket).also { bluetoothStream = it }
                val channel = Iap2Session.openWireless(
                    stream,
                    traceContext = "wireless-rfcomm",
                    onTrace = ::debugLog,
                ).also { csm = it }
                debugLog("wireless iAP2 CSM channel opened address=${device.address}")
                return channel
            } catch (error: Exception) {
                closeBluetoothBootstrapTransport()
                if (isStaleWirelessRun(generation)) throw error
                lastFailure = error
                debugLog("wireless RFCOMM attempt failed address=${device.address}", error)
            }
        }
        throw IOException(
            "Could not open iAP2 over Bluetooth with any of ${devices.size} bonded PHONE_SMART devices",
            lastFailure,
        )
    }

    private fun connectBluetoothSocket(socket: BluetoothSocket, address: String) {
        val result = AtomicReference<Throwable?>()
        val connected = CountDownLatch(1)
        Thread(
            {
                try {
                    socket.connect()
                } catch (error: Throwable) {
                    result.set(error)
                } finally {
                    connected.countDown()
                }
            },
            "wireless-rfcomm-connect",
        ).apply {
            isDaemon = true
            start()
        }
        val completed = try {
            connected.await(RFCOMM_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { socket.close() }
            throw IOException("Interrupted while connecting RFCOMM to $address", error)
        }
        if (!completed) {
            debugLog(
                "wireless RFCOMM connect timed out after " +
                    "${RFCOMM_CONNECT_TIMEOUT_MILLIS}ms address=$address",
            )
            runCatching { socket.close() }
            throw IOException(
                "Timed out after ${RFCOMM_CONNECT_TIMEOUT_MILLIS}ms connecting RFCOMM to $address",
            )
        }
        when (val failure = result.get()) {
            null -> Unit
            is IOException -> throw failure
            else -> throw IOException("Could not connect RFCOMM to $address", failure)
        }
    }

    private fun closeWirelessStack(service: CarPlayVpnService? = vpnService) {
        media.setIapTunnelHandler(null)
        val activeTunnel = wirelessTunnelChannel
        wirelessTunnelChannel = null
        if (activeTunnel != null) closeBestEffort("tunneled iAP2 link") { activeTunnel.close() }

        closeBluetoothBootstrapTransport()

        DirectedBonjour.setControlEndpointListener(null)
        val activeTboxDiscovery = tboxDiscovery
        tboxDiscovery = null
        if (activeTboxDiscovery != null) {
            closeBestEffort("TBOX discovery") { activeTboxDiscovery.close() }
        }
        val activeBonjour = bonjour
        bonjour = null
        if (activeBonjour != null) closeBestEffort("Bonjour") { activeBonjour.close() }

        val activeHotspot = hotspot
        hotspot = null
        if (activeHotspot != null) closeBestEffort("wireless hotspot") { activeHotspot.close() }
        wirelessIdentification = null
        wirelessAirPlayEndpoint = null
        wirelessRfcommPeerMac = null
        wirelessAirPlayPeerSeenMac = null
        com.carup.car.wireless.CarBtAudioRoleGuard.end(appContext)
        wirelessHandoffRequested.set(false)
        wirelessTunnelReady.set(false)
        wirelessActiveReported.set(false)

        if (service != null) closeBestEffort("AirPlay service") { service.detach() }
    }

    private fun isBluetoothDeviceConnected(device: BluetoothDevice): Boolean = try {
        val method = BluetoothDevice::class.java.getMethod("isConnected")
        method.invoke(device) as? Boolean == true
    } catch (error: ReflectiveOperationException) {
        false
    } catch (error: RuntimeException) {
        Log.w(IphoneCarPlayConfiguration.TAG, "Could not read Bluetooth connection state", error)
        false
    }

    private fun connectedBluetoothDevices(adapter: BluetoothAdapter): Set<BluetoothDevice> =
        buildSet {
            addAll(connectedBluetoothDevices(adapter, BluetoothProfile.HEADSET, BluetoothHeadset::class.java))
            addAll(connectedBluetoothDevices(adapter, BluetoothProfile.A2DP, BluetoothA2dp::class.java))
        }

    private fun <T : BluetoothProfile> connectedBluetoothDevices(
        adapter: BluetoothAdapter,
        profile: Int,
        profileClass: Class<T>,
    ): Set<BluetoothDevice> {
        val latch = CountDownLatch(1)
        val devices = java.util.Collections.synchronizedSet(mutableSetOf<BluetoothDevice>())
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                try {
                    if (profileClass.isInstance(proxy)) {
                        devices.addAll(proxy.connectedDevices.orEmpty())
                    }
                } catch (error: SecurityException) {
                    // 参照实现 dz.java:38-43：受 vr0.b 门控
                    logWIfDiagnostic("Could not read connected Bluetooth devices", error)
                } finally {
                    adapter.closeProfileProxy(profileId, proxy)
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(profileId: Int) {
                latch.countDown()
            }
        }
        if (!adapter.getProfileProxy(appContext, listener, profile)) return emptySet()
        if (!latch.await(3, TimeUnit.SECONDS)) {
            // 参照实现 hz.java:2085-2091：受 vr0.b 门控
            logWIfDiagnostic("Timed out reading Bluetooth profile $profile")
        }
        return synchronized(devices) { devices.toSet() }
    }

    @Suppress("DEPRECATION")
    private fun accessoryBluetoothMac(adapter: BluetoothAdapter?): String {
        val adapterAddress = try {
            adapter?.address
        } catch (_: SecurityException) {
            null
        }
        val secureAddress = runCatching {
            Settings.Secure.getString(appContext.contentResolver, "bluetooth_address")
        }.getOrNull()
        val sysfsAddress = sysfsBluetoothAddress()
        val resolved = resolveAccessoryBluetoothMac(adapterAddress, secureAddress, airPlayConfig.btMac, sysfsAddress)
        val source = when (resolved) {
            adapterAddress -> "adapter"
            secureAddress -> "secure-setting"
            sysfsAddress -> "sysfs"
            else -> "config-default"
        }
        // 来源进日志（不在这里重复打地址，上一行 localBt= 已有）：车机上若仍是 config-default，
        // 说明三级都读不到真实地址，/info 的 bluetoothIDs 就还是配置默认值。
        debugLog("accessory bluetooth mac source=$source")
        return resolved
    }

    private fun hostAddressText(address: InetAddress): String {
        val text = address.hostAddress?.substringBefore('%')
        if (text.isNullOrBlank()) {
            throw IOException("LocalOnlyHotspot host address is unavailable")
        }
        return text
    }

    /** 参照实现 vr0.b 门控的告警日志（dz.java:38-43、hz.java:2085-2091、ny.java case 1）。 */
    private fun logWIfDiagnostic(message: String, error: Throwable? = null) {
        if (!isDiagnosticLoggingEnabled(appContext)) return
        Log.w(IphoneCarPlayConfiguration.TAG, message, error)
    }

    private fun closeBestEffort(name: String, close: () -> Unit) {
        try {
            close()
        } catch (error: Throwable) {
            debugLog("$name teardown failed", error)
        }
    }

    private fun attachVpn(ncm: NcmUsbBridge, hostMac: ByteArray): Boolean {
        onStatus(CarPlayStatus.AttachingNetwork)
        val service = awaitVpnService() ?: run {
            debugLog("wired VPN service bind failed")
            ncm.close()
            return false
        }
        debugLog("wired VPN service bound; attaching NCM transport")
        // 参照实现 qy case 0（qy.java:19-24，hz.java:1414 取用）：有线 attach 也用适配器实际蓝牙地址覆盖 btMac，
        // /info 的 bluetoothIDs 随之变成实际地址（此前是有线写死的占位地址）。
        val wiredConfig = airPlayConfig.withWiredBluetoothMac(
            accessoryBluetoothMac(bluetoothAdapter),
        )
        val result = try {
            service.attach(
                ncm = ncm,
                linkLocal = config.linkLocal,
                hostMac = hostMac,
                config = wiredConfig,
                identity = identity,
                pairings = pairings,
                mfi = mfiSession?.client,
                listener = sessionListener,
                media = media,
            )
        } catch (error: Throwable) {
            ncm.close()
            onStatus(CarPlayStatus.Failed(error.message ?: error.javaClass.simpleName))
            return false
        }
        return when (result) {
            CarPlayVpnService.AttachResult.Started -> {
                debugLog("wired VPN/NCM transport attach result=started")
                true
            }
            CarPlayVpnService.AttachResult.AlreadyStarted -> {
                debugLog("wired VPN/NCM transport attach result=already-started")
                ncm.close()
                false
            }
            is CarPlayVpnService.AttachResult.Failed -> {
                debugLog("wired VPN/NCM transport attach result=failed ${result.message}")
                ncm.close()
                onStatus(CarPlayStatus.Failed(result.message))
                false
            }
        }
    }

    private fun ByteArray.macString(): String =
        joinToString(":") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun withUltraThemeAsset(base: Iap2IdentificationConfig): Iap2IdentificationConfig {
        if (base.themeAssetIdentity != null) return base
        val themeId = runCatching {
            com.carup.car.ultra.UltraInfoInjector.activeThemeAssetIdentity(appContext)
        }.getOrNull()
        val parsed = com.shilapi.xcertplay.transport.Iap2ThemeAssetIdentity.parseOrNull(themeId)
            ?: return base
        return base.copy(themeAssetIdentity = parsed)
    }

    private fun awaitVpnService(): CarPlayVpnService? {
        vpnService?.let { return it }
        bindVpn()
        return try {
            if (vpnLatch.await(VPN_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) vpnService else null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    private fun bindVpn() {
        if (vpnBound) return
        vpnBound = true
        vpnLatch = CountDownLatch(1)
        try {
            val intent = Intent(appContext, CarPlayVpnService::class.java)
            if (!appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)) {
                vpnBound = false
                vpnLatch.countDown()
            }
        } catch (_: Throwable) {
            vpnBound = false
            vpnLatch.countDown()
        }
    }

    private fun unbindVpn() {
        if (!vpnBound) return
        vpnBound = false
        try {
            appContext.unbindService(serviceConnection)
        } catch (_: Exception) {
            // The service may have already been unbound.
        }
        vpnService = null
    }

    private fun closeReceivers() {
        listOfNotNull(permissionCloseable, attachCloseable, detachCloseable, ch341PermissionCloseable).forEach {
            try {
                it.close()
            } catch (_: Exception) {
                // Receiver is already unregistered.
            }
        }
        permissionCloseable = null
        attachCloseable = null
        detachCloseable = null
        ch341PermissionCloseable = null
    }

    private fun closeMfiSession() {
        val session = mfiSession
        mfiSession = null
        if (session != null) {
            executor.execute {
                try {
                    session.close()
                } catch (_: Exception) {
                    // Best effort.
                }
            }
        }
    }

    private fun fail(error: Throwable) {
        if (closed) return
        onStatus(CarPlayStatus.Failed(error.message ?: error.javaClass.simpleName))
    }

    private fun debugLog(message: String) {
        Log.i(IphoneCarPlayConfiguration.TAG, message)
        try {
            uiListener?.onDebugLog(message)
        } catch (error: Exception) {
            Log.w(IphoneCarPlayConfiguration.TAG, "debug log callback failed", error)
        }
    }

    private fun debugLog(message: String, error: Throwable) {
        Log.w(IphoneCarPlayConfiguration.TAG, message, error)
        try {
            uiListener?.onDebugLog(
                "$message: ${error.message ?: error.javaClass.simpleName}",
            )
        } catch (callbackError: Exception) {
            Log.w(IphoneCarPlayConfiguration.TAG, "debug log callback failed", callbackError)
        }
    }

    private fun onStatus(status: CarPlayStatus) {
        if (closed) return
        mainHandler.post {
            if (!closed && status != lastReportedStatus) {
                lastReportedStatus = status
                uiListener?.onDebugLog(status.debugLogMessage())
                uiStatusReporter?.invoke(status)
            }
        }
    }

    private fun CarPlayStatus.debugLogMessage(): String = when (this) {
        CarPlayStatus.DiscoveringMfi ->
            "STEP mfi/start: preparing the configured MFi authentication provider"
        CarPlayStatus.WaitingForMfi ->
            "STEP mfi/wait: MFi coprocessor not present; polling"
        CarPlayStatus.RequestingMfiPermission ->
            "STEP mfi/permission: requesting CH341 USB access"
        CarPlayStatus.MfiReady ->
            "STEP mfi/ready: MFi authentication provider is ready"
        CarPlayStatus.StartingHotspot ->
            "STEP wifi/ap: starting the wireless CarPlay access point"
        is CarPlayStatus.HotspotReady ->
            "STEP wifi/ap-ready: backend=$backend ssid=$ssid band=$band " +
                "channel=$channel bssid=$bssid address=$address"
        CarPlayStatus.WaitingForPairedIphone ->
            "STEP bt/select: waiting for a paired or connected iPhone"
        CarPlayStatus.ConnectingBluetooth ->
            "STEP bt/rfcomm: connecting to the iPhone iAP2 RFCOMM service"
        CarPlayStatus.RunningWireless ->
            "STEP iap2/wireless: Bluetooth control loop running"
        CarPlayStatus.WirelessActive ->
            "STEP handoff/complete: tunnel iAP2 ready; Bluetooth bootstrap released"
        CarPlayStatus.DiscoveringIphone ->
            "STEP usb/discover: searching for an iPhone USB device"
        CarPlayStatus.WaitingForIphone ->
            "STEP usb/wait: iPhone USB device not present; polling"
        CarPlayStatus.RequestingIphonePermission ->
            "STEP usb/permission: requesting USB access to the iPhone"
        CarPlayStatus.WaitingForReenumeration ->
            "STEP usb/reenum: waiting for the CarPlay USB configuration"
        CarPlayStatus.SelectingConfiguration ->
            "STEP usb/config: selecting the iPhone CarPlay configuration"
        CarPlayStatus.OpeningDataPaths ->
            "STEP usb/data: opening iAP2 and NCM USB data paths"
        CarPlayStatus.Pairing ->
            "STEP lockdown/pair: loading or creating the pairing record"
        CarPlayStatus.ConnectingControl ->
            "STEP lockdown/carkit: opening com.apple.carkit.service"
        CarPlayStatus.AttachingNetwork ->
            "STEP network/attach: attaching the AirPlay network transport"
        CarPlayStatus.RunningControl ->
            "STEP iap2/wired: wired iAP2 control loop running"
        CarPlayStatus.ControlEnded ->
            "STEP control/end: the control window ended"
        is CarPlayStatus.Failed ->
            "ERROR $message"
    }

    companion object {
        private const val NOW_PLAYING_UPDATE = 0x5001
        private const val PREFS_BT_PREF = "carup_bt_pref"
        private const val KEY_LAST_CONNECTED_MAC = "last_connected_mac"
        internal const val MEDIA_REMOTE_SEND_TIMEOUT_MILLIS = 250L
        internal const val MEDIA_KEY_EXPIRY_MILLIS = 350L
        private const val HID_REPORT_HOLD_MILLIS = 50L
        internal const val IAP2_IPHONE_UUID = "00000000-deca-fade-deca-deafdecacafe"
        private const val HOTSPOT_START_TIMEOUT_MILLIS = 60_000L
        private const val WIFI_P2P_START_TIMEOUT_MILLIS = 20_000L
        private const val PAIR_TIMEOUT_MILLIS = 5 * 60_000L
        private const val VPN_CONNECT_TIMEOUT_MILLIS = 10_000L
        private const val CONTROL_BRING_UP_TIMEOUT_MILLIS = 5 * 60_000L
        private const val PERMISSION_POLL_INTERVAL_MILLIS = 500L
        private const val PERMISSION_POLL_TIMEOUT_MILLIS = 120_000L
        private const val DEVICE_AVAILABILITY_POLL_INTERVAL_MILLIS = 2_000L
        private const val WIRED_HANDSHAKE_WATCHDOG_MILLIS = 20_000L
        private const val WIRELESS_HANDOFF_TIMEOUT_MILLIS = 45_000L
        private const val WIRELESS_HANDOFF_REANNOUNCE_MILLIS = 10_000L
        private const val WIRELESS_HANDOFF_NO_SESSION_WATCHDOG_MILLIS = 20_000L
        internal const val HANDSHAKE_TIMEOUT_PEER_COOLDOWN_MILLIS = 90_000L
        private const val TUNNEL_CLOSE_DEFER_MILLIS = 3_000L
        private const val RFCOMM_CONNECT_TIMEOUT_MILLIS = 15_000L
        private const val MAXIMUM_REENUMERATION_ATTEMPTS = 2
        private const val EXECUTOR_CLOSE_TIMEOUT_MILLIS = 2_000L

        private val wirelessHandshakeTimedOutPeers = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private data class PreActiveTeardownStreak(val count: Int, val lastAtMs: Long)
        private val wirelessPreActiveTeardownStreaks = java.util.concurrent.ConcurrentHashMap<String, PreActiveTeardownStreak>()

        internal fun markWirelessHandshakeTimedOut(
            mac: String,
            nowMs: Long = android.os.SystemClock.elapsedRealtime(),
        ) {
            val normalized = mac.trim().uppercase(java.util.Locale.ROOT)
            if (normalized.isEmpty()) return
            wirelessHandshakeTimedOutPeers[normalized] = nowMs + HANDSHAKE_TIMEOUT_PEER_COOLDOWN_MILLIS
        }

        internal fun activeWirelessHandshakeTimedOutPeers(
            nowMs: Long = android.os.SystemClock.elapsedRealtime(),
        ): Set<String> {
            val active = LinkedHashSet<String>()
            val it = wirelessHandshakeTimedOutPeers.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.value <= nowMs) {
                    it.remove()
                } else {
                    active.add(entry.key)
                }
            }
            return active
        }

        internal fun clearWirelessWatchdogCooldown(mac: String? = null) {
            if (mac.isNullOrBlank()) {
                wirelessHandshakeTimedOutPeers.clear()
            } else {
                wirelessHandshakeTimedOutPeers.remove(mac.trim().uppercase(java.util.Locale.ROOT))
            }
        }

        internal fun recordWirelessPreActiveTeardown(
            mac: String?,
            nowMs: Long = android.os.SystemClock.elapsedRealtime(),
        ): Int {
            val key = mac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty().ifEmpty { "*" }
            val updated = wirelessPreActiveTeardownStreaks.compute(key) { _, prev ->
                val nextCount = if (prev != null && nowMs - prev.lastAtMs < PRE_ACTIVE_TEARDOWN_STREAK_TTL_MILLIS) {
                    prev.count + 1
                } else {
                    1
                }
                PreActiveTeardownStreak(nextCount, nowMs)
            }
            return updated?.count ?: 1
        }

        fun currentWirelessPreActiveTeardownStreak(
            mac: String? = null,
            nowMs: Long = android.os.SystemClock.elapsedRealtime(),
        ): Int {
            var maxStreak = 0
            val targetKey = mac?.trim()?.uppercase(java.util.Locale.ROOT)?.takeIf { it.isNotEmpty() }
            val it = wirelessPreActiveTeardownStreaks.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (nowMs - entry.value.lastAtMs >= PRE_ACTIVE_TEARDOWN_STREAK_TTL_MILLIS) {
                    it.remove()
                } else if (targetKey == null || entry.key == targetKey) {
                    if (entry.value.count > maxStreak) {
                        maxStreak = entry.value.count
                    }
                }
            }
            return maxStreak
        }

        fun preActiveTeardownHostReconnectDelayMillis(streak: Int): Long = when {
            streak <= 3 -> PRE_ACTIVE_TEARDOWN_HOST_BACKOFF_STEP1_MILLIS
            streak == 4 -> PRE_ACTIVE_TEARDOWN_HOST_BACKOFF_STEP2_MILLIS
            else -> PRE_ACTIVE_TEARDOWN_HOST_BACKOFF_MAX_MILLIS
        }

        fun clearWirelessHandshakeCooldown(mac: String? = null) {
            clearWirelessWatchdogCooldown(mac)
            if (mac.isNullOrBlank()) {
                wirelessPreActiveTeardownStreaks.clear()
            } else {
                wirelessPreActiveTeardownStreaks.remove(mac.trim().uppercase(java.util.Locale.ROOT))
            }
        }
    }
}

internal fun filterPreferredWirelessBluetoothAddresses(
    addresses: List<String>,
    preferredMac: String,
): List<String> {
    val normalizedPreferred = preferredMac.trim().uppercase(java.util.Locale.ROOT)
    if (normalizedPreferred.isEmpty() || addresses.size <= 1) return addresses
    val matched = addresses.filter { it.trim().uppercase(java.util.Locale.ROOT) == normalizedPreferred }
    return if (matched.isNotEmpty()) matched else addresses
}

private fun normalizeIpLiteral(ip: String?): String {
    val trimmed = ip?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
    return trimmed.removePrefix("::ffff:")
}

internal fun isAirPlayTcpPeerAccepted(
    hasOtherActiveLiveSession: Boolean,
    activeRemoteIp: String?,
    candidateRemoteIp: String?,
): Boolean {
    if (!hasOtherActiveLiveSession) return true
    val active = normalizeIpLiteral(activeRemoteIp)
    val candidate = normalizeIpLiteral(candidateRemoteIp)
    if (active.isEmpty() || candidate.isEmpty()) return false
    return active == candidate
}

internal fun isAirPlayPeerAuthorized(
    hasOtherActiveSession: Boolean,
    activeControllerId: String?,
    activeDeviceBtMac: String?,
    activeRemoteIp: String?,
    candidateControllerId: String?,
    candidateDeviceBtMac: String?,
    candidateRemoteIp: String?,
    strictPreferredBtMac: String?,
    requireDeviceBtMac: Boolean = false,
): Boolean {
    val candMac = candidateDeviceBtMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    val strictMac = strictPreferredBtMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    if (strictMac.isNotEmpty()) {
        if (candMac.isNotEmpty() && candMac != strictMac) return false
        if (requireDeviceBtMac && candMac.isEmpty()) return false
    }
    if (!hasOtherActiveSession) return true
    val actMac = activeDeviceBtMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    if (actMac.isNotEmpty() && candMac.isNotEmpty()) {
        return actMac == candMac
    }
    val actCtrl = activeControllerId?.trim().orEmpty()
    val candCtrl = candidateControllerId?.trim().orEmpty()
    if (actCtrl.isNotEmpty() && candCtrl.isNotEmpty()) {
        return actCtrl.equals(candCtrl, ignoreCase = true)
    }
    val actIp = normalizeIpLiteral(activeRemoteIp)
    val candIp = normalizeIpLiteral(candidateRemoteIp)
    if (actIp.isNotEmpty() && candIp.isNotEmpty()) {
        return actIp == candIp
    }
    return false
}

internal fun shouldAcceptBonjourBluetoothId(
    bluetoothId: String?,
    strictPreferredBtMac: String?,
    activeRfcommPeerMac: String?,
): Boolean {
    val peerId = bluetoothId?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    val strictMac = strictPreferredBtMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    if (strictMac.isNotEmpty()) {
        return peerId.isNotEmpty() && peerId == strictMac
    }
    if (peerId.isEmpty()) return true
    val rfcommMac = activeRfcommPeerMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    if (rfcommMac.isNotEmpty()) {
        return peerId == rfcommMac
    }
    return true
}

internal fun orderWirelessBluetoothAddresses(
    addresses: List<String>,
    connectedAddresses: Set<String>,
    preferredMac: String,
    lastConnectedMac: String,
    timedOutAddresses: Set<String>,
): List<String> {
    if (addresses.size <= 1) return addresses
    val normalizedConnected = connectedAddresses.mapTo(HashSet()) { it.trim().uppercase(java.util.Locale.ROOT) }
    val normalizedTimedOut = timedOutAddresses.mapTo(HashSet()) { it.trim().uppercase(java.util.Locale.ROOT) }
    val normalizedPreferred = preferredMac.trim().uppercase(java.util.Locale.ROOT)
    val normalizedLast = lastConnectedMac.trim().uppercase(java.util.Locale.ROOT)
    val allTimedOut = addresses.all { it.trim().uppercase(java.util.Locale.ROOT) in normalizedTimedOut }
    val effectiveTimedOut = if (allTimedOut) emptySet() else normalizedTimedOut
    return addresses.sortedWith(
        compareBy<String> { it.trim().uppercase(java.util.Locale.ROOT) in effectiveTimedOut }
            .thenByDescending { normalizedPreferred.isNotEmpty() && it.trim().uppercase(java.util.Locale.ROOT) == normalizedPreferred }
            .thenByDescending { it.trim().uppercase(java.util.Locale.ROOT) in normalizedConnected }
            .thenByDescending { normalizedLast.isNotEmpty() && it.trim().uppercase(java.util.Locale.ROOT) == normalizedLast }
            .thenBy { it },
    )
}

internal fun isMediaKeyExpired(enqueuedAtMillis: Long, nowMillis: Long): Boolean =
    nowMillis - enqueuedAtMillis > CarPlayController.MEDIA_KEY_EXPIRY_MILLIS

/** 参照实现 sy（字节码 51-55）：`(now - 入队时刻) / 1000000 > 350` 才过期，等于 350 仍发送。 */
internal fun isAirPlayMediaKeyExpired(elapsedMs: Long): Boolean =
    elapsedMs > CarPlayController.MEDIA_KEY_EXPIRY_MILLIS

/**
 * AirPlay HID media 报文值（参照实现 `g6` 描述符：1=Play、2=Pause、3=Play/Pause、4=Next、5=Previous）。
 * `KEYCODE_MEDIA_STOP(86)` 不在映射里：参照实现 `l00（字节码 3250-3567）` 的比较链没有 86，不拦、交回系统。
 * PLAY(126) → 1、PAUSE(127) → 2 保留 v2 写法（参照实现把两者接反，判定为参照实现笔误）。
 */
internal fun airPlayMediaCommand(keyCode: Int): Int? = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY -> 1
    KeyEvent.KEYCODE_MEDIA_PAUSE -> 2
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> 3
    KeyEvent.KEYCODE_MEDIA_NEXT -> 4
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> 5
    else -> null
}

/** 参照实现 `kh1`：可经 iAP2 兜底的四个媒体键；PLAY_PAUSE(3) 只走 AirPlay。 */
internal fun iap2MediaFallbackCommand(keyCode: Int): Iap2MediaRemoteCommand? = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY -> Iap2MediaRemoteCommand.PLAY
    KeyEvent.KEYCODE_MEDIA_PAUSE -> Iap2MediaRemoteCommand.PAUSE
    KeyEvent.KEYCODE_MEDIA_NEXT -> Iap2MediaRemoteCommand.NEXT
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Iap2MediaRemoteCommand.PREVIOUS
    else -> null
}

/**
 * 参照实现 qy case 0（qy.java:19-24）：有线 attach 时用适配器实际蓝牙地址覆盖配置里的 btMac；
 * 实际地址取不到（hz.E() 返回 null）或与配置相同就不动配置。
 */
internal fun AirPlayConfig.withWiredBluetoothMac(adapterMac: String?): AirPlayConfig {
    if (adapterMac == null || adapterMac == btMac) return this
    return copy(btMac = adapterMac)
}

/**
 * 参照实现等仪表热点就绪的三种失败文案：
 * - 预算耗尽（my.java:36-37）：`等待仪表热点就绪超时，请确认仪表 WiFi 已开启后重试`
 * - 仪表 App 不在或未受信、读不到配置（hz.java:1509-1515，对应「读到 null」）：`仪表热点尚未启用，请安装仪表 App 并开启 WiFi 后重试连接`
 * - 其余读取失败（jn1.java:72-76）：`仪表热点尚未就绪，请在仪表 App 开启 WiFi，等待热点启动后重试`
 *
 * [providerPresent] 为 null 表示没读到结果。hs5 `readWithRetry` 的预算耗尽 reason 形如 `timeout:<最后一轮原因>`。
 */
internal fun clusterHotspotFailureMessage(providerPresent: Boolean?, reason: String?): String {
    if (providerPresent == null || !providerPresent) {
        return "仪表热点尚未启用，请安装仪表 App 并开启 WiFi 后重试连接"
    }
    if (reason != null && reason.startsWith("timeout:")) {
        return "等待仪表热点就绪超时，请确认仪表 WiFi 已开启后重试"
    }
    return "仪表热点尚未就绪，请在仪表 App 开启 WiFi，等待热点启动后重试"
}

/** 参照实现 wy.java:26 / 有线看门狗共用的失败原因原文。 */
internal const val HANDSHAKE_WATCHDOG_MESSAGE = "握手看门狗：carplay-start 后 20s 无 AirPlay 会话，重新握手"

/** 参照实现 wy.java:24：!F0 && token==O0 && L0==null（未过期且仍无 AirPlay 会话）→ Failed；无线、有线同一条路径。 */
internal fun shouldFailHandshakeWatchdog(stale: Boolean, hasAirPlaySession: Boolean): Boolean =
    !stale && !hasAirPlaySession

/**
 * 20s 握手看门狗触发时，仅对「连上 RFCOMM 却完全未到达 AirPlay SETUP」的无响应旁机做 90s 降权轮转；
 * 若对端手机已经完成 /pair-verify + SETUP（证明蓝牙与热点双通，只是手机侧尚未放行 /info），
 * 不应将其降权排到离线旁机之后白等 30+ 秒。
 */
internal fun shouldDemoteWirelessPeerOnWatchdog(
    rfcommPeerMac: String?,
    airPlayPeerMac: String?,
): Boolean {
    val rfcomm = rfcommPeerMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    if (rfcomm.isEmpty()) return false
    val airplay = airPlayPeerMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    return airplay.isEmpty() || airplay != rfcomm
}

internal const val PRE_ACTIVE_TEARDOWN_FAST_RECOVER_MILLIS = 2_000L
internal const val PRE_ACTIVE_TEARDOWN_SECOND_RETRY_MILLIS = 6_000L
internal const val PRE_ACTIVE_TEARDOWN_STREAK_TTL_MILLIS = 120_000L
internal const val PRE_ACTIVE_TEARDOWN_HOST_BACKOFF_STEP1_MILLIS = 8_000L
internal const val PRE_ACTIVE_TEARDOWN_HOST_BACKOFF_STEP2_MILLIS = 12_000L
internal const val PRE_ACTIVE_TEARDOWN_HOST_BACKOFF_MAX_MILLIS = 15_000L
internal const val MAX_SILENT_PRE_ACTIVE_TEARDOWN_RETRIES = 2
const val PRE_ACTIVE_TEARDOWN_FAST_RECOVER_MESSAGE =
    "对端在 AirPlay SETUP 阶段主动断开，已放缓重连"

/**
 * 连续出现「SETUP 200 OK 后未发 GET /info 即 TEARDOWN」时的静默等待节奏：
 * - 第 1 次保持 2s 快恢（不影响偶发竞态秒连）；
 * - 第 2 次放缓至 6s，给 iPhone 蓝牙/CarPlay 守护进程喘息窗口，避免每 2s 拆 RFCOMM 打成 HCI_ERR_AUTH_FAILURE；
 * - 第 3 次起等待 2s 确认对端未自行重连后立即上报宿主并显示解锁/Wi-Fi 引导，由宿主执行 8s → 12s → 15s 退避重连。
 */
internal fun preActiveTeardownSilentRecoveryDelayMillis(streak: Int): Long = when {
    streak <= 1 -> PRE_ACTIVE_TEARDOWN_FAST_RECOVER_MILLIS
    streak == 2 -> PRE_ACTIVE_TEARDOWN_SECOND_RETRY_MILLIS
    else -> PRE_ACTIVE_TEARDOWN_FAST_RECOVER_MILLIS
}

/**
 * 无线建链期间，若当前已连上 RFCOMM 的主力手机已完成 Pair-Verify + SETUP（即 session.deviceBtMac
 * 与 wirelessRfcommPeerMac 一致），却在进入 active 前发来 TEARDOWN 关闭控制连接，不再白白死等剩余
 * 14~15 秒的 20s 看门狗；短暂等待 2s 确认对端未主动重建后即快速重连（且不降权该手机）。
 * 陌生探针或尚未走到 SETUP（deviceBtMac 为空）的连接保持原样忽略，不干扰主流程。
 */
internal fun shouldFastRecoverPreActiveTeardown(
    isWireless: Boolean,
    closed: Boolean,
    wasActive: Boolean,
    hasOtherActive: Boolean,
    rfcommPeerMac: String?,
    sessionDeviceBtMac: String?,
): Boolean {
    if (!isWireless || closed || wasActive || hasOtherActive) return false
    val rfcomm = rfcommPeerMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    val peer = sessionDeviceBtMac?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    return rfcomm.isNotEmpty() && peer.isNotEmpty() && rfcomm == peer
}

/**
 * 参照实现 ny.java:262：!(th instanceof IOException) || !z2 || e1.get() || g1.incrementAndGet() > 1 → 对外 Failed；
 * 否则（IOException、MFi client 可用、隧道尚未 handoff、本次连接内部重试计数为 0）内部自动重试 1 次。
 */
internal fun shouldRetryWirelessBringUp(
    error: Throwable,
    mfiAvailable: Boolean,
    tunnelHandoffActive: Boolean,
    internalRetries: Int,
): Boolean = error is IOException && mfiAvailable && !tunnelHandoffActive && internalRetries == 0

/**
 * 参照实现 oc（字节码 664-728）：每 2000ms 调一次 awaitTermination，直到返回 true；首次超时回调一次。
 * 等待线程被中断时置回中断标志并返回 false（参照实现同样就此结束等待）。
 */
internal inline fun awaitExecutorTerminated(
    pollMillis: Long,
    await: (Long) -> Boolean,
    onFirstTimeout: () -> Unit,
): Boolean {
    var loggedWait = false
    while (true) {
        val terminated = try {
            await(pollMillis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
        if (terminated) return true
        if (!loggedWait) {
            loggedWait = true
            onFirstTimeout()
        }
    }
}

internal fun isInvalidPairRecordError(error: Throwable): Boolean {
    var cause: Throwable? = error
    while (cause != null) {
        val message = cause.message
        if (message != null && (
                message.contains("InvalidPairRecord", ignoreCase = true) ||
                    message.contains("InvalidHostID", ignoreCase = true)
            )
        ) {
            return true
        }
        cause = cause.cause
    }
    return false
}

internal fun hasIap2Uuid(uuids: Array<ParcelUuid>?): Boolean {
    if (uuids == null || uuids.isEmpty()) return false
    return uuids.any { parcel ->
        parcel?.uuid?.toString()?.equals(CarPlayController.IAP2_IPHONE_UUID, ignoreCase = true) == true
    }
}

private const val PLACEHOLDER_BT_MAC = "02:00:00:00:00:00"
private val VALID_BT_MAC = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")

/**
 * 参照实现 hz.E()：取蓝牙适配器的真实地址。商家是两级——适配器 getAddress()、系统设置
 * bluetooth_address，都不行才用配置里的 btMac。这两级只对特权应用有效：普通应用在
 * Android 6+ 调 getAddress() 只得到占位符 02:00:00:00:00:00，系统设置同样读不到。
 * v2 在车机上以普通应用身份运行（untrusted_app），两级都落空 → 回落到配置默认值
 * 02:00:00:00:00:01，而那不是车机蓝牙适配器的真实地址。/info 的 bluetoothIDs 与
 * iAP2 无线识别里的地址因此跟手机蓝牙上实际连着的那台设备对不上——iOS 靠它们把
 * 「蓝牙上的设备」和「CarPlay 车机」认成同一台。
 * 这里按商家原意补第三级：内核公开的 /sys/class/bluetooth/hciN/address（所有应用可读）。
 * 读不到返回 null，行为与改前完全相同。
 */
internal fun sysfsBluetoothAddress(): String? {
    for (path in listOf("/sys/class/bluetooth/hci0/address", "/sys/class/bluetooth/hci1/address")) {
        val text = try {
            java.io.File(path).readText().trim()
        } catch (_: Throwable) {
            continue
        }
        val candidate = text.substringBefore('\n').trim()
        if (VALID_BT_MAC.matches(candidate)) return candidate
    }
    return null
}

internal fun resolveAccessoryBluetoothMac(
    adapterAddress: String?,
    secureAddress: String?,
    fallbackMac: String,
    sysfsAddress: String? = null,
): String = listOf(adapterAddress, secureAddress, sysfsAddress)
    .firstOrNull { candidate ->
        candidate != null &&
            VALID_BT_MAC.matches(candidate) &&
            !candidate.equals(PLACEHOLDER_BT_MAC, ignoreCase = true)
    }
    ?: fallbackMac
