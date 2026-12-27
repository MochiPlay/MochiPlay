package dev.mochiplay.applemusic.hls

class ProtectedMediaException : IllegalArgumentException("HLS: protected media is not supported")

fun isMasterPlaylist(body: String): Boolean = body.lineSequence().any {
    val line = it.trimStart()
    line.startsWith("#EXT-X-STREAM-INF:") || line.startsWith("#EXT-X-MEDIA:")
}

/** Quoted CODECS and URI values can contain commas and equals signs. */
fun parseAttrs(value: String): Map<String, String> = buildMap {
    var quoted = false
    var start = 0
    for (i in 0..value.length) {
        if (i == value.length || value[i] == ',' && !quoted) {
            val field = value.substring(start, i)
            val name = field.substringBefore('=').trim()
            if (name.isNotEmpty()) put(name, field.substringAfter('=', "").trim().trim('"'))
            start = i + 1
        } else if (value[i] == '"') quoted = !quoted
    }
}

private val clearDeclaration = Regex("#EXT-X-KEY:\\s*METHOD\\s*=\\s*NONE", RegexOption.IGNORE_CASE)

internal fun playlistLines(body: String): Sequence<String> = body.removePrefix("\uFEFF")
    .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.onEach { line ->
        require(line.length <= 1 shl 20) { "HLS: line too long" }
        if (line.startsWith("#EXT-X-SESSION-KEY", ignoreCase = true) ||
            line.startsWith("#EXT-X-KEY", ignoreCase = true) && !clearDeclaration.matches(line)
        ) throw ProtectedMediaException()
    }

private val absoluteScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
private val httpOrigin = Regex("^https?://[^/?#@\\\\\\s]+(?=[/?#]|$)", RegexOption.IGNORE_CASE)

private fun origin(url: String): String? = httpOrigin.find(url)?.value

private fun normalizePath(path: String): String {
    val parts = mutableListOf<String>()
    for (part in path.removePrefix("/").split('/')) {
        when (part) {
            "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            else -> parts.add(part)
        }
    }
    if (path.endsWith("/.") || path.endsWith("/..")) parts.add("")
    return parts.joinToString("/", prefix = "/")
}

/** Resolve an HTTP(S) playlist reference without decoding or re-encoding its query. */
fun resolveUrl(base: String, ref: String): String {
    if (absoluteScheme.containsMatchIn(ref)) return ref
    val baseOrigin = origin(base) ?: return ref
    if (ref.startsWith("//")) return baseOrigin.substringBefore(':') + ":" + ref
    val baseDocument = base.substringBefore('#')
    if (ref.isEmpty() || ref.startsWith('#')) return baseDocument + ref
    val basePath = baseDocument.substringBefore('?').removePrefix(baseOrigin)
    if (ref.startsWith('?')) return baseOrigin + basePath + ref
    val path = ref.substringBefore('#').substringBefore('?')
    val merged = if (path.startsWith('/')) path else basePath.substringBeforeLast('/', "") + "/" + path
    return baseOrigin + normalizePath(merged) + ref.substring(path.length)
}

/** Transfer a CDN query only between identical origins, never overriding an explicit '?'. */
fun resourceUrl(playlistUrl: String, resourceUrl: String): String {
    val document = resourceUrl.substringBefore('#')
    if ('?' in document) return resourceUrl
    val query = playlistUrl.substringBefore('#').substringAfter('?', "")
    if (query.isEmpty()) return resourceUrl
    val source = origin(playlistUrl) ?: return resourceUrl
    if (!source.equals(origin(resourceUrl), ignoreCase = true)) return resourceUrl
    return document + "?" + query + resourceUrl.substring(document.length)
}

fun resolveMediaUrl(base: String, ref: String): String {
    val resolved = resolveUrl(base, ref)
    if (ref.startsWith("//") || absoluteScheme.containsMatchIn(ref)) return resolved
    return resourceUrl(base, resolved)
}

data class ByteRange(val length: Long, val offset: Long = 0, val hasOffset: Boolean = true) {
    init {
        require(length > 0 && offset >= 0 && offset <= Long.MAX_VALUE - length) { "HLS: invalid byte range" }
    }

    val endExclusive: Long get() = offset + length
}

fun parseByteRange(raw: String): ByteRange {
    val explicit = '@' in raw
    val length = raw.substringBefore('@').trim().toLongOrNull()
    val offset = if (explicit) raw.substringAfter('@').trim().toLongOrNull() else 0L
    require(length != null && offset != null) { "HLS: malformed byte range" }
    return ByteRange(length, offset, explicit)
}
