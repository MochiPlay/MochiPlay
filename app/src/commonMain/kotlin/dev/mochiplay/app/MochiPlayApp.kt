package dev.mochiplay.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import ui.feice.mochi.effect.glass.*
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import dev.mochiplay.i18n.*
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource

@Composable
fun MochiPlayApp(store: AppStore, titleBar: (@Composable () -> Unit)? = null) {
    ProvideLanguage {
        // Preserve scroll, focus, and open sheets when changing theme families.
        val bar by rememberUpdatedState(titleBar)
        // Present an interactive first frame before compiling the backdrop shaders on Android.
        val windowInfo = LocalWindowInfo.current
        var backdropReady by remember { mutableStateOf(titleBar != null || windowInfo.isWindowFocused) }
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
                    Box(Modifier.fillMaxSize().background(MochiTheme.colorScheme.background)) {
                        Column {
                            bar?.invoke()
                            MochiNavHost(rememberMochiNavigator("music"), windowGlass = glassEnabled) {
                                MochiPageMenuHost { MusicWindow(store) }
                            }
                        }
                        if (chrome != null) {
                            chrome.Controls(Modifier.align(Alignment.TopEnd).padding(top = 5.dp, end = 10.dp))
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
private fun MusicWindow(store: AppStore) {
    val scheme = MochiTheme.colorScheme
    val focus = remember { FocusRequester() }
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
    Box(Modifier.fillMaxSize().background(scheme.background)
        .focusRequester(focus).onKeyEvent { e -> handleKeys(e,store) }.focusable()) {
        val tabs = store.tabs
        val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        if (!store.consent) {
            ConnectScreen(store)
            if (LocalWindowChrome.current != null) {
                Spacer(Modifier.fillMaxWidth().height(54.dp).windowDragArea())
            }
        } else {
            val playerMotion = remember(store) { PlayerMotion() }
            // Keep the page and its open overlays mounted across the sidebar breakpoint.
            val sidebar = key(wide) { rememberMochiSidebarState(initiallyOpen = wide) }
            MochiSidebarLayout(
                state = sidebar,
                sidebar = { Sidebar(store, tabs) },
                style = MochiSidebarStyle.Docked,
                maxWidth = sidebarWidth
            ) {
                Box(Modifier.fillMaxSize()) {
                    val backdrop = rememberMochiBarBackdrop(scheme.background)
                    Box(Modifier.fillMaxSize().background(scheme.background).mochiBackdropSource(backdrop)) {
                        val padding = playerBottomPadding(wide, store.current != null || playerMotion.sheetPresent)
                        key(store.provider.id, store.source.account, store.source.region) {
                            MusicPages(store, wide, inset, padding)
                        }
                    }
                    CompositionLocalProvider(LocalMochiBackdrop provides backdrop) {
                        if (wide) {
                            PlayerBarHost(store, playerMotion, wide, Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding())
                        } else if (store.tab in tabs) {
                            val items = remember(store, tabs, store.language) { tabs.map { tab ->
                                MochiTabItem(label = tab.label) { color ->
                                    NavigationGlyph(tab.icon, color, store.tab == tab, 23.dp)
                                }
                            }.toImmutableList() }
                            Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 570.dp).fillMaxWidth()
                                .navigationBarsPadding().padding(horizontal = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                PlayerBarHost(store, playerMotion, wide, Modifier.fillMaxWidth())
                                val behavior = store.tabStyle.behavior(mochiReduceMotion())
                                MochiTabBar(selectedIndex = tabs.indexOf(store.tab), onSelect = { store.go(tabs[it]) },
                                    items = items, behavior = behavior, windowInsets = WindowInsets(0,0,0,0), onReselect = { store.go(tabs[it]) })
                            }
                        }
                    }
                }
            }
            PlayerOverlay(store, playerMotion, wide)
            if (LocalWindowChrome.current != null && (store.showPlayer || store.page == PageId.TERMS || store.problem != null && store.tracks.isEmpty())) {
                Spacer(Modifier.fillMaxWidth().padding(start = 84.dp, end = 156.dp).height(52.dp).windowDragArea())
            }
        }
        val toast = rememberMochiToastState()
        LaunchedEffect(store) {
            store.messages.collect { message ->
                if (message == null) toast.dismiss() else toast.show(message, durationMillis = 2600)
            }
        }
        MochiToastHost(toast)
        AppDialogs(store)
        LaunchedEffect(store.consent) { focus.requestFocus() }
    }
}

@Composable
private fun MusicPages(store: AppStore, wide: Boolean, inset: Dp, padding: State<Dp>) {
    PageTransition(store.pageFrame, wide) { route, active ->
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

private fun handleKeys(e: KeyEvent, store: AppStore): Boolean {
    if (e.type != KeyEventType.KeyDown || store.dialog != null || !store.consent) return false
    when {
        e.key == Key.Escape -> return store.back()
        e.key == Key.F && (e.isCtrlPressed || e.isMetaPressed) && PageId.SEARCH in store.tabs -> store.go(PageId.SEARCH)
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
    val current = store.sidebarRoute
    val shortcuts = store.library.lists.take(6)
    val route = if (current.page == PageId.PLAYLIST && shortcuts.none { it.id == current.arg }) {
        Route(PageId.PLAYLISTS)
    } else current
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
