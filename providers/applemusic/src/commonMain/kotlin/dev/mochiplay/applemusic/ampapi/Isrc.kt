package dev.mochiplay.applemusic.ampapi

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

private val isrcPattern = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
fun normalizeIsrc(raw: String): String? = raw.trim().uppercase().replace("-", "").takeIf(isrcPattern::matches)
fun parseIsrc(raw: String): Pair<String, String>? {
    val parts = raw.trim().split(':')
    if (parts.size !in 2..3 || !parts.first().equals("isrc", true)) return null
    val sf = if (parts.size == 3) parts[1].trim().lowercase().takeIf { it.matches(Regex("[a-z]{2}")) } ?: return null else ""
    return sf to (normalizeIsrc(parts.last()) ?: return null)
}

suspend fun AmpClient.songsByIsrc(isrc: String, storefront: String = this.storefront): List<Resource> {
    val code = requireNotNull(normalizeIsrc(isrc)) { "Invalid ISRC" }
    return songsByIsrcBatch(listOf(code), storefront).getValue(code)
}

suspend fun AmpClient.songsByIsrcBatch(isrcs: List<String>, storefront: String = this.storefront): Map<String, List<Resource>> = coroutineScope {
    val codes = isrcs.filter(String::isNotBlank).map { requireNotNull(normalizeIsrc(it)) { "Invalid ISRC" } }.distinct()
    val result = mutableMapOf<String, List<Resource>>()
    for (window in codes.chunked(25 * config.maxParallel)) {
        window.chunked(25).map { chunk -> async { isrcChunk(chunk, storefront) } }.awaitAll().forEach { result.putAll(it) }
    }
    result
}

private suspend fun AmpClient.isrcChunk(codes: List<String>, sf: String): Map<String, List<Resource>> {
    val defaults = mapOf("include" to "albums,artists", "extend" to "extendedAssetUrls")
    val metadata = mutableMapOf<String, MutableList<String>>()
    val byAttribute = mutableMapOf<String, MutableList<String>>()
    val songs = mutableMapOf<String, Resource>()
    val seen = mutableSetOf<String>()
    var url = continueNextUrl("/v1/catalog/${storefrontCode(sf)}/songs", defaults + ("filter[isrc]" to codes.joinToString(",")))
    while (url.isNotBlank()) {
        if (!seen.add(url)) throw ErrRepeatedPage(url)
        val doc = Document(doJson(url, userToken = ""))
        val mapped = mutableSetOf<String>()
        for ((raw, refs) in doc.raw.obj("meta").obj("filters").obj("isrc")) {
            val code = normalizeIsrc(raw) ?: continue
            if (refs !is JsonArray) continue
            for (ref in refs.filterIsInstance<JsonObject>()) {
                val id = ref.str("id")
                if (id.isBlank() || ref.str("type") !in setOf("", "songs")) continue
                mapped.add(id)
                metadata.getOrPut(code) { mutableListOf() }.add(id)
            }
        }
        for (song in doc.data) {
            if (song.id.isBlank() || song.type !in setOf("", "songs")) continue
            songs.getOrPut(song.id) { song }
            if (song.id in mapped) continue
            val code = normalizeIsrc(song.attributes.str("isrc")) ?: codes.singleOrNull() ?: continue
            byAttribute.getOrPut(code) { mutableListOf() }.add(song.id)
        }
        url = if (doc.next.isBlank()) "" else continueNextUrl(doc.next, defaults)
    }
    return codes.associateWith { code ->
        (metadata[code].orEmpty() + byAttribute[code].orEmpty()).distinct().mapNotNull(songs::get).sortedBy { it.isCompilation }
    }
}
