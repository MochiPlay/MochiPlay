package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.PageId
import dev.mochiplay.provider.*

internal class SectionUi {
    var sorting by mutableStateOf("default")
    var filter by mutableStateOf("")
    var city by mutableStateOf("")
}

@Composable
internal fun rememberSectionUi() = rememberSaveable(saver = listSaver<SectionUi, String>(
    save = { listOf(it.sorting, it.filter, it.city) },
    restore = { SectionUi().apply { sorting = it[0]; filter = it[1]; city = it[2] } },
)) { SectionUi() }

internal fun LazyListScope.sectionPage(b: Browser, ui: SectionUi) = with(b) {
    val arg = route.arg
    val key = if (route.page == PageId.SECTION) arg.substringBefore(':') else route.page.name
    val param = arg.substringAfter(':', "")
    var title = route.page.label
    var tracks: List<Track> = emptyList()
    var records: List<Record> = emptyList()
    var categories: Map<String, List<Track>> = emptyMap()
    var people = false
    when (key) {
        "SONGS" -> tracks = savedSongs
        "ARTISTS" -> { records = index.artists.filter { artist -> artist.tracks.any { it.id in libraryIds } }; people = true }
        "ALBUMS" -> records = index.albums.filter { album -> album.tracks.any { it.id in libraryIds } }
        "HISTORY" -> tracks = history
        "FAVORITES" -> tracks = favorites
        "VIDEOS" -> tracks = index.videos.filter { arg != "library" || it.id in libraryIds }
        "recent" -> { title = text(Res.string.browse_recently_added); records = recentLibraryRecords(saved, index) }
        "new-albums" -> { title = text(Res.string.browse_new_albums); records = index.newAlbums }
        "new-songs" -> { title = text(Res.string.browse_best_new_songs); tracks = index.newSongs }
        "artists" -> { title = text(Res.string.browse_artists); records = index.artists; people = true }
        "favorite-artists" -> { title = text(Res.string.browse_favorite_artists); records = favoriteArtists; people = true }
        "episodes" -> { title = text(Res.string.browse_episodes); tracks = index.episodes }
        "editorial" -> { title = text(Res.string.browse_editors_picks); records = index.editorial }
        "genres" -> { title = text(Res.string.browse_genres); records = index.genres }
        "genre" -> { title = param; tracks = index.songs.filter { it.genre == param } }
        "library-genres" -> { title = text(Res.string.browse_genres); categories = savedSongs.filter { it.genre.isNotBlank() }.groupBy { it.genre } }
        "library-genre" -> { title = param; tracks = savedSongs.filter { it.genre == param } }
        "composers" -> { title = text(Res.string.browse_composers); categories = savedSongs.filter { "composer" in it.credits }.groupBy { it.credits.getValue("composer") } }
        "composer" -> { title = param; tracks = savedSongs.filter { it.credits["composer"] == param } }
        "label" -> { title = param; tracks = index.songs.filter { it.credits["label"] == param } }
        "curator" -> { title = param; records = index.lists.filter { it.subtitle == param } }
        "credit" -> { title = param; tracks = index.songs.filter { param in it.credits.values } }
    }
    val choices = buildList {
        fun choice(id: String, name: String) = Choice(name, selected = ui.sorting == id) { ui.sorting = id }
        if (tracks.isNotEmpty() || records.isNotEmpty()) {
            add(choice("default", text(Res.string.browse_default_sort))); add(choice("title", text(Res.string.browse_title)))
            if (!people) add(choice("artist", text(Res.string.browse_artists)))
            if (tracks.isNotEmpty()) {
                add(choice("album", text(Res.string.browse_albums))); add(choice("date", text(Res.string.browse_release_year)))
                if (library.ratings.isNotEmpty()) add(choice("rating", text(Res.string.browse_rating)))
            }
        }
    }
    item { Heading(title) { Options(choices, "swap-vertical", text(Res.string.browse_sort), Modifier.offset(x = trailingIconShift)) } }
    if (categories.isNotEmpty()) {
        tiles(categories.toList().sortedBy { it.first }, size, if (size.desktop) 2 else 1, spacing = 0.dp) { (name, items) ->
            val composer = key == "composers"
            NavLine(name, if (composer) "person" else "musical-notes", items.size.toString(), tabularSubtitle = true) {
                section(if (composer) "composer:$name" else "library-genre:$name")
            }
        }
        return@with
    }
    if (records.isEmpty() && tracks.isEmpty()) {
        item { EmptyPage(route.page.icon, text(Res.string.browse_empty)) }
        return@with
    }
    if (tracks.size + records.size >= 6) item {
        Box(Modifier.padding(horizontal = size.edge).padding(bottom = 15.dp)) {
            SearchBox(ui.filter, text(Res.string.browse_filter), onText = { ui.filter = it })
        }
    }
    val isLibraryAZ = key == "ALBUMS" || key == "ARTISTS" || key == "SONGS"
    val effectiveSort = if (ui.sorting == "default" && isLibraryAZ) "title" else ui.sorting
    val filter = ui.filter.trim()
    if (records.isNotEmpty()) {
        val filtered = records.filter { it.title.contains(filter, true) || it.subtitle.contains(filter, true) }
        val sorted = when (effectiveSort) {
            "title" -> filtered.sortedBy { sectionSortKey(it.title) }
            "artist" -> filtered.sortedBy { sectionSortKey(it.subtitle) }
            else -> filtered
        }
        if (sorted.isEmpty()) item { EmptyPage("search", text(Res.string.browse_no_results)) }
        else if (isLibraryAZ && (effectiveSort == "title" || effectiveSort == "artist")) {
            val grouped = sorted.groupBy {
                sectionInitial(if (effectiveSort == "artist") it.subtitle else it.title)
            }.entries.sortedBy { (letter, _) -> if (letter == "#") "￿" else letter }
            grouped.forEach { (letter, group) ->
                item("sec-rec-$letter") { AzSectionHeader(letter, size.edge, hairline) }
                tiles(group, size, size.squareColumns) { RecordTile(it) }
            }
        } else {
            tiles(sorted, size, size.squareColumns) { RecordTile(it) }
        }
    } else {
        val filtered = tracks.filter { it.title.contains(filter, true) || it.artist.contains(filter, true) || it.album.contains(filter, true) }
        val sorted = when (effectiveSort) {
            "title" -> filtered.sortedBy { sectionSortKey(it.title) }
            "artist" -> filtered.sortedBy { sectionSortKey(it.artist) }
            "album" -> filtered.sortedBy { sectionSortKey(it.album) }
            "date" -> filtered.sortedByDescending { it.year }
            "rating" -> filtered.sortedByDescending { library.ratings[it.id] }
            else -> filtered
        }
        if (sorted.isEmpty()) item { EmptyPage("search", text(Res.string.browse_no_results)) }
        if (sorted.size > 1 && sorted.none { it.live }) item {
            PlayButtons(sorted, Modifier.padding(horizontal = size.edge).padding(bottom = 15.dp))
        }
        if (route.page == PageId.VIDEOS) tiles(sorted, size, if (size.desktop) size.videoColumns else 1) { TrackTile(it, sorted) }
        else if (isLibraryAZ && (effectiveSort == "title" || effectiveSort == "artist" || effectiveSort == "album")) {
            val grouped = sorted.groupBy {
                val value = when (effectiveSort) {
                    "artist" -> it.artist
                    "album" -> it.album
                    else -> it.title
                }
                sectionInitial(value)
            }.entries.sortedBy { (letter, _) -> if (letter == "#") "￿" else letter }
            grouped.forEach { (letter, group) ->
                item("sec-trk-$letter") { AzSectionHeader(letter, size.edge, hairline) }
                songRows(b, group)
            }
        } else songRows(b, sorted)
    }
}

private fun sectionSortKey(raw: String): String {
    val trimmed = raw.trim()
    val stripped = when {
        trimmed.startsWith("The ", ignoreCase = true) -> trimmed.substring(4)
        trimmed.startsWith("An ", ignoreCase = true) -> trimmed.substring(3)
        trimmed.startsWith("A ", ignoreCase = true) -> trimmed.substring(2)
        else -> trimmed
    }.trim()
    return stripped.lowercase()
}

private fun sectionInitial(raw: String): String {
    val key = sectionSortKey(raw)
    val ch = key.firstOrNull() ?: return "#"
    return when {
        ch in 'a'..'z' -> ch.uppercase()
        ch in '0'..'9' -> "#"
        ch.isLetter() -> ch.uppercase()
        else -> "#"
    }
}

@Composable
private fun Browser.AzSectionHeader(
    letter: String,
    edge: androidx.compose.ui.unit.Dp,
    dividerColor: androidx.compose.ui.graphics.Color,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = edge).padding(top = 12.dp, bottom = 6.dp)) {
        Label(letter, size = 15, color = accent, weight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(dividerColor))
    }
}
