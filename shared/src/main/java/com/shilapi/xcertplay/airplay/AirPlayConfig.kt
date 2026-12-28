package com.shilapi.xcertplay.airplay

/** Display insets in pixels, used for CarPlay viewArea and safeArea declarations. */
data class AirPlayInsets(
    val top: Int = 0,
    val bottom: Int = 0,
    val left: Int = 0,
    val right: Int = 0,
)

/**
 * One selectable view area, anchored at the display origin. The display itself is declared as the
 * envelope of all its areas, so switching areas never changes the negotiated stream size.
 */
data class AirPlayViewArea(
    val widthPixels: Int,
    val heightPixels: Int,
    val safeArea: AirPlayInsets? = null,
)

/** One display advertised to the phone in /info. */
data class AirPlayDisplayConfig(
    val widthPixels: Int,
    val heightPixels: Int,
    val widthPhysicalMm: Int? = null,
    val heightPhysicalMm: Int? = null,
    val fps: Int = 60,
    val primaryInputDevice: Int = 1,
    val viewArea: AirPlayInsets? = null,
    val safeArea: AirPlayInsets? = null,
    val safeAreaDrawOutside: Boolean? = null,
    val initialUrl: String? = null,
    /** When non-empty, replaces the single [viewArea]/[safeArea] declaration. */
    val viewAreas: List<AirPlayViewArea> = emptyList(),
    val initialViewArea: Int = 0,
    /** 参照实现 y5.m：状态栏所在的边；/info 仅在非 0 时输出 viewAreaStatusBarEdge（dk.java:3653-3655）。 */
    val statusBarEdge: Int = 0,
)

/** One OEM homescreen icon. */
data class AirPlayIcon(
    val widthPixels: Int,
    val heightPixels: Int,
    val data: ByteArray,
)

data class AirPlayVideoPlaybackConfig(
    val enabled: Boolean = false,
    val featuresEx: String = "AAAAAAAAAABA",
) {
    init {
        // 参照实现 m7 构造器（m7.java:15-18，m7，字节码 33-50）：enabled 且 featuresEx 全为空白时抛 IllegalArgumentException。
        require(!enabled || featuresEx.isNotBlank()) {
            "featuresEx is required when video playback is enabled"
        }
    }
}

/** Immutable accessory configuration consumed by the AirPlay session server. */
data class AirPlayConfig(
    val deviceName: String,
    val deviceId: String,
    val btMac: String,
    val sourceVersion: String,
    val main: AirPlayDisplayConfig,
    val cluster: AirPlayDisplayConfig? = null,
    val rightHandDrive: Boolean = false,
    val port: Int = 7000,
    val entertainmentSampleRate: Int = 48000,
    val hevc: Boolean = false,
    val disableAudioOutput: Boolean = false,
    val microphone: Boolean = false,
    val wirelessAudio: Boolean = false,
    val manufacturer: String = "xcertplay",
    val model: String = "xcertplay",
    val oemLabel: String = "xcertplay",
    val icons: List<AirPlayIcon> = emptyList(),
    val audioQuality: AudioQualitySettings = AudioQualitySettings(),
    val audioSupportedFormats: Set<Long>? = null,
    val videoPlayback: AirPlayVideoPlaybackConfig = AirPlayVideoPlaybackConfig(),
)
