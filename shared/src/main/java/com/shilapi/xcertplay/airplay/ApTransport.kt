package com.shilapi.xcertplay.airplay

/**
 * APTransport 二进制包（参照实现 ch.java / fh.java，对齐自 e7.java 的解复用）。
 *
 * 32 字节大端头：
 *   0  u32 包总长（含头）
 *   4  u32 包类型 FourCC（asyn / sync / rply / comm）
 *   8  u64 groupId
 *   16 u32 messageType
 *   20 u64 replyToken
 *   28 u32 replyStatus
 *   32 ...   负载
 */
internal object ApTransport {
    const val ASYN = 0x6173796e
    const val SYNC = 0x73796e63
    const val RPLY = 0x72706c79
    const val COMM = 0x636f6d6d

    const val HEADER_BYTES = 32
    const val MAX_PAYLOAD = 4194272
    private const val MAX_PACKAGE = MAX_PAYLOAD + HEADER_BYTES

    class Frame(
        val type: Int,
        val groupId: Long,
        val messageType: Int,
        val replyToken: Long,
        val replyStatus: Int,
        val payload: ByteArray,
    ) {
        fun typeName(): String = fourCc(type)
    }

    /** 缓冲区是否以一个**完整**的 APTransport 包开始（避免把 RTSP 文本误判，也避免半包越界）。 */
    fun hasHeader(buffer: ByteArray): Boolean = startsWithHeader(buffer) && readU32(buffer, 0) <= buffer.size

    /** 头部签名合法（长度字段在范围内、类型是四种之一），不要求负载到齐。 */
    fun startsWithHeader(buffer: ByteArray): Boolean {
        if (buffer.size < HEADER_BYTES) {
            return false
        }
        // RTSP 请求以大写方法名开头，APTransport 首字节是长度的最高字节（通常 0）
        val first = buffer[0].toInt() and 0xFF
        if (first in 'A'.code..'Z'.code) {
            return false
        }
        val length = readU32(buffer, 0)
        if (length < HEADER_BYTES || length > MAX_PACKAGE) {
            return false
        }
        val type = readU32(buffer, 4)
        // 参照实现 ch.a()（ch.java:11-34）：线上只接受 {asyn, sync, rply}；comm（ch.d）仅作内层 demux 类型
        // （mb4.f 检查 fhVar.c == ch.d，对应 v2 Frame.messageType），不作为外层包类型。
        return type == ASYN || type == SYNC || type == RPLY
    }

    /** 解码一个包；buf 必须以合法包头开始。返回 frame + 剩余字节。 */
    fun decode(buffer: ByteArray): Pair<Frame, ByteArray> {
        val length = readU32(buffer, 0)
        val frame = Frame(
            type = readU32(buffer, 4),
            groupId = readU64(buffer, 8),
            messageType = readU32(buffer, 16),
            replyToken = readU64(buffer, 20),
            replyStatus = readU32(buffer, 28),
            payload = buffer.copyOfRange(HEADER_BYTES, length),
        )
        return frame to buffer.copyOfRange(length, buffer.size)
    }

    fun encode(type: Int, groupId: Long, messageType: Int, replyToken: Long,
               replyStatus: Int, payload: ByteArray): ByteArray {
        // 参照实现 ch.b()（ch.java:34-45）：包类型不在 {asyn, sync, rply}、或负载超过 4194272 时拋 IllegalArgumentException，不发。
        require(type == ASYN || type == SYNC || type == RPLY) { "Unsupported APTransport package type" }
        require(payload.size <= MAX_PAYLOAD) { "APTransport payload exceeds the package limit" }
        val out = ByteArray(HEADER_BYTES + payload.size)
        writeU32(out, 0, out.size)
        writeU32(out, 4, type)
        writeU64(out, 8, groupId)
        writeU32(out, 16, messageType)
        writeU64(out, 20, replyToken)
        writeU32(out, 28, replyStatus)
        payload.copyInto(out, HEADER_BYTES)
        return out
    }

    /** 未处理同步包时回 rply（参照实现 e7.java:1806-1816：status=-4）。 */
    fun rejectSync(frame: Frame): ByteArray =
        encode(RPLY, frame.groupId, frame.messageType, frame.replyToken, -4, ByteArray(0))

    private fun fourCc(value: Int): String = String(
        charArrayOf(
            ((value ushr 24) and 0xFF).toChar(),
            ((value ushr 16) and 0xFF).toChar(),
            ((value ushr 8) and 0xFF).toChar(),
            (value and 0xFF).toChar(),
        ),
    )

    private fun readU32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun readU64(bytes: ByteArray, offset: Int): Long =
        (readU32(bytes, offset).toLong() shl 32) or (readU32(bytes, offset + 4).toLong() and 0xFFFFFFFFL)

    private fun writeU32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun writeU64(bytes: ByteArray, offset: Int, value: Long) {
        writeU32(bytes, offset, (value ushr 32).toInt())
        writeU32(bytes, offset + 4, value.toInt())
    }
}
