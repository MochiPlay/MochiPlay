package dev.mochiplay.provider.local

import dev.mochiplay.i18n.*
import io.ktor.http.decodeURLPart
import okio.ByteString.Companion.encodeUtf8

internal data class LocalUri(
    val raw: String,
    val scheme: String,
    val authority: String?,
    val rawPath: String,
    val filePath: String?
)

internal fun parseLocalUri(value: String): LocalUri {
    val colon = value.indexOf(':')
    require(colon > 0) { text(Res.string.local_invalid_item) }
    val scheme = value.substring(0, colon).lowercase()
    val remainder = value.substring(colon + 1)
    if (scheme != "file" && scheme != "content") return LocalUri(value, scheme, null, remainder, null)

    val hasAuthority = remainder.startsWith("//") && !remainder.startsWith("////")
    val authorityEnd = if (hasAuthority) remainder.indexOf('/', 2).let { if (it < 0) remainder.length else it } else 0
    val authority = if (hasAuthority) remainder.substring(2, authorityEnd).ifBlank { null } else null
    val rawPath = if (hasAuthority) remainder.substring(authorityEnd) else remainder
    if (scheme == "content") return LocalUri(value, scheme, authority, rawPath, null)

    val path = when {
        remainder.startsWith("////") -> "//" + remainder.removePrefix("////")
        authority != null -> "//$authority${rawPath}"
        else -> rawPath.removeFileUriPrefix()
    }
    return LocalUri(value, scheme, authority, rawPath, path.decodeURLPart())
}

private fun String.removeFileUriPrefix(): String {
    var value = this
    while (value.startsWith("///")) value = value.drop(2)
    if (value.length >= 3 && value[0] == '/' && value[1].isLetter() && value[2] == ':') value = value.drop(1)
    return value
}

internal fun stableLocalId(key: String): String {
    val digest = key.encodeUtf8().md5().toByteArray()
    digest[6] = ((digest[6].toInt() and 0x0f) or 0x30).toByte()
    digest[8] = ((digest[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}
