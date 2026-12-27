package dev.mochiplay.applemusic.internal.plist

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.plist.PlistValue.*
import kotlin.time.Instant

object PlistCodec {
    fun decode(bytes: ByteArray): PlistValue =
        if (bytes.size >= 8 && bytes.decodeToString(0, 8) == "bplist00") decodeBinary(bytes) else decodeXml(bytes)

    fun decodeDict(bytes: ByteArray) = decode(bytes) as? Dict ?: throw PlistException("Expected plist dictionary")
    fun decodeBinary(bytes: ByteArray): PlistValue = checked { BinaryReader(bytes).read() }
    fun encodeBinary(value: PlistValue): ByteArray = checked { BinaryWriter().write(value) }
    fun decodeXml(bytes: ByteArray): PlistValue = checked {
        XmlReader(bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")).read()
    }
    fun encodeXml(value: PlistValue): ByteArray = checked {
        buildString {
            appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            appendLine("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">")
            appendLine("<plist version=\"1.0\">")
            writeXml(value, 0)
            appendLine("</plist>")
        }.encodeToByteArray(throwOnInvalidSequence = true)
    }

    private inline fun <T> checked(block: () -> T): T = try {
        block()
    } catch (e: PlistException) {
        throw e
    } catch (e: Exception) {
        throw PlistException("Invalid property list", e)
    }
}

private fun xmlChar(code: Int) = code in 0x20..0xd7ff || code in 0xe000..0xfffd ||
    code in 0x10000..0x10ffff || code == 9 || code == 10 || code == 13

private fun StringBuilder.escaped(text: String) {
    for (ch in text) when (ch) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '\'' -> append("&apos;")
        '"' -> append("&quot;")
        '\r' -> append("&#13;")
        else -> { require(xmlChar(ch.code) || ch.isSurrogate()); append(ch) }
    }
}

private fun StringBuilder.writeXml(value: PlistValue, depth: Int) {
    require(depth <= 128) { "Cyclic or deeply nested property list" }
    val indent = "\t".repeat(depth)
    append(indent)
    when (value) {
        is Dict -> {
            appendLine("<dict>")
            for (key in value.entries.keys.sorted()) {
                append(indent).append("\t<key>"); escaped(key); appendLine("</key>")
                writeXml(value.entries.getValue(key), depth + 1)
            }
            appendLine("$indent</dict>")
        }
        is Arr -> {
            appendLine("<array>")
            for (item in value.items) writeXml(item, depth + 1)
            appendLine("$indent</array>")
        }
        is Str -> { append("<string>"); escaped(value.value); appendLine("</string>") }
        is IntVal -> appendLine("<integer>${value.value}</integer>")
        is Real -> appendLine("<real>${value.value}</real>")
        is BoolVal -> appendLine("<${value.value}/>")
        is DateVal -> appendLine("<date>${Instant.fromEpochMilliseconds(value.epochMillis)}</date>")
        is Data -> appendLine("<data>${AmEncoding.base64Encode(value.value)}</data>")
        is Uid -> appendLine("<dict><key>CF\$UID</key><integer>${value.value}</integer></dict>")
    }
}

/** The only accepted DTD is a declaration; external subsets are never loaded or expanded. */
private class XmlReader(private val source: String) {
    private var pos = 0
    private fun at(prefix: String) = source.startsWith(prefix, pos)
    private fun until(end: String): String {
        val start = pos
        val finish = source.indexOf(end, pos)
        require(finish >= 0)
        pos = finish + end.length
        return source.substring(start, finish)
    }
    private fun skip() {
        while (pos < source.length) when {
            source[pos].isWhitespace() -> pos++
            at("<!--") -> until("-->")
            at("<?") -> until("?>")
            else -> return
        }
    }
    fun read(): PlistValue {
        skip()
        if (at("<!DOCTYPE plist")) { require('[' !in until(">")); skip() }
        val wrapped = at("<plist")
        if (wrapped) {
            require(Regex("""<plist(?:\s+version\s*=\s*(?:"1.0"|'1.0'))?\s*""").matches(until(">")))
            skip()
        }
        val value = value(0)
        skip()
        if (wrapped) { close("plist"); skip() }
        require(pos == source.length)
        return value
    }
    private fun close(name: String) { require(at("</$name>")); pos += name.length + 3 }

    private fun value(depth: Int, key: Boolean = false): PlistValue {
        require(depth <= 128 && at("<"))
        pos++
        val tag = until(">").trimEnd()
        val empty = tag.endsWith('/')
        val name = tag.removeSuffix("/").trimEnd()
        require(key == (name == "key"))
        val result = when (name) {
            "dict" -> {
                val map = linkedMapOf<String, PlistValue>()
                if (!empty) {
                    skip()
                    while (!at("</dict>")) {
                        val k = (value(depth + 1, true) as Str).value
                        skip()
                        map[k] = value(depth + 1)
                        skip()
                    }
                }
                val uid = map["CF\$UID"] as? IntVal
                if (map.size == 1 && uid != null) Uid(uid.value) else Dict(map)
            }
            "array" -> Arr(buildList {
                if (!empty) {
                    skip()
                    while (!at("</array>")) { add(value(depth + 1)); skip() }
                }
            })
            else -> {
                val text = if (empty) "" else text()
                when (name) {
                    "key", "string" -> Str(text)
                    "integer" -> IntVal(text.trim().let { if (it.startsWith("0x", true)) it.drop(2).toLong(16) else it.toLong() })
                    "real" -> Real(text.trim().toDouble())
                    "true", "false" -> { require(text.isBlank()); BoolVal(name == "true") }
                    "date" -> DateVal(Instant.parse(text.trim()).toEpochMilliseconds())
                    "data" -> Data(AmEncoding.base64Decode(text.filterNot { it.isWhitespace() }.let { it + "=".repeat((-it.length).mod(4)) }))
                    else -> throw PlistException("Unsupported plist tag")
                }
            }
        }
        if (!empty) close(name)
        return result
    }

    private fun text() = buildString {
        while (!at("</")) when {
            at("<![CDATA[") -> { pos += 9; append(until("]]>")) }
            at("<!--") -> until("-->")
            at("&") -> {
                pos++
                when (val entity = until(";")) {
                    "amp" -> append('&')
                    "gt" -> append('>')
                    "lt" -> append('<')
                    "apos" -> append('\'')
                    "quot" -> append('"')
                    else -> {
                        require(entity.startsWith('#'))
                        val code = if (entity.startsWith("#x")) entity.drop(2).toInt(16) else entity.drop(1).toInt()
                        require(xmlChar(code))
                        if (code < 65536) append(code.toChar()) else {
                            append((0xd800 + ((code - 65536) shr 10)).toChar())
                            append((0xdc00 + (code and 1023)).toChar())
                        }
                    }
                }
            }
            else -> {
                val ch = source[pos++]
                require(ch != '<' && (xmlChar(ch.code) || ch.isSurrogate()))
                append(ch)
            }
        }
    }
}
