package dev.mochiplay.applemusic.hls

import dev.mochiplay.applemusic.internal.crypto.AmEncoding

const val PLAYREADY_KEY_FORMAT = "com.microsoft.playready"
const val WIDEVINE_KEY_FORMAT = "urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
const val FAIRPLAY_KEY_FORMAT = "com.apple.streamingkeydelivery"

data class DrmKey(
    val format: String,
    val method: String,
    val uri: String,
    val iv: String = "",
    val initData: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean =
        other is DrmKey && format == other.format && method == other.method &&
            uri == other.uri && iv == other.iv && initData.contentEquals(other.initData)

    override fun hashCode(): Int {
        var r = format.hashCode()
        r = 31 * r + method.hashCode()
        r = 31 * r + uri.hashCode()
        r = 31 * r + iv.hashCode()
        r = 31 * r + initData.contentHashCode()
        return r
    }
}

data class HlsByteRange(val length: Long, val offset: Long)

data class EncryptedSegment(
    val uri: String,
    val duration: Double,
    val byteRange: HlsByteRange? = null,
    val key: DrmKey? = null,
)

data class EncryptedMediaPlaylist(
    val initUri: String = "",
    val initRange: HlsByteRange? = null,
    val segments: List<EncryptedSegment> = emptyList(),
    val keys: List<DrmKey> = emptyList(),
    val duration: Double = 0.0,
    val endList: Boolean = false,
)

private fun parseAttributes(raw: String): Map<String, String> {
    val map = linkedMapOf<String, String>()
    var i = 0
    while (i < raw.length) {
        while (i < raw.length && (raw[i] == ',' || raw[i] == ' ')) i++
        val eq = raw.indexOf('=', i)
        if (eq < 0) break
        val key = raw.substring(i, eq).trim().uppercase()
        i = eq + 1
        val value = if (i < raw.length && raw[i] == '"') {
            val end = raw.indexOf('"', i + 1)
            if (end < 0) {
                val rest = raw.substring(i + 1)
                i = raw.length
                rest
            } else {
                val v = raw.substring(i + 1, end)
                i = end + 1
                v
            }
        } else {
            val comma = raw.indexOf(',', i)
            if (comma < 0) {
                val v = raw.substring(i).trim()
                i = raw.length
                v
            } else {
                val v = raw.substring(i, comma).trim()
                i = comma + 1
                v
            }
        }
        map[key] = value
    }
    return map
}

private fun parseByteRangeAttr(value: String?, previousEnd: Long): HlsByteRange? {
    if (value.isNullOrBlank()) return null
    val parts = value.trim().split('@')
    val len = parts[0].toLongOrNull() ?: return null
    val off = parts.getOrNull(1)?.toLongOrNull() ?: previousEnd
    return HlsByteRange(len, off)
}

private fun decodeDataUriPayload(uri: String): ByteArray {
    if (!uri.startsWith("data:", ignoreCase = true)) return ByteArray(0)
    val comma = uri.indexOf(',')
    if (comma < 0) return ByteArray(0)
    val meta = uri.substring(5, comma).lowercase()
    val payload = uri.substring(comma + 1)
    return if (meta.contains(";base64")) {
        try {
            AmEncoding.base64Decode(payload)
        } catch (_: IllegalArgumentException) {
            ByteArray(0)
        }
    } else {
        payload.encodeToByteArray()
    }
}

private fun resolveHlsUri(baseUrl: String, ref: String): String {
    val clean = ref.trim()
    if (clean.isEmpty()) return ""
    if (clean.startsWith("http://", true) || clean.startsWith("https://", true) ||
        clean.startsWith("skd://", true) || clean.startsWith("data:", true)
    ) return clean
    val schemeEnd = baseUrl.indexOf("://")
    if (schemeEnd < 0) return clean
    val hostStart = schemeEnd + 3
    val pathStart = baseUrl.indexOf('/', hostStart)
    val origin = if (pathStart < 0) baseUrl else baseUrl.substring(0, pathStart)
    if (clean.startsWith("/")) return origin + clean
    val baseNoQuery = baseUrl.substringBefore('?').substringBefore('#')
    val dirEnd = baseNoQuery.lastIndexOf('/')
    return if (dirEnd >= hostStart) baseNoQuery.substring(0, dirEnd + 1) + clean else "$origin/$clean"
}

/**
 * Parses a multi-DRM HLS media playlist (`#EXT-X-MAP`, `#EXT-X-KEY`, `#EXT-X-BYTERANGE`,
 * `#EXTINF`, `#EXT-X-ENDLIST`). Mirrors `hls/drm_media.go`.
 */
fun parseEncryptedMediaPlaylist(playlistText: String, baseUrl: String = ""): EncryptedMediaPlaylist {
    var initUri = ""
    var initRange: HlsByteRange? = null
    val keys = mutableListOf<DrmKey>()
    val activeKeysByFormat = linkedMapOf<String, DrmKey>()
    val segments = mutableListOf<EncryptedSegment>()
    var pendingDuration = 0.0
    var pendingByteRange: HlsByteRange? = null
    var lastEnd = 0L
    var totalDuration = 0.0
    var endList = false

    for (rawLine in playlistText.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        when {
            line.startsWith("#EXT-X-MAP:") -> {
                val attrs = parseAttributes(line.removePrefix("#EXT-X-MAP:"))
                initUri = resolveHlsUri(baseUrl, attrs["URI"].orEmpty())
                initRange = parseByteRangeAttr(attrs["BYTERANGE"], 0L)
            }
            line.startsWith("#EXT-X-KEY:") -> {
                val attrs = parseAttributes(line.removePrefix("#EXT-X-KEY:"))
                val method = attrs["METHOD"].orEmpty().uppercase()
                val rawFormat = attrs["KEYFORMAT"].orEmpty().trim().lowercase()
                val format = when {
                    rawFormat.isEmpty() -> "identity"
                    rawFormat.contains("playready") -> PLAYREADY_KEY_FORMAT
                    rawFormat.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed") -> WIDEVINE_KEY_FORMAT
                    rawFormat.contains("streamingkeydelivery") || rawFormat.contains("fairplay") -> FAIRPLAY_KEY_FORMAT
                    else -> rawFormat
                }
                if (method == "NONE") {
                    activeKeysByFormat.remove(format)
                } else {
                    val uri = attrs["URI"].orEmpty()
                    val key = DrmKey(
                        format = format,
                        method = method,
                        uri = uri,
                        iv = attrs["IV"].orEmpty(),
                        initData = decodeDataUriPayload(uri),
                    )
                    keys.add(key)
                    if (activeKeysByFormat.size < 16 || format in activeKeysByFormat) {
                        activeKeysByFormat[format] = key
                    }
                }
            }
            line.startsWith("#EXTINF:") -> {
                pendingDuration = line.removePrefix("#EXTINF:").substringBefore(',').trim().toDoubleOrNull() ?: 0.0
            }
            line.startsWith("#EXT-X-BYTERANGE:") -> {
                pendingByteRange = parseByteRangeAttr(line.removePrefix("#EXT-X-BYTERANGE:"), lastEnd)
            }
            line == "#EXT-X-ENDLIST" -> endList = true
            !line.startsWith("#") -> {
                val segUri = resolveHlsUri(baseUrl, line)
                val br = pendingByteRange
                if (br != null) lastEnd = br.offset + br.length
                segments.add(
                    EncryptedSegment(
                        uri = segUri,
                        duration = pendingDuration,
                        byteRange = br,
                        key = activeKeysByFormat.values.lastOrNull(),
                    ),
                )
                totalDuration += pendingDuration
                pendingDuration = 0.0
                pendingByteRange = null
            }
        }
    }
    return EncryptedMediaPlaylist(
        initUri = initUri,
        initRange = initRange,
        segments = segments,
        keys = keys,
        duration = totalDuration,
        endList = endList,
    )
}

/** Selects the highest-priority DRM key supported by the caller from a playlist. */
fun selectPreferredDrmKey(keys: List<DrmKey>, supportedFormats: Set<String>): DrmKey? {
    if (keys.isEmpty() || supportedFormats.isEmpty()) return null
    val normalized = supportedFormats.map { it.lowercase() }.toSet()
    return keys.firstOrNull { it.format.lowercase() in normalized }
}
