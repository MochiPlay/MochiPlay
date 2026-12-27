package dev.mochiplay.applemusic.ampapi

private const val HEX = "0123456789ABCDEF"
internal fun encode(value: String): String = buildString {
    for (byte in value.encodeToByteArray()) {
        val n = byte.toInt() and 255
        val c = n.toChar()
        if (c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z' || c in "-._~") append(c)
        else append('%').append(HEX[n shr 4]).append(HEX[n and 15])
    }
}

private fun decode(value: String): String {
    val bytes = value.encodeToByteArray()
    var i = 0
    var end = 0
    while (i < bytes.size) {
        if (bytes[i].toInt() == 37) {
            require(i + 2 < bytes.size) { "Invalid URL escape" }
            val high = bytes[i + 1].toInt().toChar().digitToInt(16)
            val low = bytes[i + 2].toInt().toChar().digitToInt(16)
            bytes[end++] = (high * 16 + low).toByte()
            i += 3
        } else bytes[end++] = bytes[i++]
    }
    return bytes.decodeToString(0, end, throwOnInvalidSequence = true)
}

fun segment(value: String): String {
    require(value.isNotBlank() && value != "." && value != "..") { "Invalid Apple Music path component" }
    return encode(value)
}

internal fun queryOf(url: String): Map<String, String> = url.substringAfter('?', "").substringBefore('#')
    .split('&').filter(String::isNotEmpty).associate {
        decode(it.substringBefore('=').replace('+', ' ')) to decode(it.substringAfter('=', "").replace('+', ' '))
    }

fun continueNextUrl(next: String, defaults: Map<String, String>): String {
    val query = defaults + queryOf(next)
    val path = next.substringBefore('?')
    if (query.isEmpty()) return path
    return path + query.keys.sorted().joinToString("&", "?") { encode(it) + "=" + encode(query.getValue(it)) }
}

internal fun storefrontCode(value: String): String = value.trim().lowercase().also {
    require(it.length == 2 && it.all { c -> c in 'a'..'z' }) { "Invalid storefront" }
}

fun isCatalogId(id: String): Boolean = id.length in 1..20 && id.all { it in '0'..'9' }
fun isLibrarySongId(id: String): Boolean = id.startsWith("i.") && id.length > 2
fun isLibraryAlbumId(id: String): Boolean = id.startsWith("l.") && id.length > 2
fun isLibraryPlaylistId(id: String): Boolean = id.startsWith("p.") && id.length > 2

data class ParsedUrl(val raw: String, val storefront: String, val type: String, val id: String, val trackId: String = "")

private val artistSections = setOf(
    "see-all", "albums", "full-albums", "singles", "live-albums", "compilations", "essential-albums", "essentials",
    "featured-albums", "featured-playlists", "appears-on", "top-songs", "songs", "music-videos", "videos", "playlists",
    "similar-artists", "interviews", "radio-episodes", "eps", "latest-release", "dj-mixes",
)

fun parseUrl(raw: String, albumTrackUrlMode: String = "song"): ParsedUrl {
    require(albumTrackUrlMode in setOf("", "song", "album"))
    val url = raw.trim().substringBefore('#')
    require(url.substringBefore("://").lowercase() in setOf("https", "http"))
    val authority = url.substringAfter("://").substringBefore('?')
    val host = authority.substringBefore('/').lowercase()
    require(host in setOf("music.apple.com", "beta.music.apple.com", "classical.music.apple.com"))
    val parts = authority.substringAfter('/', "").trim('/').split('/').map(::decode)
    require(parts.size >= 3 && parts.none { it.isBlank() || '/' in it || '\\' in it })
    val sf = storefrontCode(parts.first())
    val kind = parts[1]
    require(kind in setOf("song", "album", "playlist", "station", "music-video", "artist"))
    require(host != "classical.music.apple.com" || kind !in setOf("station", "music-video"))
    if (kind == "artist") {
        var tail = parts.drop(2)
        if (tail.size >= 3 && tail[tail.lastIndex - 1].equals("see-all", true) &&
            tail.last().matches(Regex("[a-z0-9]+(-[a-z0-9]+)*", RegexOption.IGNORE_CASE))) tail = tail.dropLast(2)
        else if (tail.last().lowercase() in artistSections) tail = tail.dropLast(1)
        require(tail.size in 1..2 && (isCatalogId(tail.last()) || tail.last().matches(Regex("[a-zA-Z]{1,4}\\.[a-zA-Z0-9._-]+"))))
        return ParsedUrl(raw, sf, kind, tail.last())
    }
    val track = if (kind == "album") queryOf(url)["i"].orEmpty() else ""
    return if (track.isNotEmpty() && albumTrackUrlMode != "album") ParsedUrl(raw, sf, "song", track, track)
    else ParsedUrl(raw, sf, kind, parts.last(), track)
}

fun formatArtworkUrl(artworkUrl: String, format: String = "jpg", size: String = "600x600"): String {
    if (artworkUrl.isEmpty()) return ""
    val spec = format.trim().lowercase().ifEmpty { "jpg" }
    val ext = spec.substringBefore('-')
    val q = spec.substringAfter('-', "").takeIf { ext != "png" && it.length <= 3 && (it.toIntOrNull() ?: 0) in 1..100 }
    val dimensions = size.trim().lowercase().ifEmpty { "600x600" }
    val original = dimensions in setOf("original", "0x0", "0x0ss")
    val crop = if (original) "ss" else "bb"
    val w = if (original) "0" else dimensions.substringBefore('x')
    val h = if (original) "0" else dimensions.substringAfter('x')
    var url = artworkUrl.replace("bb.jpg", crop + (q?.let { "-$it" } ?: "") + ".$ext")
        .replace("{w}", w).replace("{h}", h).replace("{size}x{size}", "${w}x$h").replace("{c}", crop)
    url = when {
        q == null -> url.replace("-{q}", "").replace("{q}", "80")
        "{q}" in url -> url.replace("{q}", q)
        else -> url.replace(".{f}", "-$q.{f}")
    }
    return url.replace("{f}", ext)
}
