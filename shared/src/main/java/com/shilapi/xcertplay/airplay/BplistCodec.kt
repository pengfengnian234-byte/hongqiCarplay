package com.shilapi.xcertplay.airplay

/**
 * Minimal Apple binary property list (bplist00) codec for the CarPlay control channel.
 *
 * It covers the subset the stack emits and reads: dictionaries, arrays, ASCII and UTF-16
 * strings, raw data, non-negative integers, 32/64-bit reals, and booleans. Dictionary keys are
 * serialized in insertion order, matching the reference implementation this stack targets.
 */
object BplistCodec {
    private val magic = "bplist00".toByteArray(Charsets.US_ASCII)
    private const val MAX_OBJECTS = 65_536
    private const val MAX_DEPTH = 16
    private const val MAX_REF_BUDGET = 16_384
    private const val MAX_BYTE_BUDGET = 4 * 1024 * 1024

    private class DecodeState(val numObjects: Int) {
        val color = ByteArray(numObjects) // 0=unvisited, 1=visiting, 2=visited
        var refCount = 0
        var byteCount = 0

        fun addRefs(n: Int) {
            if (n < 0 || n > MAX_REF_BUDGET - refCount) {
                throw IllegalArgumentException("bplist: expanded reference budget exceeded")
            }
            refCount += n
        }

        fun addBytes(n: Int) {
            if (n < 0 || n > MAX_BYTE_BUDGET - byteCount) {
                throw IllegalArgumentException("bplist: expanded byte budget exceeded")
            }
            byteCount += n
        }
    }

    fun decode(bytes: ByteArray): Any? {
        if (bytes.size < 40) throw IllegalArgumentException("bplist: too short")
        if (!bytes.copyOfRange(0, magic.size).contentEquals(magic)) {
            throw IllegalArgumentException("bplist: bad magic")
        }

        val trailer = bytes.size - 32
        val offsetSize = bytes[trailer + 6].toInt() and 0xff
        val refSize = bytes[trailer + 7].toInt() and 0xff
        if (offsetSize != 1 && offsetSize != 2 && offsetSize != 4 && offsetSize != 8) {
            throw IllegalArgumentException("bplist: invalid offsetSize $offsetSize")
        }
        if (refSize != 1 && refSize != 2 && refSize != 4 && refSize != 8) {
            throw IllegalArgumentException("bplist: invalid refSize $refSize")
        }
        val numObjectsLong = readBigEndianLong(bytes, (trailer + 8).toLong(), 8)
        if (numObjectsLong <= 0L || numObjectsLong > MAX_OBJECTS.toLong()) {
            throw IllegalArgumentException("bplist: invalid numObjects $numObjectsLong")
        }
        val numObjects = numObjectsLong.toInt()
        val topObjectLong = readBigEndianLong(bytes, (trailer + 16).toLong(), 8)
        if (topObjectLong < 0L || topObjectLong >= numObjectsLong) {
            throw IllegalArgumentException("bplist: topObject out of range $topObjectLong")
        }
        val offsetTable = readBigEndianLong(bytes, (trailer + 24).toLong(), 8)
        val tableBytes = numObjectsLong * offsetSize.toLong()
        if (offsetTable < magic.size.toLong() || offsetTable > trailer.toLong() - tableBytes) {
            throw IllegalArgumentException("bplist: offsetTable out of range")
        }

        val offsets = LongArray(numObjects)
        for (index in offsets.indices) {
            val off = readBigEndianLong(bytes, offsetTable + index.toLong() * offsetSize, offsetSize)
            if (off < magic.size.toLong() || off >= offsetTable) {
                throw IllegalArgumentException("bplist: object offset out of range $off")
            }
            offsets[index] = off
        }
        val state = DecodeState(numObjects)
        return readObject(bytes, offsets, refSize, topObjectLong.toInt(), 0, state)
    }

    fun encode(root: Any?): ByteArray {
        val nodes = ArrayList<Node>()

        fun add(value: Any?): Int {
            val index = nodes.size
            nodes.add(Leaf(ByteArray(0)))
            when (value) {
                is Boolean -> nodes[index] = Leaf(byteArrayOf(if (value) 0x09 else 0x08))
                is java.math.BigInteger -> {
                    require(value.signum() >= 0) { "bplist: negative integers are not supported" }
                    require(value.bitLength() <= 64) { "bplist: integer exceeds 64 bits" }
                    nodes[index] = Leaf(encodeUnsignedInt(value))
                }
                is Byte, is Short, is Int, is Long -> {
                    val number = (value as Number).toLong()
                    nodes[index] = if (number >= 0) {
                        Leaf(encodeInt(number))
                    } else {
                        Leaf(byteArrayOf(0x23) + bigEndian(number.toDouble().toRawBits(), 8))
                    }
                }
                is Float, is Double -> {
                    val number = (value as Number).toDouble()
                    nodes[index] = Leaf(byteArrayOf(0x23) + bigEndian(number.toRawBits(), 8))
                }
                is String -> nodes[index] = Leaf(encodeString(value))
                is ByteArray -> nodes[index] = Leaf(marker(0x4, value.size) + value)
                is List<*> -> {
                    val refs = value.map { add(it) }.toIntArray()
                    nodes[index] = Container(marker(0xa, value.size), refs)
                }
                is Map<*, *> -> {
                    val entries = value.entries.toList()
                    val keyRefs = entries.map { add(it.key.toString()) }.toIntArray()
                    val valueRefs = entries.map { add(it.value) }.toIntArray()
                    nodes[index] = Container(marker(0xd, entries.size), keyRefs + valueRefs)
                }
                else -> throw IllegalArgumentException("bplist: unsupported value $value")
            }
            return index
        }

        val topIndex = add(root)
        val refSize = when {
            nodes.size > 0xffff -> 4
            nodes.size > 0xff -> 2
            else -> 1
        }

        val parts = ArrayList<ByteArray>(nodes.size + 2)
        parts.add(magic)
        var cursor = magic.size
        val offsets = ArrayList<Int>(nodes.size)
        for (node in nodes) {
            offsets.add(cursor)
            val serialized = when (node) {
                is Leaf -> node.body
                is Container -> node.head + refBytes(node.refs, refSize)
            }
            parts.add(serialized)
            cursor += serialized.size
        }

        val offsetTableOffset = cursor
        val offsetSize = when {
            cursor > 0xffff -> 4
            cursor > 0xff -> 2
            else -> 1
        }
        for (offset in offsets) parts.add(bigEndian(offset.toLong(), offsetSize))

        val trailer = ByteArray(32)
        trailer[6] = offsetSize.toByte()
        trailer[7] = refSize.toByte()
        writeBigEndian(trailer, 8, nodes.size.toLong(), 8)
        writeBigEndian(trailer, 16, topIndex.toLong(), 8)
        writeBigEndian(trailer, 24, offsetTableOffset.toLong(), 8)
        parts.add(trailer)
        return concatBytes(*parts.toTypedArray())
    }

    private fun readObject(
        bytes: ByteArray,
        offsets: LongArray,
        refSize: Int,
        index: Int,
        depth: Int,
        state: DecodeState,
    ): Any? {
        if (depth > MAX_DEPTH) {
            throw IllegalArgumentException("bplist: depth exceeded $MAX_DEPTH")
        }
        if (index < 0 || index >= offsets.size) {
            throw IllegalArgumentException("bplist: ref out of range $index")
        }
        if (state.color[index] == 1.toByte()) {
            throw IllegalArgumentException("bplist: cyclic object reference $index")
        }
        state.color[index] = 1
        try {
            val trailer = bytes.size - 32
            var position = offsets[index].toInt()
            if (position < magic.size || position >= trailer) {
                throw IllegalArgumentException("bplist: position out of range")
            }
            val markerByte = bytes[position].toInt() and 0xff
            val type = markerByte ushr 4
            val nibble = markerByte and 0x0f
            position++

            fun readCount(): Int {
                if (nibble != 0x0f) return nibble
                if (position >= trailer) throw IllegalArgumentException("bplist: truncated size marker")
                val sizeMarker = bytes[position].toInt() and 0xff
                position++
                val intBytes = 1 shl (sizeMarker and 0x0f)
                if ((sizeMarker ushr 4) != 0x1 || intBytes > 8 || position + intBytes > trailer) {
                    throw IllegalArgumentException("bplist: bad size marker")
                }
                val countLong = readBigEndianLong(bytes, position.toLong(), intBytes)
                position += intBytes
                if (countLong < 0 || countLong > MAX_BYTE_BUDGET) {
                    throw IllegalArgumentException("bplist: count out of range $countLong")
                }
                return countLong.toInt()
            }

            return when (type) {
                0x0 -> when (nibble) {
                    0x08 -> false
                    0x09 -> true
                    else -> throw IllegalArgumentException("bplist: unsupported primitive 0x0$nibble")
                }
                0x1 -> {
                    val size = 1 shl nibble
                    if (size > 8 || position + size > trailer) throw IllegalArgumentException("bplist: bad int size")
                    readBigEndianLong(bytes, position.toLong(), size)
                }
                0x2 -> {
                    val size = 1 shl nibble
                    if (position + size > trailer) throw IllegalArgumentException("bplist: truncated real")
                    when (size) {
                        4 -> Float.fromBits(readBigEndianLong(bytes, position.toLong(), size).toInt())
                        8 -> Double.fromBits(readBigEndianLong(bytes, position.toLong(), size))
                        else -> throw IllegalArgumentException("bplist: unsupported real size $size")
                    }
                }
                0x4 -> {
                    val count = readCount()
                    state.addBytes(count)
                    if (position + count > trailer) throw IllegalArgumentException("bplist: truncated data")
                    bytes.copyOfRange(position, position + count)
                }
                0x5 -> {
                    val count = readCount()
                    state.addBytes(count)
                    if (position + count > trailer) throw IllegalArgumentException("bplist: truncated ascii")
                    String(bytes, position, count, Charsets.US_ASCII)
                }
                0x6 -> {
                    val count = readCount()
                    if (count > MAX_BYTE_BUDGET / 2) throw IllegalArgumentException("bplist: utf16 too large")
                    val byteLen = count * 2
                    state.addBytes(byteLen)
                    if (position + byteLen > trailer) throw IllegalArgumentException("bplist: truncated utf16")
                    String(bytes, position, byteLen, Charsets.UTF_16BE)
                }
                0xa -> {
                    val count = readCount()
                    state.addRefs(count)
                    if (position.toLong() + count.toLong() * refSize > trailer) {
                        throw IllegalArgumentException("bplist: truncated array refs")
                    }
                    val array = ArrayList<Any?>(count)
                    for (i in 0 until count) {
                        val refLong = readBigEndianLong(bytes, position + i.toLong() * refSize, refSize)
                        if (refLong < 0 || refLong >= offsets.size) {
                            throw IllegalArgumentException("bplist: bad array ref $refLong")
                        }
                        array.add(readObject(bytes, offsets, refSize, refLong.toInt(), depth + 1, state))
                    }
                    array
                }
                0xd -> {
                    val count = readCount()
                    if (count > MAX_REF_BUDGET / 2) throw IllegalArgumentException("bplist: dict too large")
                    state.addRefs(count * 2)
                    if (position.toLong() + count.toLong() * 2L * refSize > trailer) {
                        throw IllegalArgumentException("bplist: truncated dict refs")
                    }
                    val dict = LinkedHashMap<String, Any?>(count)
                    for (i in 0 until count) {
                        val keyRefLong = readBigEndianLong(bytes, position + i.toLong() * refSize, refSize)
                        val valRefLong = readBigEndianLong(bytes, position + (count + i).toLong() * refSize, refSize)
                        if (keyRefLong < 0 || keyRefLong >= offsets.size || valRefLong < 0 || valRefLong >= offsets.size) {
                            throw IllegalArgumentException("bplist: bad dict ref")
                        }
                        val keyObj = readObject(bytes, offsets, refSize, keyRefLong.toInt(), depth + 1, state)
                            ?: throw IllegalArgumentException("bplist: dict key must be string, was null")
                        if (keyObj !is String) {
                            throw IllegalArgumentException("bplist: dict key must be string")
                        }
                        if (dict.containsKey(keyObj)) {
                            throw IllegalArgumentException("bplist: duplicate dict key $keyObj")
                        }
                        dict[keyObj] = readObject(bytes, offsets, refSize, valRefLong.toInt(), depth + 1, state)
                    }
                    dict
                }
                else -> throw IllegalArgumentException("bplist: unsupported object type 0x${type.toString(16)}")
            }
        } finally {
            state.color[index] = 2
        }
    }

    private fun encodeString(value: String): ByteArray {
        val ascii = value.all { it.code <= 0x7f }
        return if (ascii) {
            marker(0x5, value.length) + value.toByteArray(Charsets.US_ASCII)
        } else {
            marker(0x6, value.length) + value.toByteArray(Charsets.UTF_16BE)
        }
    }

    private fun encodeInt(number: Long): ByteArray {
        val size = when {
            number > 0xffffffffL -> 8
            number > 0xffffL -> 4
            number > 0xffL -> 2
            else -> 1
        }
        val log = when (size) {
            8 -> 3
            4 -> 2
            2 -> 1
            else -> 0
        }
        return byteArrayOf((0x10 or log).toByte()) + bigEndian(number, size)
    }

    private fun encodeUnsignedInt(number: java.math.BigInteger): ByteArray {
        val size = when {
            number.bitLength() > 32 -> 8
            number.bitLength() > 16 -> 4
            number.bitLength() > 8 -> 2
            else -> 1
        }
        val log = when (size) {
            8 -> 3
            4 -> 2
            2 -> 1
            else -> 0
        }
        val raw = number.toByteArray()
        return byteArrayOf((0x10 or log).toByte()) + raw.copyOfRange(raw.size - size, raw.size)
    }

    private fun marker(type: Int, count: Int): ByteArray {
        if (count < 0x0f) return byteArrayOf(((type shl 4) or count).toByte())
        val size = when {
            count > 0xffff -> 4
            count > 0xff -> 2
            else -> 1
        }
        val log = when (size) {
            4 -> 2
            2 -> 1
            else -> 0
        }
        return byteArrayOf(((type shl 4) or 0x0f).toByte(), (0x10 or log).toByte()) +
            bigEndian(count.toLong(), size)
    }

    private fun refBytes(refs: IntArray, refSize: Int): ByteArray {
        val output = ByteArray(refs.size * refSize)
        for (index in refs.indices) writeBigEndian(output, index * refSize, refs[index].toLong(), refSize)
        return output
    }

    private fun bigEndian(value: Long, size: Int): ByteArray {
        val output = ByteArray(size)
        writeBigEndian(output, 0, value, size)
        return output
    }

    private fun writeBigEndian(target: ByteArray, offset: Int, value: Long, size: Int) {
        var current = value
        for (index in size - 1 downTo 0) {
            target[offset + index] = (current and 0xff).toByte()
            current = current ushr 8
        }
    }

    private fun readBigEndianLong(bytes: ByteArray, offset: Long, size: Int): Long {
        var value = 0L
        var base = offset.toInt()
        for (index in 0 until size) {
            value = (value shl 8) or (bytes[base + index].toLong() and 0xffL)
        }
        return value
    }

    private sealed class Node
    private class Leaf(val body: ByteArray) : Node()
    private class Container(val head: ByteArray, val refs: IntArray) : Node()
}
