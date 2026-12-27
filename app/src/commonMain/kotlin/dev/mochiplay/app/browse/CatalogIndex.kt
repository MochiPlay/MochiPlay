package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import dev.mochiplay.app.AppStore
import dev.mochiplay.app.PageId
import dev.mochiplay.app.PlayerMode
import dev.mochiplay.app.Route
import dev.mochiplay.provider.*
import dev.mochiplay.provider.Collection

internal data class Record(
    val title: String, val subtitle: String, val cover: String?, val tracks: List<Track>,
    val page: PageId, val arg: String, val note: String = "", val kind: Kind = Kind.PLAYLIST,
    val bgColor: String = "",
) {
    val pin: String get() = when (page) {
        PageId.ARTIST -> "artist:$arg"
        PageId.ALBUM -> "album:$arg"
        PageId.PLAYLIST -> "list:$arg"
        else -> "collection:$arg"
    }
}

/** Relationship index for one active catalogue. Keep collection membership and release order intact. */
internal class CatalogIndex(val source: Catalog, val downloads: List<Track> = emptyList()) {
    val downloadedIds = downloads.mapTo(linkedSetOf()) { it.id }
    val catalog = if (downloads.isEmpty()) source else {
        // Append missing tracks only: banner positions are tied to the original order.
        val ids = source.tracks.mapTo(hashSetOf()) { it.id }
        source.copy(tracks = source.tracks + downloads.filter { ids.add(it.id) })
    }
    private val tracks = catalog.tracks
    private val byId = tracks.associateBy { it.id }
    fun track(id: String) = byId[id]
    val songs = tracks.filter { it.ref.kind == Kind.SONG && !it.preview }
    val stations = tracks.filter { it.live }
    val episodes = tracks.filter { it.ref.kind == Kind.EPISODE }
    val videos = tracks.filter { it.video }
    val events = catalog.events.sortedBy { it.date }
    val banners = catalog.banners.mapIndexedNotNull { i, path ->
        catalog.tracks.getOrNull(i)?.let { byId[it.id] }?.let { path to it }
    }
    val collections = catalog.collections.associate { it.ref.id to record(it) }
    val lists = collections.values.filter { it.kind == Kind.PLAYLIST && it.tracks.isNotEmpty() }
    private val namespaces = catalog.collections.associate { it.ref.id to it.ref.namespace }
    val charts = lists.filter { namespaces[it.arg] == "chart" }
    val yearly = lists.filter { namespaces[it.arg] == "replay" }
    val editorial = lists - charts.toSet() - yearly.toSet()
    private val albumCounts = catalog.collections.filter { it.ref.kind == Kind.ALBUM }.groupingBy { it.title }.eachCount()
    private val albumMetaByTitle = collections.values
        .filter { it.kind == Kind.ALBUM }
        .associateBy { it.title.trim().lowercase() }
    val albums = buildList {
        val included = mutableSetOf<MediaRef>()
        collections.values.filter { it.kind == Kind.ALBUM && it.tracks.isNotEmpty() }.forEach { album ->
            val ordered = album.tracks.sortedWith(compareBy({ it.disc }, { it.number }, { it.title }))
            val normalized = album.copy(tracks = ordered)
            add(if (albumCounts[album.title] == 1) normalized.copy(page = PageId.ALBUM, arg = normalized.title) else normalized)
            ordered.mapTo(included) { it.ref }
        }
        songs.filter { it.ref !in included && it.album.isNotBlank() }.groupBy { it.album }.forEach { (name, entries) ->
            val ordered = entries.sortedWith(compareBy({ it.disc }, { it.number }, { it.title }))
            val matched = albumMetaByTitle[name.trim().lowercase()]
            add(Record(
                name, ordered.first().artist, ordered.first().cover, ordered, PageId.ALBUM, name,
                note = matched?.note.orEmpty(), kind = Kind.ALBUM, bgColor = matched?.bgColor.orEmpty(),
            ))
        }
    }
    val artists = groups(songs, collections.values.filter { it.kind == Kind.ARTIST }, Track::artist)
        .map { (name, tracks) ->
            val metadata = tracks.first
            Record(name, metadata?.subtitle.orEmpty(), catalog.artists[name] ?: metadata?.cover
                ?: tracks.second.firstOrNull()?.cover, tracks.second, PageId.ARTIST, name, metadata?.note.orEmpty(), Kind.ARTIST)
        }
    val genres = groups(songs, collections.values.filter { it.kind == Kind.GENRE }, Track::genre)
        .map { (name, data) ->
            data.first ?: Record(name, "", data.second.firstOrNull()?.cover, data.second, PageId.SECTION,
                "genre:$name", kind = Kind.GENRE)
        }
    val newSongs = songs.sortedByDescending { it.year }
    val newAlbums = albums.sortedByDescending { it.tracks.firstOrNull()?.year }
    private val artistNames = artists.associateBy { it.title }
    private val albumMembership = buildMap {
        albums.forEach { album -> album.tracks.forEach { put(it.ref, album) } }
    }

    fun resolve(ids: Iterable<String>) = ids.mapNotNull { byId[it] }
    fun artist(name: String) = artistNames[name]
    fun album(track: Track) = albumMembership[track.ref] ?: albums.firstOrNull { it.title == track.album && it.subtitle == track.artist }
    fun portrait(track: Track) = artist(track.artist)?.cover ?: track.cover
    fun record(playlist: Playlist) = Record(playlist.title, text(Res.string.browse_playlist), playlist.cover ?: playlist.tracks.firstOrNull()?.let { byId[it]?.cover },
        resolve(playlist.tracks), PageId.PLAYLIST, playlist.id, playlist.description)

    private fun record(collection: Collection): Record {
        val members = resolve(collection.tracks)
        return Record(collection.title, collection.subtitle, collection.cover ?: members.firstOrNull()?.cover,
            members, PageId.COLLECTION, collection.ref.id, collection.description, collection.ref.kind, collection.bgColor)
    }

    private fun groups(songs: List<Track>, records: List<Record>, field: (Track) -> String): Map<String, Pair<Record?, List<Track>>> {
        val byName = records.associateBy { it.title }
        return songs.groupBy(field).filterKeys(String::isNotBlank).mapValues { (name, tracks) ->
            val record = byName[name]
            record to (record?.tracks?.takeIf { it.isNotEmpty() } ?: tracks)
        }
    }
}

internal class Browser(
    val app: AppStore, val index: CatalogIndex, val size: BrowseSize, val route: Route,
) {
    val library get() = app.library
    // Downloads are visible in the library without turning them into remote saves.
    val libraryIds by lazy { library.saved + index.downloadedIds }
    val saved by lazy { index.resolve(libraryIds).asReversed() }
    val savedSongs by lazy { saved.filter { it.ref.kind == Kind.SONG } }
    val history by lazy { index.resolve(library.history) }
    val favorites by lazy { index.resolve(library.favorites) }
    val favoriteArtists by lazy { index.artists.filter { it.pin in library.favorites } }

    fun startStation(artist: Record) {
        val seed = artist.tracks.firstOrNull { it.id !in library.disliked } ?: artist.tracks.firstOrNull() ?: return
        val status = app.status(Action.CREATE_STATION, seed)
        if (!status.enabled) return app.toast(status.message)
        val genres = artist.tracks.map { it.genre }.toSet()
        val related = index.songs.filter { it.genre in genres && it.artist != artist.title && it.id !in library.disliked }
        val songs = (artist.tracks + related).filter { it != seed && it.id !in library.disliked && app.can(Action.PLAY, it) }.shuffled()
        play(seed, listOf(seed) + songs)
    }
    fun open(record: Record) = app.go(record.page, record.arg)
    fun section(id: String) = app.go(PageId.SECTION, id)
    fun play(track: Track, context: List<Track> = listOf(track)) {
        if (!app.status(Action.PLAY, track).visible) return app.menu(track)
        app.play(track, context)
        if (track.video && app.current?.ref == track.ref && app.can(Action.PLAY, track)) {
            app.playerMode = PlayerMode.ART
            app.showPlayer = true
        }
    }
    fun playAll(items: List<Track>, shuffled: Boolean = false) {
        if (items.isEmpty()) return
        val first = if (shuffled) items.random() else items.first()
        play(first, items)
        if (shuffled && app.current?.ref == first.ref && app.can(Action.SHUFFLE, first)) app.toggleShuffle()
    }
}

internal fun Track.durationLabel(): String {
    val seconds = durationMs / 1000
    return when {
        live -> text(Res.string.browse_live)
        seconds <= 0 -> ""
        else -> "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}

internal fun Iterable<String?>.caption() = filterNotNull().filter { it.isNotBlank() }.distinct().joinToString(" · ")
