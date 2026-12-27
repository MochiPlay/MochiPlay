package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*

private val songParams = mapOf("include" to "albums,artists", "extend" to "extendedAssetUrls")
private val videoParams = mapOf("include" to "albums,artists")
private fun AmpClient.albumParams(batch: Boolean = false) = buildMap {
    put("include", if (batch) "tracks,artists" else "tracks,artists,record-labels")
    put("include[songs]", "artists")
    put("extend", "artistUrl")
    put("extend[songs]", "extendedAssetUrls")
    if (config.includeMusicVideos) put("include[music-videos]", "artists")
}

private fun catalog(sf: String, kind: String) = "/v1/catalog/${storefrontCode(sf)}/${segment(kind)}"
private suspend fun AmpClient.one(sf: String, kind: String, id: String, params: Map<String, String> = emptyMap()): Resource {
    val path = catalog(sf, kind) + "/" + segment(id)
    val token = if (kind == "playlists") mediaUserToken else ""
    return Document(doJson(path, params, userToken = token, allowAnonymousFallback = true)).data.firstOrNull()
        ?: throw AmHttpException(404, path, "Missing Apple Music $kind resource")
}

private suspend fun AmpClient.batch(
    sf: String, kind: String, ids: List<String>, size: Int, params: Map<String, String>, skipMissing: Boolean = false,
): List<Resource> {
    val unique = ids.map(String::trim).filter(String::isNotEmpty).distinct()
    val byId = mutableMapOf<String, Resource>()
    for (chunk in unique.chunked(size)) {
        val query = params + ("ids" to chunk.joinToString(","))
        val doc = try { Document(doJson(catalog(sf, kind), query, userToken = "")) }
        catch (e: AmHttpException) { if (skipMissing && e.statusCode == 404) continue else throw e }
        for (r in doc.data) if (r.type.isEmpty() || r.type == kind) byId[r.id] = r
    }
    return unique.mapNotNull(byId::get)
}

private suspend fun AmpClient.expand(first: ResourcePage, defaults: Map<String, String>, token: String = ""): List<Resource> {
    val items = first.data.toMutableList()
    val seen = mutableSetOf<String>()
    var next = first.next
    while (next.isNotBlank()) {
        val url = continueNextUrl(next, defaults)
        if (!seen.add(url)) throw ErrRepeatedPage(url)
        val doc = Document(doJson(url, userToken = token, allowAnonymousFallback = true))
        items.addAll(doc.data)
        next = doc.next
    }
    return items
}

data class CatalogCollection(val resource: Resource, val tracks: List<Resource>) {
    val discCount: Int = tracks.maxOfOrNull { it.discNumber } ?: 0
    private val discTracks = tracks.groupingBy { it.discNumber }.eachCount()
    fun discTrackCount(disc: Int): Int = discTracks[disc] ?: 0
}

private fun AmpClient.tracks(items: List<Resource>) = items.filter {
    it.type.isEmpty() || it.type.removePrefix("library-") == "songs" || (config.includeMusicVideos && it.isMusicVideo)
}

private suspend fun AmpClient.collection(resource: Resource, album: Boolean): CatalogCollection {
    val defaults = if (album) mapOf("include" to "artists", "extend" to "extendedAssetUrls") else mapOf("include" to "artists")
    val tracks = tracks(expand(resource.relationship("tracks"), defaults, if (album) "" else mediaUserToken))
    return CatalogCollection(resource, tracks)
}

suspend fun AmpClient.songMetadata(id: String, storefront: String = this.storefront): Resource = one(storefront, "songs", id, songParams)

suspend fun AmpClient.song(id: String, storefront: String = this.storefront): Resource {
    val song = songMetadata(id, storefront)
    if (song.albumId.isBlank()) return song
    val album = try { album(song.albumId, storefront) }
    catch (e: CancellationException) { throw e } catch (_: Exception) { return song }
    if (album.tracks.isEmpty()) return song
    val attributes = JsonObject(song.attributes + mapOf(
        "trackCount" to JsonPrimitive(album.tracks.size), "discCount" to JsonPrimitive(album.discCount),
        "discTrackCount" to JsonPrimitive(album.discTrackCount(song.discNumber)),
        "isCompilation" to JsonPrimitive(song.isCompilation || album.resource.isCompilation),
    ))
    return song.withAttributes(attributes)
}

suspend fun AmpClient.songsBatch(ids: List<String>, storefront: String = this.storefront): List<Resource> =
    batch(storefront, "songs", ids, 300, songParams)

suspend fun AmpClient.songsMetadataBatch(ids: List<String>, storefront: String = this.storefront): List<Resource> =
    batch(storefront, "songs", ids, 100, emptyMap(), skipMissing = true)

suspend fun AmpClient.musicVideo(id: String, storefront: String = this.storefront): Resource = one(storefront, "music-videos", id, videoParams)
suspend fun AmpClient.musicVideosBatch(ids: List<String>, storefront: String = this.storefront): List<Resource> =
    batch(storefront, "music-videos", ids, 300, videoParams)

suspend fun AmpClient.album(id: String, storefront: String = this.storefront): CatalogCollection =
    collection(one(storefront, "albums", id, albumParams()), true)

suspend fun AmpClient.albumsBatch(ids: List<String>, storefront: String = this.storefront): Map<String, CatalogCollection> =
    batch(storefront, "albums", ids, 12, albumParams(true)).associate { it.id to collection(it, true) }

suspend fun AmpClient.playlistSummary(id: String, storefront: String = this.storefront): Resource = one(storefront, "playlists", id)
suspend fun AmpClient.playlist(id: String, storefront: String = this.storefront): CatalogCollection {
    val params = buildMap {
        put("include[songs]", "artists")
        if (config.includeMusicVideos) put("include[music-videos]", "artists")
    }
    return collection(one(storefront, "playlists", id, params), false)
}

suspend fun AmpClient.artist(id: String, storefront: String = this.storefront): Resource = one(storefront, "artists", id)
suspend fun AmpClient.artistAlbums(id: String, storefront: String = this.storefront): List<Resource> =
    expand(one(storefront, "artists", id, mapOf("include" to "albums")).relationship("albums"), emptyMap()).distinctBy { it.id }

suspend fun AmpClient.artistAlbumsPage(id: String, offset: Int = 0, limit: Int = 25, storefront: String = this.storefront): ResourcePage {
    val query = buildMap {
        put("limit", (if (limit > 0) limit else 25).toString())
        if (offset > 0) put("offset", offset.toString())
    }
    val doc = Document(doJson(catalog(storefront, "artists") + "/${segment(id)}/albums", query, userToken = ""))
    return doc.page(doc.raw)
}

suspend fun AmpClient.artistMusicVideos(id: String, storefront: String = this.storefront): List<Resource> {
    val query = mapOf("limit" to "100", "include" to "artists")
    val doc = Document(doJson(catalog(storefront, "artists") + "/${segment(id)}/music-videos", query, userToken = ""))
    return expand(doc.page(doc.raw), query).distinctBy { it.id }
}

data class ArtistDiscography(val artist: Resource, val sections: Map<String, List<Resource>>, val musicVideos: List<Resource>) {
    fun albumsFor(include: String = "all"): List<Resource> = if (include.isNotEmpty() && include != "all") sections[include].orEmpty()
        else sections.filterKeys { it != "appears_on" }.values.flatten().distinctBy { it.id }.sortedByDescending { it.attributes.str("releaseDate") }
}

private val artistViews = mapOf("full-albums" to "albums", "singles" to "singles", "live-albums" to "live",
    "compilation-albums" to "compilations", "appears-on-albums" to "appears_on")

suspend fun AmpClient.artistDiscography(id: String, views: List<String> = emptyList(), storefront: String = this.storefront): ArtistDiscography = coroutineScope {
    val names = views.ifEmpty { artistViews.keys.toList() }.distinct()
    val artist = one(storefront, "artists", id, mapOf("views" to names.joinToString(",")))
    val videos = async { if (config.includeMusicVideos) artistMusicVideos(id, storefront) else emptyList() }
    val sections = names.map { name -> async {
        (artistViews[name] ?: name) to expand(artist.view(name), mapOf("limit" to "100")).distinctBy { it.id }
    } }.awaitAll().toMap().filterValues { it.isNotEmpty() }
    ArtistDiscography(artist, sections, videos.await())
}

suspend fun AmpClient.station(id: String, storefront: String = this.storefront): Resource = one(storefront, "stations", id)
suspend fun AmpClient.stationNextTracks(id: String, limit: Int = 10): List<Resource> {
    val params = buildMap {
        put("limit", (if (limit > 0) limit else 10).toString())
        put("include[songs]", "artists,albums")
        if (config.includeMusicVideos) put("include[music-videos]", "artists,albums")
    }
    return tracks(Document(doJson("/v1/me/stations/next-tracks/${segment(id)}", params, method = "POST")).data)
}

suspend fun AmpClient.motionArtwork(id: String, storefront: String = this.storefront) =
    one(storefront, "albums", id, mapOf("extend" to "editorialVideo")).motionArtwork
suspend fun AmpClient.playlistMotionArtwork(id: String, storefront: String = this.storefront) =
    one(storefront, "playlists", id, mapOf("extend" to "editorialVideo")).motionArtwork

suspend fun AmpClient.motionArtworkBatch(kind: String, ids: List<String>, storefront: String = this.storefront): Map<String, MotionArtwork> {
    val type = kind.trim().lowercase().removeSuffix("s") + "s"
    if (type !in setOf("songs", "albums", "playlists")) return emptyMap()
    val valid = ids.map(String::trim).filter { if (type == "playlists") it.startsWith("pl.") else isCatalogId(it) }
    val songs = type == "songs"
    val query = if (songs) mapOf("include" to "albums", "fields[songs]" to "name", "extend[albums]" to "editorialVideo", "fields[albums]" to "editorialVideo")
        else mapOf("extend" to "editorialVideo", "fields[$type]" to "editorialVideo")
    val data = batch(storefront, type, valid, if (songs) 300 else 100, query + ("format[resources]" to "map"), true)
    return buildMap {
        for (item in data) {
            val target = if (songs) item.relationship("albums").data.firstOrNull() ?: continue else item
            val artwork = target.motionArtwork
            if (artwork.square.isNotBlank() || artwork.tall.isNotBlank()) put(item.id, artwork)
        }
    }
}

suspend fun AmpClient.fetchCover(artworkUrls: List<String>, format: String = "jpg", size: String = ""): ByteArray {
    val sizes = listOf(size, "5000x5000", "3000x3000", "1400x1400", "600x600", "300x300").filter(String::isNotBlank)
    val headers = mapOf("Referer" to "https://music.apple.com/", "User-Agent" to "MochiPlay/1.0")
    val options = currentRequestOptions().copy(includeCookies = false, sign = false, followRedirects = false)
    var failure: Exception? = null
    for (template in artworkUrls.filter(String::isNotBlank)) {
        for (url in sizes.map { formatArtworkUrl(template, format, it) }.distinct()) {
            try {
                require(url.startsWith("https://")) { "HTTPS artwork required" }
                UrlValidator.validate(url, allowedHosts = setOf("*.mzstatic.com", "*.apple.com"))
                val response = config.http.executeStream(AmRequest(url = url, headers = headers, options = options))
                try {
                    if (!response.isSuccessful) throw MediaHttp.failure(response)
                    val content = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { response.boundedBody() }
                    if (content.isNotEmpty()) return content
                } finally { response.close() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { failure = e }
        }
    }
    throw failure ?: NoSuchElementException("No artwork available")
}
