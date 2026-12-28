package dev.mochiplay.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.app.browse.BrowseSize
import dev.mochiplay.app.browse.Browser
import dev.mochiplay.app.browse.pinnedRecord
import dev.mochiplay.app.player.AlbumColorScheme
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.Action
import org.jetbrains.compose.resources.stringResource
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.shape.mochiFocusRing
import ui.feice.mochi.theme.LocalMochiSymbolWeight
import ui.feice.mochi.theme.LocalTextStyle
import ui.feice.mochi.theme.MochiTheme

// The active album owns the window palette. Neither a departing page nor a
// previously visited album should keep tinting the sidebar after navigation.
internal class DesktopLayoutState {
    var album by mutableStateOf<AlbumColorScheme?>(null)
}

internal val LocalDesktopLayout = staticCompositionLocalOf<DesktopLayoutState?> { null }

@Composable
internal fun DesktopSidebarLayout(
    store: AppStore, tabs: List<PageId>, wide: Boolean, width: Dp, content: @Composable () -> Unit,
) {
    val layout = remember(store) { DesktopLayoutState() }
    val scroll = rememberScrollState()
    var expanded by rememberSaveable(store.source.account, store.source.region) { mutableStateOf(true) }
    Row(Modifier.fillMaxSize()) {
        if (wide) {
            SidebarSurface(layout, store.highContrast, Modifier.width(width).fillMaxHeight()) { ink, accent ->
                SidebarLinks(store, tabs, width, scroll, ink, accent, expanded) { expanded = !expanded }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            CompositionLocalProvider(LocalDesktopLayout provides layout, content = content)
        }
    }
}

@Composable
private fun SidebarSurface(
    layout: DesktopLayoutState, highContrast: Boolean, modifier: Modifier,
    content: @Composable (Color, Color) -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val album = layout.album
    val transition = tween<Color>(if (mochiReduceMotion() || highContrast) 0 else if (album == null) 155 else 280)
    val top by animateColorAsState(album?.topColor ?: colors.background, transition)
    val mid by animateColorAsState(album?.midColor ?: colors.background, transition)
    val bottom by animateColorAsState(album?.bottomColor ?: colors.background, transition)
    val gradient = remember(top, mid, bottom) {
        Brush.verticalGradient(0f to top, .45f to mid, 1f to bottom)
    }
    val acrylic = LocalWindowChrome.current?.hasFrostedBackdrop == true && MochiTheme.materials.bar != null
    val dark = mid.luminance() < .22f
    val ink = if (dark) Color.White else Color(0xFF19191B)
    val accent = when {
        highContrast || (album != null && top.luminance() in 0.11f..0.55f) -> ink
        dark -> Color(0xFF9CCAFF)
        else -> Color(0xFF0868D9)
    }
    val haze = remember(dark) {
        if (dark) Brush.horizontalGradient(listOf(Color(0xFF302D2B), Color(0xFF272627)))
        else Brush.horizontalGradient(0f to Color(0xFFF1E4D4), .42f to Color(0xFFEEECEB), 1f to Color(0xFFEEECEB))
    }
    val amount by androidx.compose.animation.core.animateFloatAsState(
        if (highContrast) 0f else if (album != null) .05f else .84f,
        tween(if (mochiReduceMotion() || highContrast) 0 else 155),
    )
    Box(modifier.drawBehind {
        if (acrylic) {
            // A neutral veil softens saturated desktop colors without tinting the labels.
            val baseAlpha = when {
                highContrast -> 1f
                dark -> .84f
                album != null -> .72f
                else -> .64f
            }
            drawRect(gradient, alpha = baseAlpha, blendMode = androidx.compose.ui.graphics.BlendMode.Src)
            drawRect(haze, alpha = amount * .55f)
        } else {
            drawRect(gradient)
            drawRect(haze, alpha = amount)
        }
    }) {
        CompositionLocalProvider(LocalMochiSymbolWeight provides FontWeight.Normal) { content(ink, accent) }
    }
}

@Composable
private fun SidebarLinks(
    store: AppStore, tabs: List<PageId>, width: Dp, scroll: ScrollState, ink: Color, accent: Color,
    expanded: Boolean, togglePins: () -> Unit,
) {
    val playlists = store.can(Action.PLAYLISTS)
    val favorites = store.can(Action.FAVORITE) || store.library.favorites.isNotEmpty()
    val videos = store.can(Action.VIDEO)
    val shortcuts = if (playlists) store.library.lists.take(6) else emptyList()
    val account = store.provider.account
    val recent = Route(PageId.SECTION, "recent")
    val selected = store.sidebarSelection { route ->
        when (route.page) {
            PageId.ARTISTS, PageId.ALBUMS, PageId.SONGS, PageId.SETTINGS -> true
            PageId.SECTION -> route == recent
            PageId.VIDEOS -> videos && route.arg == "library"
            PageId.FAVORITES -> favorites
            PageId.DOWNLOADS -> store.canManageDownloads
            PageId.PLAYLISTS -> playlists
            PageId.PLAYLIST -> shortcuts.any { it.id == route.arg }
            PageId.ACCOUNT -> account != null
            else -> false
        }
    }
    val muted = ink.copy(alpha = if (store.highContrast) .88f else .62f)
    val iconInset = 19.dp
    val iconSize = 18.dp
    @Composable fun link(page: PageId, label: String = page.label, icon: String = page.icon, arg: String = "") {
        val route = Route(page, arg)
        key(route) {
            SidebarRow(ink, store.highContrast, selected == route, { store.openDesktopDestination(route) }) {
                Spacer(Modifier.width(iconInset))
                Glyph(icon, size = iconSize, tint = accent, filled = false)
                SidebarLabel(label, ink, selected == route)
            }
        }
    }
    Column(Modifier.fillMaxSize().selectableGroup().padding(horizontal = 10.dp)) {
        WindowDragArea(Modifier.fillMaxWidth().height(42.dp))
        val scrollArea = Modifier.weight(1f)
        val faded = if (store.highContrast) scrollArea else scrollArea.mochiScrollFadeMask(scroll, 14.dp)
        Column(faded.verticalScroll(scroll)) {
            if (PageId.SEARCH in tabs) link(PageId.SEARCH)
            tabs.forEach { if (it != PageId.SEARCH && it != PageId.LIBRARY) link(it) }
            Spacer(Modifier.height(13.dp))
            // Keep the library overview available without duplicating the group name.
            SidebarRow(ink, store.highContrast, selected.page == PageId.LIBRARY,
                { store.openDesktopDestination(Route(PageId.LIBRARY)) }, height = 25.dp) {
                SidebarTitle(PageId.LIBRARY.label, if (selected.page == PageId.LIBRARY) ink else muted)
            }
            if (store.library.pins.isNotEmpty()) SidebarPins(store, width, expanded, ink, accent, togglePins)
            link(recent.page, stringResource(Res.string.browse_recently_added), "time", recent.arg)
            link(PageId.ARTISTS)
            link(PageId.ALBUMS, icon = "albums")
            link(PageId.SONGS)
            if (videos) link(PageId.VIDEOS, arg = "library")
            if (store.canManageDownloads) link(PageId.DOWNLOADS)
            if (playlists) {
                Spacer(Modifier.height(13.dp))
                SidebarTitle(PageId.PLAYLISTS.label, muted)
                link(PageId.PLAYLISTS, stringResource(Res.string.app_all_lists), "grid")
            }
            if (favorites) link(PageId.FAVORITES)
            shortcuts.forEach { link(PageId.PLAYLIST, it.title, "musical-notes", it.id) }
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(6.dp))
        link(PageId.SETTINGS)
        if (account != null) {
            val source = store.source
            val name = if (source.account.isBlank()) PageId.ACCOUNT.label else source.name.ifBlank {
                account.accounts[source.account] ?: source.account
            }
            SidebarRow(ink, store.highContrast, selected.page == PageId.ACCOUNT,
                { store.openDesktopDestination(Route(PageId.ACCOUNT)) }, height = 48.dp) {
                Spacer(Modifier.width(iconInset))
                // Center the larger avatar in the same icon column without shifting the label.
                Box(Modifier.width(iconSize).requiredSize(27.dp).background(ink.copy(alpha = .12f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Glyph("person", size = 17.dp, tint = ink)
                }
                SidebarLabel(name, ink, true)
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun SidebarPins(
    store: AppStore, width: Dp, expanded: Boolean, ink: Color, accent: Color, toggle: () -> Unit,
) {
    val catalog = store.catalogIndex
    val library = store.library
    val reduced = mochiReduceMotion()
    val browser = remember(store, catalog, width, store.highContrast, reduced) {
        Browser(store, catalog, BrowseSize(width, true, store.highContrast, reduced), Route(PageId.LIBRARY))
    }
    val pins = remember(catalog, library.pins, library.lists) {
        library.pins.mapNotNull { id ->
            val track = store.track(id)
            val record = if (track == null) browser.pinnedRecord(id) else null
            if (track == null && record == null) null else Triple(id, track, record)
        }
    }
    if (pins.isEmpty()) return
    val title = stringResource(Res.string.nav_pins)
    SidebarRow(ink, store.highContrast, null, toggle, modifier = Modifier.semantics {
        if (expanded) collapse { toggle(); true } else expand { toggle(); true }
    }) {
        Box(Modifier.width(19.dp), contentAlignment = Alignment.Center) {
            Glyph(if (expanded) "chevron-down" else "chevron-forward", size = 12.dp, tint = ink.copy(.7f))
        }
        Glyph("pin", size = 18.dp, tint = accent, filled = false)
        SidebarLabel(title, ink)
    }
    if (!expanded) return
    for ((id, track, record) in pins) key(id) {
        val name = track?.title ?: checkNotNull(record).title
        SidebarRow(ink, store.highContrast, null, {
            val mode = library.pinModes[id] ?: if (track == null) "open" else "play"
            val tracks = record?.tracks ?: listOfNotNull(track)
            when {
                mode != "open" && tracks.isNotEmpty() -> browser.playAll(tracks, shuffled = mode == "shuffle")
                record != null -> store.openDesktopDestination(Route(record.page, record.arg))
                track != null -> store.menu(track)
            }
        }) {
            Spacer(Modifier.width(28.dp))
            Art(record?.cover ?: track?.cover, Modifier.size(22.dp), if (record?.page == PageId.ARTIST) 11.dp else 4.dp)
            SidebarLabel(name, ink)
        }
    }
}

@Composable
private fun SidebarTitle(label: String, color: Color) {
    Text(label, Modifier.padding(horizontal = 6.dp, vertical = 4.dp).semantics { heading() }, color,
        style = LocalTextStyle.current.copy(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold),
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun RowScope.SidebarLabel(label: String, color: Color, emphasized: Boolean = false) {
    Text(label, Modifier.weight(1f).padding(start = 9.dp, end = 7.dp, top = 3.dp, bottom = 3.dp), color,
        style = LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 20.sp,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal),
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun SidebarRow(
    ink: Color, highContrast: Boolean, selected: Boolean?, onClick: () -> Unit,
    modifier: Modifier = Modifier, height: Dp = 37.dp, content: @Composable RowScope.() -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val pressed by interactions.collectIsPressedAsState()
    val highlight = when {
        pressed -> .20f
        selected == true -> if (highContrast) .19f else if (ink == Color.White) .15f else .095f
        hovered -> .055f
        else -> 0f
    }
    val fill by animateColorAsState(ink.copy(alpha = highlight), tween(if (mochiReduceMotion()) 0 else 115))
    val shape = RoundedCornerShape(7.dp)
    val action = if (selected == null) Modifier.clickable(interactions, indication = null, role = Role.Button, onClick = onClick)
        else Modifier.selectable(selected, interactionSource = interactions, indication = null, role = Role.Tab, onClick = onClick)
    // Keep the hit targets contiguous, but leave 6 dp between two visible highlights.
    Row(modifier.fillMaxWidth().heightIn(min = height)
        .mochiFocusRing(shape, width = 1.5.dp, inset = 3.dp, color = ink).then(action)
        .padding(vertical = 3.dp).clip(shape).background(fill),
        verticalAlignment = Alignment.CenterVertically, content = content)
}
