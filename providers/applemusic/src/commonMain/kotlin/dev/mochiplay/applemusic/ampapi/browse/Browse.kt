package dev.mochiplay.applemusic.ampapi.browse

import dev.mochiplay.applemusic.ampapi.*
import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

class BrowseClient(val client: AmpClient) {
    internal suspend fun fetch(path: String, query: Map<String, String> = emptyMap(), personal: Boolean = false): Document {
        require(path.isNotBlank())
        if (personal) require(client.mediaUserToken.isNotBlank()) { "Apple Music authorization required" }
        return Document(client.doJson(path, query, allowAnonymousFallback = !personal && client.mediaUserToken.isNotBlank()))
    }
}

internal fun Document.first(path: String): Resource = data.firstOrNull()
    ?: throw AmHttpException(404, path.substringBefore('?'), "Apple Music resource not found")

// Optional annotations and linked pages must never suppress cancellation of the parent request.
internal suspend fun <T> optional(block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal fun mapped(language: String) = mutableMapOf("platform" to "web", "format[resources]" to "map").apply {
    if (language.isNotBlank()) put("l", language)
}

typealias BrowseItem = Item
typealias BrowsePage = Page

enum class ShelfStyle { HERO, PORTRAIT, SQUARE, GRID, CIRCLE, BRICK, TRACKS, LIST, LIVE, LINKS, TEXT, FEATURED }
enum class ItemKind { SONG, ALBUM, PLAYLIST, ARTIST, VIDEO, STATION, LINK, CURATOR, FOLDER }
enum class StoreTargetKind { GROUPING, ROOM, MULTIROOM, CHARTS, CHART, CURATOR, ARTIST_VIEW, LABEL, RESOURCE_VIEW, RECOMMENDATION, LIBRARY_ARTIST, LIBRARY_FOLDER }

data class StoreTarget(
    val kind: StoreTargetKind, val id: String = "", val genreId: String = "",
    val resourceType: String = "", val view: String = "", val path: String = "",
)

private val restLink = Regex("/(room|multi-room|curator|apple-curator|grouping)/(?:[^/?#]+/)?([0-9]+)")

fun parseStoreLink(rawUrl: String): StoreTarget? {
    val url = rawUrl.trim().substringBefore('#')
    val path = url.substringBefore('?')
    val q = runCatching { queryOf(url) }.getOrNull() ?: return null
    val id = q["id"].orEmpty()
    val fc = q["fcId"].orEmpty()
    when {
        path.endsWith("/viewGrouping") && id.isNotEmpty() -> return StoreTarget(StoreTargetKind.GROUPING, id)
        path.endsWith("/viewRoom") && fc.isNotEmpty() -> return StoreTarget(StoreTargetKind.ROOM, fc)
        path.endsWith("/viewTop") -> return StoreTarget(StoreTargetKind.CHARTS, genreId = q["genreId"].orEmpty().trim().takeUnless { it == "34" }.orEmpty())
        path.endsWith("/viewCurator") && id.isNotEmpty() -> return StoreTarget(StoreTargetKind.CURATOR, id)
        fc.isNotEmpty() -> return StoreTarget(StoreTargetKind.MULTIROOM, fc)
    }
    val (name, number) = restLink.find(path)?.destructured ?: return null
    val kind = when (name) {
        "multi-room" -> StoreTargetKind.MULTIROOM
        "room" -> StoreTargetKind.ROOM
        "grouping" -> StoreTargetKind.GROUPING
        else -> StoreTargetKind.CURATOR
    }
    return StoreTarget(kind, number)
}

data class Item(
    val kind: ItemKind, val id: String = "", val resource: Resource? = null,
    val catalogId: String = "", val libraryId: String = "", val title: String = "", val subtitle: String = "",
    val note: String = "", val badge: String = "", val artists: String = "", val artistId: String = "",
    val albumId: String = "", val albumName: String = "", val imageUrl: String = "", val wideUrl: String = "",
    val tallUrl: String = "", val videoUrl: String = "", val tallVideoUrl: String = "", val colors: ArtworkColors? = null,
    val url: String = "", val target: StoreTarget? = null, val audioTraits: List<String> = emptyList(),
    val enhancedHls: String = "", val extendedAssetUrlsKnown: Boolean = false, val popular: Boolean = false,
    val inLibrary: Boolean = false, val inFavorites: Boolean = false, val isLive: Boolean = false,
    val explicit: Boolean = resource?.attributes?.str("contentRating") == "explicit",
    val uploaded: Boolean = resource?.isUploadedLibrarySong == true,
) {
    private val attrs get() = resource?.attributes ?: emptyObject
    val rawType get() = resource?.type.orEmpty()
    val added get() = attrs.str("dateAdded")
    val durationMs get() = resource?.durationInMillis ?: 0L
    val trackNumber get() = attrs.str("trackNumber").toIntOrNull() ?: 0
    val discNumber get() = attrs.str("discNumber").toIntOrNull() ?: 0
    val trackCount get() = attrs.str("trackCount").toIntOrNull() ?: 0
    val releaseDate get() = attrs.str("releaseDate")
    val genre get() = attrs.strings("genreNames").firstOrNull { it.isNotBlank() && it != "Music" }.orEmpty()

}

data class Section(
    val id: String = "", val title: String = "", val style: ShelfStyle, val items: List<Item> = emptyList(),
    val subtitle: String = "", val kicker: String = "", val seed: Item? = null, val moreTarget: StoreTarget? = null,
    val moreUrl: String = "", val next: String = "",
)

data class Page(
    val title: String = "", val sections: List<Section> = emptyList(), val subtitle: String = "",
    val description: String = "", val imageUrl: String = "", val wideUrl: String = "", val colors: ArtworkColors? = null,
    val next: String = "", val total: Int = 0,
)

internal fun JsonObject.display(key: String) = str(key).ifBlank { obj(key).str("stringForDisplay") }
internal fun String.plain() = replace(Regex("<br\\s*/?>|</p>"), "\n").replace(Regex("<[^>]*>"), "")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim()
internal fun JsonObject.longText() = str("standard").ifBlank { str("short") }.plain()
internal fun JsonObject.brief() = str("short").ifBlank { str("standard") }.plain()
internal fun JsonObject.palette() = ArtworkColors(str("bgColor"), str("textColor1"), str("textColor2"), str("textColor3"), str("textColor4"))
internal fun JsonObject.art(vararg keys: String) = keys.firstNotNullOfOrNull { obj("editorialArtwork").obj(it).takeIf { art -> art.str("url").isNotBlank() } }
internal fun JsonObject.motion(vararg keys: String) = keys.firstNotNullOfOrNull { obj("editorialVideo").obj(it).takeIf { clip -> clip.str("video").isNotBlank() } } ?: emptyObject
internal fun Resource.related(key: String) = relationship(key).data
internal fun Resource.firstId(key: String) = related(key).firstOrNull()?.id.orEmpty()
private val artistPath = Regex("/artist/(?:[^/]+/)?([0-9]+)")
private val albumPath = Regex("/album/[^/]+/([0-9]+)")

fun Resource.browseItem(): Item? {
    val a = attributes
    val play = a.obj("playParams")
    val base = Item(ItemKind.LINK, id, this, title = name, imageUrl = artworkUrl, colors = artworkColors, url = url,
        inLibrary = type.startsWith("library-") || inLibrary, inFavorites = a.str("inFavorites").toBoolean(),
        note = a.obj("plainEditorialNotes").brief(), badge = raw.obj("meta").display("reason"), audioTraits = a.strings("audioTraits"))
    fun artistId() = firstId("artists").ifBlank { artistPath.find(a.str("artistUrl"))?.groupValues?.get(1).orEmpty() }
    val tall = a.motion("motionTallVideo3x4")
    val tallStill = tall.obj("previewFrame").str("url")
    fun tallArt() = a.art("superHeroTall", "staticDetailTall")?.str("url") ?: tallStill
    fun brick() = a.art("subscriptionCover", "superHeroWide", "subscriptionHero", "storeFlowcase", "bannerUber")
    return when (type) {
        "albums", "library-albums" -> {
            val catalog = firstId("catalog").takeIf { type == "library-albums" && isCatalogId(it) } ?: play.str("catalogId")
            base.copy(kind = ItemKind.ALBUM, catalogId = catalog, id = catalog.takeIf { type == "albums" && it.isNotBlank() } ?: id,
                subtitle = artistName, artistId = artistId(), videoUrl = motionArtwork.square, tallVideoUrl = tall.str("video"), tallUrl = tallStill)
        }
        "playlists", "library-playlists" -> base.copy(kind = ItemKind.PLAYLIST, subtitle = a.str("curatorName"), artists = a.str("artistNames"),
            catalogId = play.str("catalogId").ifBlank { play.str("globalId") }.ifBlank { firstId("catalog").takeIf { it.startsWith("pl.") }.orEmpty() },
            videoUrl = motionArtwork.square, tallVideoUrl = tall.str("video"), tallUrl = tallArt())
        "artists" -> {
            val art = a.art("centeredFullscreenBackground")
            val clip = a.motion("motionArtistWide16x9", "motionArtistFullscreen16x9")
            base.copy(kind = ItemKind.ARTIST, wideUrl = art?.str("url") ?: clip.obj("previewFrame").str("url"),
                colors = art?.palette() ?: artworkColors, videoUrl = clip.str("video"))
        }
        "library-artists" -> {
            val catalog = related("catalog").firstOrNull()
            base.copy(kind = ItemKind.ARTIST, target = StoreTarget(StoreTargetKind.LIBRARY_ARTIST, id),
                catalogId = catalog?.id.orEmpty(), imageUrl = artworkUrl.ifBlank { catalog?.artworkUrl.orEmpty() })
        }
        "songs", "library-songs", "music-videos", "library-music-videos" -> {
            val cat = if (type == "library-songs") related("catalog").firstOrNull()?.attributes ?: emptyObject else emptyObject
            val resolved = play.str("catalogId").ifBlank { catalogId.takeIf(::isCatalogId) ?: id }
            base.copy(kind = if (isMusicVideo) ItemKind.VIDEO else ItemKind.SONG, id = resolved,
                libraryId = id.takeIf { type == "library-songs" }.orEmpty(), catalogId = resolved.takeIf(::isCatalogId).orEmpty(),
                subtitle = artistName, artistId = artistId(), albumName = albumName, wideUrl = if (isMusicVideo) artworkUrl else "",
                albumId = firstId("albums").ifBlank { albumPath.find(url)?.groupValues?.get(1).orEmpty() },
                audioTraits = base.audioTraits.ifEmpty { cat.strings("audioTraits") },
                extendedAssetUrlsKnown = a["extendedAssetUrls"] is JsonObject || cat["extendedAssetUrls"] is JsonObject,
                enhancedHls = extendedAssetUrls.str("enhancedHls").ifBlank { cat.obj("extendedAssetUrls").str("enhancedHls") })
        }
        "stations" -> {
            val live = a.str("isLive").toBoolean() || a.str("kind") == "streaming"
            val art = a.art("bannerUber", "subscriptionHero", "superHeroWide", "storeFlowcase", "backgroundStatic1x1")
            val notes = a.obj("editorialNotes")
            base.copy(kind = ItemKind.STATION, isLive = live, subtitle = notes.str("tagline").ifBlank { a.str("showHostName") }
                .ifBlank { related("radio-show").firstOrNull()?.name.orEmpty() }.ifBlank { if (live) notes.brief() else "" },
                wideUrl = art?.str("url").orEmpty(), colors = artworkColors.takeIf { it.bgColor.isNotBlank() } ?: art?.palette(),
                tallUrl = tallArt(), tallVideoUrl = tall.str("video"))
        }
        "apple-curators", "curators" -> base.copy(kind = ItemKind.CURATOR, target = StoreTarget(StoreTargetKind.CURATOR, id),
            subtitle = a.str("showHostName"), wideUrl = brick()?.str("url").orEmpty())
        "editorial-items" -> {
            val link = a.obj("link").str("url").ifBlank { url }
            val art = brick()
            val wide = art?.str("url").orEmpty()
            base.copy(title = name.ifBlank { a.obj("editorialNotes").str("name") }, url = link, target = parseStoreLink(link) ?: parseStoreLink(url),
                wideUrl = wide, colors = art?.palette() ?: artworkColors, imageUrl = artworkUrl.ifBlank { wide }, tallUrl = tallArt(), tallVideoUrl = tall.str("video"))
        }
        "library-playlist-folders" -> base.copy(kind = ItemKind.FOLDER, target = StoreTarget(StoreTargetKind.LIBRARY_FOLDER, id))
        else -> null
    }
}

internal fun List<Resource>.items() = mapNotNull(Resource::browseItem)
internal fun List<Item>.shelf(): ShelfStyle {
    val kind = firstOrNull()?.kind
    if (any { it.kind != kind }) return ShelfStyle.SQUARE
    return when (kind) {
        ItemKind.SONG -> ShelfStyle.TRACKS
        ItemKind.VIDEO, ItemKind.LINK, ItemKind.CURATOR -> ShelfStyle.BRICK
        ItemKind.ARTIST -> ShelfStyle.CIRCLE
        else -> ShelfStyle.SQUARE
    }
}
internal fun List<Item>.grid() = if (shelf() == ShelfStyle.TRACKS) ShelfStyle.LIST else ShelfStyle.GRID
internal fun ResourcePage.gridPage(id: String = "", title: String = ""): Page {
    val items = data.items()
    return Page(title, listOf(Section(id, title, items.grid(), items, next = next.trim())), next = next.trim(), total = total ?: 0)
}
