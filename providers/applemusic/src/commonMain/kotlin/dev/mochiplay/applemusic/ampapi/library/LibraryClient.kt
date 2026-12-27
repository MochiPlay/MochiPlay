package dev.mochiplay.applemusic.ampapi.library

import dev.mochiplay.applemusic.ampapi.*
import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal const val ROOT = "/v1/me/library"
internal fun playlistPath(id: String) = "$ROOT/playlists/${segment(id.trim())}"
internal fun albumPath(id: String) = "$ROOT/albums/${segment(id.trim())}"

internal suspend inline fun <T> missingAsNull(block: () -> T): T? = try {
    block()
} catch (e: AmHttpException) {
    if (e.statusCode != 404) throw e
    null
}

private fun paging(offset: Int, limit: Int) = buildMap {
    put("limit", pageLimit(limit).toString())
    if (offset > 0) put("offset", offset.toString())
}

// ResourcePage skips malformed references for display. A library snapshot must not silently lose them.
private fun Document.checkedData(): List<Resource> {
    stable((raw["data"] as? JsonArray)?.size == data.size && data.none { it.id.isBlank() })
    stable(raw["next"] == null || raw["next"] == JsonNull || (raw["next"] as? JsonPrimitive)?.isString == true)
    return data
}

private fun Document.asPage() = Page(checkedData().map(::itemFromResource), total ?: 0, next.trim())
private fun Document.first(path: String) = data.firstOrNull() ?: throw AmHttpException(404, path, "Library resource not found")

class LibraryClient(val client: AmpClient) {
    internal fun requireToken() {
        if (client.mediaUserToken.isBlank()) throw ErrMediaUserTokenRequired()
    }

    internal suspend fun request(
        path: String, query: Map<String, String> = emptyMap(), method: String = "GET", body: JsonElement? = null,
    ): Document {
        requireToken()
        return Document(client.doJson(path, query, method, body, allowAnonymousFallback = false, retry429 = method == "GET"))
    }

    suspend fun items(kind: Kind, opts: ItemsOptions = ItemsOptions()): Page {
        val query = paging(opts.offset, opts.limit).toMutableMap()
        if (opts.language.isNotBlank()) query["l"] = opts.language
        if (kind in setOf(Kind.ALBUMS, Kind.ARTISTS, Kind.MUSIC_VIDEOS)) query["include"] = "catalog"
        query["sort"] = when {
            kind == Kind.ARTISTS -> "name"
            opts.sort.isNotEmpty() -> requireNotNull(allowedSort(opts.sort)) { "Unsupported library sort" }
            opts.newestFirst -> "-dateAdded"
            else -> "name"
        }
        if (opts.favoritesOnly && (kind == Kind.ALBUMS || kind == Kind.SONGS)) query["filter[inFavorites]"] = "true"
        return request("$ROOT/${kind.path}", query).asPage()
    }

    suspend fun search(term: String, kind: Kind, offset: Int = 0, limit: Int = 5): Page {
        require(term.isNotBlank()) { "Search term required" }
        val type = "library-${kind.path}"
        val query = paging(offset, if (limit <= 0) 5 else minOf(limit, 25)) + mapOf("term" to term.trim(), "types" to type)
        val doc = request("$ROOT/search", query)
        val results = doc.raw["results"] as? JsonObject ?: throw ErrUnstablePage()
        if (type !in results) return Page()
        val entry = results.obj(type)
        return Document(JsonObject(entry + ("resources" to (entry["resources"] as? JsonObject ?: doc.resources)))).asPage()
    }

    suspend fun replay(): ReplaySummary {
        val doc = request("/v1/me/music-summaries", mapOf("filter[year]" to "latest", "views" to "top-artists,top-albums,top-songs"))
        val rows = doc.checkedData()
        stable(rows.all { it.type == "music-summaries" })
        val latest = rows.filter { it.attributes.str("period") == "year" && it.attributes.intValue("year") > 0 }
            .maxByOrNull { it.attributes.intValue("year") } ?: throw ErrReplayUnavailable()
        fun top(key: String) = (latest.raw.obj("views")[key] as? JsonObject)?.let(doc::page)
        return ReplaySummary(latest.id, latest.type, latest.raw.str("href"), latest.attributes.intValue("year"), "year",
            top("top-songs"), top("top-artists"), top("top-albums"), doc.raw)
    }

    suspend fun songsNewestFirst(offset: Int = 0, limit: Int = 100): SongPage {
        val doc = request("$ROOT/songs", mapOf(
            "limit" to pageLimit(limit).toString(), "offset" to maxOf(offset, 0).toString(), "sort" to "-dateAdded", "include" to "albums",
        ))
        return SongPage(doc.checkedData().map(Resource::toLibrarySong), doc.next.isNotBlank())
    }

    suspend fun song(librarySongId: String): Song {
        val path = "$ROOT/songs/${segment(librarySongId.trim())}"
        return request(path, mapOf("include" to "albums,artists")).first(path).toLibrarySong()
    }

    suspend fun album(libraryAlbumId: String): AlbumDetail {
        val path = albumPath(libraryAlbumId)
        val album = request(path, mapOf("include" to "tracks,artists,catalog")).first(path)
        val tracks = detailTracks(path, album, mapOf("include" to "catalog,artists"))
        return AlbumDetail(itemFromResource(album).withCount(tracks), tracks)
    }

    suspend fun playlist(libraryPlaylistId: String): PlaylistDetail {
        val path = playlistPath(libraryPlaylistId)
        val playlist = request(path, mapOf("include" to "tracks,catalog")).first(path)
        val tracks = detailTracks(path, playlist, emptyMap())
        return PlaylistDetail(itemFromResource(playlist).withCount(tracks), tracks)
    }

    private fun Item.withCount(tracks: List<Item>) = if (trackCount == 0) copy(trackCount = tracks.size) else this

    private suspend fun detailTracks(path: String, parent: Resource, defaults: Map<String, String>): List<Item> {
        val rel = parent.relationship("tracks")
        val raw = parent.raw.obj("relationships").obj("tracks")
        stable(raw.arr("data").size == rel.data.size && rel.data.none { it.id.isBlank() })
        return trackPages("$path/tracks", initial = rel, defaults = defaults).map(::itemFromResource)
    }

    // Mutations may only operate on a complete ordered collection. Repeated IDs represent occurrences, not duplicates.
    internal suspend fun trackPages(
        path: String, maxItems: Int? = null, initial: ResourcePage? = null, defaults: Map<String, String> = emptyMap(),
    ): List<Resource> {
        val tracks = initial?.data.orEmpty().toMutableList()
        var next = initial?.next?.trim() ?: path
        val seen = mutableSetOf<String>()
        val base = defaults + ("limit" to "100")
        var total: Int? = null
        while (next.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val target = continueNextUrl(next, base)
            val route = target.substringBefore('?')
            stable(route == path || route == AMP_API + path || route == "https://amp-api-edge.music.apple.com$path")
            stable(seen.add(target.substringAfter('?')))
            if (maxItems == null) stable(seen.size <= 50) else {
                stable(tracks.size < maxItems)
                queryOf(target)["offset"]?.let { stable(it == tracks.size.toString()) }
            }
            val doc = try { request(target) } catch (e: AmHttpException) {
                if (e.statusCode == 404 && (initial != null || tracks.isNotEmpty())) throw ErrUnstablePage()
                throw e
            }
            val data = doc.checkedData()
            next = doc.next.trim()
            stable(data.isNotEmpty() || next.isEmpty())
            if (maxItems != null) {
                stable(data.none { it.type.isBlank() } && tracks.size + data.size <= maxItems)
                doc.total?.let { count ->
                    stable(count in 0..maxItems && (total == null || count == total))
                    total = count
                }
            }
            tracks.addAll(data)
        }
        stable(total == null || tracks.size == total)
        return tracks
    }

    private suspend fun tracksPage(path: String, offset: Int, limit: Int): Page = try {
        request("$path/tracks", paging(offset, limit)).asPage()
    } catch (e: AmHttpException) {
        if (e.statusCode != 404 || offset <= 0) throw e
        Page()
    }

    suspend fun albumTracks(libraryAlbumId: String, offset: Int = 0, limit: Int = 100) = tracksPage(albumPath(libraryAlbumId), offset, limit)
    suspend fun playlistTracks(playlistId: String, offset: Int = 0, limit: Int = 100) = tracksPage(playlistPath(playlistId), offset, limit)

    suspend fun albumCatalogUrl(libraryAlbumId: String): String? = missingAsNull {
        request("${albumPath(libraryAlbumId)}/catalog").data.firstOrNull()?.url?.trim()?.takeIf(String::isNotEmpty)
    }

    suspend fun albumsCatalogUrls(libraryAlbumIds: List<String>): Map<String, String> {
        requireToken()
        val urls = mutableMapOf<String, String>()
        for (chunk in libraryAlbumIds.uniqueIds().chunked(25)) {
            val doc = try {
                request("$ROOT/albums", mapOf("ids" to chunk.joinToString(","), "include" to "catalog"))
            } catch (e: AmHttpException) {
                if (e.statusCode in setOf(401, 403, 429)) throw e
                continue
            }
            for (album in doc.data) if (album.id.isNotEmpty()) urls[album.id] = album.relationship("catalog").data.firstOrNull()?.url.orEmpty()
        }
        return urls
    }

    suspend fun recentlyAdded(offset: Int = 0, limit: Int = 25) = request("$ROOT/recently-added",
        paging(offset, if (limit <= 0) 25 else limit) + mapOf(
            "includeOnly" to "catalog,artists", "include[library-albums]" to "artists", "include[library-artists]" to "catalog",
            "fields[artists]" to "name,url", "omit[resource]" to "autos", "format[resources]" to "map",
        )).asPage()

    suspend fun playlistFolders(folderId: String = "", offset: Int = 0, limit: Int = 100): Folder {
        val id = folderId.trim().ifEmpty { "p.playlistsroot" }
        val page = request("$ROOT/playlist-folders/${segment(id)}/children", paging(offset, limit) + mapOf(
            "include" to "catalog", "extend" to "hasCollaboration", "fields[playlists]" to "curatorName",
            "omit[resource]" to "autos", "format[resources]" to "map",
        )).asPage()
        return Folder(id, page.items, page.total, page.next)
    }

    suspend fun libraryArtist(libraryArtistId: String): ArtistDetail {
        val path = "$ROOT/artists/${segment(libraryArtistId.trim())}"
        val artist = request(path, mapOf(
            "include[library-artists]" to "albums,catalog", "include[library-albums]" to "catalog",
            "fields[library-artists]" to "name,url", "omit[resource]" to "autos", "format[resources]" to "map",
        )).first(path)
        val albums = artist.relationship("albums")
        val catalog = artist.relationship("catalog").data.firstOrNull()
        return ArtistDetail(artist.id, artist.name, catalog?.id.orEmpty(), catalog?.artworkUrl.orEmpty(), albums.data.map(::itemFromResource), albums.next)
    }

    suspend fun recentPlayedTracks(limit: Int = 50): List<Resource> {
        val count = if (limit <= 0) 50 else limit
        val output = mutableListOf<Resource>()
        val seen = mutableSetOf<String>()
        var offset = 0
        while (output.size < count) {
            val doc = request("/v1/me/recent/played/tracks", mapOf(
                "limit" to minOf(10, count - output.size).toString(), "offset" to offset.toString(), "types" to "songs,library-songs",
            ))
            output += doc.data.filter { it.isAudio }.take(count - output.size)
            if (doc.next.isBlank() || doc.data.isEmpty()) break
            if (!seen.add(doc.next)) throw ErrRepeatedPage(doc.next)
            offset += 10
        }
        return output
    }

    suspend fun personalStations(storefront: String = client.storefront) = request(
        "/v1/catalog/${storefrontCode(storefront)}/stations", mapOf("filter[identity]" to "personal"),
    ).data.map(Resource::toStation)

    suspend fun recentRadioStations(limit: Int = 10) = request(
        "/v1/me/recent/radio-stations", mapOf("limit" to (if (limit <= 0) 10 else limit).toString()),
    ).data.filter { it.type.isEmpty() || it.type == "stations" }.map(Resource::toStation)
}
