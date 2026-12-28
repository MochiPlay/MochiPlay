package dev.mochiplay.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import ui.feice.mochi.anim.mochiReduceMotion
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.ColorSchemeMode
import ui.feice.mochi.theme.LocalTextStyle
import ui.feice.mochi.theme.ThemeController
import ui.feice.mochi.theme.MochiMaterials
import ui.feice.mochi.theme.MochiTextStyles
import ui.feice.mochi.theme.defaultTextStyles
import ui.feice.mochi.theme.mochiGlassMaterials
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import dev.mochiplay.app.browse.BrowseRefresh
import dev.mochiplay.app.browse.BrowseScreen
import dev.mochiplay.app.lists.ListsScreen
import dev.mochiplay.app.offline.DownloadsScreen
import dev.mochiplay.app.player.*
import dev.mochiplay.app.settings.SettingsScreen
import dev.mochiplay.provider.*
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiTabBar
import ui.feice.mochi.basic.MochiTabItem
import ui.feice.mochi.ios.MochiIosTheme
import ui.feice.mochi.navigation.MochiNavHost
import ui.feice.mochi.navigation.MochiSidebarItem
import ui.feice.mochi.navigation.MochiSidebarLayout
import ui.feice.mochi.navigation.MochiSidebarProfileRow
import ui.feice.mochi.navigation.MochiSidebarSectionHeader
import ui.feice.mochi.navigation.MochiSidebarStyle
import ui.feice.mochi.navigation.rememberMochiNavigator
import ui.feice.mochi.navigation.rememberMochiSidebarState
import ui.feice.mochi.anim.LocalMochiReduceMotion
import ui.feice.mochi.basic.MochiPageMenuHost
import ui.feice.mochi.basic.MochiActivityIndicator
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiToastHost
import ui.feice.mochi.basic.rememberMochiToastState
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.utils.LocalMochiViewportBounds
import ui.feice.mochi.effect.glass.*
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import dev.mochiplay.i18n.*
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource

@Composable
fun MochiPlayApp(store: AppStore) {
    ProvideLanguage {
        val desktop = LocalWindowChrome.current != null
        // Present an interactive first frame before compiling the backdrop shaders on Android.
        val windowInfo = LocalWindowInfo.current
        var backdropReady by remember { mutableStateOf(desktop || windowInfo.isWindowFocused) }
        if (!backdropReady) LaunchedEffect(windowInfo) {
            snapshotFlow { windowInfo.isWindowFocused }.first { it }
            withFrameNanos { }
            backdropReady = true
        }
        val glassEnabled by rememberUpdatedState(backdropReady && store.glassEnabled)
        val window = remember(store) {
            movableContentOf {
                val buttons = when {
                    glassEnabled -> store.buttonStyle
                    store.buttonStyle == ButtonStyle.GLASS -> ButtonStyle.TONAL
                    store.buttonStyle == ButtonStyle.TINTED -> ButtonStyle.FILLED
                    else -> store.buttonStyle
                }
                val appFontFamily = store.lyricsFontFamily
                val baseTextStyle = LocalTextStyle.current
                val effectiveTextStyle = remember(baseTextStyle, appFontFamily) {
                    if (appFontFamily != null) baseTextStyle.copy(fontFamily = appFontFamily) else baseTextStyle
                }
                CompositionLocalProvider(
                    LocalButtonStyle provides buttons,
                    LocalCoverNetwork provides !store.displayOffline,
                    LocalMochiReduceMotion provides if (store.reduceMotion) true else null,
                    LocalTextStyle provides effectiveTextStyle
                ) {
                    val chrome = LocalWindowChrome.current
                    val palettes = if (chrome != null) remember(chrome) { WindowControlPalettes() } else null
                    CompositionLocalProvider(LocalWindowControlPalettes provides palettes) {
                        // The native target starts opaque. Clear it outside the optional menu layer
                        // so both direct drawing and captured frames composite over the same acrylic.
                        val root = if (chrome?.hasFrostedBackdrop == true) Modifier.drawBehind {
                            drawRect(Color.Transparent, blendMode = BlendMode.Clear)
                        } else Modifier
                        Box(root.fillMaxSize()) {
                            MochiNavHost(rememberMochiNavigator("music"), windowGlass = glassEnabled) {
                                MochiPageMenuHost { MusicWindow(store, desktop = chrome != null) }
                            }
                            if (chrome != null) {
                                chrome.Controls(Modifier.align(Alignment.TopEnd).padding(top = DesktopBarInset, end = DesktopBarInset))
                            }
                        }
                    }
                }
            }
        }
        val dark = when (store.theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
        val glassMaterial = remember(store.glassStyle, dark) {
            val fallback = if (dark) androidx.compose.ui.graphics.Color(0xCC1C1C1E) else androidx.compose.ui.graphics.Color(0xD8F8F8FA)
            store.glassStyle.material.copy(fallback = fallback)
        }
        val appFontFamily = store.lyricsFontFamily
        val appTextStyles = remember(appFontFamily) {
            defaultTextStyles().withFontFamily(appFontFamily)
        }
        when (store.themeStyle) {
            ThemeStyle.MOCHI -> {
                val controller = remember(dark, store.highContrast) {
                    ThemeController(
                        colorSchemeMode = if (dark) ColorSchemeMode.MonetDark else ColorSchemeMode.MonetLight,
                        contrastLevel = if (store.highContrast) 1.0 else 0.0
                    )
                }
                val materials = if (glassEnabled) mochiGlassMaterials(glassMaterial, scrollEdge = null)
                else MochiMaterials(scrollEdge = null)
                MochiTheme(controller = controller, textStyles = appTextStyles, materials = materials, content = window)
            }
            ThemeStyle.IOS -> {
                val baseMaterials = if (glassEnabled) {
                    ui.feice.mochi.ios.iosMaterials(true, true, glassMaterial).copy(scrollEdge = null)
                } else {
                    ui.feice.mochi.ios.iosMaterials(false, false, glassMaterial).copy(scrollEdge = null)
                }
                MochiIosTheme(isDark = dark, highContrast = store.highContrast,
                    textStyles = appTextStyles,
                    glass = glassEnabled, blur = glassEnabled,
                    glassMaterial = glassMaterial, materials = baseMaterials, content = window)
            }
        }
    }
}

private fun MochiTextStyles.withFontFamily(fontFamily: FontFamily?): MochiTextStyles {
    if (fontFamily == null) return this
    return copy(
        displayLarge = displayLarge.copy(fontFamily = fontFamily),
        displayMedium = displayMedium.copy(fontFamily = fontFamily),
        displaySmall = displaySmall.copy(fontFamily = fontFamily),
        headlineLarge = headlineLarge.copy(fontFamily = fontFamily),
        headlineMedium = headlineMedium.copy(fontFamily = fontFamily),
        headlineSmall = headlineSmall.copy(fontFamily = fontFamily),
        titleLarge = titleLarge.copy(fontFamily = fontFamily),
        titleMedium = titleMedium.copy(fontFamily = fontFamily),
        titleSmall = titleSmall.copy(fontFamily = fontFamily),
        bodyLarge = bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = bodyMedium.copy(fontFamily = fontFamily),
        bodySmall = bodySmall.copy(fontFamily = fontFamily),
        labelLarge = labelLarge.copy(fontFamily = fontFamily),
        labelMedium = labelMedium.copy(fontFamily = fontFamily),
        labelSmall = labelSmall.copy(fontFamily = fontFamily),
        largeTitle = largeTitle.copy(fontFamily = fontFamily),
        navTitle = navTitle.copy(fontFamily = fontFamily),
        body = body.copy(fontFamily = fontFamily),
        subhead = subhead.copy(fontFamily = fontFamily),
        footnote = footnote.copy(fontFamily = fontFamily),
    )
}

@Composable
private fun MusicWindow(store: AppStore, desktop: Boolean) {
    if (desktop) {
        // The native host can remeasure during a live drag before WindowInfo catches up.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            MusicContent(store, desktop = true, wide = maxWidth >= 880.dp && maxHeight >= 440.dp,
                sidebarWidth = (maxWidth * .165f).coerceIn(180.dp, 244.dp))
        }
        return
    }
    val window = LocalWindowInfo.current
    val density = LocalDensity.current
    // Layout handles continuous resizing. Recompose the shell only when its breakpoint changes.
    val wide by remember(window, density) {
        val minWidth = with(density) { 880.dp.roundToPx() }
        val minHeight = with(density) { 440.dp.roundToPx() }
        derivedStateOf { window.containerSize.let { it.width >= minWidth && it.height >= minHeight } }
    }
    val sidebarWidth by remember(window, density) {
        val threshold = with(density) { 1040.dp.roundToPx() }
        derivedStateOf { if (window.containerSize.width < threshold) 200.dp else 232.dp }
    }
    MusicContent(store, desktop = false, wide = wide, sidebarWidth = sidebarWidth)
}

@Composable
private fun MusicContent(store: AppStore, desktop: Boolean, wide: Boolean, sidebarWidth: Dp) {
    val scheme = MochiTheme.colorScheme
    val focus = remember { FocusRequester() }
    // Keep the acrylic area transparent through menu capture and replay. The page column
    // paints its own opaque background; an opaque ancestor would fill the sidebar on replay.
    val frosted = desktop && wide && store.consent && LocalWindowChrome.current?.hasFrostedBackdrop == true &&
        MochiTheme.materials.bar != null
    val background = if (frosted) Modifier else Modifier.background(scheme.background)
    Box(Modifier.fillMaxSize().then(background)
        .focusRequester(focus).onKeyEvent { e -> handleKeys(e, store, desktop) }.focusable()) {
        val tabs = store.tabs
        val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        if (!store.consent) {
            ConnectScreen(store)
            if (LocalWindowChrome.current != null) {
                WindowDragArea(Modifier.fillMaxWidth().height(DesktopBarHeight))
            }
        } else {
            val playerMotion = remember(store) { PlayerMotion() }
            // Keep the page and its open overlays mounted across the sidebar breakpoint.
            MusicLayout(store, tabs, desktop, wide, sidebarWidth) {
                Box(Modifier.fillMaxSize().background(scheme.background)) {
                    val playerVisible = (desktop && wide) || store.current != null || playerMotion.sheetPresent
                    val padding = playerBottomPadding(wide, playerVisible)
                    // Keep sampling through the bar's exit, but not while the desktop has no bar.
                    val hasPadding by remember(padding) { derivedStateOf { padding.value > 0.dp } }
                    val backdrop = if (!wide || playerVisible || hasPadding) rememberMochiBarBackdrop(scheme.background) else null
                    val shownTab = remember(store, tabs, store.source.account, store.source.region) { mutableStateOf(store.tab) }
                    key(store.provider.id, store.source.account, store.source.region) {
                        MusicPages(store, wide, inset, padding, backdrop, shownTab)
                    }
                    CompositionLocalProvider(LocalMochiBackdrop provides backdrop) {
                        if (wide) {
                            PlayerBarHost(store, playerMotion, wide, Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding(),
                                persistent = desktop)
                        } else if (store.tab in tabs) {
                            val items = remember(shownTab, tabs, store.language) { tabs.map { tab ->
                                MochiTabItem(label = tab.label) { color ->
                                    NavigationGlyph(tab.icon, color, shownTab.value == tab, 23.dp)
                                }
                            }.toImmutableList() }
                            val style = store.tabStyle
                            val reduced = mochiReduceMotion()
                            val behavior = remember(style, reduced) { style.behavior(reduced) }
                            val selectTab = remember(store, tabs, desktop) { { index: Int ->
                                if (desktop) store.openDesktopDestination(Route(tabs[index])) else store.go(tabs[index])
                            } }
                            Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 570.dp).fillMaxWidth()
                                .navigationBarsPadding().padding(horizontal = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                PlayerBarHost(store, playerMotion, wide, Modifier.fillMaxWidth())
                                MochiTabBar(selectedIndex = tabs.indexOf(shownTab.value), onSelect = selectTab,
                                    items = items, behavior = behavior, windowInsets = WindowInsets(0,0,0,0), onReselect = selectTab)
                            }
                        }
                    }
                }
            }
            PlayerOverlay(store, playerMotion, wide)
            if (LocalWindowChrome.current != null && (store.showPlayer || store.problem != null && store.tracks.isEmpty() && store.page != PageId.TERMS)) {
                WindowDragArea(Modifier.fillMaxWidth().padding(start = 84.dp, end = WindowControlsWidth + DesktopBarInset).height(DesktopBarHeight))
            }
        }
        val toast = rememberMochiToastState()
        LaunchedEffect(store) {
            store.messages.collect { message ->
                if (message == null) toast.dismiss() else toast.show(message, durationMillis = 2600)
            }
        }
        MochiToastHost(toast)
        val viewport = if (frosted && !store.showPlayer) {
            val size = LocalWindowInfo.current.containerSize
            val sidebar = with(LocalDensity.current) { sidebarWidth.roundToPx() }
            IntRect(sidebar, 0, size.width, size.height)
        } else null
        CompositionLocalProvider(LocalMochiViewportBounds provides viewport) {
            AppDialogs(store)
        }
        LaunchedEffect(store.consent) { focus.requestFocus() }
    }
}

@Composable
private fun MusicPages(
    store: AppStore, wide: Boolean, inset: Dp, padding: State<Dp>, backdrop: MochiBackdrop?, shownTab: MutableState<PageId>,
) {
    PageTransition(store.pageFrame, wide, backdrop, shownTab) { route, active ->
        val bottom = inset + (if (wide) 24.dp else 92.dp) + padding.value
        val page = route.page
        val full = Modifier.fillMaxSize()
        when (page) {
            PageId.TERMS -> Box(full.statusBarsPadding()) { TermsScreen(store, bottom) }
            PageId.SETTINGS, PageId.ACCOUNT -> SettingsScreen(store, wide, full, bottom, page)
            PageId.DOWNLOADS -> DownloadsScreen(store, wide, full, bottom)
            PageId.PLAYLISTS, PageId.PLAYLIST, PageId.SOCIAL -> BrowseRefresh(store.browseRevision, active, wide) {
                ListsScreen(store, wide, full, bottom, route)
            }
            else -> when {
                page != PageId.SEARCH && store.loading && store.tracks.isEmpty() -> MochiActivityIndicator(Modifier.align(Alignment.Center), size = 30.dp)
                page != PageId.SEARCH && store.problem != null && store.tracks.isEmpty() -> Column(
                    Modifier.align(Alignment.Center).statusBarsPadding().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    MochiText(store.problem.orEmpty())
                    MochiButton({ store.reload() }, style = MochiButtonStyle.Text) { MochiText(stringResource(Res.string.app_reload)) }
                    val help = if (store.provider.account != null) PageId.ACCOUNT else PageId.SETTINGS
                    MochiButton({ store.go(help) }, style = MochiButtonStyle.Text) { MochiText(help.label) }
                }
                else -> BrowseRefresh(store.browseRevision, active, wide) {
                    BrowseScreen(store, wide, full, bottom, route, active)
                }
            }
        }
    }
}

@Composable
private fun MusicLayout(
    store: AppStore, tabs: List<PageId>, desktop: Boolean, wide: Boolean, sidebarWidth: Dp,
    content: @Composable () -> Unit,
) {
    if (desktop) {
        // Win32 hit testing sees registered rectangles even behind an overlay.
        CompositionLocalProvider(LocalPageDragEnabled provides !store.showPlayer) {
            DesktopSidebarLayout(store, tabs, wide, sidebarWidth, content)
        }
    } else {
        val sidebar = key(wide) { rememberMochiSidebarState(initiallyOpen = wide) }
        MochiSidebarLayout(
            state = sidebar,
            sidebar = { Sidebar(store, tabs) },
            style = MochiSidebarStyle.Docked,
            maxWidth = sidebarWidth,
            content = content,
        )
    }
}

private fun handleKeys(e: KeyEvent, store: AppStore, desktop: Boolean): Boolean {
    if (e.type != KeyEventType.KeyDown || store.dialog != null || !store.consent) return false
    when {
        e.key == Key.Escape -> return store.back()
        e.key == Key.F && (e.isCtrlPressed || e.isMetaPressed) && PageId.SEARCH in store.tabs -> {
            if (desktop) store.openDesktopDestination(Route(PageId.SEARCH)) else store.go(PageId.SEARCH)
        }
        store.page == PageId.SEARCH && !store.showPlayer -> return false
        store.current == null -> return false
        e.key == Key.Spacebar -> store.toggle()
        e.key == Key.DirectionLeft -> store.seek(store.playback.positionMs - 5000)
        e.key == Key.DirectionRight -> store.seek(store.playback.positionMs + 5000)
        else -> return false
    }
    return true
}

@Composable
private fun ColumnScope.Sidebar(store: AppStore, tabs: List<PageId>) {
    val colors = MochiTheme.colorScheme
    val reduced = mochiReduceMotion()
    val shortcuts = store.library.lists.take(6)
    val route = store.sidebarSelection { item ->
        when (item.page) {
            PageId.PLAYLIST -> shortcuts.any { it.id == item.arg }
            PageId.SONGS, PageId.ARTISTS, PageId.ALBUMS, PageId.FAVORITES, PageId.PLAYLISTS -> true
            else -> item.page.isUtilityPage
        }
    }
    Spacer(Modifier.statusBarsPadding().height(12.dp))
    @Composable fun entry(id: PageId, label: String = id.label, icon: String = id.icon, arg: String = "") {
        key(id, arg) {
            val selected = route.page == id && route.arg == arg
            val tint by animateColorAsState(
                if (selected) colors.primary else colors.onSurface,
                tween(if (reduced) 0 else 145), label = "Sidebar selection",
            )
            MochiSidebarItem(label, onClick = { store.go(id, arg) }, selected = selected, leading = {
                NavigationGlyph(icon, tint, selected, 19.dp, sidebar = true)
            })
        }
    }
    val scroll = rememberScrollState()
    Column(Modifier.weight(1f).mochiScrollFadeMask(scroll, 24.dp).verticalScroll(scroll)) {
        if (PageId.SEARCH in tabs) entry(PageId.SEARCH)
        tabs.filter { it != PageId.SEARCH }.forEach { entry(it) }
        MochiSidebarSectionHeader(stringResource(Res.string.app_my_music))
        entry(PageId.SONGS)
        entry(PageId.ARTISTS)
        entry(PageId.ALBUMS)
        if (store.can(Action.FAVORITE) || store.library.favorites.isNotEmpty()) entry(PageId.FAVORITES)
        if (store.canManageDownloads) entry(PageId.DOWNLOADS)
        if (store.can(Action.PLAYLISTS)) {
            MochiSidebarSectionHeader(PageId.PLAYLISTS.label)
            entry(PageId.PLAYLISTS, stringResource(Res.string.app_all_lists))
            shortcuts.forEach { entry(PageId.PLAYLIST, it.title, "musical-notes", it.id) }
        }
    }
    Spacer(Modifier.height(10.dp))
    entry(PageId.SETTINGS)
    if (store.provider.account != null) {
        val account = store.source
        val signedIn = account.account.isNotBlank()
        val title = if (signedIn) account.name.ifBlank {
            store.provider.account?.accounts?.get(account.account) ?: account.account
        } else PageId.ACCOUNT.label
        val accountSelected = route.page == PageId.ACCOUNT
        val avatarColor by animateColorAsState(
            if (accountSelected) colors.primary else colors.primary.copy(.12f),
            tween(if (reduced) 0 else 145), label = "Account selection",
        )
        MochiSidebarProfileRow(
            name = title, onClick = { store.go(PageId.ACCOUNT) },
            modifier = Modifier.semantics { selected = accountSelected },
            subtitle = if (signedIn) PageId.ACCOUNT.label else null,
            avatar = {
                Box(Modifier.size(34.dp).background(avatarColor, CircleShape), contentAlignment = Alignment.Center) {
                    Glyph("person", tint = if (accountSelected) colors.onPrimary else colors.primary, size = 19.dp)
                }
            },
            trailing = { Glyph("chevron-forward", size = 15.dp, tint = colors.onSurfaceVariant) }
        )
    }
    Spacer(Modifier.navigationBarsPadding().height(8.dp))
}
