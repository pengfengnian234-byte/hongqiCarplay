package com.shilapi.xcertplay.ui.ultra

/**
 * 歌词用的播放位置时钟。
 *
 * 参照实现媒体状态里带「位置采样的实时时刻」（q64.java:45-71 的 `d()`），每帧用
 * `p64.b(now)`（p64.java:50-89）得到实时位置：位置已知且正在播放才累加流逝时间，
 * 再封顶到曲目时长（时长 > 0 才封），每帧按实时位置选歌词行（a64.java:88-138）。
 *
 * v2 的媒体桥只给位置快照、不给采样时刻，所以由轮询方在「位置值变化」的那一刻记下采样时刻
 * （[anchor]），读取节拍远小于手机上报间隔，误差只有一个节拍。
 */
internal object MerchantLyricsClock {

    /** 一次位置采样：[positionMs] 是在 [atMs]（elapsedRealtime 基准）读到的。 */
    data class Sample(val positionMs: Long, val atMs: Long)

    /** 一拍的读数：位置采样 + 曲目时长 + 在播。整包交给歌词视图，内容不变不会触发重组。 */
    data class Reading(val sample: Sample?, val durationMs: Long, val playing: Boolean) {
        /** 此刻的实时位置；-1 表示还没有位置。 */
        fun positionMs(nowMs: Long): Long = MerchantLyricsClock.realtimeMs(sample, nowMs, playing, durationMs)
    }

    /**
     * 这一拍该用哪个采样（参照实现 q64.java:45-71 的 `d()`，四种情形按优先级）：
     * 1. 还没有位置数据：沿用上一条。
     * 2. 位置值变了（含换曲归零）：手机给了新位置，以这一拍读到的时刻为新采样。
     * 3. 位置值没变、播放态翻了：参照实现把此刻的实时位置固化下来，并把此刻记成新的采样时刻——
     *    否则暂停后恢复播放会从旧采样时刻起算，位置一下跳到「好像中间没停过」的地方。
     * 4. 其余：原样沿用。旧快照不能当成此刻的位置。
     *
     * @param previous 上一条采样；null 表示还没有
     * @param polledPositionMs 这次读到的位置，-1 表示还没有数据
     * @param wasPlaying 上一拍的播放态；null 表示不知道，不判翻转
     */
    fun anchor(
        previous: Sample?,
        polledPositionMs: Long,
        nowMs: Long,
        wasPlaying: Boolean?,
        playing: Boolean,
        durationMs: Long,
    ): Sample? {
        if (polledPositionMs < 0L) return previous
        if (previous == null) return Sample(polledPositionMs, nowMs)
        if (previous.positionMs != polledPositionMs) return Sample(polledPositionMs, nowMs)
        if (wasPlaying != null && wasPlaying != playing) {
            return Sample(realtimeMs(previous, nowMs, wasPlaying, durationMs), nowMs)
        }
        return previous
    }

    /**
     * 轮询一拍（纯函数）：[status] 为 1 表示在播，[durationMs] ≤ 0 表示时长未知。
     * 位置、状态、时长三个值一起读，采样按 [anchor] 定。
     */
    fun poll(
        previous: Reading?,
        positionMs: Long,
        status: Int,
        durationMs: Long,
        nowMs: Long,
    ): Reading {
        val playing = status == 1
        return Reading(
            anchor(previous?.sample, positionMs, nowMs, previous?.playing, playing, durationMs),
            durationMs,
            playing,
        )
    }

    /** 参照实现 p64.b(now)：实时位置 = 位置 + 流逝，仅在播才累加，封顶到时长；没有位置返回 -1。 */
    fun realtimeMs(sample: Sample?, nowMs: Long, playing: Boolean, durationMs: Long): Long {
        val position = sample?.positionMs ?: return -1L
        val base = maxOf(position, 0L)
        val elapsed = if (playing && nowMs > sample.atMs) nowMs - sample.atMs else 0L
        val positionMs = base + elapsed
        return if (durationMs > 0L) minOf(positionMs, durationMs) else positionMs
    }

    /**
     * 一行歌词内的毫秒数（参照实现 r64.d：行内位置 − 行开始时间，负数取 0）。
     * 封顶到时长后，最后一行不会越过曲目总长继续往下走。
     */
    fun lineMs(sample: Sample?, nowMs: Long, playing: Boolean, durationMs: Long, lineStartMs: Long): Long {
        val position = realtimeMs(sample, nowMs, playing, durationMs)
        if (position < 0L) return 0L
        return (position - lineStartMs).coerceAtLeast(0L)
    }
}
