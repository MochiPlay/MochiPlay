package dev.mochiplay.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.browse.CatalogIndex
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.*
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme

private data class Command(
    val title: String, val icon: String, val active: Boolean = false, val detail: String? = null,
    val destructive: Boolean = false, val run: () -> Unit
)

@Composable
private fun Commands(commands: List<Command>) {
    if (commands.isEmpty()) return
    MochiListSection(animateHeight = false) {
        for (item in commands) {
            DialogAction(item.title, item.icon, item.detail, destructive = item.destructive, filled = item.active, onClick = item.run)
        }
    }
}

@Composable
private fun Shortcuts(commands: List<Command>) {
    if (commands.isEmpty()) return
    val preferred = LocalButtonStyle.current.control
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in commands) {
            val style = if (item.active) preferred else when (preferred) {
                MochiButtonStyle.Filled -> MochiButtonStyle.Tonal
                MochiButtonStyle.ProminentGlass -> MochiButtonStyle.Glass
                else -> preferred
            }
            MochiButton(item.run, Modifier.weight(1f).fillMaxHeight(), style = style, cornerRadius = 18.dp,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp), minHeight = 68.dp,
                behavior = MochiButtonDefaults.behavior(yieldToScroll = true)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Glyph(item.icon, size = 22.dp, filled = item.active, tint = LocalContentColor.current)
                    Text(item.title, style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.TrackDialog(store: AppStore, track: Track) {
    val id = track.id
    val lib = store.library
    val favorite = id in lib.favorites
    val pinned = id in lib.pins
    val saved = id in lib.saved
    val disliked = id in lib.disliked
    val current = store.current?.ref == track.ref
    val canWrite = store.provider.library != null
    val catalog = remember(store.catalog) { CatalogIndex(store.catalog, store.tracks) }
    var editingRating by remember { mutableStateOf(false) }
    fun can(action: Action) = store.can(action, track)

    // Close first: save, pin and favorite may immediately open a download confirmation.
    fun finish(block: () -> Unit) {
        store.dialog = null
        block()
    }
    val shortcuts = buildList {
        if (canWrite && can(if (favorite) Action.UNFAVORITE else Action.FAVORITE)) {
            add(Command(text(if (favorite) Res.string.dialogs_unfavorite else Res.string.dialogs_favorite), "star", favorite) {
                finish { store.favorite(track) }
            })
        }
        if (canWrite && can(Action.PIN)) {
            add(Command(text(if (pinned) Res.string.dialogs_unpin else Res.string.dialogs_pin), "pin", pinned) {
                finish { store.pin(track) }
            })
        }
        if (can(Action.SHARE)) add(Command(text(Res.string.dialogs_share), "share") {
            finish { store.share(listOf(track.title, track.artist, track.album).filter(String::isNotBlank).distinct().joinToString(" · ")) }
        })
    }
    val playStatus = store.status(Action.PLAY, track)
    val canPlay = playStatus.enabled
    val isPlaying by remember(store) { derivedStateOf { store.playback.playing } }
    val playback = buildList {
        val playing = current && isPlaying
        if (canPlay || playing) {
            val label = when {
                playing -> text(Res.string.dialogs_pause)
                track.preview -> text(Res.string.dialogs_preview)
                else -> text(Res.string.dialogs_play)
            }
            add(Command(label, if (playing) "pause" else "play", active = true) {
                finish {
                    if (current) store.toggle() else store.play(track)
                    if (track.video && !playing) {
                        store.playerMode = PlayerMode.ART
                        store.showPlayer = true
                    }
                }
            })
        }
        if (current && (can(Action.STREAM_FORMAT) || can(Action.QUALITY))) {
            add(Command(text(Res.string.settings_quality), "options") {
                if (store.current?.ref == track.ref) store.quality()
            })
        }
        if (canPlay && store.current != null && can(Action.QUEUE)) {
            add(Command(text(Res.string.dialogs_next), "play-skip-forward") { finish { store.enqueue(track, next = true) } })
            add(Command(text(Res.string.dialogs_last), "list") { finish { store.enqueue(track) } })
            if (current) add(Command(text(Res.string.dialogs_queue), "reorder-three") {
                finish { store.playerMode = PlayerMode.QUEUE; store.showPlayer = true }
            })
        }
        if (store.provider.community != null && store.community.sharing && can(Action.GROUP_PLAY)) {
            add(Command(text(Res.string.dialogs_shared_queue), "people") { finish { store.social(Action.GROUP_PLAY, id, "add") } })
        }
    }
    val downloads by store.downloads.items.collectAsState()
    val download = downloads.firstOrNull { it.track.ref == track.ref }
    val collection = buildList {
        if (canWrite && can(if (saved) Action.UNSAVE else Action.SAVE)) {
            add(Command(text(if (saved) Res.string.dialogs_unsave else Res.string.dialogs_save),
                if (saved) "remove-circle" else "add-circle", destructive = saved) { finish { store.save(track) } })
        }
        if (canWrite && can(Action.ADD_TRACK)) add(Command(text(Res.string.dialogs_add_to_list), "duplicate") {
            store.selected = track
            store.dialog = DialogId.ADD_TO_LIST
        })
        if (store.provider.offline != null && track.variants.any { it.offline } && can(Action.DOWNLOAD) && download?.pending != true) {
            add(Command(text(if (download?.saved != null) Res.string.dialogs_redownload else Res.string.dialogs_download), "arrow-down-circle") {
                store.pendingDownloads = emptyList()
                store.selected = track
                store.dialog = DialogId.DOWNLOAD
            })
        }
        if (download != null) add(Command(text(Res.string.dialogs_manage_downloads), "download") { store.go(PageId.DOWNLOADS) })
    }
    val related = buildList {
        catalog.album(track)?.let { album ->
            add(Command(text(Res.string.dialogs_album), "disc", detail = album.title) { store.go(album.page, album.arg) })
        }
        catalog.artist(track.artist)?.let { artist ->
            add(Command(text(Res.string.dialogs_artist), "mic", detail = artist.title) { store.go(artist.page, artist.arg) })
        }
        if (can(Action.CREDITS) && track.credits.isNotEmpty()) {
            add(Command(text(Res.string.dialogs_credits), "reader") { store.go(PageId.CREDITS, id) })
        }
        if (can(Action.LYRICS) && (current || canPlay)) add(Command(text(Res.string.dialogs_lyrics), "text") {
            finish {
                if (!current) store.play(track)
                if (store.current?.ref == track.ref) {
                    store.playerMode = PlayerMode.LYRICS
                    store.showPlayer = true
                }
            }
        })
        if (canPlay && can(Action.CREATE_STATION)) {
            val relatedSongs = catalog.songs.filter { song ->
                song.ref != track.ref && song.id !in lib.disliked && store.can(Action.PLAY, song) &&
                    ((track.genre.isNotBlank() && song.genre == track.genre) || (track.artist.isNotBlank() && song.artist == track.artist))
            }
            if (relatedSongs.isNotEmpty()) add(Command(text(Res.string.dialogs_station), "radio") {
                finish { store.play(track, listOf(track) + relatedSongs.shuffled()) }
            })
        }
    }
    val preferences = buildList {
        if (canWrite && can(Action.RATE)) {
            val rating = lib.ratings[id]
            add(Command(text(Res.string.dialogs_rate), "star-half", detail = rating?.let { text(Res.string.dialogs_stars, it) }) {
                editingRating = true
            })
        }
        val feedback = if (disliked) Action.UNDISLIKE else Action.DISLIKE
        if (canWrite && can(feedback) && (store.source.recommendations || disliked)) {
            add(Command(text(if (disliked) Res.string.dialogs_undo_less else Res.string.dialogs_less),
                if (disliked) "arrow-undo" else "thumbs-down") {
                finish {
                    store.update(feedback) { it.copy(disliked = if (disliked) it.disliked - id else it.disliked + id) }
                }
            })
        }
        if (current && can(Action.SLEEP_TIMER)) add(Command(text(Res.string.dialogs_sleep), "moon", store.sleep.isNotBlank()) {
            store.dialog = DialogId.SLEEP
        })
        if (store.provider.community != null && can(Action.REPORT)) add(Command(text(Res.string.dialogs_report), "flag") {
            store.dialog = DialogId.REPORT
        })
    }
    DialogPanel(text(Res.string.player_more_actions), { store.dialog = null }) {
        DialogTrack(track, Modifier.padding(horizontal = 5.dp))
        Shortcuts(shortcuts)
        Commands(playback)
        if (!canPlay && (playStatus.visible || listOf(shortcuts, playback, collection, related, preferences).all { it.isEmpty() })) {
            DialogUnavailable(store, playStatus)
        }
        Commands(collection)
        Commands(related)
        Commands(preferences)
    }
    // Leave the menu and its scroll anchor in place while rating, including during the dialog's exit.
    RatingDialog(store, track, editingRating && can(Action.RATE)) { editingRating = false }
}

@Composable
private fun RatingDialog(store: AppStore, track: Track, visible: Boolean, dismiss: () -> Unit) {
    val previous = store.library.ratings[track.id] ?: 0
    var stars by remember { mutableIntStateOf(previous) }
    LaunchedEffect(visible) { if (visible) stars = previous }
    MochiDialog(visible, onDismissRequest = dismiss, title = text(Res.string.dialogs_rate),
        dismissOnOutsideTap = true, modifier = Modifier.fillMaxWidth().widthIn(max = 376.dp),
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.dialogs_close), MochiDialogActionRole.Cancel),
            MochiDialogAction(text(Res.string.dialogs_done), MochiDialogActionRole.Primary, enabled = previous != stars) {
                val rating = stars
                if (store.can(Action.RATE, track)) store.update(Action.RATE) { lib ->
                    lib.copy(ratings = if (rating == 0) lib.ratings - track.id else lib.ratings + (track.id to rating))
                }
                store.dialog = null
            }
        )) {
        MochiDialogScrollContent {
            DialogTrack(track, Modifier.padding(bottom = 8.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
                horizontalArrangement = Arrangement.Center) {
                for (value in 1..5) {
                    val label = text(Res.string.dialogs_stars, value)
                    MochiIconButton({ stars = value }, Modifier.semantics {
                        contentDescription = label
                        role = Role.RadioButton
                        selected = stars == value
                    }, style = MochiButtonStyle.Text, size = 48.dp) {
                        Glyph("star", size = 32.dp, filled = value <= stars, tint = MochiTheme.colorScheme.primary)
                    }
                }
            }
            if (stars > 0) MochiButton({ stars = 0 }, Modifier.fillMaxWidth(), style = MochiButtonStyle.Text,
                minHeight = 48.dp) {
                Text(text(Res.string.dialogs_clear_rating))
            }
        }
    }
}
