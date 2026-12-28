package com.shilapi.xcertplay.media

/** The player accepts the union of the wired and wireless buffer presets. */
object MainMediaAudioBuffer {
    val WIRED_OPTIONS = listOf(50, 100, 150, 200, 300, 400, 500, 600, 700, 800, 900, 1000)
    val WIRELESS_OPTIONS = listOf(300, 500, 1000)
    const val DEFAULT_DURATION_MS = 500

    private const val BYTES_PER_PCM_16_SAMPLE = 2L
    private const val MILLIS_PER_SECOND = 1_000L
    private const val STREAM_TYPE_MAIN_AUDIO = 100
    private const val STREAM_TYPE_MAIN_HIGH_AUDIO = 102

    fun sanitizeDurationMs(durationMs: Int): Int =
        if (durationMs in WIRED_OPTIONS) durationMs else 300

    /**
     * Capacity in bytes for [durationMs] of 16-bit PCM at [sampleRate] and [channelCount].
     *
     * The system minimum reported by AudioTrack stays the lower bound, and the result never
     * exceeds [Int.MAX_VALUE] so it can be handed to the AudioTrack builder directly.
     */
    fun bufferSizeBytes(
        durationMs: Int,
        sampleRate: Int,
        channelCount: Int,
        minBufferBytes: Int,
    ): Int {
        require(sampleRate > 0)
        require(channelCount > 0)
        require(minBufferBytes > 0)
        val capacity = sampleRate.toLong() * channelCount * BYTES_PER_PCM_16_SAMPLE *
            sanitizeDurationMs(durationMs) / MILLIS_PER_SECOND
        return maxOf(minBufferBytes.toLong(), capacity).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** True only for the main media stream, whose buffered duration is user configurable. */
    fun isMainMedia(audioType: String, payloadType: Int): Boolean =
        audioType.equals("media", ignoreCase = true) &&
            (payloadType == STREAM_TYPE_MAIN_AUDIO || payloadType == STREAM_TYPE_MAIN_HIGH_AUDIO)
}
