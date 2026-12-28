package dev.mochiplay.app.lists

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.*
import dev.mochiplay.app.browse.*
import dev.mochiplay.provider.*
import kotlin.uuid.Uuid
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.*
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListLeadingStyle
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection

@Composable
internal fun InlineAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    MochiButton(
        onClick,
        modifier,
        style = MochiButtonStyle.Text,
        minHeight = 48.dp,
        contentPadding = PaddingValues(horizontal = 12.dp),
        behavior = MochiButtonDefaults.behavior(yieldToScroll = true),
    ) {
        Text(
            label,
            style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ListSheet(
    title: String, close: () -> Unit, enabled: Boolean = true, save: (() -> Unit)? = null,
    initial: MochiSheetDetent = MochiSheetDetent.Large,
    body: @Composable (@Composable () -> Unit) -> Unit,
) {
    val state = rememberMochiSheetState(initial = initial)
    val closeLabel = text(Res.string.lists_close)
    LaunchedEffect(state) { state.show() }
    MochiSheet(state, MochiSheetPresentation.Adaptive, onDismiss = close, centeredMaxWidth = 510.dp) {
        body {
            MochiSheetHeader(
                title,
                Modifier.semantics { paneTitle = title },
                navigationIcon = {
                    MochiBarIconButton(
                        onClick = state::hide,
                        modifier = Modifier.semantics { contentDescription = closeLabel },
                    ) {
                        Glyph("close", size = 20.dp, tint = LocalContentColor.current)
                    }
                },
                actions = {
                    if (save != null) {
                        ListBarDoneButton(enabled = enabled) {
                            save()
                            state.hide()
                        }
                    }
                },
            )
        }
    }
}

@Composable
internal fun Form(
    title: String, close: () -> Unit, enabled: Boolean = true, save: (() -> Unit)? = null,
    initial: MochiSheetDetent = MochiSheetDetent.Large, content: @Composable ColumnScope.() -> Unit,
) {
    ListSheet(title, close, enabled, save, initial) { header ->
        MochiSheetScaffold(header, verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable
private fun PickerSheet(
    title: String, close: () -> Unit, search: (@Composable () -> Unit)? = null, content: LazyListScope.() -> Unit,
) {
    ListSheet(title, close) { header ->
        MochiLazySheetScaffold(header = {
            Column {
                header()
                if (search != null) {
                    Box(Modifier.padding(horizontal = MochiButtonDefaults.BarHorizontalPadding, vertical = 6.dp)) {
                        search()
                    }
                }
            }
        }, verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

@Composable
internal fun Confirm(
    title: String, message: String, action: String, close: () -> Unit, destructive: Boolean = true, confirm: () -> Unit,
) {
    MochiDialog(visible = true, onDismissRequest = close, title = title, message = message,
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.lists_cancel), MochiDialogActionRole.Cancel),
            MochiDialogAction(action, if (destructive) MochiDialogActionRole.Destructive else MochiDialogActionRole.Primary,
                onClick = confirm),
        ))
}

@Composable
fun ListDialog(store: AppStore) {
    val mode = store.dialog
    if (mode != DialogId.CREATE_LIST && mode != DialogId.ADD_TO_LIST) return
    val chosen = if (mode == DialogId.ADD_TO_LIST) store.selected else null
    val close = { store.dialog = null }
    val metrics = BrowseSize(400.dp, false, store.highContrast, store.reduceMotion)
    CompositionLocalProvider(LocalBrowseSize provides metrics) {
        key(mode, chosen?.ref, store.provider.id, store.source.account) {
            var create by remember { mutableStateOf(mode == DialogId.CREATE_LIST) }
            when {
                mode == DialogId.ADD_TO_LIST && (chosen == null || !store.can(Action.ADD_TRACK, chosen)) ->
                    Form(text(Res.string.lists_add_to_playlist), close) { Text(text(Res.string.lists_song_cannot_add)) }
                create && store.can(Action.CREATE_LIST) -> EditList(store, close, seed = chosen)
                chosen != null -> AddToList(store, chosen, close) { create = true }
                else -> Form(text(Res.string.lists_new_playlist), close) { Text(text(Res.string.lists_library_read_only)) }
            }
        }
    }
}

@Composable
private fun AddToList(store: AppStore, track: Track, close: () -> Unit, create: () -> Unit) {
    val lists = store.library.lists.filter { store.allowed(Action.ADD_TRACK, it, track) }.asReversed()
    var duplicate by remember { mutableStateOf<Playlist?>(null) }
    PickerSheet(text(Res.string.lists_add_to_playlist), close) {
        item {
            TrackInfo(track, Modifier.padding(bottom = 8.dp))
            MochiHorizontalDivider(color = hairline, thickness = Dp.Hairline)
        }
        if (store.can(Action.CREATE_LIST)) item {
            MochiListCard(Modifier.padding(vertical = 4.dp)) {
                MochiListRow(text(Res.string.lists_new_playlist), onClick = create,
                    leading = { Glyph("add-circle", size = 22.dp, tint = accent) }, chevron = true)
            }
        }
        if (lists.isEmpty()) item {
            Label(text(Res.string.lists_none_editable), Modifier.fillMaxWidth().padding(vertical = 24.dp),
                color = muted, lines = 2, align = TextAlign.Center)
        }
        items(lists, key = { it.id }) { list ->
            val count = songCount(list.tracks.size)
            MochiListRow(list.title, subtitle = list.folder?.let { text(Res.string.lists_folder_count, it, count) } ?: count,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)),
                leading = { ListCover(store, list, Modifier.width(48.dp), 6.dp) },
                leadingSize = 48.dp, leadingStyle = MochiListLeadingStyle.Tile,
                checked = track.id in list.tracks, onClick = {
                    if (track.id in list.tracks) duplicate = list else {
                        store.append(list, track)
                        close()
                    }
                })
            MochiHorizontalDivider(Modifier.padding(start = 76.dp), Dp.Hairline, hairline)
        }
    }
    duplicate?.let { Duplicate(store, it, track, { duplicate = null }, close) }
}

internal fun AppStore.append(list: Playlist, track: Track) {
    if (allowed(Action.ADD_TRACK, list, track)) changeList(list, Action.ADD_TRACK) { it.copy(tracks = it.tracks + track.id) }
}

@Composable
internal fun Duplicate(store: AppStore, list: Playlist, track: Track, cancel: () -> Unit, added: () -> Unit) {
    Confirm(text(Res.string.lists_duplicate_title), text(Res.string.lists_duplicate_message, track.title, list.title), text(Res.string.lists_add_again), cancel, false) {
        store.append(list, track)
        added()
    }
}

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
@Composable
internal fun EditList(store: AppStore, close: () -> Unit, original: Playlist? = null, seed: Track? = null, folder: String? = null) {
    val draft = remember { original ?: Playlist(Uuid.random().toString(), "", listOfNotNull(seed?.id), folder = folder) }
    var title by remember { mutableStateOf(draft.title) }
    var description by remember { mutableStateOf(draft.description) }
    var art by remember { mutableStateOf(draft.cover) }
    var destination by remember { mutableStateOf(draft.folder) }
    val rename = original == null || store.allowed(Action.RENAME_LIST, draft)
    val covers = if (original == null) store.can(Action.EDIT_COVER) else store.allowed(Action.EDIT_COVER, draft)
    val move = if (original == null) store.can(Action.FOLDERS) else store.allowed(Action.FOLDERS, draft)
    var folderMenuOpen by remember { mutableStateOf(false) }
    Form(if (original == null) text(Res.string.lists_new_playlist) else text(Res.string.lists_edit_playlist), close,
        enabled = !rename || title.isNotBlank(), save = {
        val next = draft.copy(title = title.trim(), description = description.trim(), cover = art, folder = destination)
        if (original == null) {
            if (seed == null || store.can(Action.ADD_TRACK, seed)) {
                store.update(Action.CREATE_LIST) { it.copy(lists = it.lists + next) }
            }
        } else {
            if (rename && (draft.title != next.title || draft.description != next.description))
                store.changeList(draft, Action.RENAME_LIST) { it.copy(title = next.title, description = next.description) }
            if (covers && draft.cover != next.cover) store.changeList(draft, Action.EDIT_COVER) { it.copy(cover = next.cover) }
            if (move && draft.folder != next.folder) store.changeList(draft, Action.FOLDERS) { it.copy(folder = next.folder) }
        }
    }) {
        ListCover(store, draft.copy(cover = art), Modifier.align(Alignment.CenterHorizontally).width(144.dp), 14.dp)
        if (rename) {
            val namePlaceholder = text(Res.string.lists_playlist_name)
            val descPlaceholder = text(Res.string.lists_description)
            MochiListSection(animateHeight = false) {
                MochiListTextFieldRow(
                    title, { title = it },
                    Modifier.semantics { contentDescription = namePlaceholder },
                    placeholder = namePlaceholder,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                MochiListTextFieldRow(
                    description, { description = it },
                    Modifier.semantics { contentDescription = descPlaceholder },
                    placeholder = descPlaceholder,
                    singleLine = false,
                    maxLines = 5,
                )
            }
        }
        if (covers) {
            val options = remember(store.tracks, draft.cover) { (listOfNotNull(draft.cover) + store.tracks.mapNotNull { it.cover }).distinct() }
            if (options.isNotEmpty()) {
                val coverLabel = text(Res.string.lists_choose_cover)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Label(coverLabel, Modifier.padding(horizontal = 4.dp), size = 15, weight = FontWeight.SemiBold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            val autoSelected = art == null
                            Box(
                                Modifier.widthIn(min = 56.dp).height(56.dp).clip(RoundedCornerShape(8.dp)).background(well)
                                    .then(if (autoSelected) Modifier.border(2.dp, accent, RoundedCornerShape(8.dp)) else Modifier)
                                    .semantics { selected = autoSelected }
                                    .browseClick { art = null },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text(Res.string.lists_automatic),
                                    color = if (autoSelected) accent else LocalContentColor.current,
                                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                )
                            }
                        }
                        items(options) { path ->
                            val isSelected = art == path
                            Box(
                                Modifier.size(56.dp).clip(RoundedCornerShape(8.dp))
                                    .then(if (isSelected) Modifier.border(2.dp, accent, RoundedCornerShape(8.dp)) else Modifier)
                                    .semantics {
                                        contentDescription = coverLabel
                                        selected = isSelected
                                    }
                                    .browseClick { art = path },
                                contentAlignment = Alignment.Center,
                            ) {
                                Art(path, Modifier.fillMaxSize(), 0.dp)
                                if (isSelected) {
                                    Glyph("checkmark", Modifier.background(accent, CircleShape).padding(3.dp),
                                        16.dp, MochiTheme.colorScheme.onPrimary)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (move && store.library.folders.isNotEmpty()) {
            val folderChoices = listOf(null) + store.library.folders
            val folderItems = folderChoices.map { name ->
                ListMenuItem(name ?: text(Res.string.lists_no_folder), selected = destination == name) { destination = name }
            }
            val folderBehavior = remember {
                MochiDropdownDefaults.behavior(align = MochiAlign.End, itemLayout = MochiItemLayout.Ios, liquidCover = false)
            }
            MochiListSection(animateHeight = false) {
                MochiListRow(
                    title = text(Res.string.lists_move_to_folder),
                    value = destination ?: text(Res.string.lists_no_folder),
                    leading = { Glyph("folder", size = 20.dp, tint = accent) },
                    onClick = { folderMenuOpen = true },
                    trailing = {
                        Box {
                            Glyph("chevron-expand", size = 16.dp, tint = muted)
                            if (folderMenuOpen) {
                                MochiDropdown(
                                    expanded = true,
                                    onExpandedChange = { if (!it) folderMenuOpen = false },
                                    items = folderItems.toMochiItems(),
                                    onItemClick = { folderItems[it].action() },
                                    selectedIndex = folderChoices.indexOf(destination),
                                    behavior = folderBehavior,
                                    menuWidth = 264.dp,
                                    modifier = Modifier.clearAndSetSemantics {},
                                    colors = MochiDropdownDefaults.dropdownColors(buttonColor = Color.Transparent),
                                    buttonPadding = PaddingValues(0.dp),
                                    buttonMinWidth = 1.dp,
                                    buttonMinHeight = 1.dp,
                                ) {}
                            }
                        }
                    },
                )
            }
        }
        if (seed != null) {
            MochiListSection(animateHeight = false) {
                TrackInfo(seed, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
            }
        }
    }
}

private val trackCoverSize = 44.dp
private val trackGap = 12.dp
internal val trackTitleInset = trackCoverSize + trackGap

@Composable
internal fun TrackInfo(track: Track, modifier: Modifier = Modifier, active: Boolean = false) {
    Row(modifier.heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(trackGap)) {
        Art(track.cover, Modifier.size(trackCoverSize), 6.dp)
        Column(Modifier.weight(1f)) {
            Label(track.title, color = if (active) accent else LocalContentColor.current, weight = FontWeight.Medium)
            Label(track.artist, size = 14, color = muted)
        }
    }
}

@Composable
internal fun TrackPicker(store: AppStore, close: () -> Unit, list: Playlist? = null) {
    var query by remember { mutableStateOf("") }
    var duplicate by remember { mutableStateOf<Track?>(null) }
    val tracks = remember(store.tracks, query) {
        val term = query.trim()
        store.tracks.filter { !it.live && (it.title.contains(term, true) || it.artist.contains(term, true) || it.album.contains(term, true)) }
    }
    val selected = list?.tracks ?: store.community.queue
    PickerSheet(text(Res.string.lists_add_music), close, search = {
        SearchBox(query, text(Res.string.lists_search_hint), { query = it })
    }) {
        if (tracks.isEmpty()) item {
            Label(text(Res.string.lists_no_results), Modifier.fillMaxWidth().padding(vertical = 32.dp),
                color = muted, align = TextAlign.Center)
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            val allowed = if (list == null) store.can(Action.GROUP_PLAY, track) else store.allowed(Action.ADD_TRACK, list, track)
            BrowseRow(minHeight = 58.dp, interaction = Modifier.browseClick { store.play(track) },
                dividerStart = trackTitleInset.takeIf { index < tracks.lastIndex }) {
                TrackInfo(track, Modifier.weight(1f), store.current?.id == track.id)
                if (allowed) IconAction(if (track.id in selected) "checkmark-circle" else "add-circle",
                    if (track.id in selected) text(Res.string.lists_add_again) else text(Res.string.lists_add_song), tint = accent) {
                    when {
                        list == null -> store.social(Action.GROUP_PLAY, track.id, "add")
                        track.id in list.tracks -> duplicate = track
                        else -> store.append(list, track)
                    }
                }
            }
        }
    }
    if (list != null) duplicate?.let { Duplicate(store, list, it, { duplicate = null }) {} }
}
