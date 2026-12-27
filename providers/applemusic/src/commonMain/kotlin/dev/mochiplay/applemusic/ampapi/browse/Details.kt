package dev.mochiplay.applemusic.ampapi.browse

import dev.mochiplay.applemusic.ampapi.*
import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject

data class DetailOptions(val language: String = "")

data class RichAlbumPage(
    val album: Item, val tracks: List<Item>, val sections: List<Section> = emptyList(),
    val recordLabel: String = "", val recordLabelId: String = "", val copyright: String = "",
    val releaseDate: String = album.releaseDate, val genre: String = album.genre,
    val notes: String = "", val tagline: String = "", val trackCount: Int = album.trackCount,
    val isSingle: Boolean = false, val audioTraits: List<String> = album.audioTraits, val completeAlbumId: String = "",
)

data class RichArtistPage(
    val artist: Item, val bio: String, val bornOrFormed: String, val origin: String, val isGroup: Boolean,
    val topSongs: List<Item>, val albums: List<Item>, val sections: List<Section>,
)

data class RichPlaylistPage(
    val playlist: Item, val curatorName: String, val curatorId: String, val description: String,
    val versionHash: String, val canEdit: Boolean, val tracks: List<Item>, val sections: List<Section>,
) {
    val trackCount get() = tracks.size
}

private val albumViews = mapOf(
    "more-by-artist" to ShelfStyle.SQUARE, "other-versions" to ShelfStyle.SQUARE, "appears-on" to ShelfStyle.SQUARE,
    "related-videos" to ShelfStyle.BRICK, "you-might-also-like" to ShelfStyle.SQUARE,
    "audio-extras" to ShelfStyle.SQUARE, "video-extras" to ShelfStyle.BRICK,
)
private val labelViews = mapOf("top-releases" to ShelfStyle.SQUARE, "latest-releases" to ShelfStyle.SQUARE)
private val playlistViews = mapOf("featured-artists" to ShelfStyle.CIRCLE, "more-by-curator" to ShelfStyle.SQUARE)

private fun Resource.viewTitle(name: String) = raw.obj("views").obj(name).obj("attributes").display("title")

private fun Resource.sections(views: Map<String, ShelfStyle>) = views.mapNotNull { (key, style) ->
    val page = view(key)
    val items = page.data.items()
    if (items.isEmpty()) return@mapNotNull null
    val more = if (page.next.isBlank()) null else StoreTarget(StoreTargetKind.RESOURCE_VIEW, id, resourceType = type, view = key)
    Section(key, viewTitle(key), if (items.shelf() == ShelfStyle.TRACKS) ShelfStyle.TRACKS else style, items, next = page.next.trim(), moreTarget = more)
}

private suspend fun BrowseClient.detail(path: String, type: String, params: Map<String, String>): Item = coroutineScope {
    val personal = async {
        if (client.mediaUserToken.isBlank()) null else optional {
            val fields = mapOf("relate" to "library", "fields[$type]" to "inFavorites,inLibrary")
            fetch(path, fields, personal = true).data.firstOrNull()
        }
    }
    val item = requireNotNull(fetch(path, params).first(path).browseItem()) { "Expected $type" }
    val flags = personal.await() ?: return@coroutineScope item
    item.copy(inLibrary = item.inLibrary || flags.inLibrary || flags.related("library").isNotEmpty(),
        inFavorites = item.inFavorites || flags.attributes.str("inFavorites").toBoolean())
}

private suspend fun BrowseClient.allTracks(path: String, personal: Boolean, maxItems: Int): List<Resource> {
    val params = mapOf("limit" to if (personal) "100" else "300")
    val seen = mutableSetOf<String>()
    val result = mutableListOf<Resource>()
    var next = "$path/tracks"
    while (next.isNotBlank() && result.size < maxItems) {
        val url = continueNextUrl(next, params)
        if (!seen.add(url)) throw ErrRepeatedPage(url)
        val doc = fetch(url, personal = personal)
        result.addAll(doc.data.take(maxItems - result.size))
        next = doc.next.trim()
    }
    return result
}

private fun List<Resource>.songs() = items().filter { it.kind == ItemKind.SONG }
private fun songFields(personal: Boolean) = if (personal) "extendedAssetUrls,inLibrary" else "extendedAssetUrls"

private fun DetailOptions.albumParams(personal: Boolean) = mapped(language) + mapOf(
    "extend" to "editorialArtwork,editorialVideo,extendedAssetUrls", "art[url]" to "f", "include" to "tracks,artists,record-labels",
    "meta[albums:tracks]" to "popularity", "include[songs]" to "artists,composers", "include[music-videos]" to "artists",
    "fields[artists]" to "name,url", "fields[record-labels]" to "name,url", "views" to albumViews.keys.joinToString(","),
    "extend[songs]" to songFields(personal),
)

private fun Resource.popularity() = raw.obj("meta").str("popularity").toDoubleOrNull() ?: 0.0

private fun Item.albumPage(): RichAlbumPage {
    val res = requireNotNull(resource)
    val a = res.attributes
    val label = res.related("record-labels").firstOrNull()
    val refs = res.related("tracks")
    val threshold = maxOf(0.7, (refs.maxOfOrNull { it.popularity() } ?: 0.0) * 0.85)
    val tracks = refs.songs().map { it.copy(popular = (it.resource?.popularity() ?: 0.0) >= threshold) }
    val notes = a.obj("editorialNotes")
    return RichAlbumPage(this, tracks, res.sections(albumViews), label?.name.orEmpty().ifBlank { a.str("recordLabel") },
        label?.id.orEmpty(), a.str("copyright"), notes = notes.longText().ifBlank { a.obj("plainEditorialNotes").longText() },
        tagline = notes.str("tagline"), isSingle = a.str("isSingle").toBoolean())
}

suspend fun BrowseClient.richAlbum(id: String, options: DetailOptions = DetailOptions(), storefront: String = client.storefront): RichAlbumPage {
    val sf = storefrontCode(storefront)
    val key = id.trim()
    if (!isLibraryAlbumId(key)) {
        val path = "/v1/catalog/$sf/albums/${segment(key)}"
        return detail(path, "albums", options.albumParams(client.mediaUserToken.isNotBlank())).albumPage()
    }
    val path = "/v1/me/library/albums/${segment(key)}"
    val lib = fetch(path, mapOf("include" to "catalog,tracks"), personal = true).first(path)
    return coroutineScope {
        val catalog = async { optional { resolveAlbum(lib, sf, options) } }
        val refs = allTracks(path, personal = true, maxItems = 1000)
        val tracks = refs.songs()
        val item = requireNotNull(lib.browseItem()).copy(id = key, inLibrary = true, uploaded = tracks.any { it.uploaded })
        val whole = catalog.await() ?: return@coroutineScope RichAlbumPage(item, tracks)
        val other = whole.album
        val catalogId = requireNotNull(other.resource).id
        val enriched = item.copy(catalogId = catalogId, imageUrl = item.imageUrl.ifBlank { other.imageUrl },
            colors = item.colors?.takeIf { it.bgColor.isNotBlank() } ?: other.colors, explicit = item.explicit || other.explicit,
            videoUrl = item.videoUrl.ifBlank { other.videoUrl }, url = item.url.ifBlank { other.url }, artistId = item.artistId.ifBlank { other.artistId })
        whole.copy(album = enriched, tracks = tracks, trackCount = item.trackCount, releaseDate = item.releaseDate.ifBlank { whole.releaseDate },
            genre = item.genre.ifBlank { whole.genre }, completeAlbumId = if (whole.trackCount > refs.size) catalogId else "")
    }
}

private suspend fun BrowseClient.resolveAlbum(lib: Resource, sf: String, options: DetailOptions): RichAlbumPage? {
    var id = lib.firstId("catalog")
    if (!isCatalogId(id)) {
        val song = lib.related("tracks").firstNotNullOfOrNull { it.catalogId.takeIf(::isCatalogId) } ?: return null
        val res = fetch("/v1/catalog/$sf/songs/$song", mapOf("include" to "albums")).data.firstOrNull() ?: return null
        id = res.browseItem()?.albumId.orEmpty()
    }
    if (!isCatalogId(id)) return null
    return fetch("/v1/catalog/$sf/albums/$id", options.albumParams(false)).data.firstOrNull()?.browseItem()?.albumPage()
}

fun matchArtistByName(resources: List<Resource>, name: String): Resource? = resources.firstOrNull { it.name == name }
    ?: resources.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: resources.firstOrNull()

private val markerViews = mapOf(
    "TopSongs" to "top-songs", "Albums" to "full-albums", "ArtistSingles" to "singles", "LiveAlbums" to "live-albums",
    "CompilationAlbums" to "compilation-albums", "AppearsOn" to "appears-on-albums", "Essentials" to "featured-albums",
    "ArtistPlaylists" to "playlists", "MusicVideos" to "top-music-videos", "SimilarArtists" to "similar-artists",
    "MoreToHear" to "more-to-hear", "MoreToSee" to "more-to-see",
)

suspend fun BrowseClient.richArtist(id: String, options: DetailOptions = DetailOptions(), storefront: String = client.storefront): RichArtistPage {
    val path = "/v1/catalog/${storefrontCode(storefront)}/artists/${segment(id.trim())}"
    val params = mapped(options.language) + mapOf(
        "views" to "canvas,top-songs", "art[url]" to "c,f", "include" to "default-playable-content",
        "extend" to "artistBio,bornOrFormed,editorialArtwork,editorialVideo,extendedAssetUrls,hasBiographyContent,isGroup,keyColor,origin,plainEditorialNotes",
        "include[canvas-shelves]" to "contents,children", "include[songs]" to "albums", "extend[canvas-shelves-header]" to "badge",
        "filter[canvas-shelves-collection:contents{type}]" to "albums,apple-curators,artists,music-movies,music-videos,playlists,songs,stations,uploaded-videos",
        "limit[canvas-shelves-collection:contents]" to "12", "limit[canvas-shelves-collection:contents{displayStyle}]" to "artist-featured-track-lockup:24",
        "relate[canvas-shelves-collection]" to "see-all", "omit[resource]" to "autos",
    )
    val artist = detail(path, "artists", params)
    val res = requireNotNull(artist.resource)
    val a = res.attributes
    var top = res.view("top-songs").data
    val canvas = res.view("canvas").data.leaves { it.type == "canvas-shelves-group" || it.related("children").isNotEmpty() }
    val sections = canvas.mapNotNull { node ->
        val attrs = node.attributes
        val style = when (attrs.obj("display").str("style")) {
            "artist-featured-content" -> ShelfStyle.FEATURED
            "artist-featured-track-lockup" -> ShelfStyle.TRACKS
            "square-lockup", "square-lockup-medium", "square-lockup-large", "adaptive-horizontal-square-lockup-medium", "horizontal-lockup" -> ShelfStyle.SQUARE
            "brick-lockup", "brick-lockup-large" -> ShelfStyle.BRICK
            "circle-lockup" -> ShelfStyle.CIRCLE
            else -> return@mapNotNull null
        }
        val refs = node.related("contents")
        if (top.isEmpty() && attrs.str("kind") == "TOP_SONGS") top = refs
        val items = refs.items()
        if (items.isEmpty()) return@mapNotNull null
        val more = markerViews[node.id.substringAfter(".marker.", "")]?.let { StoreTarget(StoreTargetKind.ARTIST_VIEW, res.id, view = it) }
        val layout = if (style == ShelfStyle.SQUARE && items.shelf() == ShelfStyle.TRACKS) ShelfStyle.TRACKS else style
        Section(node.id, attrs.display("title"), layout, items, moreTarget = more)
    }
    val albums = sections.filterNot { it.style == ShelfStyle.FEATURED }.flatMap { it.items }.filter { it.kind == ItemKind.ALBUM }
    return RichArtistPage(artist, a.str("artistBio").plain().ifBlank { a.obj("plainEditorialNotes").longText() },
        a.str("bornOrFormed"), a.str("origin"), a.str("isGroup").toBoolean(), top.songs(), albums, sections)
}

suspend fun BrowseClient.artistView(artistId: String, view: String, next: String = "", options: DetailOptions = DetailOptions(), storefront: String = client.storefront): Page {
    val params = mapped(options.language) + mapOf(
        "include[songs]" to "artists,composers", "include[albums]" to "artists,composers", "include[music-videos]" to "artists,composers",
        "extend[songs]" to "extendedAssetUrls", "limit" to "20", "with" to "attributes", "art[url]" to "f",
    )
    val sf = storefrontCode(storefront)
    val doc = if (next.isNotBlank()) fetch(continueNextUrl(next, params)) else fetch("/v1/catalog/$sf/artists/${segment(artistId)}/view/${segment(view)}", params)
    return doc.page(doc.raw).gridPage(view, doc.raw.obj("attributes").display("title"))
}

suspend fun BrowseClient.recordLabel(id: String, options: DetailOptions = DetailOptions(), storefront: String = client.storefront): Page {
    val path = "/v1/catalog/${storefrontCode(storefront)}/record-labels/${segment(id.trim())}"
    val params = mapped(options.language) + mapOf("views" to labelViews.keys.joinToString(","), "extend" to "editorialArtwork", "art[url]" to "f")
    val label = fetch(path, params).first(path)
    val art = label.attributes.art("bannerUber")
    return Page(label.name, label.sections(labelViews), description = label.attributes.description(),
        imageUrl = if (art == null) label.artworkUrl else "", wideUrl = art?.str("url").orEmpty(), colors = art?.palette() ?: label.artworkColors)
}

suspend fun BrowseClient.resourceView(resourceType: String, id: String, view: String, next: String = "", options: DetailOptions = DetailOptions(), storefront: String = client.storefront): Page {
    val sf = storefrontCode(storefront)
    val params = mapped(options.language) + mapOf("art[url]" to "f", "include[albums]" to "artists", "include[songs]" to "artists",
        "extend[songs]" to "extendedAssetUrls", "fields[artists]" to "name,url")
    if (next.isNotBlank()) {
        val doc = fetch(continueNextUrl(next, params))
        return doc.page(doc.raw).gridPage(view)
    }
    require(view.isNotBlank())
    val path = "/v1/catalog/$sf/${segment(resourceType)}/${segment(id)}"
    val res = fetch(path, params + mapOf("views" to view, "limit[view.$view]" to "30")).first(path)
    if (res.raw.obj("views")[view] !is JsonObject) throw AmHttpException(404, path, "Apple Music view not found")
    return res.view(view).gridPage(view, res.viewTitle(view))
}

private fun DetailOptions.playlistParams(personal: Boolean) = mapped(language) + mapOf(
    "extend" to "editorialArtwork,editorialVideo,trackCount", "art[url]" to "f", "include" to "tracks,curator",
    "include[songs]" to "artists", "include[music-videos]" to "artists", "fields[artists]" to "name,artwork,url",
    "fields[curators]" to "name,url", "fields[apple-curators]" to "name,url", "limit[tracks]" to "300",
    "views" to playlistViews.keys.joinToString(","), "limit[view.more-by-curator]" to "15", "limit[view.featured-artists]" to "15",
    "omit[resource]" to "autos", "extend[songs]" to songFields(personal),
)

suspend fun BrowseClient.richPlaylist(id: String, options: DetailOptions = DetailOptions(), storefront: String = client.storefront): RichPlaylistPage {
    val key = id.trim()
    val library = isLibraryPlaylistId(key)
    val root = if (library) "/v1/me/library" else "/v1/catalog/${storefrontCode(storefront)}"
    val path = "$root/playlists/${segment(key)}"
    val item = if (library) requireNotNull(fetch(path, personal = true).first(path).browseItem())
        else detail(path, "playlists", options.playlistParams(client.mediaUserToken.isNotBlank()))
    val res = requireNotNull(item.resource)
    val rel = res.relationship("tracks")
    val tracks = if (!library && rel.next.isBlank()) rel.data.songs() else try {
        allTracks(path, library, 5000).songs()
    } catch (e: AmHttpException) {
        if (!library || e.statusCode != 404) throw e
        emptyList()
    }
    val a = res.attributes
    val curator = res.related("curator").firstOrNull()
    return RichPlaylistPage(item, a.str("curatorName").ifBlank { curator?.name.orEmpty() }, curator?.id.orEmpty(),
        a.description().ifBlank { a.obj("editorialNotes").brief() }, a.obj("playParams").str("versionHash"),
        library && a.str("canEdit").toBoolean(), tracks, res.sections(playlistViews))
}
