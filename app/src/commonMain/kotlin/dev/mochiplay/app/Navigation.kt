package dev.mochiplay.app

import androidx.compose.runtime.*
import dev.mochiplay.provider.*

import dev.mochiplay.i18n.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.StringResource

enum class PageId(private val title: StringResource, val icon: String) {
    HOME(Res.string.nav_home, "home"), DISCOVER(Res.string.nav_discover, "grid"), RADIO(Res.string.nav_radio, "radio"),
    LIBRARY(Res.string.nav_library, "albums"), SEARCH(Res.string.nav_search, "search"), ALBUM(Res.string.nav_album, "disc"),
    ARTIST(Res.string.nav_artist, "mic"), COLLECTION(Res.string.nav_featured, "musical-notes"), SECTION(Res.string.nav_browse, "grid"),
    EVENTS(Res.string.nav_concerts, "ticket"), EVENT(Res.string.nav_event, "ticket"), SONGS(Res.string.nav_songs, "musical-note"),
    ARTISTS(Res.string.nav_artists, "mic"), ALBUMS(Res.string.nav_albums, "disc"), VIDEOS(Res.string.nav_videos, "videocam"),
    HISTORY(Res.string.nav_history, "time"), FAVORITES(Res.string.nav_favorites, "star"), PLAYLISTS(Res.string.nav_playlists, "list"),
    PLAYLIST(Res.string.nav_playlist, "list"), DOWNLOADS(Res.string.nav_downloads, "arrow-down-circle"), SETTINGS(Res.string.nav_settings, "settings"),
    TERMS(Res.string.nav_terms, "document-text"), SOCIAL(Res.string.nav_friends, "people"), ACCOUNT(Res.string.nav_account, "person-circle"),
    CREDITS(Res.string.nav_credits, "reader");

    val label: String get() = text(title)
    val isUtilityPage: Boolean get() = this == SETTINGS || this == ACCOUNT || this == DOWNLOADS || this == TERMS
}
enum class DialogId { QUALITY, OUTPUT, CREATE_LIST, ADD_TO_LIST, SLEEP, IMPORT, TRACK, DOWNLOAD, TERMS, REVOKE, REPORT }
enum class PlayerMode { ART, LYRICS, QUEUE }

@Serializable
data class Route(val page: PageId, val arg: String = "")

// A departing page keeps its own arguments, even when the next page has the same PageId.
internal data class PageFrame(val tab: PageId, val route: Route, val depth: Int) {
    val stateKey = "$tab/$depth/${route.page}/${route.arg}"
}

@Serializable
private data class SavedNavigation(
    val tab: PageId,
    val stacks: Map<PageId, List<Route>> = emptyMap(),
    val query: String = "",
)

open class Navigation {
    private val stacks = mutableStateMapOf<PageId, List<Route>>()
    private val utilityStack = mutableStateListOf<Route>()
    private var rootTab = PageId.HOME
    protected var onRouteChanged: (() -> Unit)? = null
    var tab by mutableStateOf(PageId.HOME); private set
    private val stack get() = stacks[tab].orEmpty()
    internal val currentRoute get() = utilityStack.lastOrNull() ?: stack.lastOrNull() ?: Route(tab)
    internal val pageFrame get() = PageFrame(tab, currentRoute, stack.size + utilityStack.size)
    // A nested album or artist should keep its nearest sidebar destination highlighted.
    internal val sidebarRoute: Route get() = utilityStack.lastOrNull()?.let {
        if (it.page == PageId.TERMS) Route(PageId.SETTINGS) else it
    } ?: stack.lastOrNull {
        when (it.page) {
            PageId.SONGS, PageId.ARTISTS, PageId.ALBUMS, PageId.FAVORITES, PageId.PLAYLISTS, PageId.PLAYLIST -> true
            else -> false
        }
    } ?: Route(tab)
    val page get() = currentRoute.page
    val arg get() = currentRoute.arg
    private val reselects = mutableStateMapOf<PageId, Int>()
    internal fun reselectSerial(page: PageId) = reselects[page] ?: 0
    val scrollToTopSerial get() = reselectSerial(tab)
    var query by mutableStateOf("")
    var dialog by mutableStateOf<DialogId?>(null)
    var showPlayer by mutableStateOf(false)
    var playerMode by mutableStateOf(PlayerMode.ART)
    var selected by mutableStateOf<Track?>(null)
    fun go(page: PageId, arg: String = "") {
        dialog = null
        showPlayer = false
        val target = Route(page, arg)
        when {
            page <= PageId.SEARCH -> {
                if (tab == page) {
                    if (stack.isNotEmpty()) stacks.remove(page)
                    else if (utilityStack.isEmpty()) reselects[page] = scrollToTopSerial + 1
                }
                utilityStack.clear()
                tab = page
                onRouteChanged?.invoke()
            }
            page.isUtilityPage -> {
                if (utilityStack.lastOrNull() != target) {
                    utilityStack.remove(target)
                    utilityStack.add(target)
                }
            }
            else -> {
                utilityStack.clear()
                if (target != stack.lastOrNull()) {
                    stacks[tab] = stack + target
                    onRouteChanged?.invoke()
                }
            }
        }
    }
    fun back(): Boolean {
        when {
            dialog != null -> dialog = null
            showPlayer && playerMode != PlayerMode.ART -> playerMode = PlayerMode.ART
            showPlayer -> showPlayer = false
            utilityStack.isNotEmpty() -> utilityStack.removeAt(utilityStack.lastIndex)
            stack.isNotEmpty() -> {
                stacks[tab] = stack.dropLast(1)
                onRouteChanged?.invoke()
            }
            tab != rootTab -> {
                tab = rootTab
                onRouteChanged?.invoke()
            }
            else -> return false
        }
        return true
    }
    protected fun exportNavigation(): String {
        val contentStacks = stacks.entries
            .filter { (root, routes) -> root <= PageId.SEARCH && routes.isNotEmpty() }
            .associate { (root, routes) -> root to routes.filterNot { it.page.isUtilityPage } }
            .filterValues { it.isNotEmpty() }
        return Json.encodeToString(SavedNavigation(tab = tab, stacks = contentStacks, query = query))
    }
    protected fun restoreNavigation(raw: String?, allowedTabs: Set<PageId>, root: PageId) {
        rootTab = root
        dialog = null; showPlayer = false; playerMode = PlayerMode.ART
        selected = null; utilityStack.clear(); stacks.clear()
        val saved = raw?.let { runCatching { Json.decodeFromString<SavedNavigation>(it) }.getOrNull() }
        if (saved == null) {
            query = ""; tab = root
            return
        }
        query = saved.query
        saved.stacks.forEach { (tabId, routes) ->
            if (tabId in allowedTabs) {
                val filtered = routes.filterNot { it.page.isUtilityPage }
                if (filtered.isNotEmpty()) stacks[tabId] = filtered
            }
        }
        tab = if (saved.tab in allowedTabs) saved.tab else root
    }
    protected fun resetNavigation(root: PageId) {
        rootTab = root
        dialog = null; showPlayer = false; playerMode = PlayerMode.ART
        selected = null; query = ""; utilityStack.clear(); stacks.clear(); tab = root
    }
    fun menu(track: Track) { selected = track; dialog = DialogId.TRACK }
    fun quality() { dialog = DialogId.QUALITY }
    fun output() { dialog = DialogId.OUTPUT }
}

internal expect class Preferences(dir: String) {
    fun get(key: String): String?
    fun set(key: String, value: String?)
    fun removeScope(prefix: String)
}
