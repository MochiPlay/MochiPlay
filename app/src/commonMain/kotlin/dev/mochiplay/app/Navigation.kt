package dev.mochiplay.app

import androidx.compose.runtime.*
import dev.mochiplay.provider.*

import dev.mochiplay.i18n.*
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
}
enum class DialogId { QUALITY, OUTPUT, CREATE_LIST, ADD_TO_LIST, SLEEP, IMPORT, TRACK, DOWNLOAD, TERMS, REVOKE, REPORT }
enum class PlayerMode { ART, LYRICS, QUEUE }

data class Route(val page: PageId, val arg: String = "")

open class Navigation {
    private val stacks = mutableStateMapOf<PageId, List<Route>>()
    private var rootTab = PageId.HOME
    var tab by mutableStateOf(PageId.HOME); private set
    private val stack get() = stacks[tab].orEmpty()
    val page get() = stack.lastOrNull()?.page ?: tab
    val arg get() = stack.lastOrNull()?.arg.orEmpty()
    var scrollToTopSerial by mutableIntStateOf(0); private set
    var query by mutableStateOf("")
    var dialog by mutableStateOf<DialogId?>(null)
    var showPlayer by mutableStateOf(false)
    var playerMode by mutableStateOf(PlayerMode.ART)
    var selected by mutableStateOf<Track?>(null)
    fun go(page: PageId, arg: String = "") {
        dialog = null
        showPlayer = false
        if (page <= PageId.SEARCH) {
            if (tab == page) { stacks.remove(page); scrollToTopSerial++ }
            tab = page
        } else if (Route(page, arg) != stack.lastOrNull()) stacks[tab] = stack + Route(page, arg)
    }
    fun back(): Boolean {
        when {
            dialog != null -> dialog = null
            showPlayer && playerMode != PlayerMode.ART -> playerMode = PlayerMode.ART
            showPlayer -> showPlayer = false
            stack.isNotEmpty() -> stacks[tab] = stack.dropLast(1)
            tab != rootTab -> tab = rootTab
            else -> return false
        }
        return true
    }
    protected fun resetNavigation(root: PageId) {
        rootTab = root
        dialog = null; showPlayer = false; playerMode = PlayerMode.ART
        selected = null; query = ""; stacks.clear(); tab = root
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
