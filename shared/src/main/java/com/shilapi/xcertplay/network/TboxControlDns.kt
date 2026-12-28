package com.shilapi.xcertplay.network

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 定向 DNS（`_carplay-ctrl._tcp.local`）的应答解析与每站点实例表，纯 Kotlin、不依赖 Android。
 *
 * 对应参照实现 `xx.h()`（解析，`xx，字节码 497-975`）、`mt3`（每站点三张 `LinkedHashMap`：PTR / SRV / TXT，
 * `mt3.java`）与 `uo2.i()`（实例名判定）。hs5 的 `DirectedBonjour.parseControlResponse` 把解析与建表合在一处、
 * 校验比参照实现松，5 参重载又是 private，所以 `:shared` 的 TBOX 路径改用这里。
 *
 * 解析规则（任一条不满足即抛 [TboxControlDnsException]，调用方整包丢弃）：
 * - 长度 12..9000 且不超过数据长度；ID 等于查询 ID 或 0；QR=1、opcode=0、TC=0（`flags & 0x200`）、RCODE=0。
 * - QDCOUNT ≤ 65，记录总数 ≤ 128；每条记录 CLASS（去掉高位）必须为 IN(1)。
 * - PTR：owner 等于服务名，rdata 恰好被一个名字读完，目标是实例名。
 * - SRV：owner 是实例名，rdlen ≥ 7，target 恰好填满 rdata；port 为 0 或 target 为空视为离场。
 * - TXT：owner 是实例名；`id=` 键名忽略大小写、值不裁空白、只去掉行尾 NUL、空白记 null、后出现的覆盖先出现的。
 * - 名字：压缩指针只能指回头部 `[12, 当前偏移)`，总长 ≤ 255，标签 ≤ 128 个，字符 ≥ ' ' 且 ≠ 127，严格 UTF-8。
 */
internal class TboxControlDnsException : Exception()

/** DNS 名字：原大小写标签。[lowerKey] 是各标签按 ASCII 小写后用 `\0` 拼接（参照实现 `ft3.b`）。 */
internal class TboxControlDnsName(val labels: List<String>) {
    val lowerKey: String = labels.joinToString("\u0000") { label -> asciiLower(label) }

    companion object {
        private fun asciiLower(label: String): String {
            val chars = label.toCharArray()
            for (i in chars.indices) {
                val c = chars[i]
                if (c in 'A'..'Z') chars[i] = c + 32
            }
            return String(chars)
        }
    }
}

internal sealed interface TboxControlDnsRecord {
    /** 参照实现 `kt3.getName()`：PTR 记的是 PTR 的目标名（实例全名），SRV / TXT 记的是 owner。 */
    val name: TboxControlDnsName
    val ttl: Long
}

internal class TboxControlDnsPointer(override val name: TboxControlDnsName, override val ttl: Long) : TboxControlDnsRecord

internal class TboxControlDnsService(val target: TboxControlDnsName, val port: Int)

internal class TboxControlDnsServer(
    override val name: TboxControlDnsName,
    override val ttl: Long,
    /** null = port 为 0 或 target 为空，参照实现 `mt3.a` 对此直接删表项。 */
    val service: TboxControlDnsService?,
) : TboxControlDnsRecord

internal class TboxControlDnsText(
    override val name: TboxControlDnsName,
    override val ttl: Long,
    /** TXT 里的 `id`；没有 `id=` 段或值为空白时为 null。 */
    val bluetoothId: String?,
) : TboxControlDnsRecord

internal data class TboxControlDnsEndpoint(
    val serviceName: String,
    val port: Int,
    val host: String,
    val bluetoothId: String?,
)

internal object TboxControlDnsCodec {
    const val SERVICE_TYPE_PTR = 12
    const val SERVICE_TYPE_TXT = 16
    const val SERVICE_TYPE_SRV = 33
    const val CLASS_IN = 1
    const val MAX_PACKET_BYTES = 9_000
    private const val MAX_QUESTIONS = 65
    private const val MAX_RECORDS = 128
    val SERVICE_LABELS = listOf("_carplay-ctrl", "_tcp", "local")
    private val SERVICE_KEY = SERVICE_LABELS.joinToString("\u0000")
    private val INSTANCE_LABEL_COUNT = SERVICE_LABELS.size + 1

    /** 参照实现 `uo2.i(ft3)`：恰好 4 段，且后三段等于 `_carplay-ctrl._tcp.local`。 */
    fun isInstanceName(name: TboxControlDnsName): Boolean =
        name.labels.size == INSTANCE_LABEL_COUNT && TboxControlDnsName(name.labels.drop(1)).lowerKey == SERVICE_KEY

    /** 参照实现 `xx.h(txId)`：解析整包；任何畸形都抛 [TboxControlDnsException]。 */
    fun parse(data: ByteArray, length: Int, txId: Int): List<TboxControlDnsRecord> {
        if (length < 12 || length > MAX_PACKET_BYTES || length > data.size) throw TboxControlDnsException()
        val id = u16(data, length, 0)
        val flags = u16(data, length, 2)
        if (
            (id != txId && id != 0) ||
            (flags and 0x8000) == 0 ||
            (flags and 0x7800) != 0 ||
            (flags and 0x0200) != 0 ||
            (flags and 0x000F) != 0
        ) {
            throw TboxControlDnsException()
        }
        val questions = u16(data, length, 4)
        val records = u16(data, length, 6) + u16(data, length, 8) + u16(data, length, 10)
        if (questions > MAX_QUESTIONS || records > MAX_RECORDS) throw TboxControlDnsException()
        var offset = 12
        repeat(questions) {
            offset = readName(data, length, offset).end + 4
            requireRange(data, length, offset - 4, 4)
        }
        val result = ArrayList<TboxControlDnsRecord>()
        repeat(records) {
            val owner = readName(data, length, offset)
            offset = owner.end
            requireRange(data, length, offset, 10)
            val type = u16(data, length, offset)
            val recordClass = u16(data, length, offset + 2) and 0x7FFF
            val ttl = (u16(data, length, offset + 4).toLong() shl 16) or u16(data, length, offset + 6).toLong()
            val rdataLength = u16(data, length, offset + 8)
            val rdata = offset + 10
            val end = rdata + rdataLength
            requireRange(data, length, rdata, rdataLength)
            if (recordClass == CLASS_IN) {
                when (type) {
                    SERVICE_TYPE_PTR -> if (owner.name.lowerKey == SERVICE_KEY) {
                        val target = readName(data, length, rdata)
                        if (target.end != end) throw TboxControlDnsException()
                        if (isInstanceName(target.name)) {
                            result += TboxControlDnsPointer(target.name, ttl)
                        }
                    }
                    SERVICE_TYPE_SRV -> if (isInstanceName(owner.name)) {
                        if (rdataLength < 7) throw TboxControlDnsException()
                        val port = u16(data, length, rdata + 4)
                        val target = readName(data, length, rdata + 6)
                        if (target.end != end) throw TboxControlDnsException()
                        val service =
                            if (port == 0 || target.name.labels.isEmpty()) null else TboxControlDnsService(target.name, port)
                        result += TboxControlDnsServer(owner.name, ttl, service)
                    }
                    SERVICE_TYPE_TXT -> if (isInstanceName(owner.name)) {
                        result += TboxControlDnsText(owner.name, ttl, readBluetoothId(data, length, rdata, end))
                    }
                }
            }
            offset = end
        }
        if (offset != length) throw TboxControlDnsException()
        return result
    }

    /** TXT 的 `id=` 段：键名忽略大小写，值只去掉行尾 NUL、不裁空白，空白记 null，后者覆盖前者。 */
    private fun readBluetoothId(data: ByteArray, length: Int, rdata: Int, end: Int): String? {
        var bluetoothId: String? = null
        var cursor = rdata
        while (cursor < end) {
            val segmentLength = u8(data, length, cursor)
            val next = cursor + 1 + segmentLength
            if (next > end) throw TboxControlDnsException()
            if (
                segmentLength >= 3 &&
                equalsIgnoreCase(u8(data, length, cursor + 1), 'i') &&
                equalsIgnoreCase(u8(data, length, cursor + 2), 'd') &&
                u8(data, length, cursor + 3) == '='.code
            ) {
                val value = strictUtf8(data, length, cursor + 4, segmentLength - 3).trimEnd('\u0000')
                bluetoothId = value.ifBlank { null }
            }
            cursor = next
        }
        return bluetoothId
    }

    private fun equalsIgnoreCase(a: Int, b: Char): Boolean =
        a == b.code || Character.toLowerCase(a.toChar()) == Character.toLowerCase(b) ||
            Character.toUpperCase(a.toChar()) == Character.toUpperCase(b)

    /** 参照实现 `xx.g(offset)`：返回名字与其在报文里的结束偏移（压缩指针按指针后的位置算）。 */
    private fun readName(data: ByteArray, length: Int, firstOffset: Int): NameEnd {
        val labels = ArrayList<String>()
        val visited = LinkedHashSet<Int>()
        var endAfterPointer = -1
        var totalLength = 1
        var offset = firstOffset
        var jumps = 0
        while (true) {
            jumps++
            if (jumps > 128 || !visited.add(offset)) throw TboxControlDnsException()
            val labelLength = u8(data, length, offset)
            if (labelLength and 0xC0 == 0xC0) {
                val pointer = ((labelLength and 0x3F) shl 8) or u8(data, length, offset + 1)
                if (pointer < 12 || pointer >= offset) throw TboxControlDnsException()
                if (endAfterPointer < 0) endAfterPointer = offset + 2
                offset = pointer
            } else {
                if (labelLength and 0xC0 != 0) throw TboxControlDnsException()
                if (labelLength == 0) {
                    // 参照实现 `xx.g`：未压缩的结尾返回根标记之后的位置；跟过指针的返回指针之后的位置。
                    return NameEnd(TboxControlDnsName(labels), if (endAfterPointer >= 0) endAfterPointer else offset + 1)
                }
                totalLength += labelLength + 1
                if (totalLength > 255) throw TboxControlDnsException()
                val label = strictUtf8(data, length, offset + 1, labelLength)
                if (label.any { it < ' ' || it == '\u007f' }) throw TboxControlDnsException()
                labels += label
                offset += 1 + labelLength
            }
        }
    }

    private fun strictUtf8(data: ByteArray, length: Int, offset: Int, count: Int): String {
        requireRange(data, length, offset, count)
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data, offset, count))
                .toString()
        } catch (_: CharacterCodingException) {
            throw TboxControlDnsException()
        }
    }

    private fun requireRange(data: ByteArray, length: Int, offset: Int, count: Int) {
        if (offset < 0 || count < 0 || offset > length - count || offset > data.size - count) {
            throw TboxControlDnsException()
        }
    }

    private fun u8(data: ByteArray, length: Int, offset: Int): Int {
        requireRange(data, length, offset, 1)
        return data[offset].toInt() and 0xFF
    }

    private fun u16(data: ByteArray, length: Int, offset: Int): Int =
        (u8(data, length, offset) shl 8) or u8(data, length, offset + 1)

    private class NameEnd(val name: TboxControlDnsName, val end: Int)
}

/**
 * 参照实现 `mt3`：一个站点的实例表。三张表的键都是实例全名的小写形式（`ft3.b`）。
 *
 * - [apply] 是 `mt3.a(data, len, txId)`：解析 → 清掉到期项 → 写表 → 列出端点；畸形应答整包丢弃、不写任何一条。
 *   TTL 按 `min(ttl, 120)` 秒计到期时刻，TTL 为 0 视为离场直接删；新键且表已 32 项时先删最早的一项。
 * - [buildQuery] 是 `mt3.c(id)`：PTR 问题 + 对每个已知实例「缺 SRV 才问 SRV、缺 TXT 才问 TXT」。
 */
internal class TboxControlInstanceTable(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Entry(val value: Any?, val expiresAtMs: Long)

    private val pointers = LinkedHashMap<String, Entry>()
    private val servers = LinkedHashMap<String, Entry>()
    private val texts = LinkedHashMap<String, Entry>()

    /** @return 本次应答建表后的端点列表；应答畸形时为空表且不改动任何一张表。 */
    fun apply(data: ByteArray, length: Int, txId: Int, stationHost: String): List<TboxControlDnsEndpoint> {
        if (txId < 1 || txId >= 65536) return emptyList()
        return try {
            val records = TboxControlDnsCodec.parse(data, length, txId)
            val now = purgeExpired()
            for (record in records) {
                val expiresAt = minOf(record.ttl, MAX_TTL_SECONDS) * 1_000L + now
                val key = record.name.lowerKey
                when (record) {
                    is TboxControlDnsPointer ->
                        put(pointers, key, record.name, expiresAt, record.ttl == 0L)
                    is TboxControlDnsServer -> {
                        val service = record.service
                        if (service == null) {
                            servers.remove(key)
                        } else {
                            put(servers, key, service, expiresAt, record.ttl == 0L)
                        }
                    }
                    is TboxControlDnsText ->
                        put(texts, key, record.bluetoothId, expiresAt, record.ttl == 0L)
                }
            }
            endpoints(stationHost)
        } catch (_: TboxControlDnsException) {
            emptyList()
        }
    }

    /** 参照实现 `mt3.c(id)`：返回查询报文；ID 不是非零 16 位时返回 null。 */
    fun buildQuery(txId: Int): ByteArray? {
        if (txId < 1 || txId >= 65536) return null
        purgeExpired()
        val questions = ArrayList<Pair<List<String>, Int>>()
        questions += TboxControlDnsCodec.SERVICE_LABELS to TboxControlDnsCodec.SERVICE_TYPE_PTR
        for ((key, entry) in pointers) {
            val instance = (entry.value as TboxControlDnsName).labels
            if (!servers.containsKey(key)) {
                questions += instance to TboxControlDnsCodec.SERVICE_TYPE_SRV
            }
            if (!texts.containsKey(key)) {
                questions += instance to TboxControlDnsCodec.SERVICE_TYPE_TXT
            }
        }
        val out = ByteArrayOutputStream()
        writeU16(out, txId)
        writeU16(out, 0)
        writeU16(out, questions.size)
        repeat(3) { writeU16(out, 0) }
        for ((labels, type) in questions) {
            for (label in labels) {
                val bytes = label.toByteArray(StandardCharsets.UTF_8)
                out.write(bytes.size)
                out.write(bytes, 0, bytes.size)
            }
            out.write(0)
            writeU16(out, type)
            writeU16(out, TboxControlDnsCodec.CLASS_IN)
        }
        return out.toByteArray()
    }

    /** 参照实现 `mt3.b()`：删掉三张表里 `expires <= now` 的项，返回当前时刻。 */
    private fun purgeExpired(): Long {
        val now = clock()
        for (table in listOf(pointers, servers, texts)) {
            table.entries.removeIf { it.value.expiresAtMs <= now }
        }
        return now
    }

    /** 参照实现 `mt3.d(map, key, value, expires, ttlZero)`。 */
    private fun put(table: LinkedHashMap<String, Entry>, key: String, value: Any?, expiresAt: Long, ttlZero: Boolean) {
        if (ttlZero) {
            table.remove(key)
            return
        }
        if (!table.containsKey(key) && table.size == TABLE_CAPACITY) {
            table.remove(table.keys.first())
        }
        table[key] = Entry(value, expiresAt)
    }

    /** 遍历 PTR 表，取同键的 SRV；SRV 缺失或已离场则跳过。主机地址用站点地址。 */
    private fun endpoints(stationHost: String): List<TboxControlDnsEndpoint> {
        val result = ArrayList<TboxControlDnsEndpoint>()
        for ((key, pointer) in pointers) {
            val service = servers[key]?.value as? TboxControlDnsService ?: continue
            result += TboxControlDnsEndpoint(
                serviceName = (pointer.value as TboxControlDnsName).labels.first(),
                port = service.port,
                host = stationHost,
                bluetoothId = texts[key]?.value as? String,
            )
        }
        return result
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    companion object {
        /** 参照实现 `mt3.a`：TTL 上限 120 秒。 */
        const val MAX_TTL_SECONDS = 120L
        /** 参照实现 `mt3.d`：每张表上限 32 项，满了删最早的一项。 */
        const val TABLE_CAPACITY = 32
    }
}
