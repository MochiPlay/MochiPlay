package dev.mochiplay.applemusic.ampapi.library

import dev.mochiplay.applemusic.ampapi.*
import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.serialization.json.*

suspend fun LibraryClient.removeLibraryAlbum(libraryAlbumId: String) {
    val path = albumPath(libraryAlbumId)
    val tracks = missingAsNull { trackPages("$path/tracks", maxItems = 1000) }.orEmpty()
    if (tracks.any { it.isUploadedLibrarySong }) throw ErrContainsUploadedTracks()
    val songs = tracks.filter { it.type == "library-songs" }
    // A bare reference is not proof that a song can be recovered from the catalog.
    stable(songs.all { isCatalogId(it.catalogId) })
    for (track in songs) missingAsNull { request("$ROOT/songs/${segment(track.id)}", method = "DELETE") }
    missingAsNull { request(path, method = "DELETE") }
}

suspend fun LibraryClient.removeLibraryPlaylist(libraryPlaylistId: String) {
    val path = playlistPath(libraryPlaylistId)
    val doc = missingAsNull { request(path) } ?: return
    val playlist = doc.data.singleOrNull() ?: throw ErrUnstablePage()
    stable(playlist.id == libraryPlaylistId.trim())
    when (playlist.attributes.str("canEdit").toBooleanStrictOrNull()) {
        true -> throw ErrCannotUnfavoriteEditablePlaylist()
        null -> throw ErrUnstablePage()
        false -> missingAsNull { request(path, method = "DELETE") }
    }
}

private fun playlistAttributes(name: String, description: String = "") = buildJsonObject {
    require(name.isNotBlank()) { "Playlist name required" }
    putJsonObject("attributes") {
        put("name", name.trim())
        if (description.isNotBlank()) put("description", description.trim())
    }
}

suspend fun LibraryClient.createPlaylist(name: String, description: String = ""): Item {
    val doc = request("$ROOT/playlists", method = "POST", body = playlistAttributes(name, description))
    val playlist = checkNotNull(doc.data.firstOrNull()) { "Apple Music returned no created playlist" }
    return itemFromResource(playlist).copy(canEdit = true)
}

suspend fun LibraryClient.renamePlaylist(playlistId: String, name: String) {
    request(playlistPath(playlistId), method = "PATCH", body = playlistAttributes(name))
}

/** Permanently deletes a playlist. Use removeLibraryPlaylist to remove a saved playlist safely. */
suspend fun LibraryClient.deletePlaylist(playlistId: String) {
    request(playlistPath(playlistId), method = "DELETE")
}

private fun reference(id: String, type: String) = buildJsonObject { put("id", id); put("type", type) }
private fun trackBody(refs: List<JsonObject>) = buildJsonObject { put("data", JsonArray(refs)) }

suspend fun LibraryClient.addPlaylistTracks(playlistId: String, trackIds: List<String>) {
    requireToken()
    val path = playlistPath(playlistId)
    val refs = trackIds.mapNotNull {
        val id = it.trim()
        when {
            isCatalogId(id) -> reference(id, "songs")
            isLibrarySongId(id) -> reference(id, "library-songs")
            else -> null
        }
    }
    if (refs.isNotEmpty()) request("$path/tracks", method = "POST", body = trackBody(refs))
}

suspend fun LibraryClient.allPlaylistTracks(playlistId: String) = trackPages("${playlistPath(playlistId)}/tracks", maxItems = 5000)

suspend fun LibraryClient.removePlaylistTracks(playlistId: String, trackIds: List<String>) {
    requireToken()
    val path = playlistPath(playlistId)
    if (trackIds.isEmpty()) return
    val wanted = trackIds.uniqueIds().toSet()
    val tracks = missingAsNull { allPlaylistTracks(playlistId) } ?: throw ErrTrackNotFound()
    val ids = tracks.filter { it.type == "library-songs" && (it.id in wanted || it.catalogId in wanted) }.map { it.id }.distinct()
    if (ids.isEmpty()) throw ErrTrackNotFound()
    for (id in ids) request("$path/tracks", mapOf("ids[library-songs]" to id, "mode" to "all"), "DELETE")
}

/** Moves one audio occurrence, retaining every video at its original index. */
fun reorderedTracks(tracks: List<Resource>, from: Int, to: Int): List<Resource> {
    stable(tracks.all { it.id.isNotBlank() && it.type.isNotBlank() })
    val songs = tracks.filter { it.isAudio }.toMutableList()
    if (from !in songs.indices || to !in songs.indices) throw ErrInvalidPosition()
    songs.add(to, songs.removeAt(from))
    val iterator = songs.iterator()
    return tracks.map { if (it.isAudio) iterator.next() else it }
}

suspend fun LibraryClient.reorderPlaylistTracks(playlistId: String, from: Int, to: Int) {
    val reordered = reorderedTracks(allPlaylistTracks(playlistId), from, to)
    if (from == to) return
    request("${playlistPath(playlistId)}/tracks", method = "PUT", body = trackBody(reordered.map { reference(it.id, it.type) }))
}

suspend fun LibraryClient.listPins(): List<Pin> {
    val doc = request("$ROOT/pins", mapOf(
        "meta" to "libraryPin", "limit" to "100", "include[library-songs]" to "albums",
        "include[library-music-videos]" to "albums", "include[library-artists]" to "catalog",
        "fields[artists]" to "artwork", "format[resources]" to "map",
    ))
    return doc.raw.arr("data").filterIsInstance<JsonObject>().map { ref ->
        val item = itemFromResource(doc.resolve(ref))
        val uuid = ref.obj("meta").obj("libraryPin").str("positionUUID").ifBlank { item.positionUuid }
        Pin(item.copy(positionUuid = uuid), item.id, uuid)
    }
}

suspend fun LibraryClient.addPin(libraryId: String) {
    try {
        request("$ROOT/pins/${segment(libraryId.trim())}", method = "POST")
    } catch (e: AmHttpException) {
        if (e.statusCode == 400) throw ErrPinLimitReached(e)
        throw e
    }
}

suspend fun LibraryClient.removePin(libraryId: String) {
    request("$ROOT/pins/${segment(libraryId.trim())}", method = "DELETE")
}

suspend fun LibraryClient.reorderPin(libraryId: String, after: String = "top") {
    request("$ROOT/pins/${segment(libraryId.trim())}", mapOf("after" to after.trim().ifEmpty { "top" }), "POST")
}

suspend fun LibraryClient.continuousStation(seedSongIds: List<String>, limit: Int = 10): ContinuousResult {
    requireToken()
    val refs = seedSongIds.map { it.trim() }.filter(::isCatalogId).map { reference(it, "songs") }
    if (refs.isEmpty()) return ContinuousResult("", emptyList())
    val doc = request("/v1/me/stations/continuous", mapOf(
        "with" to "tracks", "limit[results:tracks]" to (if (limit <= 0) 10 else limit).toString(),
    ), "POST", trackBody(refs))
    val results = doc.raw.obj("results")
    val tracks = results.arr("tracks").filterIsInstance<JsonObject>().map(doc::resolve).filter { it.isAudio }
    return ContinuousResult(results.obj("station").str("id"), tracks)
}
