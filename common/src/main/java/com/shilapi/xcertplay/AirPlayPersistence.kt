package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlayPhysicalSizeBasis
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AudioQualitySettings
import com.shilapi.xcertplay.airplay.AudioQualityLimit
import com.shilapi.xcertplay.airplay.AudioQualityProfiles
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.airplay.SafeAreaCodec
import com.shilapi.xcertplay.airplay.SafeAreaRect
import com.shilapi.xcertplay.media.MainMediaAudioBuffer
import com.shilapi.xcertplay.media.MicrophoneGain
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.isManualHotspotChannelCompatible
import com.shilapi.xcertplay.transport.LockdownPairRecord
import java.io.File

/** SharedPreferences persistence for the accessory identity and paired controllers. */
object AirPlayPersistence {
    private const val PREFS = "xcertplay_airplay"
    private const val KEY_IDENT_PRIVATE = "identity_private"
    private const val KEY_IDENT_PUBLIC = "identity_public"
    private const val KEY_PAIRING_ID = "pairing_id"
    private const val KEY_PAIRING_IDS = "pairing_ids"
    private const val KEY_LOCKDOWN_HOST_ID = "lockdown_host_id"
    private const val KEY_LOCKDOWN_SYSTEM_BUID = "lockdown_system_buid"
    private const val KEY_LOCKDOWN_WIFI_MAC = "lockdown_wifi_mac"
    private const val KEY_LOCKDOWN_DEVICE_PUBLIC = "lockdown_device_public"
    private const val KEY_LOCKDOWN_DEVICE_CERT = "lockdown_device_cert"
    private const val KEY_LOCKDOWN_HOST_PRIVATE = "lockdown_host_private"
    private const val KEY_LOCKDOWN_HOST_CERT = "lockdown_host_cert"
    private const val KEY_LOCKDOWN_ROOT_PRIVATE = "lockdown_root_private"
    private const val KEY_LOCKDOWN_ROOT_CERT = "lockdown_root_cert"
    private const val KEY_DISPLAY_SCALE_TENTHS = "display_scale_tenths"
    private const val KEY_HEVC_ENABLED = "hevc_enabled"
    private const val KEY_HEVC_SOFTWARE_DECODER = "hevc_software_decoder"
    private const val KEY_ADVANCED_AUDIO_CHANNEL_MAPPING = "advanced_audio_channel_mapping_v2"
    private const val KEY_LEGACY_ADVANCED_AUDIO_CHANNEL_MAPPING = "advanced_audio_channel_mapping"
    private const val KEY_AUDIO_FOCUS_ENABLED = "audio_focus_enabled_v1"
    private const val KEY_LEGACY_AUDIO_FOCUS_ENABLED = "audio_focus_enabled"
    private const val KEY_MAIN_MEDIA_AUDIO_BUFFER_DURATION_MS = "main_media_audio_buffer_duration_ms"
    private const val KEY_WIRED_MUSIC_BUFFER_MS = "hs5_wired_music_buffer_ms"
    private const val KEY_WIRELESS_MUSIC_BUFFER_MS = "hs5_wireless_music_buffer_ms"
    private const val KEY_VIDEO_PLAYBACK_ENABLED = "video_playback_enabled_v1"
    private const val KEY_MICROPHONE_GAIN_PERCENT = "microphone_gain_percent"
    private const val KEY_WIRELESS_ENABLED = "wireless_enabled"
    private const val KEY_WIFI_HIGH_PERFORMANCE_ENABLED = "wifi_high_performance_enabled"
    private const val KEY_WIRELESS_HOTSPOT_MODE = "wireless_hotspot_mode"
    private const val KEY_MANUAL_HOTSPOT_SSID = "manual_hotspot_ssid"
    private const val KEY_MANUAL_HOTSPOT_PASSPHRASE = "manual_hotspot_passphrase"
    private const val KEY_MANUAL_HOTSPOT_BAND = "manual_hotspot_band"
    private const val KEY_MANUAL_HOTSPOT_CHANNEL = "manual_hotspot_channel"
    private const val KEY_MANUAL_HOTSPOT_SECURITY = "manual_hotspot_security"
    // Reference implementation CarPlayHostActivity.java:983-1028 / bytecode 2171 -- user-unconfigured fallbacks.
    const val DEFAULT_MANUAL_HOTSPOT_SSID = "xcertplay"
    const val DEFAULT_MANUAL_HOTSPOT_PASSPHRASE = "a353129020"

    /** 手动热点频段的兜底值（参照实现 h12.Y）。 */
    val DEFAULT_MANUAL_HOTSPOT_BAND = ManualHotspotBand.GHZ_5
    private const val KEY_VIDEO_FRAME_LOGS_ENABLED = "video_frame_logs_enabled"
    private const val KEY_DEBUG_LOGS_ENABLED = "debug_logs_enabled"
    private const val KEY_DIAGNOSTIC_LOGGING_ENABLED = "diagnostic_logging_enabled"
    private const val KEY_MEDIA_METRICS_ENABLED = "media_metrics_enabled"
    private const val KEY_AUDIO_PACKET_CAPTURE_ENABLED = "audio_packet_capture_enabled"
    private const val KEY_MORE_GESTURES_TO_SETTINGS = "more_gestures_to_settings"
    private const val KEY_MANUFACTURER = "manufacturer"
    private const val KEY_MODEL = "model"
    private const val KEY_OEM_LABEL = "oem_label"
    private const val KEY_FPS = "display_fps"
    private const val KEY_WIDTH_PHYSICAL_MM = "display_width_physical_mm"
    private const val KEY_PHYSICAL_SIZE_BASIS = "display_physical_size_basis"
    private const val KEY_MAX_DETECTED_WIDTH = "display_max_detected_width"
    private const val KEY_MAX_DETECTED_HEIGHT = "display_max_detected_height"
    private const val KEY_RIGHT_HAND_DRIVE = "right_hand_drive"
    private const val KEY_HIDE_TOP_BAR = "hide_top_bar"
    private const val KEY_HIDE_BOTTOM_BAR = "hide_bottom_bar"
    private const val KEY_SAFE_AREA_DRAW_OUTSIDE = "safe_area_draw_outside"
    private const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
    private const val KEY_LOCATION_REPORTING_ENABLED = "location_reporting_enabled"
    private const val KEY_MFI_TARGET = "mfi_target"
    private const val KEY_MFI_I2C_PATH = "mfi_i2c_path"
    private const val KEY_REMOTE_MFI_SERVER = "remote_mfi_server"
    private const val KEY_REMOTE_MFI_TOKEN = "remote_mfi_token"
    private const val KEY_LOCAL_MFI_CERTIFICATE_URI = "local_mfi_certificate_uri"
    private const val KEY_LOCAL_MFI_PRIVATE_KEY_URI = "local_mfi_private_key_uri"
    private const val SAFE_AREA_KEY_PREFIX = "safe_area_"
    private val SAFE_AREA_KEY_PATTERN = Regex("""safe_area_(\d{1,5})x(\d{1,5})""")
    private const val CUSTOM_ICON_FILE = "airplay-icon.png"

    const val DEFAULT_MANUFACTURER = "HONGQI"
    const val DEFAULT_MODEL = "HS5"
    const val DEFAULT_OEM_LABEL = "红旗"
    const val DEFAULT_MFI_I2C_PATH = "/dev/i2c-1"

    fun loadWebDisplay(context: Context, type: Int): CarPlayWebDisplayConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = "web_display_${type}_"
        val fallback = CarPlayWebDisplayConfig(width = if (type == 111) 1920 else 1280)
        return runCatching {
            fallback.copy(
                enabled = prefs.getBoolean(prefix + "enabled", false),
                width = prefs.getInt(prefix + "width", fallback.width),
                height = prefs.getInt(prefix + "height", fallback.height),
                preview = prefs.getBoolean(prefix + "preview", true),
            )
        }.getOrDefault(fallback)
    }

    fun saveWebDisplay(context: Context, type: Int, config: CarPlayWebDisplayConfig) {
        val prefix = "web_display_${type}_"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(prefix + "enabled", config.enabled)
            .putInt(prefix + "width", config.width).putInt(prefix + "height", config.height)
            .putBoolean(prefix + "preview", config.preview).apply()
    }

    fun loadDisplayScaleTenths(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return CarPlayDisplayScale.sanitize(
            prefs.getInt(KEY_DISPLAY_SCALE_TENTHS, CarPlayDisplayScale.DEFAULT_TENTHS),
        )
    }

    fun saveDisplayScaleTenths(context: Context, tenths: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_DISPLAY_SCALE_TENTHS, CarPlayDisplayScale.sanitize(tenths))
            .apply()
    }

    fun loadHevcEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(
                KEY_HEVC_ENABLED,
                com.carup.car.hs5.Hs5DevicePolicy.defaultHevcEnabled(context),
            )

    fun saveHevcEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_HEVC_ENABLED, enabled)
            .apply()
    }

    fun loadHevcSoftwareDecoderEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HEVC_SOFTWARE_DECODER, false)

    fun saveHevcSoftwareDecoderEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_HEVC_SOFTWARE_DECODER, enabled)
            .apply()
    }

    fun loadAudioQuality(context: Context): AudioQualitySettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val defaults = AudioQualitySettings()
        // 历史值可能来自另一台车机或旧版本，必须收敛到该路合法的协议取值，
        // 否则会推出一个空的格式声明，让这一路彻底没有声音。
        fun limit(route: AudioQualityProfiles.Route, fallback: AudioQualityLimit): AudioQualityLimit {
            val rate = prefs.getInt("audio_quality_${route.name.lowercase()}_rate", fallback.sampleRate)
            val channels = prefs.getInt("audio_quality_${route.name.lowercase()}_channels", fallback.channels)
            return AudioQualityLimit(
                rate.takeIf { it in AudioQualityProfiles.persistentRates(route) } ?: fallback.sampleRate,
                channels.takeIf { it in AudioQualityProfiles.persistentChannels(route) } ?: fallback.channels,
            )
        }
        return AudioQualitySettings(
            opusEnabled = prefs.getBoolean("audio_quality_opus", defaults.opusEnabled),
            music = limit(AudioQualityProfiles.Route.MUSIC, defaults.music),
            assistant = limit(AudioQualityProfiles.Route.ASSISTANT, defaults.assistant),
            navigation = limit(AudioQualityProfiles.Route.NAVIGATION, defaults.navigation),
            phone = limit(AudioQualityProfiles.Route.PHONE, defaults.phone),
            microphone = limit(AudioQualityProfiles.Route.MICROPHONE, defaults.microphone),
        )
    }

    fun saveAudioQuality(context: Context, quality: AudioQualitySettings) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("audio_quality_opus", quality.opusEnabled)
        listOf(
            AudioQualityProfiles.Route.MUSIC to quality.music,
            AudioQualityProfiles.Route.ASSISTANT to quality.assistant,
            AudioQualityProfiles.Route.NAVIGATION to quality.navigation,
            AudioQualityProfiles.Route.PHONE to quality.phone,
            AudioQualityProfiles.Route.MICROPHONE to quality.microphone,
        ).forEach { (route, limit) ->
            val name = route.name.lowercase()
            editor.putInt("audio_quality_${name}_rate", limit.sampleRate)
                .putInt("audio_quality_${name}_channels", limit.channels)
        }
        editor.apply()
    }

    fun loadAdvancedAudioChannelMapping(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_ADVANCED_AUDIO_CHANNEL_MAPPING)) {
            return prefs.getBoolean(KEY_ADVANCED_AUDIO_CHANNEL_MAPPING, true)
        }
        if (prefs.contains(KEY_LEGACY_ADVANCED_AUDIO_CHANNEL_MAPPING)) {
            return prefs.getBoolean(KEY_LEGACY_ADVANCED_AUDIO_CHANNEL_MAPPING, true)
        }
        return true
    }

    fun saveAdvancedAudioChannelMapping(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ADVANCED_AUDIO_CHANNEL_MAPPING, enabled)
            .apply()
    }

    fun loadAudioFocusEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_AUDIO_FOCUS_ENABLED)) {
            return prefs.getBoolean(KEY_AUDIO_FOCUS_ENABLED, true)
        }
        if (prefs.contains(KEY_LEGACY_AUDIO_FOCUS_ENABLED)) {
            return prefs.getBoolean(KEY_LEGACY_AUDIO_FOCUS_ENABLED, true)
        }
        return true
    }

    fun saveAudioFocusEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUDIO_FOCUS_ENABLED, enabled)
            .apply()
    }

    fun loadMainMediaAudioBufferDurationMs(context: Context): Int =
        MainMediaAudioBuffer.sanitizeDurationMs(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(
                KEY_MAIN_MEDIA_AUDIO_BUFFER_DURATION_MS,
                MainMediaAudioBuffer.DEFAULT_DURATION_MS,
            ),
        )

    fun saveMainMediaAudioBufferDurationMs(context: Context, durationMs: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(
                KEY_MAIN_MEDIA_AUDIO_BUFFER_DURATION_MS,
                MainMediaAudioBuffer.sanitizeDurationMs(durationMs),
            )
            .apply()
    }

    // 参照实现 f32.b：[50,100,150,200] ∪ 300..1000 任意整数（如 350 也合法）
    fun loadWiredMusicBufferMs(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getInt(KEY_WIRED_MUSIC_BUFFER_MS, 500)
        return MainMediaAudioBuffer.sanitizeDurationMs(raw)
    }

    fun saveWiredMusicBufferMs(context: Context, durationMs: Int) {
        val sanitized = MainMediaAudioBuffer.sanitizeDurationMs(durationMs)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_WIRED_MUSIC_BUFFER_MS, sanitized)
            .apply()
    }

    fun loadWirelessMusicBufferMs(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getInt(KEY_WIRELESS_MUSIC_BUFFER_MS, 500)
        return if (raw in MainMediaAudioBuffer.WIRELESS_OPTIONS) raw else 300
    }

    fun saveWirelessMusicBufferMs(context: Context, durationMs: Int) {
        val sanitized = if (durationMs in MainMediaAudioBuffer.WIRELESS_OPTIONS) durationMs else 300
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_WIRELESS_MUSIC_BUFFER_MS, sanitized)
            .apply()
    }


    fun loadVideoPlaybackEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_VIDEO_PLAYBACK_ENABLED, false)

    fun saveVideoPlaybackEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_VIDEO_PLAYBACK_ENABLED, enabled)
            .apply()
    }

    fun loadMicrophoneGainPercent(context: Context): Int =
        MicrophoneGain.sanitize(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_MICROPHONE_GAIN_PERCENT, MicrophoneGain.DEFAULT_PERCENT),
        )

    fun saveMicrophoneGainPercent(context: Context, percent: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_MICROPHONE_GAIN_PERCENT, MicrophoneGain.sanitize(percent))
            .apply()
    }

    fun loadWirelessEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIRELESS_ENABLED, false)

    fun saveWirelessEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WIRELESS_ENABLED, enabled)
            .apply()
    }

    /**
     * Pure decision (JVM-testable). carup_transport_mode is the authority (reference implementation
     * hz.c0 hz.java:1489-1539: one backend branch from one mode; reference implementation CarPlayHostActivity.java:913
     * reads wireless_enabled only when auto transport is off). Returns the effective wireless flag
     * and the mode that should be persisted (null = leave storage as-is).
     *  - WIRELESS / WIRED: derived directly from the mode, legacy key ignored.
     *  - AUTO: resolved from USB inventory by the caller (reference implementation yx.b), legacy key ignored.
     *  - One-shot migration: an install that never wrote carup_transport_mode but had
     *    wireless_enabled=true is promoted to WIRELESS so it does not silently flip to wired.
     */
    data class TransportResolution(val wireless: Boolean, val persistMode: String?)

    fun resolveTransport(
        transportModeStored: Boolean,
        transportMode: String?,
        legacyWirelessEnabled: Boolean,
        autoWireless: Boolean,
    ): TransportResolution {
        val wireless = com.carup.car.hs5.Hs5DevicePolicy.TRANSPORT_WIRELESS
        val auto = com.carup.car.hs5.Hs5DevicePolicy.TRANSPORT_AUTO
        if (!transportModeStored) {
            return if (legacyWirelessEnabled) {
                TransportResolution(wireless = true, persistMode = wireless)
            } else {
                TransportResolution(wireless = autoWireless, persistMode = auto)
            }
        }
        val normalized = transportMode?.trim()?.uppercase()
        return when {
            normalized == com.carup.car.hs5.Hs5DevicePolicy.TRANSPORT_WIRED ->
                TransportResolution(wireless = false, persistMode = null)
            normalized == com.carup.car.hs5.Hs5DevicePolicy.TRANSPORT_WIRELESS ->
                TransportResolution(wireless = true, persistMode = null)
            else -> TransportResolution(wireless = autoWireless, persistMode = null)
        }
    }

    /** Single read point for the effective wireless flag; see [resolveTransport] for the policy. */
    fun loadWirelessEnabledResolved(
        context: Context,
        transportMode: String?,
        resolveAuto: () -> Boolean,
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val res = resolveTransport(
            transportModeStored = prefs.contains(com.carup.car.hs5.Hs5DevicePolicy.KEY_TRANSPORT_MODE),
            transportMode = transportMode,
            legacyWirelessEnabled = prefs.getBoolean(KEY_WIRELESS_ENABLED, false),
            autoWireless = resolveAuto(),
        )
        res.persistMode?.let { com.carup.car.hs5.Hs5DevicePolicy.saveTransportMode(context, it) }
        return res.wireless
    }

    fun loadWifiHighPerformanceEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_HIGH_PERFORMANCE_ENABLED, false)

    fun saveWifiHighPerformanceEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WIFI_HIGH_PERFORMANCE_ENABLED, enabled)
            .apply()
    }

    fun loadMfiTarget(context: Context): MfiTarget {
        // CarUp v2 使用 App 内置证书自动签名（assets/op_mfi）：内置可用时强制 LOCAL_FILES，
        // 忽略设备上历史残留的 USB/CH341、I2C、远程服务器等目标，避免没有外接认证模块时卡在
        // 「MFi 认证源就绪」步骤。
        if (BundledMfiProvider.available(context)) return MfiTarget.LOCAL_FILES
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MFI_TARGET, null)
        return MfiTarget.entries.firstOrNull { it.name == stored } ?: MfiTarget.USB_CH341
    }

    fun saveMfiTarget(context: Context, target: MfiTarget) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MFI_TARGET, target.name)
            .apply()
    }

    fun loadMfiI2cPath(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MFI_I2C_PATH, null)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_MFI_I2C_PATH

    fun saveMfiI2cPath(context: Context, path: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MFI_I2C_PATH, path.trim())
            .apply()
    }

    fun loadRemoteMfiServer(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REMOTE_MFI_SERVER, null)
            .orEmpty()

    fun saveRemoteMfiServer(context: Context, server: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_REMOTE_MFI_SERVER, server)
            .apply()
    }

    fun loadRemoteMfiToken(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REMOTE_MFI_TOKEN, null)
            .orEmpty()

    fun saveRemoteMfiToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_REMOTE_MFI_TOKEN, token)
            .apply()
    }

    private fun loadRawMfiSelection(context: Context): MfiDocumentSelection {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return MfiDocumentSelection(
            prefs.getString(KEY_LOCAL_MFI_CERTIFICATE_URI, null).orEmpty(),
            prefs.getString(KEY_LOCAL_MFI_PRIVATE_KEY_URI, null).orEmpty(),
        )
    }

    fun loadLocalMfiCertificateUri(context: Context): String {
        // 内置证书可用时始终使用 App 自带的 certificate.p7b（忽略历史自定义 URI）
        if (BundledMfiProvider.available(context)) {
            return BundledMfiSelection.documents(context.packageName).certificate
        }
        return BundledMfiSelection.resolve(
            context.packageName,
            loadRawMfiSelection(context),
            false,
        ).certificate
    }

    fun saveLocalMfiCertificateUri(context: Context, uri: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LOCAL_MFI_CERTIFICATE_URI, uri)
            .apply()
    }

    fun loadLocalMfiPrivateKeyUri(context: Context): String {
        if (BundledMfiProvider.available(context)) {
            return BundledMfiSelection.documents(context.packageName).privateKey
        }
        return BundledMfiSelection.resolve(
            context.packageName,
            loadRawMfiSelection(context),
            false,
        ).privateKey
    }

    fun saveLocalMfiPrivateKeyUri(context: Context, uri: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LOCAL_MFI_PRIVATE_KEY_URI, uri)
            .apply()
    }

    fun defaultWirelessHotspotMode(): WirelessHotspotMode =
        ZeroConfigConnectionPolicy.resolveDefaultWirelessHotspotMode(
            sdkInt = Build.VERSION.SDK_INT,
            autoApEnabled = false,
            clusterManagedAvailable = false,
        )

    fun defaultWirelessHotspotMode(context: Context): WirelessHotspotMode =
        ZeroConfigConnectionPolicy.resolveDefaultWirelessHotspotMode(
            sdkInt = Build.VERSION.SDK_INT,
            autoApEnabled = runCatching {
                com.carup.car.hs5.Hs5DevicePolicy.isAutoApEnabled(context)
            }.getOrDefault(false),
            clusterManagedAvailable = runCatching {
                com.carup.car.wireless.ClusterManagedHotspotProvider.isAvailable(context)
            }.getOrDefault(false),
        )

    fun isManualHotspotConfigValid(
        ssid: String,
        passphrase: String,
        band: ManualHotspotBand,
        channel: Int,
        security: ManualHotspotSecurity,
    ): Boolean {
        if (ssid.isBlank() || '\u0000' in ssid || ssid.encodeToByteArray().size > 32) return false
        if ('\u0000' in passphrase) return false
        if (channel !in 0..196) return false
        if (channel != 0 && !isManualHotspotChannelCompatible(band, channel)) return false
        return if (security == ManualHotspotSecurity.OPEN) {
            passphrase.isEmpty()
        } else {
            passphrase.length in 8..63
        }
    }

    fun loadWirelessHotspotMode(context: Context): WirelessHotspotMode {
        val fallback = defaultWirelessHotspotMode(context)
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_WIRELESS_HOTSPOT_MODE, null)
        val mode = WirelessHotspotMode.entries.firstOrNull { it.name == stored }
            ?: fallback
        if (mode == WirelessHotspotMode.MANUAL) {
            val valid = isManualHotspotConfigValid(
                ssid = loadManualHotspotSsid(context),
                passphrase = loadManualHotspotPassphrase(context),
                band = loadManualHotspotBand(context),
                channel = loadManualHotspotChannel(context),
                security = loadManualHotspotSecurity(context),
            )
            if (!valid) {
                saveWirelessHotspotMode(context, fallback)
                return fallback
            }
        }
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            mode == WirelessHotspotMode.WIFI_P2P
        ) {
            fallback
        } else {
            mode
        }
    }

    fun saveWirelessHotspotMode(context: Context, mode: WirelessHotspotMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WIRELESS_HOTSPOT_MODE, mode.name)
            .apply()
    }

    /**
     * Reference implementation CarPlayHostActivity.java:983-986 (bytecode 2171 for the passphrase): when the user has
     * never stored a value the fallback is xcertplay / a353129020. Only a missing key falls back;
     * an explicitly saved value (even empty) is honoured as-is, so HotspotCredentialBootstrap's
     * device-unique identity (written before this load on the host) is never overridden.
     */
    /** 是否已由用户（或车机初始化）实际保存过非空手动热点名称；首次安装未保存时返回 false。 */
    fun hasSavedManualHotspotSsid(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_MANUAL_HOTSPOT_SSID)) return false
        return !prefs.getString(KEY_MANUAL_HOTSPOT_SSID, "").isNullOrBlank()
    }

    fun loadManualHotspotSsid(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MANUAL_HOTSPOT_SSID, DEFAULT_MANUAL_HOTSPOT_SSID)
            ?: DEFAULT_MANUAL_HOTSPOT_SSID

    fun saveManualHotspotSsid(context: Context, ssid: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MANUAL_HOTSPOT_SSID, ssid)
            .apply()
    }

    fun loadManualHotspotPassphrase(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MANUAL_HOTSPOT_PASSPHRASE, DEFAULT_MANUAL_HOTSPOT_PASSPHRASE)
            ?: DEFAULT_MANUAL_HOTSPOT_PASSPHRASE

    fun saveManualHotspotPassphrase(context: Context, passphrase: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MANUAL_HOTSPOT_PASSPHRASE, passphrase)
            .apply()
    }

    fun loadManualHotspotBand(context: Context): ManualHotspotBand =
        parseManualHotspotBand(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_MANUAL_HOTSPOT_BAND, null),
        )

    /**
     * 存值按枚举名全等匹配，匹配不到（从未设置、存值损坏）落 5 GHz。
     * 参照实现 CarPlayHostActivity.java:993-1006：`no1.c(name, 存值)` 全等，`h12Var == null` 时取 `h12.Y`（GHZ_5）。
     */
    internal fun parseManualHotspotBand(stored: String?): ManualHotspotBand =
        ManualHotspotBand.entries.firstOrNull { it.name == stored }
            ?: DEFAULT_MANUAL_HOTSPOT_BAND

    fun saveManualHotspotBand(context: Context, band: ManualHotspotBand) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MANUAL_HOTSPOT_BAND, band.name)
            .apply()
    }

    fun loadManualHotspotChannel(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_MANUAL_HOTSPOT_CHANNEL, 0)
            .coerceIn(0, 196)

    fun saveManualHotspotChannel(context: Context, channel: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_MANUAL_HOTSPOT_CHANNEL, channel.coerceIn(0, 196))
            .apply()
    }

    fun loadManualHotspotSecurity(context: Context): ManualHotspotSecurity {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_MANUAL_HOTSPOT_SECURITY, null)
        return ManualHotspotSecurity.entries.firstOrNull { it.name == stored }
            ?: if (loadManualHotspotPassphrase(context).isEmpty()) {
                ManualHotspotSecurity.OPEN
            } else {
                ManualHotspotSecurity.WPA2
            }
    }

    fun saveManualHotspotSecurity(context: Context, security: ManualHotspotSecurity) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MANUAL_HOTSPOT_SECURITY, security.name)
            .apply()
    }

    fun loadDebugLogsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DEBUG_LOGS_ENABLED, false)

    fun saveDebugLogsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DEBUG_LOGS_ENABLED, enabled)
            .apply()
    }

    /** Reference implementation `uz.java:220` `diagnostic_logging_enabled`, default off; independent of the on-screen overlay. */
    fun loadDiagnosticLoggingEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DIAGNOSTIC_LOGGING_ENABLED, false)

    fun saveDiagnosticLoggingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DIAGNOSTIC_LOGGING_ENABLED, enabled)
            .apply()
    }

    fun loadVideoFrameLogsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_VIDEO_FRAME_LOGS_ENABLED, false)

    fun saveVideoFrameLogsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_VIDEO_FRAME_LOGS_ENABLED, enabled)
            .apply()
    }

    fun loadMediaMetricsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_MEDIA_METRICS_ENABLED, false)

    fun saveMediaMetricsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_MEDIA_METRICS_ENABLED, enabled)
            .apply()
    }

    fun loadAudioPacketCaptureEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUDIO_PACKET_CAPTURE_ENABLED, false)

    fun saveAudioPacketCaptureEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUDIO_PACKET_CAPTURE_ENABLED, enabled)
            .apply()
    }

    fun loadMoreGesturesToSettings(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_MORE_GESTURES_TO_SETTINGS, false)

    fun saveMoreGesturesToSettings(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_MORE_GESTURES_TO_SETTINGS, enabled)
            .apply()
    }

    fun loadAutoStartOnBoot(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_START_ON_BOOT, true)

    fun saveAutoStartOnBoot(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_START_ON_BOOT, enabled)
            .apply()
    }

    fun loadLocationReportingEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOCATION_REPORTING_ENABLED, true)

    fun saveLocationReportingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_LOCATION_REPORTING_ENABLED, enabled)
            .apply()
    }

    fun loadVehicleDataConfig(context: Context): com.shilapi.xcertplay.vehicle.VehicleDataConfig {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return com.shilapi.xcertplay.vehicle.VehicleDataConfig(
            enabled = com.shilapi.xcertplay.vehicle.VehicleDataFeature.entries.filter {
                preferences.getBoolean("vehicle_data_${it.name}", it.defaultEnabled)
            }.toSet(),
            platform = runCatching { com.shilapi.xcertplay.vehicle.VehiclePlatform.valueOf(
                preferences.getString("vehicle_data_platform", "STANDARD_ANDROID")!!)
            }.getOrDefault(com.shilapi.xcertplay.vehicle.VehiclePlatform.STANDARD_ANDROID),
            sourceId = preferences.getString("vehicle_data_source", null)
                ?: com.shilapi.xcertplay.vehicle.source.VehicleDataEntries.DEFAULT_ID,
        )
    }

    fun saveVehicleDataConfig(context: Context, config: com.shilapi.xcertplay.vehicle.VehicleDataConfig) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("vehicle_data_platform", config.platform.name)
            .putString("vehicle_data_source", config.sourceId)
        com.shilapi.xcertplay.vehicle.VehicleDataFeature.entries.forEach {
            editor.putBoolean("vehicle_data_${it.name}", config.isEnabled(it))
        }
        editor.apply()
    }

    /** Which JSON profile is selected: "bundled:<asset file>" or "imported"; null before any save. */
    fun loadVehicleProfileSelection(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("vehicle_profile_selection", null)

    fun saveVehicleProfileSelection(context: Context, selection: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("vehicle_profile_selection", selection)
            .apply()
    }

    fun loadManufacturer(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MANUFACTURER, null)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_MANUFACTURER

    fun saveManufacturer(context: Context, manufacturer: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MANUFACTURER, manufacturer)
            .apply()
    }

    fun loadModel(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODEL, null)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_MODEL

    fun saveModel(context: Context, model: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODEL, model)
            .apply()
    }

    fun loadOemLabel(context: Context): String = OemLabelSanitizer.sanitize(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_OEM_LABEL, DEFAULT_OEM_LABEL)
            .orEmpty()
    )

    fun saveOemLabel(context: Context, oemLabel: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_OEM_LABEL, oemLabel)
            .apply()
    }

    fun loadFps(context: Context): Int = AirPlayDisplaySettings.sanitizeFps(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_FPS, AirPlayDisplaySettings.DEFAULT_FPS),
    )

    fun saveFps(context: Context, fps: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_FPS, AirPlayDisplaySettings.sanitizeFps(fps))
            .apply()
    }

    fun loadWidthPhysicalMm(context: Context): Int =
        AirPlayDisplaySettings.sanitizeWidthPhysicalMm(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(
                KEY_WIDTH_PHYSICAL_MM,
                AirPlayDisplaySettings.DEFAULT_WIDTH_PHYSICAL_MM,
            ),
        )

    fun saveWidthPhysicalMm(context: Context, widthPhysicalMm: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(
                KEY_WIDTH_PHYSICAL_MM,
                AirPlayDisplaySettings.sanitizeWidthPhysicalMm(widthPhysicalMm),
            )
            .apply()
    }

    fun loadPhysicalSizeBasis(context: Context): AirPlayPhysicalSizeBasis {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PHYSICAL_SIZE_BASIS, null)
        return AirPlayPhysicalSizeBasis.entries.firstOrNull { it.name == stored }
            ?: AirPlayDisplaySettings.DEFAULT_PHYSICAL_SIZE_BASIS
    }

    fun savePhysicalSizeBasis(context: Context, basis: AirPlayPhysicalSizeBasis) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PHYSICAL_SIZE_BASIS, basis.name)
            .apply()
    }

    fun loadMaximumDetectedDisplay(context: Context): Pair<Int, Int> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_MAX_DETECTED_WIDTH, 0) to
            prefs.getInt(KEY_MAX_DETECTED_HEIGHT, 0)
    }

    fun saveMaximumDetectedDisplay(
        context: Context,
        widthPixels: Int,
        heightPixels: Int,
    ) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_MAX_DETECTED_WIDTH, widthPixels.coerceAtLeast(0))
            .putInt(KEY_MAX_DETECTED_HEIGHT, heightPixels.coerceAtLeast(0))
            .apply()
    }

    fun loadRightHandDrive(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_RIGHT_HAND_DRIVE, false)

    fun saveRightHandDrive(context: Context, rightHandDrive: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_RIGHT_HAND_DRIVE, rightHandDrive)
            .apply()
    }

    fun loadHideTopBar(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDE_TOP_BAR, true)

    fun saveHideTopBar(context: Context, hide: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_HIDE_TOP_BAR, hide)
            .apply()
    }

    fun loadHideBottomBar(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDE_BOTTOM_BAR, true)

    fun saveHideBottomBar(context: Context, hide: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_HIDE_BOTTOM_BAR, hide)
            .apply()
    }

    fun loadSafeAreaDrawOutside(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SAFE_AREA_DRAW_OUTSIDE, false)

    fun saveSafeAreaDrawOutside(context: Context, drawOutside: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SAFE_AREA_DRAW_OUTSIDE, drawOutside)
            .apply()
    }

    fun loadSafeAreaRect(context: Context, widthPixels: Int, heightPixels: Int): SafeAreaRect? {
        require(widthPixels > 0 && heightPixels > 0) { "Activity dimensions must be positive" }
        return SafeAreaCodec.decode(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(safeAreaKey(widthPixels, heightPixels), null),
        )
    }

    /** Activity sizes ("width" to "height") that have a stored safe area, in key order. */
    fun loadSafeAreaSizes(context: Context): List<Pair<Int, Int>> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.entries.mapNotNull { (key, value) ->
            val match = SAFE_AREA_KEY_PATTERN.matchEntire(key) ?: return@mapNotNull null
            if (SafeAreaCodec.decode(value as? String) == null) return@mapNotNull null
            match.groupValues[1].toInt() to match.groupValues[2].toInt()
        }.filter { (width, height) -> width > 0 && height > 0 }.sortedWith(compareBy({ it.first }, { it.second }))

    fun saveSafeAreaRect(
        context: Context,
        activityWidthPixels: Int,
        activityHeightPixels: Int,
        rect: SafeAreaRect,
        commit: Boolean = false,
    ) {
        require(activityWidthPixels > 0 && activityHeightPixels > 0) {
            "Activity dimensions must be positive"
        }
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(
                safeAreaKey(activityWidthPixels, activityHeightPixels),
                SafeAreaCodec.encode(rect.clampTo(activityWidthPixels, activityHeightPixels)),
            )
        if (commit) editor.commit() else editor.apply()
    }

    fun clearSafeAreaRect(
        context: Context,
        activityWidthPixels: Int,
        activityHeightPixels: Int,
        commit: Boolean = false,
    ) {
        require(activityWidthPixels > 0 && activityHeightPixels > 0) {
            "Activity dimensions must be positive"
        }
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(safeAreaKey(activityWidthPixels, activityHeightPixels))
        if (commit) editor.commit() else editor.apply()
    }

    fun loadCustomAirPlayIconFile(context: Context): File? =
        File(context.filesDir, CUSTOM_ICON_FILE).takeIf { it.isFile }

    fun saveCustomAirPlayIcon(context: Context, encodedImage: ByteArray) {
        require(encodedImage.isNotEmpty()) { "AirPlay icon data must not be empty" }
        File(context.filesDir, CUSTOM_ICON_FILE).outputStream().use { output ->
            output.write(encodedImage)
        }
    }

    fun clearCustomAirPlayIcon(context: Context) {
        File(context.filesDir, CUSTOM_ICON_FILE).delete()
    }

    fun loadIdentity(context: Context): AirPlayIdentity {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val privateKey = prefs.getString(KEY_IDENT_PRIVATE, null)
        val publicKey = prefs.getString(KEY_IDENT_PUBLIC, null)
        val pairingId = prefs.getString(KEY_PAIRING_ID, null)
        if (privateKey != null && publicKey != null && pairingId != null) {
            return AirPlayIdentity(privateKey.decodeHex(), publicKey.decodeHex(), pairingId)
        }
        return AirPlayIdentity.generate().also { identity ->
            prefs.edit()
                .putString(KEY_IDENT_PRIVATE, identity.privateKey.toHex())
                .putString(KEY_IDENT_PUBLIC, identity.publicKey.toHex())
                .putString(KEY_PAIRING_ID, identity.pairingId)
                .apply()
        }
    }

    fun loadPairings(context: Context, onSave: (String, ByteArray) -> Unit): PairingStore {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val store = PairingStore(onSave)
        for (identifier in prefs.getStringSet(KEY_PAIRING_IDS, emptySet()).orEmpty()) {
            prefs.getString("pairing.$identifier", null)?.let { store.save(identifier, it.decodeHex()) }
        }
        return store
    }

    fun savePairing(context: Context, identifier: String, longTermPublicKey: ByteArray) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val identifiers = prefs.getStringSet(KEY_PAIRING_IDS, emptySet()).orEmpty().toMutableSet()
        identifiers.add(identifier)
        prefs.edit()
            .putString("pairing.$identifier", longTermPublicKey.toHex())
            .putStringSet(KEY_PAIRING_IDS, identifiers)
            .apply()
    }

    fun loadLockdownRecord(context: Context): LockdownPairRecord? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hostId = prefs.getString(KEY_LOCKDOWN_HOST_ID, null) ?: return null
        val systemBuid = prefs.getString(KEY_LOCKDOWN_SYSTEM_BUID, null) ?: return null
        val wifiMac = prefs.getString(KEY_LOCKDOWN_WIFI_MAC, null) ?: return null
        val devicePublic = prefs.getString(KEY_LOCKDOWN_DEVICE_PUBLIC, null) ?: return null
        val deviceCert = prefs.getString(KEY_LOCKDOWN_DEVICE_CERT, null) ?: return null
        val hostPrivate = prefs.getString(KEY_LOCKDOWN_HOST_PRIVATE, null) ?: return null
        val hostCert = prefs.getString(KEY_LOCKDOWN_HOST_CERT, null) ?: return null
        val rootPrivate = prefs.getString(KEY_LOCKDOWN_ROOT_PRIVATE, null) ?: return null
        val rootCert = prefs.getString(KEY_LOCKDOWN_ROOT_CERT, null) ?: return null
        return try {
            LockdownPairRecord.restore(
                hostId = hostId,
                systemBuid = systemBuid,
                wifiMacAddress = wifiMac,
                devicePublicKeyPem = devicePublic.decodeHex(),
                deviceCertificatePem = deviceCert.decodeHex(),
                hostPrivateKeyPem = hostPrivate.decodeHex(),
                hostCertificatePem = hostCert.decodeHex(),
                rootPrivateKeyPem = rootPrivate.decodeHex(),
                rootCertificatePem = rootCert.decodeHex(),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveLockdownRecord(context: Context, record: LockdownPairRecord) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LOCKDOWN_HOST_ID, record.hostId)
            .putString(KEY_LOCKDOWN_SYSTEM_BUID, record.systemBuid)
            .putString(KEY_LOCKDOWN_WIFI_MAC, record.wifiMacAddress)
            .putString(KEY_LOCKDOWN_DEVICE_PUBLIC, record.devicePublicKeyPem.toHex())
            .putString(KEY_LOCKDOWN_DEVICE_CERT, record.deviceCertificatePem.toHex())
            .putString(KEY_LOCKDOWN_HOST_PRIVATE, record.hostPrivateKeyPem.toHex())
            .putString(KEY_LOCKDOWN_HOST_CERT, record.hostCertificatePem.toHex())
            .putString(KEY_LOCKDOWN_ROOT_PRIVATE, record.rootPrivateKeyPem.toHex())
            .putString(KEY_LOCKDOWN_ROOT_CERT, record.rootCertificatePem.toHex())
            .apply()
    }

    fun clearLockdownRecord(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_LOCKDOWN_HOST_ID)
            .remove(KEY_LOCKDOWN_SYSTEM_BUID)
            .remove(KEY_LOCKDOWN_WIFI_MAC)
            .remove(KEY_LOCKDOWN_DEVICE_PUBLIC)
            .remove(KEY_LOCKDOWN_DEVICE_CERT)
            .remove(KEY_LOCKDOWN_HOST_PRIVATE)
            .remove(KEY_LOCKDOWN_HOST_CERT)
            .remove(KEY_LOCKDOWN_ROOT_PRIVATE)
            .remove(KEY_LOCKDOWN_ROOT_CERT)
            .apply()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun String.decodeHex(): ByteArray {
        require(length % 2 == 0) { "hex string must have even length" }
        return ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private fun safeAreaKey(widthPixels: Int, heightPixels: Int): String =
        "$SAFE_AREA_KEY_PREFIX${widthPixels}x$heightPixels"
}

/**
 * 设置页「取消」回滚的纯计算部分。
 *
 * 参照实现是「草稿 + 保存 / 取消」两态：设置页里的改动只落在内存字段上，取消时 `oz case 11`（oz.java:139-145）调
 * `ia.r0`（ia.java:2602-2725）—— 先 `F()`（CarPlayHostActivity.java:891-1032）把偏好重读进字段，再逐类重建 / 回填控件。
 * v2 的设置项是切换即落盘，所以取消要先按「打开设置页时的快照」把偏好写回（[plan] + [apply]），
 * 再由宿主用 loadPersistedSettings() 等完成 `F()` 与控件回填那一步。
 *
 * 只回滚 [SETTING_KEYS] 列出的键（设置页里「切换即落盘」的那些）。同一批偏好文件里还有会话 / 协商 / 探测等运行时状态键，
 * 它们在设置页打开期间也会被写，不能跟着回滚，否则会破坏「保持当前 CarPlay 连接」。
 * 本对象不依赖 Android 类以外的任何东西，判定全部可在 JVM 单测里跑。
 */
object SettingsRollback {

    private const val FILE_AIRPLAY = "xcertplay_airplay"
    private const val FILE_DIPLAY = "diplay"
    private const val FILE_HQPLAY = "hqplay_ultra"
    private const val FILE_HS5_ULTRA = "hs5_ultra_v2"
    /** 常驻开关自己的偏好文件（CarUpKeepAliveService.PREFS），键是 enabled / user_disabled。 */
    private const val FILE_KEEP_ALIVE = "carup_keepalive"

    /** 要拍快照的偏好文件；定义表里的键只落在这几个文件里（SettingsRollbackTest 断言）。 */
    val FILES: List<String> = listOf(FILE_AIRPLAY, FILE_DIPLAY, FILE_HQPLAY, FILE_HS5_ULTRA, FILE_KEEP_ALIVE)

    /** 参照实现 oz.java:143 的 Toast 原文（LENGTH_LONG）。 */
    const val CANCEL_TOAST = "已取消本次修改；保持当前 CarPlay 连接"

    /** 一个「切换即落盘」的设置键；[prefix] 为 true 时匹配以 [key] 开头的全部键（枚举名拼出的动态键）。 */
    data class SettingKey(val file: String, val key: String, val prefix: Boolean = false)

    /** 一个键的恢复动作。[value] 为 null 表示打开设置页时该键不存在，要从偏好里移除。 */
    data class Restore(val file: String, val key: String, val value: Any?)

    /**
     * v2 设置页会写到的设置键（= 参照实现 `F()` 重读进字段的那组偏好），范围按设置页的回调逐个核过：
     * - HongqiSettingsScreen(...) 的回调直接写的键（CarPlayHostActivity.SettingsScreen）；
     * - 设置页里「还原预设」（Hs5DevicePolicy.forceResetHs5FixedPreset）会一并改掉的 MFi 路径 / 远程地址；
     * - 页面打开期间页面退到后台时 persistMenuSettings() 会落盘的草稿项（主媒体缓冲、网页显示）。
     * 不在此列、取消时有意不回滚的：
     * - 会话 / 配对 / 协商 / 探测等运行时状态键（回滚会破坏「保持当前 CarPlay 连接」）；
     * - 自启 AP（carup_auto_local_ap）：开关会启停本地热点，回滚它有可能断掉当前无线连接；
     * - 车辆画像选择：走 VehicleProfileRepository 的文件保存，取消时不保存草稿；
     * - Ultra 娱乐配置（UltraEntertainmentConfig 自己的偏好文件，带迁移写入，v2 设置页里没有入口）。
     */
    val SETTING_KEYS: List<SettingKey> = listOf(
        // ---- xcertplay_airplay：布尔开关 ----
        SettingKey(FILE_AIRPLAY, "wireless_enabled"),
        SettingKey(FILE_AIRPLAY, "wifi_high_performance_enabled"),
        SettingKey(FILE_AIRPLAY, "auto_start_on_boot"),
        SettingKey(FILE_AIRPLAY, "advanced_audio_channel_mapping_v2"),
        SettingKey(FILE_AIRPLAY, "audio_focus_enabled_v1"),
        SettingKey(FILE_AIRPLAY, "hevc_enabled"),
        SettingKey(FILE_AIRPLAY, "hevc_software_decoder"),
        SettingKey(FILE_AIRPLAY, "video_playback_enabled_v1"),
        SettingKey(FILE_AIRPLAY, "debug_logs_enabled"),
        SettingKey(FILE_AIRPLAY, "diagnostic_logging_enabled"),
        SettingKey(FILE_AIRPLAY, "video_frame_logs_enabled"),
        SettingKey(FILE_AIRPLAY, "media_metrics_enabled"),
        SettingKey(FILE_AIRPLAY, "audio_packet_capture_enabled"),
        SettingKey(FILE_AIRPLAY, "more_gestures_to_settings"),
        SettingKey(FILE_AIRPLAY, "right_hand_drive"),
        SettingKey(FILE_AIRPLAY, "hide_top_bar"),
        SettingKey(FILE_AIRPLAY, "hide_bottom_bar"),
        SettingKey(FILE_AIRPLAY, "safe_area_draw_outside"),
        SettingKey(FILE_AIRPLAY, "location_reporting_enabled"),
        SettingKey(FILE_AIRPLAY, "carup_force_immersive_v1"),
        SettingKey(FILE_AIRPLAY, "audio_duck_enabled_v1"),
        SettingKey(FILE_AIRPLAY, "hs5_music_clock_correction"),
        SettingKey(FILE_AIRPLAY, "carup_auto_connect_on_open"),
        SettingKey(FILE_AIRPLAY, "carup_return_ball"),
        // hs5 侧的开关（Hs5DevicePolicy，同一个偏好文件）
        SettingKey(FILE_AIRPLAY, "cluster_enabled"),
        SettingKey(FILE_AIRPLAY, "cluster_mirror_main"),
        SettingKey(FILE_AIRPLAY, "hud_forwarding_enabled"),
        SettingKey(FILE_AIRPLAY, "hud_call_forwarding_enabled"),
        SettingKey(FILE_AIRPLAY, "bt_auto_toggle_v1"),
        // ---- xcertplay_airplay：整数 ----
        SettingKey(FILE_AIRPLAY, "display_scale_tenths"),
        SettingKey(FILE_AIRPLAY, "display_fps"),
        SettingKey(FILE_AIRPLAY, "display_width_physical_mm"),
        SettingKey(FILE_AIRPLAY, "microphone_gain_percent"),
        SettingKey(FILE_AIRPLAY, "hs5_wired_music_buffer_ms"),
        SettingKey(FILE_AIRPLAY, "hs5_wireless_music_buffer_ms"),
        SettingKey(FILE_AIRPLAY, "audio_duck_percent_v1"),
        SettingKey(FILE_AIRPLAY, "hs5_navigation_trim_db"),
        SettingKey(FILE_AIRPLAY, "speech_output_trim_db_v1"),
        SettingKey(FILE_AIRPLAY, "cluster_fps"),
        SettingKey(FILE_AIRPLAY, "screen_off_grace_seconds_v1"),
        SettingKey(FILE_AIRPLAY, "carup_wired_charge_ma"),
        SettingKey(FILE_AIRPLAY, "manual_hotspot_channel"),
        SettingKey(FILE_AIRPLAY, "main_media_audio_buffer_duration_ms"),
        // ---- xcertplay_airplay：字符串 ----
        SettingKey(FILE_AIRPLAY, "display_physical_size_basis"),
        SettingKey(FILE_AIRPLAY, "manufacturer"),
        SettingKey(FILE_AIRPLAY, "model"),
        SettingKey(FILE_AIRPLAY, "oem_label"),
        SettingKey(FILE_AIRPLAY, "mfi_target"),
        SettingKey(FILE_AIRPLAY, "local_mfi_certificate_uri"),
        SettingKey(FILE_AIRPLAY, "local_mfi_private_key_uri"),
        SettingKey(FILE_AIRPLAY, "mfi_i2c_path"),
        SettingKey(FILE_AIRPLAY, "remote_mfi_server"),
        SettingKey(FILE_AIRPLAY, "remote_mfi_token"),
        SettingKey(FILE_AIRPLAY, "wireless_hotspot_mode"),
        SettingKey(FILE_AIRPLAY, "manual_hotspot_ssid"),
        SettingKey(FILE_AIRPLAY, "manual_hotspot_passphrase"),
        SettingKey(FILE_AIRPLAY, "manual_hotspot_band"),
        SettingKey(FILE_AIRPLAY, "manual_hotspot_security"),
        SettingKey(FILE_AIRPLAY, "appearance_mode"),
        SettingKey(FILE_AIRPLAY, "usb_charging_current"),
        SettingKey(FILE_AIRPLAY, "carup_preferred_bt_mac"),
        SettingKey(FILE_AIRPLAY, "cluster_size_override"),
        SettingKey(FILE_AIRPLAY, "cluster_safe_insets"),
        SettingKey(FILE_AIRPLAY, "cluster_view_insets"),
        // ---- xcertplay_airplay：动态键 ----
        SettingKey(FILE_AIRPLAY, "audio_quality_", prefix = true),
        SettingKey(FILE_AIRPLAY, "vehicle_data_", prefix = true),
        SettingKey(FILE_AIRPLAY, "web_display_", prefix = true),
        // ---- diplay ----
        SettingKey(FILE_DIPLAY, "appearance"),
        SettingKey(FILE_DIPLAY, "carup_auto_night_mode"),
        SettingKey(FILE_DIPLAY, "hongqi_default_logo_v1"),
        SettingKey(FILE_DIPLAY, "hongqi_icon_user_cleared"),
        // ---- hqplay_ultra：只回滚主题选择这三个键，其余是 Ultra 会话 / 主题校验的运行时状态 ----
        SettingKey(FILE_HQPLAY, "center_layout"),
        SettingKey(FILE_HQPLAY, "center_palette"),
        SettingKey(FILE_HQPLAY, "center_layout_wallpaper"),
        // ---- carup_keepalive：后台常驻开关（KeepAliveBoot.setKeepAlive 一次写这两个键） ----
        SettingKey(FILE_KEEP_ALIVE, "enabled"),
        SettingKey(FILE_KEEP_ALIVE, "user_disabled"),
    )

    /** 拍下 [files] 各偏好文件的完整内容；之后作为 [plan] 的快照入参。 */
    fun snapshot(context: Context, files: List<String>): Map<String, Map<String, *>> =
        files.associateWith { name -> context.getSharedPreferences(name, Context.MODE_PRIVATE).all }

    private fun List<SettingKey>.covers(file: String, key: String): Boolean =
        any { it.file == file && if (it.prefix) key.startsWith(it.key) else key == it.key }

    /**
     * 算出把设置键恢复到快照状态要写的键值：逐个文件、逐个键比较，只看 [keys] 覆盖的键。
     * - 值相同 → 不动（未改项不产生动作）；
     * - 值不同且快照里有 → 写回快照值；
     * - 值不同且快照里没有（设置页期间新增的键）→ 移除。
     * 不在 [keys] 里的键即使变了也不出现在结果里。
     */
    fun plan(
        snapshot: Map<String, Map<String, *>>,
        current: Map<String, Map<String, *>>,
        keys: List<SettingKey> = SETTING_KEYS,
    ): List<Restore> {
        val out = ArrayList<Restore>()
        for (file in snapshot.keys.sorted()) {
            val snap = snapshot[file] ?: continue
            val cur: Map<String, *> = current[file] ?: emptyMap<String, Any?>()
            // 快照与当前两侧的键都看：设置页期间新增的键只在当前这一侧
            for (key in (snap.keys + cur.keys).filter { keys.covers(file, it) }.sorted()) {
                val before = snap[key]
                if (before == cur[key]) continue
                out.add(Restore(file, key, before))
            }
        }
        return out
    }

    /** 把 [plan] 的结果写回偏好：同文件的键合并成一次提交，[Restore.value] 的类型原样写回。 */
    fun apply(context: Context, restores: List<Restore>) {
        if (restores.isEmpty()) return
        for ((file, items) in restores.groupBy { it.file }) {
            val editor = context.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            for (item in items) {
                when (val value = item.value) {
                    null -> editor.remove(item.key)
                    is Boolean -> editor.putBoolean(item.key, value)
                    is Int -> editor.putInt(item.key, value)
                    is Long -> editor.putLong(item.key, value)
                    is Float -> editor.putFloat(item.key, value)
                    is String -> editor.putString(item.key, value)
                    is Set<*> -> editor.putStringSet(item.key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.apply()
        }
    }

    /**
     * 取消路径上要「最后再写一次」的那部分：常驻开关的两个键。
     * 运行时效果靠 KeepAliveBoot.setKeepAlive(ctx, on) 重新施加，它会连带把 user_disabled 写成 !on
     * （KeepAliveBoot.java:183-186）；快照里这两个键不一定成对（从没动过时都不存在），
     * 所以施加完要把这部分按快照再写一遍，结果才与快照逐键一致。
     */
    fun lateRestores(restores: List<Restore>): List<Restore> =
        restores.filter { it.file == FILE_KEEP_ALIVE }

    /**
     * 取消前后那些「切换时会立即触发动作」的开关值。偏好回滚 + 重读只改字段，
     * 这些项的运行时效果要按重读后的值重新施加；只对值真的变了的项施加，避免无谓的服务启停 / 窗口操作。
     */
    data class RuntimeSwitches(
        val keepAlive: Boolean,
        val clusterWindow: Boolean,
        val returnBall: Boolean,
        val hudForwarding: Boolean,
        val hudCallForwarding: Boolean = true,
        val audioFocus: Boolean,
        val diagnosticLogging: Boolean,
    )

    /** 需要重新施加的动作；某项为 null 表示该开关取消前后没变，不动。 */
    data class Reapply(
        val keepAliveTo: Boolean?,
        val clusterWindowTo: Boolean?,
        val returnBallTo: Boolean?,
        val hudForwardingTo: Boolean?,
        val hudCallForwardingTo: Boolean?,
        val audioFocusTo: Boolean?,
        val diagnosticLoggingTo: Boolean?,
    )

    fun reapplyPlan(before: RuntimeSwitches, after: RuntimeSwitches): Reapply = Reapply(
        keepAliveTo = after.keepAlive.takeIf { it != before.keepAlive },
        clusterWindowTo = after.clusterWindow.takeIf { it != before.clusterWindow },
        returnBallTo = after.returnBall.takeIf { it != before.returnBall },
        hudForwardingTo = after.hudForwarding.takeIf { it != before.hudForwarding },
        hudCallForwardingTo = after.hudCallForwarding.takeIf { it != before.hudCallForwarding },
        audioFocusTo = after.audioFocus.takeIf { it != before.audioFocus },
        diagnosticLoggingTo = after.diagnosticLogging.takeIf { it != before.diagnosticLogging },
    )
}
