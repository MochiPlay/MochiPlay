package dev.mochiplay.applemusic.lyrics

/** Keeps text interleaved with elements, including whitespace between timed spans. */
internal class XmlNode(val tag: String, private val attrs: Map<String, String>, val text: String? = null) {
    val children = mutableListOf<XmlNode>()

    fun attr(name: String): String = attrs[name] ?: attrs[name.substringAfter(':')].orEmpty()

    fun find(tag: String): List<XmlNode> = buildList {
        fun visit(node: XmlNode) {
            if (node.tag == tag) add(node) else node.children.forEach(::visit)
        }
        visit(this@XmlNode)
    }

    fun rawText(): String = buildString {
        fun visit(node: XmlNode) {
            if (node.text != null) append(node.text) else node.children.forEach(::visit)
        }
        visit(this@XmlNode)
    }
}

/** A deliberately non-validating XML subset: no DTDs, entity declarations or external references. */
internal class LyricsXml(private val input: String) {
    private var pos = 0
    private fun checkXml(valid: Boolean) = require(valid) { "lyrics: malformed XML at position $pos" }
    private fun skipSpace() {
        while (pos < input.length && input[pos].isWhitespace()) pos++
    }

    private fun consume(token: String): Boolean {
        if (!input.startsWith(token, pos)) return false
        pos += token.length
        return true
    }

    private fun until(token: String): String {
        val end = input.indexOf(token, pos)
        checkXml(end >= 0)
        val result = input.substring(pos, end)
        pos = end + token.length
        return result
    }

    private fun name(): String {
        val start = pos
        checkXml(pos < input.length && (input[pos].isLetter() || input[pos] == '_'))
        while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] in "_.-:")) pos++
        return input.substring(start, pos)
    }

    private fun decode(text: String): String {
        if ('&' !in text) return text
        return buildString {
            var i = 0
            while (i < text.length) {
                if (text[i] != '&') {
                    append(text[i++])
                    continue
                }
                val end = text.indexOf(';', i + 1)
                checkXml(end >= 0)
                when (val ref = text.substring(i + 1, end)) {
                    "lt" -> append('<')
                    "gt" -> append('>')
                    "amp" -> append('&')
                    "apos" -> append('\'')
                    "quot" -> append('"')
                    else -> {
                        checkXml(ref.startsWith('#'))
                        val code = if (ref.startsWith("#x")) ref.drop(2).toInt(16) else ref.drop(1).toInt()
                        checkXml(code == 9 || code == 10 || code == 13 || code in 32..0xD7FF ||
                            code in 0xE000..0xFFFD || code in 0x10000..0x10FFFF)
                        if (code <= 0xFFFF) append(code.toChar()) else {
                            append((0xD800 + ((code - 0x10000) shr 10)).toChar())
                            append((0xDC00 + (code and 1023)).toChar())
                        }
                    }
                }
                i = end + 1
            }
        }
    }

    private fun misc(): Boolean = when {
        consume("<?") -> { until("?>"); true }
        consume("<!--") -> { checkXml("--" !in until("-->")); true }
        else -> false
    }

    fun parse(): XmlNode {
        skipSpace()
        while (misc()) skipSpace()
        val root = element(emptyMap(), 0)
        skipSpace()
        while (misc()) skipSpace()
        checkXml(pos == input.length)
        return root
    }

    private fun element(parentNs: Map<String, String>, depth: Int): XmlNode {
        checkXml(depth < 128 && consume("<"))
        val qualified = name()
        val attrs = mutableMapOf<String, String>()
        var namespaces = parentNs
        while (true) {
            val before = pos
            skipSpace()
            if (input.getOrNull(pos) == '>' || input.startsWith("/>", pos)) break
            checkXml(pos > before)
            val key = name()
            skipSpace()
            checkXml(consume("="))
            skipSpace()
            val quote = input.getOrNull(pos++)
            checkXml(quote == '\'' || quote == '"')
            val value = until(quote.toString())
            checkXml('<' !in value && key !in attrs)
            attrs[key] = decode(value)
            if (key.startsWith("xmlns:")) {
                val alias = when (attrs[key]) {
                    "http://music.apple.com/lyric-ttml-internal" -> "itunes"
                    "http://www.w3.org/ns/ttml#metadata" -> "ttm"
                    "http://www.w3.org/XML/1998/namespace" -> "xml"
                    else -> "unknown"
                }
                namespaces = namespaces + (key.substringAfter(':') to alias)
            }
        }
        val canonical = attrs.mapKeys { (key, _) ->
            val prefix = namespaces[key.substringBefore(':')]
            if (prefix != null && ':' in key) "$prefix:${key.substringAfter(':')}" else key
        }
        val node = XmlNode(qualified.substringAfter(':'), canonical)
        if (consume("/>")) return node
        checkXml(consume(">"))
        while (!consume("</")) {
            checkXml(pos < input.length)
            when {
                misc() -> continue
                consume("<![CDATA[") -> node.children += XmlNode("", emptyMap(), until("]]>"))
                input[pos] == '<' -> node.children += element(namespaces, depth + 1)
                else -> {
                    val start = pos
                    while (pos < input.length && input[pos] != '<') pos++
                    val text = input.substring(start, pos)
                    checkXml("]]>" !in text)
                    node.children += XmlNode("", emptyMap(), decode(text))
                }
            }
        }
        checkXml(name() == qualified)
        skipSpace()
        checkXml(consume(">"))
        return node
    }
}
