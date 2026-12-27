package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import ui.feice.mochi.basic.MochiBarGroup
import ui.feice.mochi.basic.MochiBarGroupDropdownItem
import ui.feice.mochi.basic.MochiBarGroupItem
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiBarIconDropdown
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiHorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.*
import dev.mochiplay.provider.*

internal class LibraryUi(val sections: List<Route>, val hidden: Set<String>, val edit: Boolean,
    val setEditing: (Boolean) -> Unit, val toggle: (String) -> Unit)

@Composable
internal fun Browser.libraryState(): LibraryUi {
    var editing by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(app.readPref("hiddenSections").orEmpty().split(',').filter { it.isNotBlank() }.toSet()) }
    val sections = buildList {
        if (app.can(Action.PLAYLISTS)) add(Route(PageId.PLAYLISTS))
        add(Route(PageId.ARTISTS)); add(Route(PageId.ALBUMS)); add(Route(PageId.SONGS))
        if (app.canManageDownloads) add(Route(PageId.DOWNLOADS))
        if (app.status(Action.FAVORITE).visible || favorites.isNotEmpty()) add(Route(PageId.FAVORITES))
        if (app.status(Action.VIDEO).visible) add(Route(PageId.VIDEOS, "library"))
        if (savedSongs.any { it.genre.isNotBlank() }) add(Route(PageId.SECTION, "library-genres"))
        if (savedSongs.any { "composer" in it.credits }) add(Route(PageId.SECTION, "composers"))
        if (history.isNotEmpty() || app.can(Action.HISTORY)) add(Route(PageId.HISTORY))
    }
    return LibraryUi(sections, hidden, editing, { editing = it }) { id ->
        hidden = if (id in hidden) hidden - id else hidden + id
        app.writePref("hiddenSections", hidden.joinToString(","))
    }
}

@Composable
internal fun Browser.LibraryActions(ui: LibraryUi) {
    val barColors = MochiButtonDefaults.barColors()
    if (ui.edit) {
        val doneColors = MochiButtonDefaults.barColors().copy(container = accent, content = MochiTheme.colorScheme.onPrimary)
        MochiBarIconButton(
            onClick = { ui.setEditing(false) },
            colors = doneColors,
            modifier = Modifier.semantics { contentDescription = text(Res.string.browse_done) },
        ) { Glyph("checkmark", size = 22.dp, tint = MochiTheme.colorScheme.onPrimary) }
        return
    }
    var menuOpen by remember { mutableStateOf(false) }
    val choices = buildList {
        if (app.can(Action.IMPORT)) add(Choice(text(Res.string.browse_import_music), "add-circle") { app.dialog = DialogId.IMPORT })
        add(Choice(text(Res.string.browse_edit_library), "create") { ui.setEditing(true) })
        if (app.can(Action.SYNC)) add(Choice(text(Res.string.browse_sync_library), "sync") { app.reload() })
        if (app.provider.account != null) add(Choice(text(Res.string.browse_account), "person-circle") { app.go(PageId.ACCOUNT) })
        add(Choice(text(Res.string.browse_settings), "settings") { app.go(PageId.SETTINGS) })
    }
    val items = choices.menuItems()
    if (app.can(Action.CREATE_LIST)) {
        MochiBarGroup(colors = barColors) {
            MochiBarGroupItem(
                onClick = { app.dialog = DialogId.CREATE_LIST },
                modifier = Modifier.semantics { contentDescription = text(Res.string.browse_new_playlist) },
            ) { Glyph("add", size = 22.dp) }
            MochiBarGroupDropdownItem(
                expanded = menuOpen, onExpandedChange = { menuOpen = it },
                items = items, onItemClick = { choices[it].action() },
                modifier = Modifier.semantics { contentDescription = text(Res.string.browse_options) },
            ) { Glyph("ellipsis-horizontal", size = 22.dp) }
        }
    } else {
        MochiBarIconDropdown(
            expanded = menuOpen, onExpandedChange = { menuOpen = it },
            items = items, onItemClick = { choices[it].action() },
            colors = barColors,
            modifier = Modifier.semantics { contentDescription = text(Res.string.browse_options) },
        ) { Glyph("ellipsis-horizontal", size = 22.dp) }
    }
}

internal fun LazyListScope.libraryPage(b: Browser, ui: LibraryUi) = with(b) {
    if (saved.isEmpty() && library.lists.isEmpty() && app.can(Action.IMPORT)) {
        item { EmptyPage("musical-notes", text(Res.string.browse_add_music), text(Res.string.browse_import_hint)) {
            MusicButton(text(Res.string.browse_choose_files), { app.importMusic() }, icon = "add")
            BrowseTextButton({ app.importMusic(true) }) { Label(text(Res.string.browse_import_folder)) }
        } }
        return@with
    }
    val pins = library.pins.filter { app.track(it) != null || pinnedRecord(it) != null }
    item { Spacer(Modifier.height(16.dp)) }
    tiles(pins, size, if (size.desktop) size.columns(127.dp, 3) else 3) { pin -> key(pin) { PinTile(pin, ui.edit) } }
    val visible = ui.sections.filter { ui.edit || it.key !in ui.hidden }
    tiles(visible, size, if (size.desktop && size.inner >= 700.dp) 2 else 1, spacing = 0.dp) { route ->
        val (title, glyph) = when (route.arg) {
            "library-genres" -> text(Res.string.browse_genres) to "grid"
            "composers" -> text(Res.string.browse_composers) to "person"
            else -> route.page.label to route.page.icon
        }
        if (ui.edit) {
            val checked = route.key !in ui.hidden
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(8.dp))
                    .toggleable(checked, role = Role.Checkbox) { ui.toggle(route.key) },
                    verticalAlignment = Alignment.CenterVertically) {
                    MochiCheckbox(checked, onCheckedChange = null)
                    Label(title, Modifier.weight(1f).padding(start = 14.dp), size = 18, lines = 2)
                }
                MochiHorizontalDivider(color = hairline, thickness = Dp.Hairline)
            }
        } else NavLine(title, glyph) { app.go(route.page, route.arg) }
    }
    if (saved.isNotEmpty()) {
        val recentAlbums = recentLibraryRecords(saved, index)
        item { SectionTitle(text(Res.string.browse_recently_added), { section("recent") }) }
        tiles(recentAlbums.take(20), size, size.squareColumns) { record -> RecordTile(record) }
    } else if (library.lists.isEmpty()) item {
        EmptyPage("albums", text(Res.string.browse_empty_library)) {
            if (app.can(Action.DISCOVER)) BrowseTextButton({ app.go(PageId.DISCOVER) }) { Label(text(Res.string.browse_explore)) }
        }
    }
}

private val Route.key get() = "$page:$arg"

/**
 * Apple Music Android "Recently Added" groups library additions by album/collection
 * instead of repeating individual tracks from the same album.
 */
internal fun recentLibraryRecords(saved: List<Track>, index: CatalogIndex): List<Record> {
    if (saved.isEmpty()) return emptyList()
    val albumsByTitle = index.albums.associateBy { it.title }
    val seen = LinkedHashSet<String>()
    return buildList {
        for (track in saved) {
            val key = track.album.takeIf { it.isNotBlank() }?.let { "album:$it" } ?: "track:${track.id}"
            if (!seen.add(key)) continue
            if (track.album.isNotBlank()) {
                val match = albumsByTitle[track.album]
                if (match != null) add(match)
                else add(
                    Record(
                        title = track.album,
                        subtitle = track.artist,
                        cover = track.cover,
                        tracks = saved.filter { it.album == track.album },
                        page = PageId.ALBUM,
                        arg = track.album,
                        kind = Kind.ALBUM,
                    ),
                )
            } else {
                add(
                    Record(
                        title = track.title,
                        subtitle = track.artist,
                        cover = track.cover,
                        tracks = listOf(track),
                        page = PageId.ALBUM,
                        arg = track.album,
                        kind = Kind.SONG,
                    ),
                )
            }
        }
    }
}

private fun Browser.pinnedRecord(key: String): Record? {
    val arg = key.substringAfter(':')
    return when (key.substringBefore(':')) {
        "list" -> library.lists.firstOrNull { it.id == arg }?.let(index::record)
        "artist" -> index.artist(arg)
        "album" -> index.albums.firstOrNull { it.arg == arg }
        "collection" -> index.collections[arg]
        else -> null
    }
}

@Composable
private fun Browser.PinTile(key: String, edit: Boolean) {
    val track = app.track(key)
    val record = if (track == null) pinnedRecord(key) else null
    val title = track?.title ?: record?.title ?: return
    var expanded by remember(key) { mutableStateOf(false) }
    val mode = library.pinModes[key] ?: if (track == null) "open" else "play"
    val tracks = record?.tracks ?: listOfNotNull(track)
    val changePin = app.can(Action.PIN)
    fun openPin() {
        if (record != null) open(record) else if (track != null) app.menu(track)
    }
    val choices = buildList {
        add(Choice(if (track == null) text(Res.string.browse_open) else text(Res.string.browse_options), "open", action = ::openPin))
        if (changePin) {
            val i = library.pins.indexOf(key)
            if (i > 0) add(Choice(text(Res.string.browse_move_earlier), "arrow-back") { movePin(key, -1) })
            if (i in 0 until library.pins.lastIndex) add(Choice(text(Res.string.browse_move_later), "arrow-forward") { movePin(key, 1) })
            fun modeChoice(value: String, title: String) = Choice(title, selected = mode == value) {
                app.update(Action.PIN) { it.copy(pinModes = it.pinModes + (key to value)) }
            }
            add(modeChoice("open", if (track == null) text(Res.string.browse_tap_open) else text(Res.string.browse_tap_options)))
            if (tracks.isNotEmpty()) add(modeChoice("play", text(Res.string.browse_tap_play)))
            if (tracks.size > 1 && app.can(Action.SHUFFLE)) add(modeChoice("shuffle", text(Res.string.browse_tap_shuffle)))
            add(Choice(text(Res.string.browse_unpin), "remove-circle") { togglePin(key, tracks) })
        }
    }
    Box {
        ChoiceContext(choices) {
            ArtworkTile(title, "", record?.cover ?: track?.cover, artist = record?.kind == Kind.ARTIST, pin = true) {
                when {
                    edit -> expanded = true
                    mode == "open" || tracks.isEmpty() -> openPin()
                    else -> playAll(tracks, shuffled = mode == "shuffle")
                }
            }
        }
        if (edit && changePin) BrowseIconButton(
            onClick = { togglePin(key, tracks) },
            modifier = Modifier.align(Alignment.TopStart).offset(x = (-8).dp, y = (-8).dp)
                .semantics { contentDescription = text(Res.string.browse_unpin) },
        ) {
            Box(Modifier.size(22.dp).background(MochiTheme.colorScheme.surface, CircleShape), contentAlignment = Alignment.Center) {
                Glyph("remove-circle", size = 24.dp, tint = MochiTheme.colorScheme.error)
            }
        }
        ChoicePopup(expanded, choices) { expanded = false }
    }
}

private fun Browser.movePin(key: String, by: Int) {
    app.update(Action.PIN) { lib ->
        val i = lib.pins.indexOf(key)
        if (i < 0 || i + by !in lib.pins.indices) lib else lib.copy(pins = lib.pins.toMutableList().apply { add(i + by, removeAt(i)) })
    }
}

private fun Browser.togglePin(key: String, tracks: List<Track>) {
    val adding = key !in library.pins
    if (adding && library.pins.size >= app.source.capabilities.pinLimit) return app.toast(text(Res.string.browse_pin_limit))
    app.writeLibrary(Action.PIN, { lib ->
        if (adding) lib.copy(pins = (lib.pins + key).distinct())
        else lib.copy(pins = lib.pins - key, pinModes = lib.pinModes - key)
    }) {
        if (adding && app.downloadPinned && tracks.any { app.can(Action.DOWNLOAD, it) }) app.downloadAll(tracks)
    }
}

internal fun Browser.recordOptions(record: Record, includeOpen: Boolean = false): List<Choice> = buildList {
    val tracks = record.tracks
    val first = tracks.firstOrNull()
    if (includeOpen) add(Choice(text(Res.string.browse_open), "open") { open(record) })
    if (first != null && app.can(Action.PLAY, first)) {
        add(Choice(text(Res.string.browse_play), "play") { playAll(tracks) })
        if (tracks.size > 1 && app.can(Action.SHUFFLE, first)) add(Choice(text(Res.string.browse_shuffle), "shuffle") { playAll(tracks, true) })
        if (record.kind == Kind.ARTIST && app.can(Action.CREATE_STATION, first)) add(Choice(text(Res.string.browse_create_station), "radio") {
            startStation(record)
        })
    }
    if (app.can(Action.PIN) && record.kind != Kind.GENRE) {
        add(Choice(if (record.pin in library.pins) text(Res.string.browse_unpin) else text(Res.string.browse_pin), "pin") { togglePin(record.pin, tracks) })
    }
    if (tracks.isNotEmpty()) {
        val ids = tracks.map { it.id }.toSet()
        val saved = library.saved.containsAll(ids)
        val action = if (saved) Action.UNSAVE else Action.SAVE
        if (app.can(action)) add(Choice(if (saved) text(Res.string.browse_remove_library) else text(Res.string.browse_add_library), if (saved) "remove-circle" else "add-circle") {
            val newTracks = tracks.filter { it.id !in library.saved }
            app.writeLibrary(action, { lib -> lib.copy(saved = if (saved) lib.saved - ids else lib.saved + ids) }) {
                if (!saved && app.autoDownload && newTracks.any { app.can(Action.DOWNLOAD, it) }) app.downloadAll(newTracks)
            }
        })
        if (tracks.all { app.can(Action.DOWNLOAD, it) }) add(Choice(text(Res.string.browse_download_all), "arrow-down-circle") { app.downloadAll(tracks) })
    }
    if (app.can(Action.SHARE)) add(Choice(text(Res.string.browse_share), "share") { app.share(listOf(record.title, record.subtitle).caption()) })
}
