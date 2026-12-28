package dev.mochiplay.applemusic.ampapi.library

import dev.mochiplay.applemusic.ampapi.*
import kotlinx.serialization.json.*
import kotlin.time.Instant

class ErrMediaUserTokenRequired : IllegalStateException("Library requires a media user token")
class ErrUnstablePage : IllegalStateException("Library collection is incomplete or changed during pagination")
class ErrContainsUploadedTracks : IllegalStateException("Album contains uploaded tracks that cannot be restored")
class ErrCannotUnfavoriteEditablePlaylist : IllegalStateException("Use deletePlaylist explicitly for editable playlists")
class ErrPinLimitReached(cause: Throwable) : IllegalStateException("Library pin limit reached", cause)
class ErrTrackNotFound : IllegalStateException("None of the requested songs are in the playlist")
class ErrInvalidPosition : IllegalArgumentException("Audio track index out of range")
class ErrReplayUnavailable : IllegalStateException("No annual Replay summary available")

internal fun stable(condition: Boolean) { if (!condition) throw ErrUnstablePage() }
internal fun pageLimit(limit: Int) = limit.takeIf { it in 1..100 } ?: 100
internal fun List<String>.uniqueIds() = map { it.trim() }.filter(String::isNotEmpty).distinct()
internal fun JsonObject.intValue(key: String) = str(key).toIntOrNull() ?: 0
internal val Resource.isAudio get() = type == "songs" || type == "library-songs"

typealias LibraryItem = Item
typealias LibraryPage = Page

enum class Kind(val path: String) {
    ALBUMS("albums"), SONGS("songs"), PLAYLISTS("playlists"), ARTISTS("artists"), MUSIC_VIDEOS("music-videos")
}
val allKinds = listOf(Kind.ALBUMS, Kind.SONGS, Kind.PLAYLISTS, Kind.ARTISTS)
enum class PlaylistKind { FAVORITES, OWN, REPLAY, SHARED, EDITORIAL }

data class ItemsOptions(
    val sort: String = "", val newestFirst: Boolean = false, val favoritesOnly: Boolean = false,
    val offset: Int = 0, val limit: Int = 100, val language: String = "",
)

data class Item(
    val id: String, val type: String = "", val catalogId: String = "", val catalogUrl: String = "",
    val name: String = "", val artistName: String = "", val albumName: String = "", val artworkUrl: String = "",
    val artworkColors: ArtworkColors = ArtworkColors("", "", "", "", ""), val description: String = "",
    val genre: String = "", val releaseDate: String = "", val trackCount: Int = 0, val durationMs: Long = 0,
    val trackNumber: Int = 0, val discNumber: Int = 0, val dateAdded: String = "", val lastModified: String = "",
    val versionHash: String = "", val canEdit: Boolean = false, val canDelete: Boolean = false,
    val hasCatalog: Boolean = false, val uploaded: Boolean = false, val isVideo: Boolean = false,
    val positionUuid: String = "",
    val workCredits: Map<String, String> = emptyMap(),
)

data class Page(val items: List<Item> = emptyList(), val total: Int = 0, val next: String = "") {
    val hasMore get() = next.isNotBlank()
}

data class Song(
    val id: String, val catalogId: String = "", val name: String = "", val artistName: String = "",
    val libraryAlbumId: String = "", val albumName: String = "", val albumArtist: String = "",
    val genre: String = "", val releaseDate: String = "", val durationMs: Long = 0,
    val trackNumber: Int = 0, val discNumber: Int = 0, val artworkUrl: String = "", val uploaded: Boolean = false,
)

data class SongPage(val songs: List<Song>, val hasMore: Boolean)
data class AlbumDetail(val item: Item, val tracks: List<Item>)
data class PlaylistDetail(val item: Item, val tracks: List<Item>)
data class PersonalState(
    val inLibrary: Boolean = false, val inFavorites: Boolean = false, val libraryId: String = "", val libraryType: String = "",
)
data class Pin(val item: Item, val pinId: String, val positionUuid: String)
data class Folder(val id: String, val items: List<Item>, val total: Int, val next: String)
data class ArtistDetail(
    val id: String, val name: String, val catalogId: String, val artworkUrl: String, val albums: List<Item>, val next: String,
)
data class Station(
    val id: String, val name: String, val subtitle: String, val description: String, val artworkUrl: String,
    val wideUrl: String, val artworkColors: ArtworkColors, val isLive: Boolean, val format: String,
)
data class ContinuousResult(val stationId: String, val tracks: List<Resource>)
data class ReplaySummary(
    val id: String, val type: String, val href: String, val year: Int, val period: String,
    val topSongs: ResourcePage?, val topArtists: ResourcePage?, val topAlbums: ResourcePage?, val raw: JsonObject,
)

fun allowedSort(key: String) = key.trim().takeIf { it in setOf("name", "-name", "dateAdded", "-dateAdded") }
fun isFavoriteSongsPlaylist(item: Item) = !item.canDelete && !item.hasCatalog && item.catalogId.isEmpty()
fun classifyPlaylistKind(item: Item) = when {
    isFavoriteSongsPlaylist(item) -> PlaylistKind.FAVORITES
    item.canEdit -> PlaylistKind.OWN
    item.catalogId.startsWith("pl.rp-") -> PlaylistKind.REPLAY
    item.catalogId.startsWith("pl.u-") -> PlaylistKind.SHARED
    item.catalogId.startsWith("pl.") -> PlaylistKind.EDITORIAL
    else -> PlaylistKind.OWN
}

fun playlistOrderTime(dateAdded: String, lastModified: String): Long {
    for (raw in listOf(dateAdded, lastModified)) {
        val date = raw.trim()
        if ((date.take(4).toIntOrNull() ?: 0) <= 1970) continue
        try { return Instant.parse(date).epochSeconds } catch (_: IllegalArgumentException) { continue }
    }
    return 0L
}

fun catalogLink(storefront: String, kind: Kind, item: Item): String {
    if (item.catalogId.isBlank()) return ""
    val url = item.catalogUrl.substringBefore('?').substringBefore('#')
    if (url.startsWith("https://music.apple.com/", ignoreCase = true)) return url
    val sf = storefront.trim().lowercase()
    if (sf.length != 2 || sf.any { it !in 'a'..'z' }) return ""
    return "https://music.apple.com/$sf/${kind.path.removeSuffix("s")}/${segment(item.catalogId)}"
}

private fun Resource.genre() = attributes.strings("genreNames").firstOrNull { it.isNotBlank() && it != "Music" }.orEmpty()
private fun JsonObject.brief() = str("short").ifBlank { str("standard") }
private fun String.plainText() = replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("<[^>]*>"), "").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&nbsp;", " ").replace("&amp;", "&").trim()

fun itemFromResource(resource: Resource): Item = with(resource) {
    val a = attributes
    val play = a.obj("playParams")
    val catalog = relationship("catalog").data.firstOrNull()
    val catId = if (type == "library-songs") catalogId.takeIf(::isCatalogId).orEmpty() else {
        play.str("catalogId").ifBlank { play.str("globalId") }.ifBlank {
            play.str("reportingId").takeIf(::isCatalogId) ?: catalog?.id.orEmpty()
        }
    }
    val art = if (artworkUrl.isBlank() && catalog != null) catalog else this
    val description = when (val desc = a["description"]) {
        is JsonObject -> desc.str("standard").ifBlank { desc.str("short") }
        is JsonPrimitive -> desc.contentOrNull.orEmpty()
        else -> a.obj("editorialNotes").brief()
    }
    Item(
        id, type, catId, catalog?.url.orEmpty(), name,
        artistName.ifBlank { a.str("curatorName") }.ifBlank { catalog?.artistName.orEmpty() }
            .ifBlank { catalog?.attributes?.str("curatorName").orEmpty() },
        albumName, art.artworkUrl, art.artworkColors, description.plainText(), genre().ifBlank { catalog?.genre().orEmpty() },
        a.str("releaseDate"), a.intValue("trackCount"), durationInMillis, a.intValue("trackNumber"), a.intValue("discNumber"),
        a.str("dateAdded"), a.str("lastModifiedDate"), play.str("versionHash"), a.str("canEdit") == "true",
        a.str("canDelete") == "true", a.str("hasCatalog") == "true", isUploadedLibrarySong, isMusicVideo,
        raw.obj("meta").obj("libraryPin").str("positionUUID"),
        workCredits = catalog?.workCredits.orEmpty() + workCredits,
    )
}

internal fun Resource.toLibrarySong(): Song {
    val album = relationship("albums").data.firstOrNull()
    return Song(
        id, catalogId.takeIf(::isCatalogId).orEmpty(), name, artistName, album?.id.orEmpty(),
        album?.name.orEmpty().ifBlank { albumName }, album?.artistName.orEmpty(), genre().ifBlank { album?.genre().orEmpty() },
        attributes.str("releaseDate"), durationInMillis, attributes.intValue("trackNumber"), attributes.intValue("discNumber"),
        artworkUrl.ifBlank { album?.artworkUrl.orEmpty() }, isUploadedLibrarySong,
    )
}

internal fun Resource.toStation(): Station {
    val a = attributes
    val wide = listOf("bannerUber", "subscriptionHero", "superHeroWide", "storeFlowcase", "backgroundStatic1x1")
        .map { a.obj("editorialArtwork").obj(it) }.firstOrNull { it.str("url").isNotBlank() }
    val notes = a.obj("editorialNotes")
    val description = notes.brief().plainText()
    val live = a.str("isLive") == "true" || a.str("kind") == "streaming"
    val subtitle = notes.str("tagline").ifBlank { a.str("showHostName") }.ifBlank { if (live) description else "" }
    val colors = if (wide == null || artworkColors.bgColor.isNotBlank()) artworkColors else ArtworkColors(
        wide.str("bgColor"), wide.str("textColor1"), wide.str("textColor2"), wide.str("textColor3"), wide.str("textColor4"),
    )
    return Station(id, name, subtitle, description, artworkUrl, wide?.str("url").orEmpty(), colors, live, a.obj("playParams").str("format"))
}
