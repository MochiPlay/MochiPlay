package dev.mochiplay.applemusic.internal.plist

import dev.mochiplay.applemusic.internal.plist.PlistValue.*
import kotlin.math.roundToLong

private const val MAC_EPOCH = 978307200000L
private fun Long.index(): Int { require(this in 0..Int.MAX_VALUE.toLong()); return toInt() }

internal class BinaryReader(private val input: ByteArray) {
    private var end = input.size
    private var pos = 0
    private var refWidth = 0
    private lateinit var offsets: IntArray
    private lateinit var memo: Array<PlistValue?>
    private lateinit var visiting: BooleanArray

    private fun number(size: Int): Long {
        require(size in 1..8 && pos <= end - size)
        var n = 0L
        repeat(size) { n = (n shl 8) or (input[pos++].toLong() and 255L) }
        return n
    }

    fun read(): PlistValue {
        require(input.size >= 42 && input.decodeToString(0, 8) == "bplist00")
        pos = end - 26
        val offsetWidth = number(1).index()
        refWidth = number(1).index()
        require(offsetWidth in 1..8 && refWidth in 1..8)
        val count = number(8).index()
        val root = number(8).index()
        val table = number(8).index()
        end -= 32
        require(table in 9..end && count in 1..((end - table) / offsetWidth))
        pos = table
        offsets = IntArray(count) { number(offsetWidth).index().also { require(it in 8 until table) } }
        memo = arrayOfNulls(count)
        visiting = BooleanArray(count)
        end = table
        return obj(root, 0)
    }

    private fun length(info: Int): Int {
        if (info < 15) return info
        val marker = number(1).index()
        require(marker in 0x10..0x13)
        return number(1 shl (marker and 15)).index()
    }

    private fun integer(width: Int): Long {
        if (width <= 8) return number(width)
        require(width == 16)
        val high = number(8)
        val low = number(8)
        require(high == low shr 63) { "Integer outside PlistValue.Long range" }
        return low
    }

    private fun obj(id: Int, depth: Int): PlistValue {
        require(depth <= 128 && id in offsets.indices && !visiting[id])
        memo[id]?.let { return it }
        visiting[id] = true
        pos = offsets[id]
        val marker = number(1).index()
        val info = marker and 15
        val value = when (val kind = marker shr 4) {
            0 -> { require(info == 8 || info == 9); BoolVal(info == 9) }
            1 -> IntVal(integer(1 shl info))
            2 -> Real(when (info) {
                2 -> Float.fromBits(number(4).toInt()).toDouble()
                3 -> Double.fromBits(number(8))
                else -> throw PlistException("Invalid real size")
            })
            3 -> {
                require(info == 3)
                val millis = Double.fromBits(number(8)) * 1000 + MAC_EPOCH
                require(millis.isFinite() && millis >= Long.MIN_VALUE.toDouble() && millis < Long.MAX_VALUE.toDouble())
                DateVal(millis.roundToLong())
            }
            4, 5, 6, 7 -> {
                val count = length(info)
                require(count <= (end - pos) / if (kind == 6) 2 else 1)
                when (kind) {
                    4 -> Data(input.copyOfRange(pos, pos + count))
                    6 -> Str(CharArray(count) { number(2).toInt().toChar() }.concatToString())
                    else -> Str(input.decodeToString(pos, pos + count, throwOnInvalidSequence = true))
                }
            }
            8 -> Uid(integer(info + 1))
            10, 12, 13 -> {
                val count = length(info)
                val groups = if (kind == 13) 2 else 1
                require(count <= (end - pos) / refWidth / groups)
                val refs = IntArray(count * groups) { number(refWidth).index() }
                fun child(i: Int) = obj(refs[i], depth + 1)
                if (kind == 13) Dict(buildMap {
                    repeat(count) { put((child(it) as Str).value, child(it + count)) }
                }) else Arr(List(count) { child(it) })
            }
            else -> throw PlistException("Unsupported binary plist marker")
        }
        visiting[id] = false
        memo[id] = value
        return value
    }
}

internal class BinaryWriter {
    private var buffer = ByteArray(256)
    private var pos = 0
    private class Node(val value: PlistValue, val refs: List<Int>)
    private val nodes = mutableListOf<Node>()

    private fun emit(value: Int) {
        if (pos == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
        buffer[pos++] = value.toByte()
    }
    private fun number(n: Long, width: Int) {
        for (i in width - 1 downTo 0) emit((n ushr (8 * i)).toInt())
    }
    private fun exponent(n: Long) = when (n) {
        in 0..255 -> 0
        in 256..65535 -> 1
        in 65536..0xffffffffL -> 2
        else -> 3
    }
    private fun integer(n: Long) {
        val power = exponent(n)
        emit(0x10 or power)
        number(n, 1 shl power)
    }
    private fun count(kind: Int, size: Int) {
        emit(kind or minOf(size, 15))
        if (size >= 15) integer(size.toLong())
    }
    private fun add(value: PlistValue, depth: Int): Int {
        require(depth <= 128) { "Cyclic or deeply nested plist" }
        val children = when (value) {
            is Arr -> value.items.map { add(it, depth + 1) }
            is Dict -> {
                val keys = value.entries.keys.sorted()
                keys.map { add(Str(it), depth + 1) } + keys.map { add(value.entries.getValue(it), depth + 1) }
            }
            else -> emptyList()
        }
        nodes.add(Node(value, children))
        return nodes.lastIndex
    }
    fun write(value: PlistValue): ByteArray {
        val root = add(value, 0)
        val refWidth = 1 shl exponent(nodes.size.toLong())
        "bplist00".forEach { emit(it.code) }
        val offsets = IntArray(nodes.size)
        nodes.forEachIndexed { index, node ->
            offsets[index] = pos
            when (val v = node.value) {
                is Dict -> count(0xd0, v.entries.size)
                is Arr -> count(0xa0, v.size)
                is BoolVal -> emit(if (v.value) 9 else 8)
                is Str -> {
                    val ascii = v.value.all { it.code < 128 }
                    count(if (ascii) 0x50 else 0x60, v.value.length)
                    v.value.forEach { number(it.code.toLong(), if (ascii) 1 else 2) }
                }
                is Real -> { emit(0x23); number(v.value.toBits(), 8) }
                is IntVal -> integer(v.value)
                is Uid -> {
                    val width = 1 shl exponent(v.value)
                    emit(0x80 + width - 1); number(v.value, width)
                }
                is Data -> { count(0x40, v.value.size); v.value.forEach { emit(it.toInt()) } }
                is DateVal -> { emit(0x33); number(((v.epochMillis.toDouble() - MAC_EPOCH) / 1000).toBits(), 8) }
            }
            node.refs.forEach { number(it.toLong(), refWidth) }
        }
        val table = pos.toLong()
        val width = 1 shl exponent(table)
        offsets.forEach { number(it.toLong(), width) }
        number(0, 6); emit(width); emit(refWidth)
        number(nodes.size.toLong(), 8); number(root.toLong(), 8); number(table, 8)
        return buffer.copyOf(pos)
    }
}
