package dev.mochiplay.app.lists

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import ui.feice.mochi.basic.*
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.*
import dev.mochiplay.app.browse.*
import dev.mochiplay.provider.*
import kotlinx.collections.immutable.toImmutableList

@Composable
fun ListsScreen(store: AppStore, wide: Boolean, modifier: Modifier = Modifier, bottomPadding: Dp = 0.dp,
                route: Route = store.currentRoute) {
    BoxWithConstraints(modifier) {
        val size = BrowseSize(maxWidth, wide, store.highContrast, ui.feice.mochi.anim.mochiReduceMotion())
        CompositionLocalProvider(LocalBrowseSize provides size) {
            key(route) {
                when (route.page) {
                    PageId.PLAYLISTS -> LibraryLists(store, bottomPadding)
                    PageId.PLAYLIST -> {
                        val list = store.library.lists.find { it.id == route.arg }
                        if (list != null) PlaylistDetail(store, list, bottomPadding)
                        else Column(Modifier.fillMaxSize()) {
                            TopLine(store)
                            if (store.loading) MochiProgressBar(Modifier.fillMaxWidth())
                            else EmptyPage("musical-notes", text(Res.string.lists_unavailable)) {
                                MusicButton(text(Res.string.lists_all_playlists), { store.go(PageId.PLAYLISTS) }, Modifier.widthIn(max = 300.dp))
                            }
                        }
                    }
                    PageId.SOCIAL -> Friends(store, bottomPadding)
                    else -> Unit
                }
            }
        }
    }
}

internal data class ListMenuItem(
    val title: String,
    val icon: String? = null,
    val selected: Boolean = false,
    val destructive: Boolean = false,
    val divider: Boolean = false,
    val action: () -> Unit,
)

internal fun List<ListMenuItem>.toMochiItems() = map { item ->
    MochiItem(
        label = item.title,
        destructive = item.destructive || item.icon == "trash" || item.icon == "remove-circle",
        icon = if (item.icon == null) null else ({ tint -> Glyph(item.icon, size = 20.dp, tint = tint) }),
        divider = item.divider,
        checked = item.selected,
    )
}.toImmutableList()

internal fun Modifier.listSecondaryPress(open: () -> Unit) = pointerInput(open) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                open()
            }
        }
    }
}

@Composable
internal fun listDoneBarColors(): MochiButtonColors {
    val cs = MochiTheme.colorScheme
    val neutral = MochiButtonDefaults.barColors()
    return remember(cs, neutral) {
        MochiButtonColors(
            container = cs.primary,
            content = cs.onPrimary,
            outline = Color.Transparent,
            pressedContainer = Color.Transparent,
            glow = Color.White.copy(alpha = if (cs.isDark) 0.22f else 0.24f),
            disabledContainer = neutral.container,
            disabledContent = cs.onSurface.copy(alpha = 0.38f),
        )
    }
}

@Composable
internal fun ListBarDoneButton(enabled: Boolean = true, onClick: () -> Unit) {
    val label = text(Res.string.lists_done)
    MochiBarIconButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = label },
        enabled = enabled,
        colors = listDoneBarColors(),
    ) {
        Glyph("checkmark", size = 22.dp, tint = LocalContentColor.current)
    }
}

@Composable
internal fun ListOptions(
    choices: List<ListMenuItem>,
    icon: String = "ellipsis-horizontal",
    label: String = text(Res.string.browse_options),
    tint: Color? = null,
) {
    if (choices.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val resolvedTint = tint ?: LocalContentColor.current
    val behavior = remember {
        MochiDropdownDefaults.iconBehavior().copy(itemLayout = MochiItemLayout.Ios, trigger = MochiTrigger.LongPress)
    }
    MochiIconDropdown(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        items = choices.toMochiItems(),
        onItemClick = { choices[it].action() },
        selectedIndex = choices.indexOfFirst { it.selected },
        modifier = Modifier.semantics { contentDescription = label }.listSecondaryPress { expanded = true },
        behavior = behavior,
        menuWidth = 286.dp,
        colors = MochiDropdownDefaults.iconDropdownColors(buttonColor = Color.Transparent, buttonContentColor = resolvedTint),
    ) { Glyph(icon, size = 22.dp, tint = resolvedTint) }
}

@Composable
internal fun ListBarMenu(
    choices: List<ListMenuItem>,
    icon: String = "ellipsis-horizontal",
    label: String = text(Res.string.browse_options),
) {
    if (choices.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    MochiBarIconDropdown(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        items = choices.toMochiItems(),
        onItemClick = { choices[it].action() },
        selectedIndex = choices.indexOfFirst { it.selected },
        modifier = Modifier.semantics { contentDescription = label }.listSecondaryPress { expanded = true },
    ) { Glyph(icon, size = 20.dp, tint = LocalContentColor.current) }
}

@Composable
internal fun TopLine(store: AppStore, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    val m = LocalBrowseSize.current
    val backLabel = text(Res.string.lists_back)
    val chrome = LocalWindowChrome.current
    val bar = if (chrome == null) modifier.fillMaxWidth().padding(horizontal = m.edge, vertical = 4.dp).heightIn(min = 52.dp)
        else modifier.fillMaxWidth().height(DesktopBarHeight).padding(horizontal = DesktopBarInset)
    Row(
        bar,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MochiBarIconButton(
            onClick = { store.back() },
            modifier = Modifier.semantics { contentDescription = backLabel },
        ) {
            Arrow(back = true, tint = LocalContentColor.current, size = 22.dp)
        }
        if (chrome == null) Spacer(Modifier.weight(1f)) else WindowDragArea(Modifier.weight(1f).fillMaxHeight())
        trailing()
        if (chrome != null) Spacer(Modifier.width(chrome.controlsInset + 10.dp))
    }
}

@Composable
internal fun LargeTitle(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = LocalBrowseSize.current.edge).padding(top = 6.dp, bottom = 14.dp)
            .semantics { heading() },
        style = pageTitleStyle(),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

internal fun songCount(count: Int): String = if (count == 1) text(Res.string.lists_track_one)
    else text(Res.string.lists_track_count, count)

internal fun AppStore.role(id: String): String? = community.roles["$id:${source.account}"]

/** Global capability, the actual library object and the active member's role all have to agree. */
internal fun AppStore.allowed(action: Action, list: Playlist, track: Track? = null): Boolean {
    if (!can(action, track)) return false
    val role = role(list.id)
    if (list.id in community.members && role != "owner") {
        when (action) {
            Action.ADD_TRACK, Action.REMOVE_TRACK, Action.REORDER_LIST -> if (role != "editor") return false
            Action.RENAME_LIST, Action.EDIT_COVER, Action.DELETE_LIST, Action.FOLDERS,
            Action.COLLABORATE, Action.END_COLLABORATION, Action.APPROVE, Action.INVITE -> return false
            else -> Unit
        }
    }
    val ref = MediaRef(provider.id, list.id, Kind.PLAYLIST, source.account, source.region, "library")
    return provider.availability(action, Context(network = network, subject = ref)).enabled
}

internal fun AppStore.changeList(list: Playlist, action: Action, change: (Playlist) -> Playlist) {
    update(action) { lib ->
        lib.copy(lists = lib.lists.map { current ->
            if (current.id != list.id) current else {
                check(allowed(action, current)) { text(Res.string.lists_cannot_edit) }
                change(current)
            }
        })
    }
}

@Composable
internal fun ListCover(store: AppStore, list: Playlist, modifier: Modifier, radius: Dp = 10.dp) {
    val paths = remember(store.tracks, list.tracks, list.cover) {
        list.cover?.let { listOf(it) } ?: list.tracks.asSequence().mapNotNull { store.track(it)?.cover }
            .distinct().take(4).toList()
    }
    Box(modifier.aspectRatio(1f).clip(RoundedCornerShape(radius)).background(well), contentAlignment = Alignment.Center) {
        when {
            paths.isEmpty() -> BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val glyphSize = (minOf(maxWidth, maxHeight) * 0.42f).coerceIn(18.dp, 48.dp)
                Glyph("musical-notes", size = glyphSize, tint = muted)
            }
            paths.size < 4 -> Art(paths.first(), Modifier.fillMaxSize(), 0.dp)
            else -> Column(Modifier.fillMaxSize()) {
                repeat(2) { row ->
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        repeat(2) { col -> Art(paths[2 * row + col], Modifier.weight(1f).fillMaxHeight(), 0.dp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryLists(store: AppStore, bottom: Dp) {
    val lib = store.library
    val m = LocalBrowseSize.current
    var order by rememberSaveable { mutableIntStateOf(0) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var createHere by remember { mutableStateOf(false) }
    var folderEditor by remember { mutableStateOf(false) }
    var removeFolder by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val current = folder?.takeIf { it in lib.folders }
    val lists = remember(lib.lists, current, order) {
        val filtered = lib.lists.filter { current == null || it.folder == current }
        when (order) {
            1 -> filtered.sortedBy { it.title.lowercase() }
            2 -> filtered.sortedByDescending { it.tracks.size }
            else -> filtered.asReversed()
        }
    }
    val folders = store.can(Action.FOLDERS)
    val create = store.can(Action.CREATE_LIST)
    val social = store.can(Action.SOCIAL)
    val index = store.catalogIndex
    val browser = Browser(store, index, m, Route(PageId.PLAYLISTS))
    val menuItems = buildList {
        listOf(
            text(Res.string.lists_recently_added),
            text(Res.string.lists_title),
            text(Res.string.lists_song_count_sort),
        ).forEachIndexed { i, name ->
            add(ListMenuItem(name, selected = i == order) { order = i })
        }
        if (folders) {
            add(ListMenuItem(text(Res.string.lists_new_folder), "folder-open", divider = true) { folder = null; folderEditor = true })
            if (current != null) {
                add(ListMenuItem(text(Res.string.lists_rename_folder), "pencil") { folderEditor = true })
                add(ListMenuItem(text(Res.string.lists_delete_folder), "trash", destructive = true) { removeFolder = true })
            }
        }
    }
    val sortFoldersLabel = text(Res.string.lists_sort_folders)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val collapse = rememberCollapseProgress(listState)
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    GlassTopBarScaffold(
        edge = m.edge,
        progress = collapse,
        title = text(Res.string.lists_playlists),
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
            if (social || create) {
                MochiBarGroup {
                    if (social) {
                        val friendsLabel = text(Res.string.lists_friends)
                        MochiBarGroupItem(
                            onClick = { store.go(PageId.SOCIAL) },
                            modifier = Modifier.semantics { contentDescription = friendsLabel },
                        ) { Glyph("people", size = 20.dp, tint = LocalContentColor.current) }
                    }
                    if (create) {
                        val newLabel = text(Res.string.lists_new_playlist)
                        MochiBarGroupItem(
                            onClick = { createHere = true },
                            modifier = Modifier.semantics { contentDescription = newLabel },
                        ) { Glyph("add", size = 22.dp, tint = LocalContentColor.current) }
                    }
                    MochiBarGroupDropdownItem(
                        expanded = menuExpanded,
                        onExpandedChange = { menuExpanded = it },
                        items = menuItems.toMochiItems(),
                        onItemClick = { menuItems[it].action() },
                        selectedIndex = menuItems.indexOfFirst { it.selected },
                        modifier = Modifier.semantics { contentDescription = sortFoldersLabel }
                            .listSecondaryPress { menuExpanded = true },
                    ) { Glyph("ellipsis-horizontal", size = 20.dp, tint = LocalContentColor.current) }
                }
            } else {
                ListBarMenu(menuItems, label = sortFoldersLabel)
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(top = statusTop + topBarContentPadding(60.dp), bottom = bottom + 24.dp)) {
            item {
                LargeTitle(text(Res.string.lists_playlists))
                if (lib.folders.isNotEmpty()) {
                    LazyRow(Modifier.padding(bottom = 16.dp), contentPadding = PaddingValues(horizontal = m.edge),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(null) + lib.folders) { name ->
                            val active = current == name
                            MochiButton(onClick = { folder = name }, modifier = Modifier.semantics { selected = active },
                                style = if (active) MochiButtonStyle.Filled else MochiButtonStyle.Tonal,
                                minHeight = 48.dp, contentPadding = PaddingValues(horizontal = 16.dp),
                                behavior = MochiButtonDefaults.behavior(yieldToScroll = true)) {
                                if (name != null) {
                                    Glyph("folder", size = 16.dp, tint = LocalContentColor.current)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(name ?: text(Res.string.lists_all), Modifier.widthIn(max = 200.dp),
                                    style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (lists.isEmpty()) item {
                EmptyPage("musical-notes", if (current == null) text(Res.string.lists_empty) else text(Res.string.lists_folder_empty)) {
                    if (create) MusicButton(text(Res.string.lists_new_playlist), { createHere = true }, Modifier.widthIn(max = 300.dp), icon = "add")
                }
            }
            tiles(lists, m, m.squareColumns, 22.dp) { list ->
                ChoiceContext(browser.recordOptions(index.record(list), includeOpen = true)) {
                    Column(Modifier.fillMaxWidth().refreshItem(list).clip(RoundedCornerShape(10.dp)).browseClick {
                        store.go(PageId.PLAYLIST, list.id)
                    }.padding(5.dp)) {
                        ListCover(store, list, Modifier.fillMaxWidth())
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (list.id in store.community.members) {
                                val sharedLabel = text(Res.string.lists_collaborative_playlist)
                                Glyph("people", Modifier.padding(end = 5.dp).semantics { contentDescription = sharedLabel }, 15.dp, accent)
                            }
                            Label(list.title, Modifier.weight(1f), 15, weight = FontWeight.Medium)
                            if ("list:${list.id}" in lib.pins) {
                                val pinnedLabel = text(Res.string.lists_pin)
                                Glyph("pin", Modifier.padding(start = 4.dp).semantics { contentDescription = pinnedLabel }, size = 14.dp, tint = muted)
                            }
                        }
                        val count = songCount(list.tracks.size)
                        Label(list.folder?.let { text(Res.string.lists_folder_count, it, count) } ?: count, size = 13, color = muted)
                    }
                }
            }
        }
    }
    if (createHere && create) EditList(store, { createHere = false }, folder = current.takeIf { folders })
    if (folderEditor) FolderEditor(store, current, { folderEditor = false }) { folder = it }
    if (removeFolder && current != null) Confirm(text(Res.string.lists_delete_folder_title), text(Res.string.lists_delete_folder_message), text(Res.string.lists_delete), { removeFolder = false }) {
        store.update(Action.FOLDERS) { it.replaceFolder(current, null) }
    }
}

private fun Library.replaceFolder(old: String?, new: String?): Library = if (old == null) copy(folders = folders + requireNotNull(new))
else copy(folders = folders.mapNotNull { if (it == old) new else it },
    lists = lists.map { if (it.folder == old) it.copy(folder = new) else it })

@Composable
private fun FolderEditor(store: AppStore, current: String?, close: () -> Unit, select: (String) -> Unit) {
    var name by remember { mutableStateOf(current.orEmpty()) }
    val clean = name.trim()
    val exists = clean != current && clean in store.library.folders
    val placeholder = text(Res.string.lists_folder_name)
    Form(if (current == null) text(Res.string.lists_new_folder) else text(Res.string.lists_rename_folder), close,
        enabled = clean.isNotEmpty() && !exists && current != clean, initial = MochiSheetDetent.Medium, save = {
            store.writeLibrary(Action.FOLDERS, { it.replaceFolder(current, clean) }) { select(clean) }
        }) {
        MochiTextField(
            name, { name = it },
            Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
            placeholder = placeholder,
            error = if (exists) text(Res.string.lists_folder_exists) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            shape = RoundedCornerShape(12.dp),
        )
    }
}
