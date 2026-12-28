package com.shilapi.xcertplay.airplay

/**
 * 生成 `/info` 的 `audioFormats` 声明（严格对齐参照实现 dk.java:3265-3292）。
 *
 * - 有线（`wireless=false`）：100/101 全量 LPCM（`50172 = 0xC3FC` 立体声+单声道，`16724 = 0x4154` 单声道与麦上行），102 AAC-LC 48k 立体声（`8388608 = 0x800000`）。
 * - 无线（`wireless=true`）：在 LPCM 之上叠加全量 Opus 16k/24k/48k（`0x70000000`），`compatibility` 与 `100/media` 保持 LPCM，`102/media` 为 AAC-LC 48k 立体声。
 * 不受独立音质上限或本地探测收窄影响，避免特定 iOS 版本/语音模式协商不到匹配格式。
 */
object CarPlayAudioFormats {
    /** 50172 (0xC3FC): LPCM 8/16/24/32/44.1/48 kHz mono+stereo */
    const val LPCM_ALL_BITS = 0x0000C3FCL
    /** 16724 (0x4154): LPCM 8/16/24/32/44.1/48 kHz mono */
    const val LPCM_MONO_BITS = 0x00004154L
    /** 1879048192 (0x70000000): Opus 16/24/48 kHz mono */
    const val OPUS_ALL_BITS = 0x70000000L
    /** 8388608 (0x800000): AAC-LC 48 kHz stereo */
    const val AAC_LC_48K_STEREO_BIT = 0x00800000L

    fun build(
        @Suppress("UNUSED_PARAMETER") quality: AudioQualitySettings = AudioQualitySettings(),
        microphone: Boolean,
        wireless: Boolean,
        @Suppress("UNUSED_PARAMETER") supportedOutput: Set<Long>? = null,
    ): List<Map<String, Any?>> {
        val opusBits = if (wireless) OPUS_ALL_BITS else 0L
        val compatMicBits = if (microphone) LPCM_MONO_BITS else null
        val activeMicBits = if (microphone) (LPCM_MONO_BITS or opusBits) else null
        val wideOutputBits = LPCM_ALL_BITS or opusBits
        val narrowOutputBits = LPCM_MONO_BITS or opusBits

        fun entry(type: Int, audioType: String, output: Long, input: Long? = null): Map<String, Any?> =
            linkedMapOf<String, Any?>("type" to type, "audioType" to audioType, "audioOutputFormats" to output)
                .apply { if (input != null && input != 0L) put("audioInputFormats", input) }

        return listOf(
            entry(100, "compatibility", LPCM_ALL_BITS, compatMicBits),
            entry(101, "compatibility", LPCM_ALL_BITS),
            entry(100, "default", wideOutputBits, activeMicBits),
            entry(100, "alert", wideOutputBits),
            entry(100, "media", LPCM_ALL_BITS),
            entry(100, "telephony", narrowOutputBits, activeMicBits),
            entry(100, "speechRecognition", narrowOutputBits, activeMicBits),
            entry(101, "default", wideOutputBits),
            entry(102, "media", AAC_LC_48K_STEREO_BIT),
        )
    }
}
