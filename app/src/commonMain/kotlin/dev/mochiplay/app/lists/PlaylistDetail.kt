package dev.mochiplay.app.lists

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import ui.feice.mochi.basic.MochiBarGroup
import ui.feice.mochi.basic.MochiBarGroupDropdownItem
import ui.feice.mochi.basic.MochiBarGroupItem
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.mochiplay.app.*
import dev.mochiplay.app.browse.*
import dev.mochiplay.provider.*
import kotlinx.coroutines.isActive

private enum class Panel { EDIT, ADD, DELETE, COLLAB, PIN }

@Composable
internal fun PlaylistDetail(store: AppStore, list: Playlist, bottom: Dp) {
    val m = LocalBrowseSize.current
    val state = rememberLazyListState()
    var panel by remember { mutableStateOf<Panel?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }
    val index = store.catalogIndex
    val browser = Browser(store, index, m, Route(PageId.PLAYLIST, list.id))
    val tracks = remember(list.tracks, index) { list.tracks.map(index::track) }
    val sorted = remember(tracks, sort) {
        val order = tracks.indices.toList()
        when (sort) {
            1 -> order.sortedBy { tracks[it]?.title?.lowercase() }
            2 -> order.sortedBy { tracks[it]?.artist?.lowercase() }
            3 -> order.sortedBy { tracks[it]?.album?.lowercase() }
            4 -> order.sortedByDescending { tracks[it]?.year }
            5 -> order.asReversed()
            else -> order
        }
    }
    val queue = remember(tracks, sorted) { sorted.mapNotNull { tracks[it] } }
    val playbackSlots = remember(tracks, sorted) {
        val slots = IntArray(tracks.size) { -1 }
        var next = 0
        for (entry in sorted) if (tracks[entry] != null) slots[entry] = next++
        slots
    }
    val playingSlot = store.queueIndex.takeIf { store.queue == queue }
    val canMove = store.allowed(Action.REORDER_LIST, list) && tracks.size > 1
    val canRemove = store.allowed(Action.REMOVE_TRACK, list)
    val canAdd = store.allowed(Action.ADD_TRACK, list)
    val shared = list.id in store.community.members
    val canCollab = shared || store.allowed(Action.COLLABORATE, list)
    val canDownload = queue.any { store.can(Action.DOWNLOAD, it) }
    val pin = "list:${list.id}"
    val pinned = pin in store.library.pins
    val editTracks = editing && (canRemove || canMove)
    val canEdit = store.allowed(Action.RENAME_LIST, list) || store.allowed(Action.EDIT_COVER, list) ||
        (store.library.folders.isNotEmpty() && store.allowed(Action.FOLDERS, list))
    val pending = if (store.role(list.id) == "owner") store.community.requests.count { it.startsWith("${list.id}:") } else 0
    val drag = remember(list.tracks, editTracks, canMove) { DragOrder(state, list.tracks.size) }
    val shown = drag.order ?: sorted
    LaunchedEffect(drag, drag.key) {
        if (drag.key != null) while (isActive) {
            withFrameNanos { }
            drag.edgeScroll()
        }
    }
    fun commit(order: List<Int>) {
        if (order == tracks.indices.toList()) return
        store.changeList(list, Action.REORDER_LIST) { current ->
            check(current.tracks == list.tracks) { text(Res.string.lists_reorder_conflict) }
            current.copy(tracks = order.map { current.tracks[it] })
        }
    }
    val menuItems = buildList {
        if (canEdit) add(ListMenuItem(text(Res.string.lists_edit_playlist), "pencil") { panel = Panel.EDIT })
        if (canRemove || canMove) add(ListMenuItem(text(Res.string.lists_edit_songs), "reorder-three") { sort = 0; editing = true })
        if (canAdd) add(ListMenuItem(text(Res.string.lists_add_music), "add-circle") { panel = Panel.ADD })
        val canPin = store.allowed(Action.PIN, list)
        val canShare = store.allowed(Action.SHARE, list)
        if (canPin) {
            add(ListMenuItem(if (pinned) text(Res.string.lists_pin_options) else text(Res.string.lists_pin), "pin", divider = isNotEmpty()) { panel = Panel.PIN })
        }
        if (canShare) add(ListMenuItem(text(Res.string.lists_share_playlist), "share", divider = !canPin && isNotEmpty()) {
            store.share((listOf(list.title, list.description) + queue.map { "${it.title} — ${it.artist}" })
                .filter(String::isNotBlank).joinToString("\n"))
        })
        if (store.allowed(Action.DELETE_LIST, list)) add(ListMenuItem(text(Res.string.lists_delete_playlist), "trash", destructive = true, divider = isNotEmpty()) { panel = Panel.DELETE })
    }
    val trailingCount = (if (canCollab) 1 else 0) + (if (canDownload) 1 else 0) + (if (menuItems.isNotEmpty()) 1 else 0)
    val collapse = rememberCollapseProgress(state)
    GlassTopBarScaffold(
        edge = m.edge,
        progress = collapse,
        title = list.title,
        leading = {
            val backLabel = text(Res.string.lists_back)
            MochiBarIconButton(
                onClick = { store.back() },
                modifier = Modifier.semantics { contentDescription = backLabel },
            ) {
                Arrow(back = true, tint = LocalContentColor.current, size = 22.dp)
            }
        },
        trailing = {
            if (editTracks) {
                ListBarDoneButton { editing = false }
            } else if (trailingCount >= 2) {
                MochiBarGroup {
                    if (canCollab) {
                        val collabLabel = text(Res.string.lists_collaborate)
                        MochiBarGroupItem(
                            onClick = { panel = Panel.COLLAB },
                            modifier = Modifier.semantics { contentDescription = collabLabel },
                        ) { Glyph(if (shared) "people" else "person-add", size = 20.dp, tint = LocalContentColor.current) }
                    }
                    if (canDownload) {
                        val downloadLabel = text(Res.string.lists_download_playlist)
                        MochiBarGroupItem(
                            onClick = { store.downloadAll(queue) },
                            modifier = Modifier.semantics { contentDescription = downloadLabel },
                        ) { Glyph("arrow-down-circle", size = 20.dp, tint = LocalContentColor.current) }
                    }
                    if (menuItems.isNotEmpty()) {
                        val moreLabel = text(Res.string.browse_options)
                        MochiBarGroupDropdownItem(
                            expanded = menuExpanded,
                            onExpandedChange = { menuExpanded = it },
                            items = menuItems.toMochiItems(),
                            onItemClick = { menuItems[it].action() },
                            selectedIndex = menuItems.indexOfFirst { it.selected },
                            modifier = Modifier.semantics { contentDescription = moreLabel }
                                .listSecondaryPress { menuExpanded = true },
                        ) { Glyph("ellipsis-horizontal", size = 20.dp, tint = LocalContentColor.current) }
                    }
                }
            } else if (menuItems.isNotEmpty()) {
                ListBarMenu(menuItems)
            } else if (canCollab) {
                val collabLabel = text(Res.string.lists_collaborate)
                MochiBarIconButton({ panel = Panel.COLLAB }, Modifier.semantics { contentDescription = collabLabel }) {
                    Glyph(if (shared) "people" else "person-add", size = 20.dp, tint = LocalContentColor.current)
                }
            } else if (canDownload) {
                val downloadLabel = text(Res.string.lists_download_playlist)
                MochiBarIconButton({ store.downloadAll(queue) }, Modifier.semantics { contentDescription = downloadLabel }) {
                    Glyph("arrow-down-circle", size = 20.dp, tint = LocalContentColor.current)
                }
            }
        },
    ) {
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(top = statusTop + topBarContentPadding(60.dp), bottom = bottom + 24.dp)) {
            item("header") {
                @Composable fun Info(modifier: Modifier) {
                    val align = if (m.desktop) TextAlign.Start else TextAlign.Center
                    Column(modifier,
                        horizontalAlignment = if (m.desktop) Alignment.Start else Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Label(list.title, Modifier.semantics { heading() }, size = if (m.desktop) 30 else 24,
                            weight = FontWeight.Bold, lines = 3, align = align)
                        if (shared) {
                            val count = store.community.members[list.id].orEmpty().size
                            MochiButton({ panel = Panel.COLLAB }, style = MochiButtonStyle.Text, minHeight = 48.dp,
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                behavior = MochiButtonDefaults.behavior(yieldToScroll = true)) {
                                Glyph("people", size = 18.dp, tint = accent)
                                Spacer(Modifier.width(6.dp))
                                MochiText(if (pending > 0) text(Res.string.lists_member_requests, count, pending) else text(Res.string.lists_member_count, count),
                                    style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium))
                            }
                        } else if (store.source.name.isNotBlank()) {
                            Label(store.source.name, size = 17, color = accent, lines = 2, align = align)
                        }
                        if (list.description.isNotBlank()) Label(list.description, size = 15, color = muted, lines = 5, align = align)
                        if (queue.isNotEmpty()) browser.PlayButtons(queue, Modifier.then(if (m.desktop) Modifier.widthIn(max = 436.dp) else Modifier.fillMaxWidth()).padding(top = 10.dp))
                    }
                }
                val frame = Modifier.fillMaxWidth().refreshItem(list).padding(horizontal = m.edge).padding(top = 6.dp, bottom = 16.dp)
                if (m.desktop) Row(frame, verticalAlignment = Alignment.CenterVertically) {
                    ListCover(store, list, Modifier.width((m.inner * .33f).coerceAtMost(280.dp)), 14.dp)
                    Spacer(Modifier.width(28.dp))
                    Info(Modifier.weight(1f))
                } else Column(frame, horizontalAlignment = Alignment.CenterHorizontally) {
                    ListCover(store, list, Modifier.width((m.inner * .72f).coerceAtMost(300.dp)), 14.dp)
                    Spacer(Modifier.height(16.dp))
                    Info(Modifier.fillMaxWidth())
                }
            }
            if (tracks.isEmpty()) {
                item("empty") {
                    EmptyPage("musical-notes", songCount(0)) {
                        if (canAdd) MusicButton(text(Res.string.lists_add_music), { panel = Panel.ADD }, Modifier.widthIn(max = 300.dp), icon = "add")
                    }
                }
            } else {
                item("controls") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = m.edge).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Label(
                            if (editTracks && canMove) text(Res.string.lists_drag_reorder) else songCount(tracks.size),
                            Modifier.weight(1f),
                            size = 14,
                            color = muted,
                        )
                        if (canAdd) IconAction("add-circle", text(Res.string.lists_add_music), tint = accent) { panel = Panel.ADD }
                        if (!editTracks && tracks.size > 1) {
                            val sortItems = listOf(
                                text(Res.string.lists_playlist_order),
                                text(Res.string.lists_title),
                                text(Res.string.lists_artist),
                                text(Res.string.lists_album),
                                text(Res.string.lists_release_year),
                                text(Res.string.lists_reverse),
                            ).mapIndexed { i, label ->
                                ListMenuItem(label, selected = sort == i) { sort = i }
                            }
                            ListOptions(sortItems, "swap-vertical", text(Res.string.lists_sort), tint = accent)
                        }
                        if (!editTracks && (canRemove || canMove)) {
                            IconAction("reorder-three", text(Res.string.lists_edit_songs), tint = accent) { sort = 0; editing = true }
                        }
                    }
                    MochiHorizontalDivider(Modifier.padding(horizontal = m.edge), Dp.Hairline, hairline)
                }
            }
            itemsIndexed(shown, key = { _, entry -> entry }) { index, entry ->
                val track = tracks[entry]
                val active = drag.key == entry
                val showRemove = editTracks && canRemove && store.allowed(Action.REMOVE_TRACK, list, track)
                val lifted = if (active) Modifier.zIndex(1f).graphicsLayer { translationY = drag.offset() } else Modifier
                val play = if (track == null) Modifier else Modifier.browseClick(menu = { store.menu(track) }) {
                    store.play(track, queue, playbackSlots[entry])
                    if (track.video && store.can(Action.PLAY, track)) store.showPlayer = true
                }
                val trackInset = if (editTracks) 4.dp else 0.dp
                val dividerStart = (if (showRemove) 48.dp else 0.dp) + (if (track != null) trackTitleInset + trackInset else 0.dp)
                BrowseRow(
                    modifier = Modifier.refreshItem(track).then(lifted), edge = m.edge, minHeight = 62.dp,
                    interaction = when {
                        active -> Modifier.background(MochiTheme.colorScheme.surfaceContainerHigh)
                        editTracks -> Modifier
                        else -> play
                    },
                    dividerStart = dividerStart.takeIf { !active && index < shown.lastIndex },
                ) {
                    if (showRemove) {
                        IconAction("remove-circle", text(Res.string.lists_remove_song), tint = MochiTheme.colorScheme.error) {
                            store.changeList(list, Action.REMOVE_TRACK) { current ->
                                check(current.tracks == list.tracks) { text(Res.string.lists_edit_conflict) }
                                current.copy(tracks = current.tracks.toMutableList().apply { removeAt(entry) })
                            }
                        }
                    }
                    if (track == null) Label(text(Res.string.lists_track_unavailable), Modifier.weight(1f), color = muted)
                    else {
                        val trackClick = if (editTracks && !active) Modifier.clip(rowShape).then(play) else Modifier
                        TrackInfo(track, Modifier.weight(1f).then(trackClick).padding(horizontal = trackInset),
                            store.current?.id == track.id && (playingSlot == null || playingSlot == playbackSlots[entry]))
                        if (!editTracks) {
                            if (m.desktop) {
                                Label(track.album, Modifier.weight(.7f).padding(horizontal = 12.dp), 14, muted)
                                Label(track.durationLabel(), Modifier.padding(start = 8.dp), size = 13, color = muted)
                            }
                            if (shared && store.allowed(Action.REACT, list, track)) Reaction(store, list, track)
                            IconAction("ellipsis-horizontal", text(Res.string.lists_song_options)) { store.menu(track) }
                        }
                    }
                    if (editTracks && canMove) DragHandle(drag, entry, ::commit)
                }
            }
            if (!editTracks && canAdd && store.source.recommendations && store.can(Action.SUGGEST)) {
                val ids = list.tracks.toSet()
                val suggestions = store.tracks.filter { it.ref.kind == Kind.SONG && it.id !in ids && store.allowed(Action.ADD_TRACK, list, it) }
                    .sortedByDescending { it.preview && store.can(Action.PREVIEW, it) }.take(5)
                if (suggestions.isNotEmpty()) item { SectionTitle(text(Res.string.lists_suggestions)) }
                itemsIndexed(suggestions, key = { _, track -> "suggest:${track.id}" }) { index, track ->
                    val active = store.current?.id == track.id && store.playback.playing
                    val preview = store.can(Action.PREVIEW, track)
                    val play = { if (active) store.toggle() else store.play(track) }
                    BrowseRow(edge = m.edge, minHeight = 62.dp, interaction = Modifier.browseClick(onClick = play),
                        dividerStart = trackTitleInset.takeIf { index < suggestions.lastIndex }) {
                        TrackInfo(track, Modifier.weight(1f), active)
                        if (preview) IconAction(if (active) "pause-circle" else "play-circle", if (active) text(Res.string.lists_pause) else text(Res.string.lists_preview),
                            tint = accent, onClick = play)
                        IconAction("add", text(Res.string.lists_add_song), tint = accent) { store.append(list, track) }
                    }
                }
            }
        }
    }
    val close = { panel = null }
    when (panel) {
        Panel.EDIT -> EditList(store, close, list)
        Panel.ADD -> TrackPicker(store, close, list)
        Panel.COLLAB -> Collaboration(store, list, close)
        Panel.PIN -> Form(text(Res.string.lists_pin_behavior), close, initial = MochiSheetDetent.Medium) {
            MochiListSection(Modifier.selectableGroup(), animateHeight = false) {
                val modes = listOf("open" to text(Res.string.lists_open), "play" to text(Res.string.lists_play),
                    "shuffle" to text(Res.string.lists_shuffle))
                modes.forEach { (mode, label) ->
                    if (mode == "open" || (queue.isNotEmpty() && store.can(if (mode == "play") Action.PLAY else Action.SHUFFLE))) {
                        val checked = pinned && (store.library.pinModes[pin] ?: "open") == mode
                        MochiListRow(label, checked = checked, selected = checked, role = Role.RadioButton, onClick = {
                            store.writeLibrary(Action.PIN, { lib ->
                                check(pin in lib.pins || lib.pins.size < store.source.capabilities.pinLimit) { text(Res.string.lists_pin_limit) }
                                lib.copy(pins = (lib.pins + pin).distinct(), pinModes = lib.pinModes + (pin to mode))
                            }) {
                                if (!pinned && pin in store.library.pins && store.downloadPinned && queue.any { store.can(Action.DOWNLOAD, it) }) {
                                    store.downloadAll(queue)
                                }
                            }
                            close()
                        })
                    }
                }
            }
            if (pinned) MochiListSection(animateHeight = false) {
                MochiListRow(text(Res.string.lists_unpin), destructive = true, onClick = {
                    store.update(Action.PIN) { it.copy(pins = it.pins - pin, pinModes = it.pinModes - pin) }
                    close()
                })
            }
        }
        Panel.DELETE -> Confirm(text(Res.string.lists_delete_playlist_title), text(Res.string.lists_delete_playlist_message, list.title), text(Res.string.lists_delete), close) {
            store.writeLibrary(Action.DELETE_LIST, { lib ->
                lib.copy(lists = lib.lists.filterNot { it.id == list.id }, pins = lib.pins - pin, pinModes = lib.pinModes - pin)
            }) {
                if (store.page == PageId.PLAYLIST && store.arg == list.id) store.back()
            }
        }
        null -> Unit
    }
}

/** Entries use their original slot, not track ID: a duplicate has its own drag and removal target. */
private class DragOrder(val state: LazyListState, val count: Int) {
    var order by mutableStateOf<List<Int>?>(null)
    var key by mutableStateOf<Int?>(null)
    private var top by mutableFloatStateOf(0f)
    private val item get() = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
    fun start(entry: Int) {
        key = entry
        top = item?.offset?.toFloat() ?: 0f
        order = (0 until count).toList()
    }
    fun offset() = top - (item?.offset ?: 0)
    fun move(delta: Float) {
        val active = item ?: return
        val slots = order ?: return
        val layout = state.layoutInfo
        // Keep the dragged center within the viewport, including when the pointer leaves it.
        val half = active.size / 2f
        val end = (layout.viewportEndOffset - layout.afterContentPadding).coerceAtLeast(active.size)
        top = (top + delta).coerceIn(1f - half, end - half - 1f)
        val center = top + half
        val over = layout.visibleItemsInfo.firstOrNull {
            it.key is Int && center >= it.offset && center < it.offset + it.size
        } ?: return
        val from = slots.indexOf(active.key as Int)
        val to = slots.indexOf(over.key as Int)
        if (from >= 0 && to >= 0 && from != to) order = slots.toMutableList().apply { add(to, removeAt(from)) }
    }
    suspend fun edgeScroll() {
        val visible = state.layoutInfo
        val height = item?.size ?: return
        val end = visible.viewportEndOffset - visible.afterContentPadding
        val distance = when {
            top < 0 -> top
            top + height > end -> top + height - end
            else -> return
        }
        val limit = height * .18f
        state.scrollBy(distance.coerceIn(-limit, limit))
        move(0f)
    }
    fun reset() { key = null; order = null }
}

@Composable
private fun DragHandle(drag: DragOrder, entry: Int, commit: (List<Int>) -> Unit) {
    val save by rememberUpdatedState(commit)
    fun shift(target: Int): Boolean {
        if (target !in 0 until drag.count) return false
        save((0 until drag.count).toMutableList().apply { add(target, removeAt(entry)) })
        return true
    }
    Box(Modifier.size(48.dp).semantics {
        contentDescription = text(Res.string.lists_drag_reorder)
        customActions = buildList {
            if (entry > 0) add(CustomAccessibilityAction(text(Res.string.lists_move_up)) { shift(entry - 1) })
            if (entry < drag.count - 1) add(CustomAccessibilityAction(text(Res.string.lists_move_down)) { shift(entry + 1) })
        }
    }.pointerInput(drag, entry) {
        detectVerticalDragGestures(onDragStart = { drag.start(entry) }, onDragCancel = drag::reset,
            onDragEnd = { drag.order?.let(save); drag.reset() }) { change, delta -> change.consume(); drag.move(delta) }
    }, contentAlignment = Alignment.Center) { Glyph("reorder-three", tint = muted, size = 24.dp) }
}
