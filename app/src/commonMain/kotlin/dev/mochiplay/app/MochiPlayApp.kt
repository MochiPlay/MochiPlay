package dev.mochiplay.app

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.ColorSchemeMode
import ui.feice.mochi.theme.ThemeController
import ui.feice.mochi.theme.MochiMaterials
import ui.feice.mochi.theme.mochiGlassMaterials
import androidx.compose.ui.unit.*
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
import org.jetbrains.compose.resources.stringResource

@Composable
fun MochiPlayApp(store: AppStore, titleBar: (@Composable () -> Unit)? = null) {
    ProvideLanguage {
        // Preserve scroll, focus, and open sheets when changing theme families.
        val bar by rememberUpdatedState(titleBar)
        val window = remember(store) {
            movableContentOf {
                val buttons = when {
                    store.glassEnabled -> store.buttonStyle
                    store.buttonStyle == ButtonStyle.GLASS -> ButtonStyle.TONAL
                    store.buttonStyle == ButtonStyle.TINTED -> ButtonStyle.FILLED
                    else -> store.buttonStyle
                }
                CompositionLocalProvider(
                    LocalButtonStyle provides buttons,
                    LocalMochiReduceMotion provides if (store.reduceMotion) true else null
                ) {
                    Column(Modifier.fillMaxSize().background(MochiTheme.colorScheme.background)) {
                        bar?.invoke()
                        MochiNavHost(rememberMochiNavigator("music"), windowGlass = store.glassEnabled) {
                            MochiPageMenuHost { MusicWindow(store) }
                        }
                    }
                }
            }
        }
        val dark = when (store.theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
        when (store.themeStyle) {
            ThemeStyle.MOCHI -> {
                val controller = remember(dark, store.highContrast) {
                    ThemeController(
                        colorSchemeMode = if (dark) ColorSchemeMode.MonetDark else ColorSchemeMode.MonetLight,
                        contrastLevel = if (store.highContrast) 1.0 else 0.0
                    )
                }
                val materials = if (store.glassEnabled) mochiGlassMaterials(store.glassStyle.material)
                    else MochiMaterials(scrollEdge = null)
                MochiTheme(controller = controller, materials = materials, content = window)
            }
            ThemeStyle.IOS -> MochiIosTheme(isDark = dark, highContrast = store.highContrast,
                glass = store.glassEnabled, blur = store.glassEnabled,
                glassMaterial = store.glassStyle.material, content = window)
        }
    }
}

@Composable
private fun MusicWindow(store: AppStore) {
    val scheme = MochiTheme.colorScheme
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current.containerSize
    val wide = with(LocalDensity.current) { window.width >= 880.dp.roundToPx() && window.height >= 440.dp.roundToPx() }
    Box(Modifier.fillMaxSize().background(scheme.background)
        .focusRequester(focus).onKeyEvent { e -> handleKeys(e,store) }.focusable()) {
        val contentState = rememberSaveableStateHolder()
        val tabs = store.tabs
        val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        if (!store.consent) {
            ConnectScreen(store)
        } else {
            // Keep the page and its open overlays mounted across the sidebar breakpoint.
            val sidebar = key(wide) { rememberMochiSidebarState(initiallyOpen = wide) }
            MochiSidebarLayout(
                state = sidebar,
                sidebar = { Sidebar(store, tabs) },
                style = MochiSidebarStyle.Docked,
                maxWidth = if (with(LocalDensity.current) { window.width < 1040.dp.roundToPx() }) 200.dp else 232.dp
            ) {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    val backdrop = rememberMochiBarBackdrop(scheme.background)
                    Box(Modifier.fillMaxSize().mochiBackdropSource(backdrop)) {
                        val bottom = inset + if (wide) {
                            if (store.current == null) 24.dp else 102.dp
                        } else if (store.current == null) 92.dp else 164.dp
                        val key = "${store.provider.id}/${store.source.account}/${store.tab}"
                        when {
                            store.page == PageId.TERMS -> TermsScreen(store, bottom)
                            store.page == PageId.SETTINGS || store.page == PageId.ACCOUNT -> SettingsScreen(store,wide,Modifier.fillMaxSize(),bottom)
                            store.page == PageId.DOWNLOADS -> DownloadsScreen(store,wide,Modifier.fillMaxSize(),bottom)
                            store.page in listOf(PageId.PLAYLISTS,PageId.PLAYLIST,PageId.SOCIAL) -> ListsScreen(store,wide,Modifier.fillMaxSize(),bottom)
                            store.loading && store.tracks.isEmpty() -> MochiActivityIndicator(Modifier.align(Alignment.Center), size = 30.dp)
                            store.problem != null -> Column(Modifier.align(Alignment.Center).padding(24.dp),horizontalAlignment = Alignment.CenterHorizontally) {
                                MochiText(store.problem.orEmpty())
                                MochiButton({ store.reload() }, style = MochiButtonStyle.Text) { MochiText(stringResource(Res.string.app_reload)) }
                                val help = if (store.provider.account != null) PageId.ACCOUNT else PageId.SETTINGS
                                MochiButton({ store.go(help) }, style = MochiButtonStyle.Text) { MochiText(help.label) }
                            }
                            else -> contentState.SaveableStateProvider(key) {
                                BrowseScreen(store,wide,Modifier.fillMaxSize(),bottom)
                            }
                        }
                        if (store.current != null || !wide) {
                            val base = scheme.background
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bottom + 12.dp)
                                .background(Brush.verticalGradient(0f to base.copy(alpha = 0f),
                                    .32f to base.copy(alpha = .52f), 1f to base.copy(alpha = .9f))))
                        }
                    }
                    CompositionLocalProvider(LocalMochiBackdrop provides backdrop) {
                        if (wide) {
                            if (store.current != null) DesktopBar(store, Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding())
                        } else if (store.tab in tabs) {
                            val items = remember(tabs, store.language) { tabs.map { tab ->
                                MochiTabItem(label = tab.label) { color -> Glyph(tab.icon, tint = color, size = 23.dp) }
                            }.toImmutableList() }
                            Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 570.dp).fillMaxWidth()
                                .navigationBarsPadding().padding(horizontal = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (store.current != null) MiniPlayer(store, Modifier.fillMaxWidth())
                                val behavior = store.tabStyle.behavior(store.reduceMotion)
                                MochiTabBar(selectedIndex = tabs.indexOf(store.tab), onSelect = { store.go(tabs[it]) },
                                    items = items, behavior = behavior, windowInsets = WindowInsets(0,0,0,0), onReselect = { store.go(tabs[it]) })
                            }
                        }
                    }
                }
            }
            val ms = if (store.reduceMotion) 0 else 270
            AnimatedVisibility(store.showPlayer && store.current != null,
                enter = slideInVertically(tween(ms)) { it } + fadeIn(tween(ms)),
                exit = slideOutVertically(tween(ms)) { it } + fadeOut(tween(ms))) {
                PlayerScreen(store,Modifier.fillMaxSize())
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
    Spacer(Modifier.statusBarsPadding().height(12.dp))
    @Composable fun entry(id: PageId, label: String = id.label, icon: String = id.icon, arg: String = "") {
        val selected = store.page == id && store.arg == arg
        MochiSidebarItem(label, onClick = { store.go(id, arg) }, selected = selected, leading = {
            Glyph(icon, size = 19.dp, tint = if (selected) colors.primary else colors.onSurface, filled = selected)
        })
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
            store.library.lists.take(6).forEach { entry(PageId.PLAYLIST, it.title, "musical-notes", it.id) }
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
        MochiSidebarProfileRow(
            name = title, onClick = { store.go(PageId.ACCOUNT) },
            subtitle = if (signedIn) PageId.ACCOUNT.label else null,
            avatar = {
                Box(Modifier.size(34.dp).background(colors.primary.copy(.12f), CircleShape), contentAlignment = Alignment.Center) {
                    Glyph("person", tint = colors.primary, size = 19.dp)
                }
            },
            trailing = { Glyph("chevron-forward", size = 15.dp, tint = colors.onSurfaceVariant) }
        )
    }
    Spacer(Modifier.navigationBarsPadding().height(8.dp))
}
