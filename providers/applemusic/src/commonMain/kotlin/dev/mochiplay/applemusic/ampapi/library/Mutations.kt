package dev.mochiplay.applemusic.ampapi.library

import dev.mochiplay.applemusic.ampapi.*
import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.serialization.json.*

private fun catalogType(kind: String): String = when (val value = kind.trim().lowercase()) {
    "song", "album", "playlist", "artist" -> "${value}s"
    "video", "music-video" -> "music-videos"
    else -> value
}

private fun ratingPath(id: String): String {
    require(isCatalogId(id) || isLibrarySongId(id)) { "Invalid song ID" }
    val type = if (isLibrarySongId(id)) "library-songs" else "songs"
    return "/v1/me/ratings/$type/${segment(id)}"
}

suspend fun LibraryClient.songRatingsBatch(ids: List<String>): Map<String, Int> {
    requireToken()
    val unique = ids.uniqueIds()
    val result = unique.associateWith { 0 }.toMutableMap()
    val groups = mapOf("songs" to unique.filter(::isCatalogId), "library-songs" to unique.filter(::isLibrarySongId))
    for ((type, group) in groups) {
        for (chunk in group.chunked(100)) {
            val doc = missingAsNull { request("/v1/me/ratings/$type", mapOf("ids" to chunk.joinToString(","))) } ?: continue
            for (row in doc.data) if (row.id.isNotBlank()) result[row.id] = row.attributes.intValue("value")
        }
    }
    return result
}

suspend fun LibraryClient.inLibraryBatch(kind: String, ids: List<String>, storefront: String = client.storefront): Map<String, Boolean> {
    requireToken()
    val sf = storefrontCode(storefront)
    val type = catalogType(kind)
    require(type in setOf("songs", "albums", "music-videos", "playlists")) { "Unsupported library type" }
    val result = mutableMapOf<String, Boolean>()
    for (id in ids.uniqueIds()) {
        when {
            type == "songs" && isLibrarySongId(id) -> result[id] = true
            type == "albums" && isLibraryAlbumId(id) -> result[id] = true
            type == "playlists" && isLibraryPlaylistId(id) -> result[id] = true
            isCatalogId(id) || type == "playlists" && id.startsWith("pl.") -> result[id] = false
        }
    }
    for (chunk in result.filterValues { !it }.keys.chunked(100)) {
        val doc = missingAsNull {
            request("/v1/catalog/$sf", mapOf(
                "ids[$type]" to chunk.joinToString(","), "fields[$type]" to "inLibrary", "omit[resource]" to "autos",
            ))
        } ?: continue
        for (row in doc.data) if (row.inLibrary) result[row.id] = true
    }
    return result
}

suspend fun LibraryClient.resourcePersonalState(resourceType: String, id: String, storefront: String = client.storefront): PersonalState {
    val type = catalogType(resourceType)
    val path = "/v1/catalog/${storefrontCode(storefront)}/${segment(type)}/${segment(id.trim())}"
    val row = request(path, mapOf("relate" to "library", "fields[$type]" to "inFavorites,inLibrary")).data.firstOrNull()
        ?: return PersonalState()
    val ref = row.relationship("library").data.firstOrNull()
    return PersonalState(row.inLibrary || ref != null, row.attributes.str("inFavorites") == "true", ref?.id.orEmpty(), ref?.type.orEmpty())
}

suspend fun LibraryClient.setSongRating(id: String, value: Int, addToLibrary: Boolean = false): String {
    require(value == 1 || value == -1) { "Rating must be 1 or -1" }
    request(ratingPath(id), method = "PUT", body = buildJsonObject {
        put("type", "rating")
        putJsonObject("attributes") { put("value", value) }
    })
    if (value != 1 || !addToLibrary || !isCatalogId(id)) return ""
    // Rating succeeded; the optional library add is best effort.
    return try { this.addToLibrary("songs", id) } catch (_: AmHttpException) { "" }
}

suspend fun LibraryClient.removeSongRating(id: String) {
    request(ratingPath(id), method = "DELETE")
}

suspend fun LibraryClient.addFavorite(kind: String, id: String) = setFavorite(kind, id.trim(), "POST")
suspend fun LibraryClient.removeFavorite(kind: String, id: String) = setFavorite(kind, id.trim(), "DELETE")

private suspend fun LibraryClient.setFavorite(kind: String, id: String, method: String) {
    require(id.isNotBlank()) { "Favorite ID required" }
    val type = when {
        id.startsWith("i.") -> "library-songs"
        id.startsWith("l.") -> "library-albums"
        id.startsWith("p.") -> "library-playlists"
        id.startsWith("r.") -> "library-artists"
        else -> catalogType(kind)
    }
    require(type !in setOf("", "music-videos", "stations")) { "Unsupported favorite type" }
    request("/v1/me/favorites", mapOf("ids[$type]" to id), method)
}

suspend fun LibraryClient.addToLibrary(resourceType: String, id: String): String {
    val type = catalogType(resourceType)
    val target = id.trim()
    require(type.isNotBlank() && target.isNotEmpty()) { "Resource type and ID required" }
    return request(ROOT, mapOf("ids[$type]" to target, "representation" to "ids"), "POST").operationId(type, target)
}
