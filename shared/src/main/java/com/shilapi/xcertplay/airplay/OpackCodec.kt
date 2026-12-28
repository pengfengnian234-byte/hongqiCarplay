package com.shilapi.xcertplay.airplay

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Pure-Kotlin Apple OPACK binary codec (ported from reference implementation o34.j0 / th4.s / xx):
 * Supports OPACK dictionaries, arrays, booleans, null, UUIDs, inline & signed little-endian
 * integers, float32/float64, UTF-8 strings, byte data blocks (up to 8-byte length), and
 * object back-references without throwing on malformed input from [decodeDictionary].
 */
object OpackCodec {
    private const val MAX_DEPTH = 32

    fun decode(bytes: ByteArray): Any? {
        if (bytes.isEmpty()) {
            throw IllegalArgumentException("Empty OPACK payload")
        }
        val reader = Reader(bytes)
        val root = reader.readValue(0)
        if (reader.pos != bytes.size) {
            throw IllegalStateException("Trailing OPACK bytes at ${reader.pos}/${bytes.size}")
        }
        return root
    }

    fun looksLikeOpackDictionary(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val marker = bytes[0].toInt() and 0xFF
        return marker in 0xE0..0xEF
    }

    fun decodeDictionary(bytes: ByteArray): Map<String, Any?>? {
        if (bytes.isEmpty() || !looksLikeOpackDictionary(bytes)) {
            return null
        }
        return runCatching {
            val reader = Reader(bytes)
            val root = reader.readValue(0)
            if (root !is Map<*, *> || reader.pos != bytes.size) {
                return null
            }
            val out = LinkedHashMap<String, Any?>(root.size)
            for ((k, v) in root) {
                if (k !is String) return null
                out[k] = v
            }
            out
        }.getOrNull()
    }

    fun encodeDictionary(map: Map<String, Any?>): ByteArray {
        val out = ByteArrayOutputStream()
        writeDictionary(out, map)
        return out.toByteArray()
    }

    private fun writeValue(out: ByteArrayOutputStream, value: Any?) {
        when (value) {
            null -> out.write(0x04)
            is Boolean -> out.write(if (value) 0x01 else 0x02)
            is Number -> writeNumber(out, value)
            is String -> writeString(out, value)
            is ByteArray -> writeBytes(out, value)
            is UUID -> writeUuid(out, value)
            is List<*> -> writeArray(out, value)
            is Map<*, *> -> writeDictionary(out, value)
            else -> throw IllegalArgumentException("Unsupported OPACK value type: ${value.javaClass.name}")
        }
    }

    private fun writeUuid(out: ByteArrayOutputStream, uuid: UUID) {
        out.write(0x05)
        val buf = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        buf.putLong(uuid.mostSignificantBits)
        buf.putLong(uuid.leastSignificantBits)
        out.write(buf.array())
    }

    private fun writeNumber(out: ByteArrayOutputStream, number: Number) {
        if (number is Float) {
            out.write(0x35)
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            buf.putFloat(number)
            out.write(buf.array())
            return
        }
        if (number is Double) {
            out.write(0x36)
            val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            buf.putDouble(number)
            out.write(buf.array())
            return
        }
        val v = number.toLong()
        when {
            v in 0L..39L -> out.write((0x08L + v).toInt())
            v in Byte.MIN_VALUE.toLong()..Byte.MAX_VALUE.toLong() -> {
                out.write(0x30)
                writeLe(out, v, 1)
            }
            v in Short.MIN_VALUE.toLong()..Short.MAX_VALUE.toLong() -> {
                out.write(0x31)
                writeLe(out, v, 2)
            }
            v in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() -> {
                out.write(0x32)
                writeLe(out, v, 4)
            }
            else -> {
                out.write(0x33)
                writeLe(out, v, 8)
            }
        }
    }

    private fun writeString(out: ByteArrayOutputStream, s: String) {
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        when {
            bytes.size <= 32 -> {
                out.write(0x40 + bytes.size)
                out.write(bytes)
            }
            bytes.size <= 0xFF -> {
                out.write(0x61)
                out.write(bytes.size)
                out.write(bytes)
            }
            bytes.size <= 0xFFFF -> {
                out.write(0x62)
                writeLe(out, bytes.size.toLong(), 2)
                out.write(bytes)
            }
            else -> {
                out.write(0x63)
                writeLe(out, bytes.size.toLong(), 4)
                out.write(bytes)
            }
        }
    }

    private fun writeBytes(out: ByteArrayOutputStream, bytes: ByteArray) {
        when {
            bytes.size <= 32 -> {
                out.write(0x70 + bytes.size)
                out.write(bytes)
            }
            bytes.size <= 0xFF -> {
                out.write(0x91)
                out.write(bytes.size)
                out.write(bytes)
            }
            bytes.size <= 0xFFFF -> {
                out.write(0x92)
                writeLe(out, bytes.size.toLong(), 2)
                out.write(bytes)
            }
            else -> {
                out.write(0x93)
                writeLe(out, bytes.size.toLong(), 4)
                out.write(bytes)
            }
        }
    }

    private fun writeArray(out: ByteArrayOutputStream, list: List<*>) {
        if (list.size < 15) {
            out.write(0xD0 + list.size)
            for (item in list) {
                writeValue(out, item)
            }
        } else {
            out.write(0xDF)
            for (item in list) {
                writeValue(out, item)
            }
            out.write(0x03)
        }
    }

    private fun writeDictionary(out: ByteArrayOutputStream, map: Map<*, *>) {
        if (map.size < 15) {
            out.write(0xE0 + map.size)
            for ((k, v) in map) {
                writeString(out, k?.toString() ?: "")
                writeValue(out, v)
            }
        } else {
            out.write(0xEF)
            for ((k, v) in map) {
                writeString(out, k?.toString() ?: "")
                writeValue(out, v)
            }
            out.write(0x03)
        }
    }

    private fun writeLe(out: ByteArrayOutputStream, value: Long, width: Int) {
        for (i in 0 until width) {
            out.write(((value ushr (i * 8)) and 0xFFL).toInt())
        }
    }

    private class Reader(private val data: ByteArray) {
        var pos = 0
        private val objectTable = ArrayList<Any>()

        private fun <T : Any> trackObject(value: T): T {
            objectTable.add(value)
            return value
        }

        private fun readObjectRef(index: Int): Any {
            if (index < 0 || index >= objectTable.size) {
                throw IllegalStateException("OPACK object reference $index is out of range")
            }
            return objectTable[index]
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH || pos >= data.size) {
                throw IllegalStateException("Invalid OPACK depth or EOF")
            }
            val marker = data[pos++].toInt() and 0xFF
            return when {
                marker == 0x01 -> true
                marker == 0x02 -> false
                marker == 0x04 -> null
                marker == 0x05 -> {
                    val bytes = readBytes(16)
                    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                    trackObject(UUID(bb.getLong(), bb.getLong()))
                }
                marker == 0x06 ->
                    throw IllegalStateException("Unsupported OPACK absolute-time tag 0x06")
                marker in 0x08..0x2F -> (marker - 0x08).toLong()
                marker in 0x30..0x33 -> {
                    val width = 1 shl (marker and 0x0F)
                    var value = readLeUnsigned(width)
                    if (width < 8 && (data[pos - 1].toInt() and 0x80) != 0) {
                        value = value or (-1L shl (width * 8))
                    }
                    trackObject(value)
                }
                marker == 0x35 ->
                    trackObject(java.lang.Float.intBitsToFloat(readLeUnsigned(4).toInt()))
                marker == 0x36 ->
                    trackObject(java.lang.Double.longBitsToDouble(readLeUnsigned(8)))
                marker in 0x40..0x60 -> trackObject(readString(marker - 0x40))
                marker in 0x61..0x64 -> trackObject(readString(readLenChecked(marker - 0x60)))
                marker in 0x70..0x90 -> trackObject(readBytes(marker - 0x70))
                marker in 0x91..0x94 -> trackObject(readBytes(readLenChecked(1 shl (marker - 0x91))))
                marker in 0xA0..0xC0 -> readObjectRef(marker - 0xA0)
                marker in 0xC1..0xC4 -> readObjectRef(readLenChecked(marker - 0xC0))
                marker in 0xD0..0xDE -> {
                    val count = marker - 0xD0
                    val list = ArrayList<Any?>(count)
                    for (i in 0 until count) {
                        list.add(readValue(depth + 1))
                    }
                    list
                }
                marker == 0xDF -> {
                    val list = ArrayList<Any?>()
                    while (pos < data.size && (data[pos].toInt() and 0xFF) != 0x03) {
                        list.add(readValue(depth + 1))
                    }
                    if (pos >= data.size) throw IllegalStateException("Unterminated OPACK array")
                    pos++ // consume 0x03 terminator
                    list
                }
                marker in 0xE0..0xEE -> {
                    val count = marker - 0xE0
                    val map = LinkedHashMap<String, Any?>(count)
                    for (i in 0 until count) {
                        val key = readValue(depth + 1) as? String
                            ?: throw IllegalStateException("OPACK dict key is not string")
                        map[key] = readValue(depth + 1)
                    }
                    map
                }
                marker == 0xEF -> {
                    val map = LinkedHashMap<String, Any?>()
                    while (pos < data.size && (data[pos].toInt() and 0xFF) != 0x03) {
                        val key = readValue(depth + 1) as? String
                            ?: throw IllegalStateException("OPACK dict key is not string")
                        map[key] = readValue(depth + 1)
                    }
                    if (pos >= data.size) throw IllegalStateException("Unterminated OPACK dict")
                    pos++ // consume 0x03 terminator
                    map
                }
                else -> throw IllegalStateException("Unsupported OPACK marker 0x${marker.toString(16)}")
            }
        }

        private fun readLenChecked(width: Int): Int {
            val len = readLeUnsigned(width)
            if (len < 0L || len > Int.MAX_VALUE.toLong() || pos + len > data.size) {
                throw IllegalStateException("OPACK length out of bounds")
            }
            return len.toInt()
        }

        private fun readLeUnsigned(width: Int): Long {
            if (pos + width > data.size) throw IllegalStateException("Truncated OPACK int")
            var acc = 0L
            for (i in 0 until width) {
                acc = acc or ((data[pos++].toLong() and 0xFFL) shl (i * 8))
            }
            return acc
        }

        private fun readString(len: Int): String = String(readBytes(len), StandardCharsets.UTF_8)

        private fun readBytes(len: Int): ByteArray {
            if (len < 0 || pos + len > data.size) throw IllegalStateException("Truncated OPACK bytes")
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }
    }
}
