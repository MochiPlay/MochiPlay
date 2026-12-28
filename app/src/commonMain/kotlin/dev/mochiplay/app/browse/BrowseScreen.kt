package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import ui.feice.mochi.basic.MochiBarGroup
import ui.feice.mochi.basic.MochiBarGroupDropdownItem
import ui.feice.mochi.basic.MochiBarGroupItem
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiBarIconDropdown
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiProgressBar
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import ui.feice.mochi.basic.MochiButtonColors
import dev.mochiplay.app.player.extractAppleAlbumColorScheme
import dev.mochiplay.app.player.AlbumColorScheme
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.*
import ui.feice.mochi.anim.mochiReduceMotion
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.*
import dev.mochiplay.provider.*

@Composable
fun BrowseScreen(store: AppStore, wide: Boolean, modifier: Modifier = Modifier, bottomPadding: Dp = 0.dp,
                 route: Route = store.currentRoute, active: Boolean = true) {
    val page = route.page
    val catalog = store.catalogIndex
    val scrollSerial = store.reselectSerial(page)
    var lastScroll by remember { mutableIntStateOf(scrollSerial) }
    val reduced = mochiReduceMotion()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val metrics = remember(maxWidth, wide, store.highContrast, reduced) {
            BrowseSize(maxWidth, wide, store.highContrast, reduced)
        }
        val browser = remember(store, catalog, metrics, store.library, route) { Browser(store, catalog, metrics, route) }
        CompositionLocalProvider(LocalBrowseSize provides metrics) {
            key(route) {
                val list = rememberLazyListState()
                val sectionUi = rememberSectionUi()
                LaunchedEffect(scrollSerial, active) {
                    if (active && lastScroll != scrollSerial) {
                        lastScroll = scrollSerial
                        if (reduced) list.scrollToItem(0) else list.animateScrollToItem(0)
                    }
                }
                val root = page <= PageId.SEARCH
                val isSearch = page == PageId.SEARCH
                val search = if (isSearch) browser.searchState(list) else null
                val library = if (page == PageId.LIBRARY) browser.libraryState() else null
                val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val showScope = isSearch && search != null && (search.query.isNotBlank() || search.focused) && store.can(Action.LIBRARY)
                val searchKinds = if (isSearch && search != null && search.query.isNotBlank()) browser.searchKindFilters(search) else emptyList()
                val showKinds = searchKinds.size > 2
                val showTopRow = !isSearch && (!root || library != null || !metrics.desktop)
                val albumRecord = if (page == PageId.ALBUM) browser.currentRecord() else null
                val albumMetaKey = albumRecord?.let { "${store.provider.id}:${it.title}:${it.subtitle}" }.orEmpty()
                val cachedAlbumMeta = if (albumRecord != null) store.albumMetaCache[albumMetaKey] else null
                LaunchedEffect(albumMetaKey, store.displaySession, store.displayOffline, active) {
                    if (active && albumRecord != null && (albumRecord.note.isBlank() || albumRecord.bgColor.isBlank())) {
                        store.fetchAlbumMeta(
                            albumMetaKey,
                            albumRecord.title,
                            albumRecord.subtitle,
                            albumRecord.tracks.map { it.id },
                        )
                    }
                }
                val resolvedAlbumNote = albumRecord?.let {
                    it.note.ifBlank { cachedAlbumMeta?.description.orEmpty() }
                }.orEmpty()
                val resolvedAlbumBgHex = albumRecord?.let {
                    it.bgColor.ifBlank { cachedAlbumMeta?.bgColor.orEmpty() }
                }.orEmpty()
                val albumCoverBitmap = if (albumRecord != null) rememberCoverBitmap(albumRecord.cover) else null
                val themeBg = MochiTheme.colorScheme.background
                val rawAlbumScheme: AlbumColorScheme? = if (albumRecord != null) {
                    val cacheKey = albumRecord.cover.orEmpty().ifBlank { albumMetaKey }
                    remember(albumRecord.title, resolvedAlbumBgHex, albumCoverBitmap, store.highContrast, cacheKey, themeBg) {
                        extractAppleAlbumColorScheme(
                            seedKey = albumRecord.title,
                            bgColorHex = resolvedAlbumBgHex,
                            bitmap = albumCoverBitmap,
                            highContrast = store.highContrast,
                            cacheKey = cacheKey,
                            fallbackBg = themeBg,
                        )
                    }
                } else null
                val albumScheme: AlbumColorScheme? = if (rawAlbumScheme != null) {
                    val spec = androidx.compose.animation.core.tween<Color>(if (reduced) 0 else 280)
                    val topC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.topColor, spec)
                    val midC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.midColor, spec)
                    val botC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.bottomColor, spec)
                    val onBgC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.onBackground, spec)
                    val onMutedC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.onMuted, spec)
                    val onSubtleC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.onSubtle, spec)
                    val dividerC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.divider, spec)
                    val glassC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.glassContainer, spec)
                    val actionC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.actionSurface, spec)
                    val playBgC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.playContainer, spec)
                    val playFgC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.playContent, spec)
                    val scrimC by androidx.compose.animation.animateColorAsState(rawAlbumScheme.overlayScrim, spec)
                    rawAlbumScheme.copy(
                        topColor = topC,
                        midColor = midC,
                        bottomColor = botC,
                        onBackground = onBgC,
                        onMuted = onMutedC,
                        onSubtle = onSubtleC,
                        divider = dividerC,
                        glassContainer = glassC,
                        actionSurface = actionC,
                        playContainer = playBgC,
                        playContent = playFgC,
                        overlayScrim = scrimC,
                    )
                } else null
                if (active) {
                    val desktop = LocalDesktopLayout.current
                    if (desktop != null && rawAlbumScheme != null) {
                        // Publish targets, not animation frames. The persistent sidebar can then
                        // continue its transition when an album is popped or replaced.
                        DisposableEffect(desktop, rawAlbumScheme) {
                            desktop.album = rawAlbumScheme
                            onDispose { desktop.album = null }
                        }
                    }
                    DisposableEffect(rawAlbumScheme?.isResolved, rawAlbumScheme?.isDark) {
                        store.immersiveStatusBarDark = rawAlbumScheme?.takeIf { it.isResolved }?.isDark
                        onDispose { store.immersiveStatusBarDark = null }
                    }
                }
                val albumBrush = albumScheme?.let {
                    Brush.verticalGradient(
                        0f to it.topColor,
                        0.45f to it.midColor,
                        1f to it.bottomColor,
                    )
                }
                val isImmersiveAlbum = albumScheme != null && !metrics.desktop
                val density = LocalDensity.current
                val albumScrollProgress by remember(list, isImmersiveAlbum) {
                    derivedStateOf {
                        if (!isImmersiveAlbum) 0f
                        else if (list.firstVisibleItemIndex > 0) 1f
                        else (list.firstVisibleItemScrollOffset / with(density) { 260.dp.toPx() }).coerceIn(0f, 1f)
                    }
                }
                val baseScheme = MochiTheme.colorScheme
                val baseMaterials = MochiTheme.materials
                val baseControlGlass = baseMaterials.controlGlass
                val glassOn = baseMaterials.bar != null && baseControlGlass != null
                // Match the topbar overlay's colorScheme.isDark to the album header when glass is on so
                // GlassSurface picks the dark glass recipe on dark covers and light glass recipe on light covers.
                val albumOverlayScheme = remember(baseScheme, albumScheme?.isDark) {
                    if (albumScheme == null || baseScheme.isDark == albumScheme.isDark) baseScheme
                    else baseScheme.copy(isDark = albumScheme.isDark)
                }
                val albumTopBarMaterials = remember(baseMaterials, baseControlGlass, albumScheme?.glassContainer, albumScheme?.isDark) {
                    if (albumScheme == null || baseControlGlass == null) baseMaterials
                    else baseMaterials.copy(
                        control = baseControlGlass.copy(
                            fallback = albumScheme.glassContainer,
                            adaptive = false,
                        )
                    )
                }
                // Keep exact default barColors() when liquid glass is active: MochiBarButtons.barGlass()
                // returns null (disabling glass and falling back to a flat white/tinted circle) whenever
                // colors != MochiButtonDefaults.barColors().
                val barColors: MochiButtonColors = if (albumScheme != null && !glassOn) {
                    MochiButtonDefaults.barColors().copy(
                        container = albumScheme.glassContainer,
                        content = albumScheme.onBackground,
                    )
                } else {
                    MochiButtonDefaults.barColors()
                }
                val albumIconTint = albumScheme?.onBackground
                @Composable fun TopBarTheme(content: @Composable (MochiButtonColors) -> Unit) {
                    if (albumScheme == null) {
                        content(barColors)
                        return
                    }
                    // Scope the cover's brightness to the controls, without installing another system-bar effect.
                    ui.feice.mochi.theme.MochiHostTheme(
                        colors = albumOverlayScheme,
                        textStyles = MochiTheme.textStyles,
                        shapes = MochiTheme.shapes,
                        motionScheme = MochiTheme.motionScheme,
                        materials = albumTopBarMaterials,
                        shadows = MochiTheme.shadows,
                        contentColor = albumScheme.onBackground,
                        textStyle = ui.feice.mochi.theme.LocalTextStyle.current,
                    ) {
                        content(if (glassOn) MochiButtonDefaults.barColors() else barColors)
                    }
                }
                val topPadding = when {
                    isSearch -> statusTop + topBarContentPadding(60.dp) + (if (showScope) 46.dp else 0.dp) + (if (showKinds) 48.dp else 0.dp)
                    isImmersiveAlbum -> 0.dp
                    else -> statusTop + topBarContentPadding(if (root) 50.dp else 60.dp)
                }
                GlassTopBarScaffold(
                    edge = metrics.edge,
                    barHeight = 54.dp,
                    showTopRow = showTopRow,
                    backgroundBrush = albumBrush,
                    backdropColor = albumScheme?.topColor,
                    topScrim = if (isImmersiveAlbum && albumScheme != null) ({
                        val alpha = (albumScrollProgress * 0.94f).coerceIn(0f, 0.94f)
                        if (alpha > 0.01f) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(statusTop + 72.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            0f to albumScheme.topColor.copy(alpha = alpha),
                                            0.62f to albumScheme.topColor.copy(alpha = alpha * 0.85f),
                                            1f to Color.Transparent,
                                        ),
                                    ),
                            )
                        }
                    }) else null,
                    leading = if (!root) ({
                        TopBarTheme { scopedBarColors ->
                            browser.BackButton(scopedBarColors, albumIconTint)
                        }
                    }) else null,
                    trailing = {
                        TopBarTheme { scopedBarColors ->
                            if (active && albumScheme != null) {
                                LocalWindowControlPalettes.current?.Album(
                                    albumScheme, ui.feice.mochi.effect.glass.LocalMochiBackdrop.current,
                                )
                            }
                            if (!root) {
                                browser.BackTrailingActions(scopedBarColors, albumIconTint)
                            } else if (!isSearch) {
                                if (library != null) browser.LibraryActions(library)
                                if (!metrics.desktop) {
                                    if (library != null) Spacer(Modifier.width(8.dp))
                                    browser.AccountMenuButton()
                                }
                            }
                        }
                    },
                    floatingBottom = if (isSearch && search != null) ({
                        val chrome = LocalWindowChrome.current
                        val searchTop = if (chrome == null) 6.dp else (DesktopBarHeight - 48.dp) / 2
                        Column(Modifier.fillMaxWidth().padding(top = searchTop)) {
                            val desktop = LocalDesktopLayout.current != null
                            Row(Modifier.fillMaxWidth().padding(horizontal = metrics.edge)) {
                                Box(Modifier.weight(1f)) {
                                    SearchBox(
                                        store.query,
                                        if (store.can(Action.SEARCH_LYRICS)) text(Res.string.browse_search_hint_lyrics) else text(Res.string.browse_search_hint),
                                        search::edit,
                                        { search.focused = it },
                                        { search.save() },
                                        focusSerial = if (desktop || metrics.desktop) scrollSerial else null,
                                        focusOnEntry = desktop && active,
                                    )
                                }
                                if (chrome != null) {
                                    WindowDragArea(Modifier.width(64.dp).height(44.dp))
                                    Spacer(Modifier.width(chrome.controlsInset + DesktopBarInset - metrics.edge))
                                }
                            }
                            if (showScope) {
                                browser.SearchScopeControl(search)
                            }
                            if (showKinds) {
                                Selector(searchKinds, search.filter) { search.filter = it; search.save() }
                            }
                        }
                    }) else null,
                    overlay = {
                        if (store.loading) MochiProgressBar(Modifier.align(Alignment.TopCenter).fillMaxWidth())
                    },
                ) {
                    LazyColumn(Modifier.fillMaxSize(), state = list,
                        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding + 32.dp)) {
                        if (root && !isSearch) item("page-title") { browser.PageHeading() }
                        if (isSearch) item("page-title-spacer") { Spacer(Modifier.height(4.dp)) }
                        store.problem?.let { message ->
                            item { EmptyPage("cloud-offline", text(Res.string.browse_load_error), message) {
                                BrowseTextButton(onClick = { store.reload() }) { Label(text(Res.string.browse_retry)) }
                            } }
                        }
                        if ((store.loading || store.problem != null) && store.tracks.isEmpty()) return@LazyColumn
                        when {
                            search != null -> searchPage(browser, search)
                            library != null -> libraryPage(browser, library)
                            page == PageId.HOME -> home(browser)
                            page == PageId.DISCOVER -> discover(browser)
                            page == PageId.RADIO -> radio(browser)
                            page == PageId.ARTIST || page == PageId.ALBUM || page == PageId.COLLECTION ->
                                releasePage(browser, albumScheme, resolvedAlbumNote, list)
                            page == PageId.CREDITS -> credits(browser)
                            page == PageId.EVENTS -> concerts(browser, sectionUi)
                            page == PageId.EVENT -> concertDetail(browser)
                            else -> sectionPage(browser, sectionUi)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Browser.BackButton(
    barColors: MochiButtonColors = MochiButtonDefaults.barColors(),
    iconTint: Color? = null,
) {
    MochiBarIconButton(
        onClick = { app.back() },
        colors = barColors,
        modifier = Modifier.semantics { contentDescription = text(Res.string.browse_back) },
    ) {
        Arrow(back = true, tint = iconTint ?: barColors.content, size = 22.dp, modifier = Modifier.offset(x = (-1).dp))
    }
}

@Composable
private fun Browser.BackTrailingActions(
    barColors: MochiButtonColors = MochiButtonDefaults.barColors(),
    iconTint: Color? = null,
) {
    val record = currentRecord()
    val resolvedTint = iconTint ?: barColors.content
    if (record != null) {
        val favorite = record.kind == Kind.ARTIST && record.pin in library.favorites
        val favoriteAction = if (favorite) Action.UNFAVORITE else Action.FAVORITE
        val showFavorite = record.kind == Kind.ARTIST && app.can(favoriteAction)
        val choices = recordOptions(record)
        var menuOpen by remember { mutableStateOf(false) }
        if (showFavorite && choices.isNotEmpty()) {
            MochiBarGroup(colors = barColors) {
                MochiBarGroupItem(
                    onClick = {
                        app.update(favoriteAction) { lib ->
                            lib.copy(favorites = if (favorite) lib.favorites - record.pin else lib.favorites + record.pin)
                        }
                    },
                    modifier = Modifier.semantics {
                        contentDescription = if (favorite) text(Res.string.browse_unfavorite_artist) else text(Res.string.browse_favorite_artist)
                    },
                ) { Glyph("star", size = 20.dp, tint = accent, filled = favorite) }
                MochiBarGroupDropdownItem(
                    expanded = menuOpen, onExpandedChange = { menuOpen = it },
                    items = choices.menuItems(), onItemClick = { choices[it].action() },
                    modifier = Modifier.semantics { contentDescription = text(Res.string.browse_options) },
                ) { Glyph("ellipsis-horizontal", size = 20.dp, tint = resolvedTint) }
            }
        } else if (showFavorite) {
            MochiBarIconButton(
                onClick = {
                    app.update(favoriteAction) { lib ->
                        lib.copy(favorites = if (favorite) lib.favorites - record.pin else lib.favorites + record.pin)
                    }
                },
                colors = barColors,
                modifier = Modifier.semantics {
                    contentDescription = if (favorite) text(Res.string.browse_unfavorite_artist) else text(Res.string.browse_favorite_artist)
                },
            ) { Glyph("star", size = 20.dp, tint = accent, filled = favorite) }
        } else if (choices.isNotEmpty()) {
            MochiBarIconDropdown(
                expanded = menuOpen, onExpandedChange = { menuOpen = it },
                items = choices.menuItems(), onItemClick = { choices[it].action() },
                colors = barColors,
                modifier = Modifier.semantics { contentDescription = text(Res.string.browse_options) },
            ) { Glyph("ellipsis-horizontal", size = 20.dp, tint = resolvedTint) }
        }
    }
    if (route.page == PageId.HISTORY && history.isNotEmpty() && app.can(Action.HISTORY)) {
        MochiBarIconButton(
            onClick = { app.clearHistory() },
            colors = barColors,
            modifier = Modifier.semantics { contentDescription = text(Res.string.browse_clear) },
        ) { Glyph("trash", size = 20.dp, tint = resolvedTint) }
    }
    if (route.page == PageId.CREDITS) app.track(route.arg)?.let { track ->
        MochiBarIconButton(
            onClick = { app.menu(track) },
            colors = barColors,
            modifier = Modifier.semantics { contentDescription = text(Res.string.browse_options) },
        ) { Glyph("ellipsis-horizontal", size = 20.dp, tint = resolvedTint) }
    }
}

@Composable
private fun Browser.AccountMenuButton() {
    var expanded by remember { mutableStateOf(false) }
    val hasAccount = app.provider.account != null
    val choices = buildList {
        if (hasAccount) add(Choice(text(Res.string.browse_account), "person-circle") { app.go(PageId.ACCOUNT) })
        add(Choice(text(Res.string.browse_settings), "settings") { app.go(PageId.SETTINGS) })
    }
    val items = choices.menuItems()
    val name = app.source.name.takeIf { app.source.account.isNotBlank() }.orEmpty()
    val description = if (hasAccount) text(Res.string.browse_account) else text(Res.string.browse_settings)
    val barColors = MochiButtonDefaults.barColors()
    MochiBarIconDropdown(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        items = items,
        onItemClick = { choices[it].action() },
        colors = barColors,
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        if (name.isNotEmpty()) {
            Box(Modifier.size(30.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
                Label(name.take(1), size = 14, color = MochiTheme.colorScheme.onPrimary, weight = FontWeight.SemiBold)
            }
        } else {
            Glyph("person-circle", size = 26.dp, tint = LocalContentColor.current)
        }
    }
}

@Composable
private fun Browser.PageHeading() {
    Row(Modifier.fillMaxWidth().padding(start = size.edge, end = size.edge, top = if (size.desktop) 10.dp else 2.dp)
        .heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        MochiText(
            route.page.label,
            Modifier.weight(1f).semantics { heading() },
            style = pageTitleStyle(),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun Browser.Heading(title: String, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = size.edge).padding(top = 3.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        MochiText(title, Modifier.weight(1f).semantics { heading() },
            style = pageTitleStyle(), maxLines = 3, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

private fun LazyListScope.home(b: Browser) = with(b) {
    val personalized = app.source.recommendations && app.can(Action.RECOMMENDATIONS)
    val avoid = if (personalized) library.disliked else emptySet()
    val editors = index.editorial.filter { it.tracks.none { song -> song.id in avoid } }
    val releases = index.newAlbums.filter { it.tracks.none { song -> song.id in avoid } }
    val cards = buildList {
        val lead = editors.firstOrNull() ?: releases.firstOrNull()
        if (lead != null) add(lead)
        val artists = if (personalized) favoriteArtists + index.artists else index.artists
        val artist = artists.firstOrNull { it.title != lead?.tracks?.firstOrNull()?.artist && it.tracks.none { t -> t.id in avoid } }
        if (artist != null) add(artist)
        addAll(editors.drop(1))
        addAll(releases.filter { it != lead }.take(3))
    }
    if (cards.isNotEmpty()) item("highlights") {
        Shelf(if (personalized) text(Res.string.browse_top_picks) else text(Res.string.browse_picks), cards.size, size.portrait) { i ->
            val card = cards[i]
            val lead = card.tracks.firstOrNull()
            val image = lead?.artworkVideo ?: index.banners.firstOrNull { it.second == lead }?.first
            Feature(card, image, when (card.kind) {
                Kind.ARTIST -> text(Res.string.browse_artist_spotlight)
                Kind.ALBUM -> text(Res.string.browse_featured_album)
                else -> card.subtitle.ifBlank { text(Res.string.browse_featured_playlist) }
            })
        }
    }
    if (history.isNotEmpty()) item("history") { TrackShelf(text(Res.string.browse_recently_played), history.take(15)) { app.go(PageId.HISTORY) } }
    if (favorites.isNotEmpty()) item("favorites") { TrackShelf(text(Res.string.browse_favorite_songs), favorites) { app.go(PageId.FAVORITES) } }
    if (personalized && history.isNotEmpty()) {
        val often = history.filterNot { it.id in avoid }.groupBy { it.artist }.entries.sortedByDescending { it.value.size }.mapNotNull { index.artist(it.key) }
        item("often") { RecordShelf(text(Res.string.browse_frequent_artists), often) }
    }
    item("new-albums") { RecordShelf(text(Res.string.browse_new_releases), releases.take(12)) { section("new-albums") } }
    if (app.can(Action.RADIO)) item("stations") { TrackShelf(text(Res.string.browse_recommended_radio), index.stations.filterNot { it.id in avoid }) { app.go(PageId.RADIO) } }
    if (favoriteArtists.isNotEmpty()) item("artists") { RecordShelf(text(Res.string.browse_favorite_artists), favoriteArtists) { section("favorite-artists") } }
    if (app.can(Action.REPLAY)) item("year") { RecordShelf(text(Res.string.browse_replay), index.yearly) }
    if (app.can(Action.SOCIAL)) {
        val friends = app.community.people.filter { it.following }.mapNotNull { person ->
            person.playing?.let { app.track(it) }?.let { person to it }
        }
        if (friends.isNotEmpty()) item("friends") {
            Shelf(text(Res.string.browse_friends), friends.size, size.square, { app.go(PageId.SOCIAL) }) { i ->
                val (person, song) = friends[i]
                ArtworkTile(song.title, person.name, song.cover, menu = { app.menu(song) }) { play(song) }
            }
        }
    }
    if (cards.isEmpty() && history.isEmpty() && favorites.isEmpty()) item { EmptyPage("musical-notes", text(Res.string.browse_no_recommendations)) }
}

private fun LazyListScope.discover(b: Browser) = with(b) {
    if (index.banners.isNotEmpty()) item("editorial") {
        Column(Modifier.padding(top = 15.dp)) {
            Shelf(if (size.desktop) text(Res.string.browse_editor_recommendation) else null, index.banners.size, size.banner) {
                val (path, track) = index.banners[it]
                EditorialBanner(path, track)
            }
        }
    }
    if (app.can(Action.VIDEO) && index.videos.isNotEmpty()) item("videos") {
        TrackShelf(text(Res.string.browse_music_videos), index.videos) { app.go(PageId.VIDEOS) }
    }
    item("new-songs") { SongShelf(text(Res.string.browse_best_new_songs), index.newSongs.take(12)) { section("new-songs") } }
    item("editors") { RecordShelf(text(Res.string.browse_editors_picks), index.editorial) { section("editorial") } }
    item("new-albums") { RecordShelf(text(Res.string.browse_new_albums), index.newAlbums.take(12)) { section("new-albums") } }
    index.charts.forEach { chart -> item { SongShelf(chart.title, chart.tracks.take(12), rank = true) { open(chart) } } }
    item("genres") { RecordShelf(text(Res.string.browse_by_genre), index.genres) { section("genres") } }
    if (app.can(Action.EVENTS)) item("events") { EventShelf(index.events) }
    if (index.songs.isEmpty() && index.videos.isEmpty()) item { EmptyPage("disc", text(Res.string.browse_no_releases)) }
}

private fun LazyListScope.radio(b: Browser) = with(b) {
    val stations = index.stations
    if (stations.isNotEmpty()) {
        item("on-air") { Shelf(text(Res.string.browse_on_air), stations.size, size.banner) { BroadcastCard(stations[it]) } }
        item("schedule") { SectionTitle(text(Res.string.browse_schedule)) }
        items(stations.size) { i ->
            val track = stations[i]
            SongRow(track, listOf(track), subtitle = listOf(track.album, track.credits["airtime"]).caption())
        }
    }
    if (index.episodes.isNotEmpty()) item("replay") { TrackShelf(text(Res.string.browse_episodes), index.episodes) { section("episodes") } }
    if (app.can(Action.CREATE_STATION)) item("by-artist") {
        Shelf(text(Res.string.browse_artist_radio), index.artists.size, size.square, { section("artists") }) { i ->
            val artist = index.artists[i]
            ChoiceContext(recordOptions(artist, includeOpen = true)) {
                ArtworkTile(artist.title, "", artist.cover, artist = true) { startStation(artist) }
            }
        }
    }
    if (stations.isEmpty() && index.episodes.isEmpty()) item { EmptyPage("radio", text(Res.string.browse_no_broadcasts)) }
}
