package dev.mochiplay.applemusic.playready

/**
 * Minimal, strict XML 1.0 tokenizer used by the PlayReady protocol code.
 *
 * It mirrors the subset of Go `encoding/xml` behavior the reference relies on:
 * namespace resolution, predefined/numeric entity decoding, CDATA as character
 * data, processing instructions, comments/directives as separate tokens, and
 * byte offsets of each token's opening '<' (needed to validate signed fragments
 * against the raw response bytes). No DTD processing, no external entities.
 */
internal const val XML_NAMESPACE_URI = "http://www.w3.org/XML/1998/namespace"

internal sealed class PrXmlToken {
    abstract val offset: Int
}

internal class PrXmlAttr(
    val space: String,
    val local: String,
    val prefix: String,
    val value: String,
)

internal class PrXmlStart(
    val local: String,
    val space: String,
    val prefix: String,
    val attrs: List<PrXmlAttr>,
    val selfClosing: Boolean,
    override val offset: Int,
) : PrXmlToken()

internal class PrXmlEnd(
    val local: String,
    val space: String,
    override val offset: Int,
) : PrXmlToken()

internal class PrXmlText(
    val text: String,
    override val offset: Int,
) : PrXmlToken()

internal class PrXmlProcInst(
    val target: String,
    override val offset: Int,
) : PrXmlToken()

internal class PrXmlComment(override val offset: Int) : PrXmlToken()

internal class PrXmlDirective(override val offset: Int) : PrXmlToken()

private class PrXmlFrame(
    val rawName: String,
    val local: String,
    val space: String,
    val scope: Map<String, String>,
)

internal fun prXmlIsSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r'

internal fun prXmlDecodeEntities(text: String, inAttribute: Boolean): String {
    if ('&' !in text) {
        if (inAttribute && '<' in text) throw IllegalArgumentException("playready: invalid '<' in attribute value")
        return text
    }
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c != '&') {
            if (inAttribute && c == '<') throw IllegalArgumentException("playready: invalid '<' in attribute value")
            out.append(c)
            i++
            continue
        }
        val semi = text.indexOf(';', i + 1)
        if (semi < 0) throw IllegalArgumentException("playready: unterminated XML entity")
        val body = text.substring(i + 1, semi)
        when {
            body == "amp" -> out.append('&')
            body == "lt" -> out.append('<')
            body == "gt" -> out.append('>')
            body == "quot" -> out.append('"')
            body == "apos" -> out.append('\'')
            body.startsWith("#x") -> {
                val hex = body.substring(2)
                if (hex.isEmpty() || hex.length > 8 || hex.any { !(it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F') }) {
                    throw IllegalArgumentException("playready: invalid XML character reference")
                }
                appendCodePoint(out, hex.toLong(16).toInt())
            }
            body.startsWith("#") -> {
                val dec = body.substring(1)
                if (dec.isEmpty() || dec.length > 10 || dec.any { it !in '0'..'9' }) {
                    throw IllegalArgumentException("playready: invalid XML character reference")
                }
                val value = dec.toLongOrNull() ?: throw IllegalArgumentException("playready: invalid XML character reference")
                if (value > 0x10FFFF) throw IllegalArgumentException("playready: invalid XML character reference")
                appendCodePoint(out, value.toInt())
            }
            else -> throw IllegalArgumentException("playready: unknown XML entity &$body;")
        }
        i = semi + 1
    }
    return out.toString()
}

private fun appendCodePoint(out: StringBuilder, cp: Int) {
    val valid = cp == 0x9 || cp == 0xA || cp == 0xD ||
        (cp in 0x20..0xD7FF) || (cp in 0xE000..0xFFFD) || (cp in 0x10000..0x10FFFF)
    if (!valid) throw IllegalArgumentException("playready: invalid XML character reference")
    if (cp < 0x10000) {
        out.append(cp.toChar())
    } else {
        val v = cp - 0x10000
        out.append((0xD800 + (v shr 10)).toChar())
        out.append((0xDC00 + (v and 0x3FF)).toChar())
    }
}

internal class PrXmlTokenizer(private val data: ByteArray) {
    private var pos = 0
    private val stack = ArrayList<PrXmlFrame>()
    private var pendingEnd: PrXmlEnd? = null

    init {
        if (data.size >= 3 && (data[0].toInt() and 0xFF) == 0xEF && (data[1].toInt() and 0xFF) == 0xBB &&
            (data[2].toInt() and 0xFF) == 0xBF
        ) {
            pos = 3
        }
    }

    private fun startsWith(prefix: String): Boolean {
        val p = prefix.encodeToByteArray()
        if (data.size - pos < p.size) return false
        for (i in p.indices) if (data[pos + i] != p[i]) return false
        return true
    }

    private fun indexOf(prefix: String, from: Int): Int {
        val p = prefix.encodeToByteArray()
        var i = from
        outer@ while (i + p.size <= data.size) {
            for (j in p.indices) if (data[i + j] != p[j]) {
                i++
                continue@outer
            }
            return i
        }
        return -1
    }

    private fun skipSpace() {
        while (pos < data.size) {
            val c = (data[pos].toInt() and 0xFF).toChar()
            if (!prXmlIsSpace(c)) break
            pos++
        }
    }

    private fun readName(): String {
        val start = pos
        while (pos < data.size) {
            val c = (data[pos].toInt() and 0xFF).toChar()
            if (prXmlIsSpace(c) || c == '/' || c == '>' || c == '=' || c == '<') break
            pos++
        }
        if (pos == start) throw IllegalArgumentException("playready: expected XML name")
        return data.decodeToString(start, pos)
    }

    private fun substring(from: Int, to: Int): String = data.decodeToString(from, to)

    /** Returns the next token, or null at end of input. */
    fun next(): PrXmlToken? {
        pendingEnd?.let { e ->
            pendingEnd = null
            return e
        }
        if (pos >= data.size) {
            if (stack.isNotEmpty()) throw IllegalArgumentException("playready: unexpected EOF in XML")
            return null
        }
        if ((data[pos].toInt() and 0xFF) != '<'.code) {
            val start = pos
            while (pos < data.size && (data[pos].toInt() and 0xFF) != '<'.code) pos++
            val raw = substring(start, pos)
            return PrXmlText(prXmlDecodeEntities(raw, inAttribute = false), start)
        }
        val start = pos
        // Processing instruction
        if (pos + 1 < data.size && (data[pos + 1].toInt() and 0xFF) == '?'.code) {
            val end = indexOf("?>", pos + 2)
            if (end < 0) throw IllegalArgumentException("playready: unterminated XML processing instruction")
            var i = pos + 2
            val nameStart = i
            while (i < end) {
                val c = (data[i].toInt() and 0xFF).toChar()
                if (prXmlIsSpace(c)) break
                i++
            }
            val target = substring(nameStart, i)
            if (target.isEmpty()) throw IllegalArgumentException("playready: invalid XML processing instruction")
            pos = end + 2
            return PrXmlProcInst(target, start)
        }
        // Comment
        if (startsWith("<!--")) {
            val end = indexOf("-->", pos + 4)
            if (end < 0) throw IllegalArgumentException("playready: unterminated XML comment")
            pos = end + 3
            return PrXmlComment(start)
        }
        // CDATA
        if (startsWith("<![CDATA[")) {
            val end = indexOf("]]>", pos + 9)
            if (end < 0) throw IllegalArgumentException("playready: unterminated XML CDATA")
            val text = substring(pos + 9, end)
            pos = end + 3
            return PrXmlText(text, start)
        }
        // Directive (DOCTYPE etc.) - not supported semantically, surfaced as its own token.
        if (startsWith("<!")) {
            val end = indexOf(">", pos + 2)
            if (end < 0) throw IllegalArgumentException("playready: unterminated XML directive")
            pos = end + 1
            return PrXmlDirective(start)
        }
        // End tag
        if (startsWith("</")) {
            pos += 2
            val qname = readName()
            skipSpace()
            if (pos >= data.size || (data[pos].toInt() and 0xFF) != '>'.code) {
                throw IllegalArgumentException("playready: malformed XML end tag")
            }
            pos++
            if (stack.isEmpty()) throw IllegalArgumentException("playready: unexpected XML end tag")
            val frame = stack.removeAt(stack.size - 1)
            if (frame.rawName != qname) throw IllegalArgumentException("playready: mismatched XML end tag")
            return PrXmlEnd(frame.local, frame.space, start)
        }
        // Start tag or empty-element tag
        pos++
        val rawQName = if (pos < data.size && (data[pos].toInt() and 0xFF) == '/'.code) "" else readName()
        if (rawQName.isEmpty()) throw IllegalArgumentException("playready: expected XML element name")
        val rawAttrs = ArrayList<Triple<String, String, String>>()
        var selfClosing = false
        while (true) {
            val before = pos
            skipSpace()
            if (pos >= data.size) throw IllegalArgumentException("playready: unterminated XML start tag")
            if ((data[pos].toInt() and 0xFF) == '>'.code) {
                pos++
                break
            }
            if (pos + 1 < data.size && (data[pos].toInt() and 0xFF) == '/'.code && (data[pos + 1].toInt() and 0xFF) == '>'.code) {
                selfClosing = true
                pos += 2
                break
            }
            if (pos == before) throw IllegalArgumentException("playready: missing whitespace before XML attribute")
            val attrName = readName()
            skipSpace()
            if (pos >= data.size || (data[pos].toInt() and 0xFF) != '='.code) {
                throw IllegalArgumentException("playready: expected '=' after XML attribute name")
            }
            pos++
            skipSpace()
            if (pos >= data.size) throw IllegalArgumentException("playready: unterminated XML attribute")
            val quote = (data[pos].toInt() and 0xFF).toChar()
            if (quote != '"' && quote != '\'') throw IllegalArgumentException("playready: expected quote for XML attribute")
            pos++
            val valStart = pos
            while (pos < data.size && (data[pos].toInt() and 0xFF).toChar() != quote) pos++
            if (pos >= data.size) throw IllegalArgumentException("playready: unterminated XML attribute value")
            val rawValue = substring(valStart, pos)
            pos++
            val value = prXmlDecodeEntities(rawValue, inAttribute = true)
            rawAttrs.add(Triple(attrName, attrDeclPrefix(attrName), value))
        }

        // Namespace declarations apply to the element itself and its attributes.
        val parentScope = if (stack.isEmpty()) emptyMap() else stack[stack.size - 1].scope
        val scope = HashMap<String, String>(parentScope)
        for ((name, _, value) in rawAttrs) {
            if (name == "xmlns") scope[""] = value
            else if (name.startsWith("xmlns:")) scope[name.substring(6)] = value
        }

        val attrs = ArrayList<PrXmlAttr>(rawAttrs.size)
        for ((name, _, value) in rawAttrs) {
            if (name == "xmlns") {
                attrs.add(PrXmlAttr(space = "", local = "xmlns", prefix = "", value = value))
            } else if (name.startsWith("xmlns:")) {
                attrs.add(PrXmlAttr(space = "xmlns", local = name.substring(6), prefix = "xmlns", value = value))
            } else {
                val colon = name.indexOf(':')
                val prefix = if (colon < 0) "" else name.substring(0, colon)
                val local = if (colon < 0) name else name.substring(colon + 1)
                val space = when {
                    prefix.isEmpty() -> ""
                    prefix == "xml" -> XML_NAMESPACE_URI
                    else -> scope[prefix] ?: prefix
                }
                attrs.add(PrXmlAttr(space = space, local = local, prefix = prefix, value = value))
            }
        }

        val colon = rawQName.indexOf(':')
        val prefix = if (colon < 0) "" else rawQName.substring(0, colon)
        val local = if (colon < 0) rawQName else rawQName.substring(colon + 1)
        val space = when {
            prefix.isEmpty() -> scope[""] ?: ""
            prefix == "xml" -> XML_NAMESPACE_URI
            else -> scope[prefix] ?: prefix
        }
        if (!selfClosing) {
            stack.add(PrXmlFrame(rawQName, local, space, scope))
        } else {
            pendingEnd = PrXmlEnd(local, space, start)
        }
        return PrXmlStart(local, space, prefix, attrs, selfClosing, start)
    }
}

private fun attrDeclPrefix(name: String): String = name

internal class PrXmlNode(val local: String, val attrs: List<PrXmlAttr>) {
    val children = ArrayList<PrXmlNode>()
    val text = StringBuilder()

    fun attr(local: String): String? =
        attrs.firstOrNull { it.space == "" && it.local == local }?.value

    fun child(local: String): PrXmlNode? = children.firstOrNull { it.local == local }

    fun childrenNamed(local: String): List<PrXmlNode> = children.filter { it.local == local }
}

/**
 * Parses a full XML document into a light DOM. Enforces exactly one root
 * element and no non-whitespace character data outside the root.
 */
internal fun parsePrXmlDocument(data: ByteArray): PrXmlNode {
    val tokenizer = PrXmlTokenizer(data)
    var root: PrXmlNode? = null
    val stack = ArrayList<PrXmlNode>()
    while (true) {
        val tok = tokenizer.next() ?: break
        when (tok) {
            is PrXmlStart -> {
                val node = PrXmlNode(tok.local, tok.attrs)
                if (stack.isEmpty()) {
                    if (root != null) throw IllegalArgumentException("playready: multiple XML root elements")
                    root = node
                } else {
                    stack[stack.size - 1].children.add(node)
                }
                // Self-closing tags also emit a synthetic EndElement token, so push in both cases.
                stack.add(node)
            }
            is PrXmlEnd -> {
                if (stack.isEmpty()) throw IllegalArgumentException("playready: unexpected XML end element")
                stack.removeAt(stack.size - 1)
            }
            is PrXmlText -> {
                if (stack.isEmpty()) {
                    if (tok.text.any { !prXmlIsSpace(it) }) {
                        throw IllegalArgumentException("playready: character data outside XML root")
                    }
                } else {
                    stack[stack.size - 1].text.append(tok.text)
                }
            }
            is PrXmlProcInst, is PrXmlComment, is PrXmlDirective -> Unit
        }
    }
    return root ?: throw IllegalArgumentException("playready: empty XML document")
}
