package dev.mochiplay.applemusic.cloudlibrary

class CloudProtocolException(
    val operation: String,
    detail: String,
    val httpStatus: Int? = null,
    val code: Long? = null,
) : RuntimeException("Cloud Library $operation: $detail" + (httpStatus?.let { " HTTP $it" } ?: "") + (code?.let { " code=$it" } ?: ""))

internal const val UINT32_MAX = 0xffff_ffffL

internal class DmapWriter {
    private val parts = mutableListOf<ByteArray>()
    private var size = 0

    private fun number(value: Long, width: Int): ByteArray {
        require(value >= 0 && (width == 8 || value ushr (8 * width) == 0L)) { "Invalid DMAP integer" }
        return ByteArray(width) { (value ushr (8 * (width - 1 - it))).toByte() }
    }

    fun tag(name: String, payload: ByteArray) {
        require(name.length == 4 && name.all { it in ' '..'~' })
        require(payload.size <= Int.MAX_VALUE - size - 8)
        parts.add(name.encodeToByteArray())
        parts.add(number(payload.size.toLong(), 4))
        parts.add(payload)
        size += 8 + payload.size
    }

    fun container(name: String, block: DmapWriter.() -> Unit) = tag(name, dmap(block))
    fun u32(name: String, value: Long) = tag(name, number(value, 4))
    fun u64(name: String, value: Long) = tag(name, number(value, 8))
    fun u16(name: String, value: Int?) { if (value != null) tag(name, number(value.toLong(), 2)) }
    fun u8(name: String, value: Int?) { if (value != null) tag(name, number(value.toLong(), 1)) }
    fun text(name: String, value: String?) { if (value != null) tag(name, value.encodeToByteArray()) }

    fun bytes(): ByteArray {
        val out = ByteArray(size)
        var offset = 0
        for (part in parts) {
            part.copyInto(out, offset)
            offset += part.size
        }
        return out
    }
}

internal fun dmap(block: DmapWriter.() -> Unit): ByteArray = DmapWriter().apply(block).bytes()

/** Views keep large item lists in the original response buffer. Repeated tags remain ordered. */
internal class DmapReader(
    private val op: String,
    private val bytes: ByteArray,
    private val start: Int = 0,
    private val end: Int = bytes.size,
) {
    private fun unsigned(offset: Int, width: Int): Long {
        var value = 0L
        for (i in offset until offset + width) value = (value shl 8) or (bytes[i].toLong() and 255L)
        return value
    }

    fun visit(block: (String, DmapReader) -> Unit) {
        var pos = start
        while (pos < end) {
            if (end - pos < 8) throw CloudProtocolException(op, "Truncated DMAP header")
            val name = bytes.decodeToString(pos, pos + 4)
            val size = unsigned(pos + 4, 4)
            pos += 8
            if (size > end - pos) throw CloudProtocolException(op, "Truncated $name payload")
            block(name, DmapReader(op, bytes, pos, pos + size.toInt()))
            pos += size.toInt()
        }
    }

    fun fields(): DmapFields = buildMap { visit { name, payload -> put(name, payload) } }
    fun text() = bytes.decodeToString(start, end)
    fun number(width: Int): Long {
        if (end - start != width) throw CloudProtocolException(op, "Invalid DMAP integer width")
        return unsigned(start, width)
    }

    fun response(expected: String): DmapFields {
        var result: DmapFields? = null
        visit { name, payload ->
            if (result != null || (name != expected && name != "merr")) throw CloudProtocolException(op, "Invalid $expected response")
            val fields = payload.fields()
            val status = fields.u32("mstt")
            if (name == "merr" || status != 200L) throw CloudProtocolException(op, "DAAP rejected $name", code = status)
            result = fields
        }
        return result ?: throw CloudProtocolException(op, "Empty $expected response")
    }
}

internal typealias DmapFields = Map<String, DmapReader>
internal fun DmapFields.u32(key: String) = get(key)?.number(4) ?: 0L
internal fun DmapFields.u16(key: String) = get(key)?.number(2)?.toInt() ?: 0
internal fun DmapFields.u8(key: String) = get(key)?.number(1)?.toInt() ?: 0
internal fun DmapFields.text(key: String) = get(key)?.text().orEmpty()
internal fun DmapFields.items(op: String, consume: (DmapFields) -> Unit) {
    get("mlcl")?.visit { name, payload ->
        if (name != "mlit") throw CloudProtocolException(op, "Expected mlit in mlcl")
        consume(payload.fields())
    }
}
