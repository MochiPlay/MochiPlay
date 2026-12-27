package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.Glyph
import dev.mochiplay.app.AppStore
import dev.mochiplay.lyrics.LyricsParser
import dev.mochiplay.provider.*
import kotlinx.coroutines.*
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiChipGroup
import ui.feice.mochi.basic.MochiProgressBar
import ui.feice.mochi.basic.MochiSearchBar
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.effect.glass.LocalMochiBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBarBackdrop
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.foundation.background

private val lrcMetaTag = Regex("""^\[[a-z]{2,8}:.*]$""", RegexOption.IGNORE_CASE)

internal class SearchUi(private val app: AppStore) {
    var history by mutableStateOf(app.readPref("searchHistory")?.lines().orEmpty().filter { it.isNotBlank() })
    var focused by mutableStateOf(false)
    var scopeLibrary by mutableStateOf(false)
    var pages by mutableStateOf(emptyList<Page<Track>>()); private set
    var requested by mutableIntStateOf(1)
    val loading get() = requested > pages.size && failure == null
    val next get() = pages.lastOrNull()?.next
    var libraryMatches by mutableStateOf(emptyList<Track>())
    val results by derivedStateOf {
        (pages.flatMap { it.items } + libraryMatches).distinctBy { it.ref }
    }
    var snippets by mutableStateOf(emptyMap<MediaRef, String>())
    var failure by mutableStateOf<String?>(null)

    fun show(index: Int, cursor: String?, page: Page<Track>) {
        if (index > 0 && pages.getOrNull(index - 1)?.next != cursor) return
        val old = pages.getOrNull(index)
        if (page == old) return
        // Replace a refreshed page in place. A changed continuation invalidates only its suffix.
        if (old != null) app.displayContentChanged()
        val sameChain = old == null || old.next == page.next
        if (!sameChain) requested = index + 1
        pages = pages.take(index) + page + if (sameChain) pages.drop(index + 1) else emptyList()
        if (pages.size == requested) failure = null
    }
    var attempt by mutableIntStateOf(0)
    var submitted by mutableStateOf(false)
    var filter by mutableStateOf<Kind?>(null)
    val query get() = app.query.trim()
    fun edit(text: String) {
        val unchanged = query == text.trim()
        app.query = text
        if (unchanged) return
        pages = emptyList(); requested = 1; libraryMatches = emptyList(); snippets = emptyMap()
        failure = null; submitted = false; filter = null
    }
    fun save(text: String = query) {
        if (text.isBlank()) return
        history = (listOf(text) + history.filterNot { it.equals(text, true) }).take(8)
        app.writePref("searchHistory", history.joinToString("\n"))
        submitted = true
    }
    fun erase(text: String? = null) {
        history = if (text == null) emptyList() else history - text
        app.writePref("searchHistory", history.joinToString("\n"))
    }
}

@Composable
internal fun Browser.searchState(list: LazyListState): SearchUi {
    val session = app.displaySession
    val state = rememberSaveable(session, saver = listSaver<SearchUi, String>(
        save = { listOf(it.scopeLibrary.toString(), it.filter?.name.orEmpty(), it.submitted.toString()) },
        restore = { data -> SearchUi(app).apply {
            scopeLibrary = data[0].toBoolean()
            filter = Kind.entries.find { it.name == data[1] }
            submitted = data[2].toBoolean()
        } },
    )) { SearchUi(app) }
    val q = state.query
    val offline = app.displayOffline
    val localCatalog = if (app.provider.imports != null) app.catalog else null
    var previous by rememberSaveable { mutableStateOf(q) }
    LaunchedEffect(q) {
        if (previous != q) { previous = q; list.scrollToItem(0) }
    }
    if (q.isBlank()) return state
    // A downloaded song can be searchable even when this exact query was never submitted online.
    val fallback = if (localCatalog == null && (offline || state.scopeLibrary || state.failure != null)) app.tracks else null
    LaunchedEffect(state, q, fallback) {
        state.libraryMatches = if (fallback == null) emptyList() else withContext(Dispatchers.Default) {
            fallback.filter { track ->
                (track.ref.kind == Kind.SONG || track.video) && (track.title.contains(q, true) ||
                    track.artist.contains(q, true) || track.album.contains(q, true))
            }
        }
    }
    // One effect per visible page, so loading more can't cancel an earlier background refresh.
    repeat(state.requested) { index ->
        val cursor = if (index == 0) null else state.pages.getOrNull(index - 1)?.next ?: return@repeat
        LaunchedEffect(session, state, q, cursor, offline, localCatalog, state.attempt) {
            if (index == state.requested - 1) state.failure = null
            val access = app.status(Action.SEARCH)
            if (!access.enabled && !(offline && access.reason == Reason.OFFLINE)) {
                state.failure = access.message
                return@LaunchedEffect
            }
            try {
                val page = session.search(q, cursor) {
                    if (q == state.query) state.show(index, cursor, it)
                }
                if (page == null && index >= state.pages.size) {
                    state.failure = text(if (offline) Res.string.offline_waiting_network else Res.string.browse_search_failure)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (index >= state.pages.size) state.failure = e.message ?: text(Res.string.browse_search_failure)
            }
        }
        val page = state.pages.getOrNull(index) ?: return@repeat
        if (app.can(Action.SEARCH_LYRICS)) LaunchedEffect(session, page, q, offline) {
            val excerpts = withContext(Dispatchers.Default) {
                buildMap<MediaRef, String> {
                    for (track in page.items) {
                        if (track.hasLyrics != true) continue
                        try {
                            session.lyrics(track) { data ->
                                val line = LyricsParser.parse(data.text).lines.firstOrNull {
                                    !lrcMetaTag.matches(it.text.trim()) && it.text.contains(q, ignoreCase = true)
                                }
                                if (line != null) put(track.ref, line.text)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* A missing excerpt does not invalidate the page. */ }
                    }
                }
            }
            if (state.query == q) state.snippets += excerpts
        }
    }
    return state
}

@Composable
internal fun SearchBox(text: String, hint: String, onText: (String) -> Unit,
    onFocused: (Boolean) -> Unit = {}, onSubmit: () -> Unit = {}, focusSerial: Int? = null) {
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val initialSerial = remember { focusSerial }
    LaunchedEffect(focusSerial) { if (focusSerial != null && focusSerial != initialSerial) requester.requestFocus() }
    val inherited = LocalMochiBackdrop.current
    val glassEnabled = MochiTheme.materials.bar != null
    // When embedded inside a scrolling list (e.g. Library albums/artists/songs), supply a safe local backdrop
    // so MochiSearchBar still renders Liquid Glass matching Settings without recursive self-sampling.
    val ownBackdrop = if (inherited == null && glassEnabled) rememberMochiBarBackdrop(MochiTheme.colorScheme.surfaceVariant) else null
    val bar: @Composable () -> Unit = {
        MochiSearchBar(
            query = text, onQueryChange = onText, placeholder = hint,
            modifier = Modifier.onFocusChanged { onFocused(it.hasFocus) }.focusGroup().focusRequester(requester)
                .semantics { contentDescription = hint },
            cancelText = text(Res.string.browse_clear_search),
            onSearch = { focus.clearFocus(); onSubmit() },
            height = 48.dp,
        )
    }
    if (ownBackdrop != null) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(50))
                .mochiBackdropSource(ownBackdrop).background(MochiTheme.colorScheme.surfaceVariant))
            CompositionLocalProvider(LocalMochiBackdrop provides ownBackdrop) { bar() }
        }
    } else {
        bar()
    }
}

@Composable
internal fun Browser.SearchScopeControl(ui: SearchUi) {
    MochiSegmentedControl(
        selectedIndex = if (ui.scopeLibrary) 1 else 0,
        onSelect = { ui.scopeLibrary = it == 1; ui.filter = null },
        items = listOf(app.provider.name, text(Res.string.browse_library)).toImmutableList(),
        modifier = Modifier.padding(horizontal = size.edge).padding(top = 8.dp, bottom = 2.dp)
            .then(if (size.desktop) Modifier.widthIn(max = 520.dp) else Modifier)
            .fillMaxWidth(),
    )
}

internal fun Browser.searchKindFilters(ui: SearchUi): List<Pair<Kind?, String>> {
    val q = ui.query
    if (q.isBlank()) return emptyList()
    fun available(track: Track) = !ui.scopeLibrary || track.id in libraryIds
    fun matches(record: Record) = record.title.contains(q, true) || record.subtitle.contains(q, true)
    val results = ui.results.filter(::available)
    val albums = index.albums.filter { matches(it) && it.tracks.any(::available) }
    val artists = index.artists.filter { matches(it) && it.tracks.any(::available) }
    val playlists = (library.lists.map(index::record) + if (ui.scopeLibrary) emptyList() else index.lists).filter(::matches)
    return buildList {
        add(null to text(Res.string.browse_all))
        if (results.any { !it.video }) add(Kind.SONG to text(Res.string.browse_songs))
        if (artists.isNotEmpty()) add(Kind.ARTIST to text(Res.string.browse_artists))
        if (albums.isNotEmpty()) add(Kind.ALBUM to text(Res.string.browse_albums))
        if (playlists.isNotEmpty()) add(Kind.PLAYLIST to text(Res.string.browse_playlist))
        if (results.any { it.video }) add(Kind.VIDEO to text(Res.string.browse_music_videos))
    }
}

@Composable
internal fun <T> Selector(values: List<Pair<T, String>>, selectedValue: T, onChange: (T) -> Unit) {
    MochiChipGroup(contentPadding = PaddingValues(horizontal = LocalBrowseSize.current.edge, vertical = 6.dp)) {
        values.forEach { (value, label) ->
            key(value) { MochiChip(label, selected = value == selectedValue, onClick = { onChange(value) }) }
        }
    }
}

internal fun LazyListScope.searchPage(b: Browser, ui: SearchUi) = with(b) {
    val q = ui.query
    if (q.isBlank()) {
        if (ui.history.isNotEmpty()) {
            item { SectionTitle(text(Res.string.browse_recent_searches)) { BrowseTextButton({ ui.erase() }, Modifier.offset(x = 10.dp)) { Label(text(Res.string.browse_clear), color = accent) } } }
            ui.history.forEach { text -> item { SearchTerm(text, { ui.edit(text); ui.save(text) }, { ui.erase(text) }) } }
        }
        if (ui.focused && app.can(Action.SEARCH_NATURAL)) item {
            Label(text(Res.string.browse_natural_search_hint), Modifier.padding(horizontal = size.edge, vertical = 10.dp), 15, muted, lines = 2)
        }
        val categories = buildList {
            addAll(index.genres)
            addAll(index.charts)
            addAll(index.editorial)
        }
        tiles(categories.withIndex().toList(), size, if (size.desktop) size.columns(219.dp) else 2, size.gap) { (i, category) ->
            val image = category.tracks.firstOrNull()?.let(index::portrait) ?: category.cover
            GenreTile(category.title, image, i) { open(category) }
        }
        if (categories.isEmpty()) item { EmptyPage("search", text(Res.string.browse_search_music), text(Res.string.browse_search_prompt)) }
        return@with
    }
    fun available(track: Track) = !ui.scopeLibrary || track.id in libraryIds
    fun matches(record: Record) = record.title.contains(q, true) || record.subtitle.contains(q, true)
    val results = ui.results.filter { available(it) }
    val albums = index.albums.filter { matches(it) && it.tracks.any(::available) }
    val artists = index.artists.filter { matches(it) && it.tracks.any(::available) }
    val playlists = (library.lists.map(index::record) + if (ui.scopeLibrary) emptyList() else index.lists).filter(::matches)
    val kinds = buildList<Pair<Kind?, String>> {
        add(null to text(Res.string.browse_all))
        if (results.any { !it.video }) add(Kind.SONG to text(Res.string.browse_songs))
        if (artists.isNotEmpty()) add(Kind.ARTIST to text(Res.string.browse_artists))
        if (albums.isNotEmpty()) add(Kind.ALBUM to text(Res.string.browse_albums))
        if (playlists.isNotEmpty()) add(Kind.PLAYLIST to text(Res.string.browse_playlist))
        if (results.any { it.video }) add(Kind.VIDEO to text(Res.string.browse_music_videos))
    }
    if (!ui.submitted && ui.focused && app.can(Action.SUGGEST)) {
        val terms = (artists.map { it.title } + albums.map { it.title } + results.map { it.title })
            .distinct().filter { it.contains(q, true) && !it.equals(q, true) }.take(3)
        terms.forEach { term -> item { SearchTerm(term, { ui.edit(term); ui.save(term) }) } }
    }
    for ((kind, title, group) in listOf(Triple(Kind.ARTIST, text(Res.string.browse_artists), artists), Triple(Kind.ALBUM, text(Res.string.browse_albums), albums), Triple(Kind.PLAYLIST, text(Res.string.browse_playlist), playlists))) {
        if (group.isNotEmpty() && (ui.filter == null || ui.filter == kind)) item {
            Shelf(title, group.size, size.square) { i ->
                val entry = group[i]
                RecordTile(entry) { ui.save(); open(entry) }
            }
        }
    }
    val songs = results.filter { ui.filter == null || ui.filter == if (it.video) Kind.VIDEO else Kind.SONG }
    if (songs.isNotEmpty()) {
        item { SectionTitle(text(Res.string.browse_results)) }
        items(songs.size, key = { "search:${songs[it].ref}" }) { i ->
            val song = songs[i]
            val snippet = ui.snippets[song.ref]
            val motion = if (size.reduceMotion) Modifier else Modifier.animateItem(
                fadeInSpec = tween(170), placementSpec = tween(210), fadeOutSpec = tween(115),
            )
            Box(motion) {
                SongRow(song, songs, subtitle = if (snippet == null) song.artist else "${song.artist} · $snippet",
                    onPlay = { ui.save(); play(song, songs) })
            }
        }
    }
    when {
        ui.loading -> item { MochiProgressBar(Modifier.fillMaxWidth().padding(horizontal = size.edge, vertical = 12.dp)) }
        app.displayOffline && ui.failure != null && ui.pages.isEmpty() && kinds.size > 1 -> Unit
        ui.failure != null -> item { EmptyPage("alert-circle", text(Res.string.browse_search_failure), ui.failure.orEmpty()) {
            BrowseTextButton({ ui.attempt++ }) { Label(text(Res.string.browse_retry), color = accent) }
        } }
        ui.next != null -> item { BrowseTextButton({ ui.requested++ }, Modifier.fillMaxWidth().padding(horizontal = size.edge, vertical = 8.dp)) { Label(text(Res.string.browse_more_results), color = accent) } }
        kinds.size == 1 -> item { EmptyPage("search", text(Res.string.browse_no_results), text(Res.string.browse_search_again)) }
    }
}

@Composable
private fun Browser.SearchTerm(text: String, use: () -> Unit, remove: (() -> Unit)? = null) {
    val endInset = if (remove != null) (size.edge - trailingIconShift).coerceAtLeast(0.dp) else size.edge
    Row(Modifier.fillMaxWidth().padding(start = size.edge, end = endInset).heightIn(min = 48.dp)
        .clip(RoundedCornerShape(8.dp)).browseClick(onClick = use),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (remove == null) "search" else "time", tint = muted, size = 18.dp)
        Label(text, Modifier.weight(1f).padding(horizontal = 12.dp))
        if (remove != null) IconAction("close", text(Res.string.browse_remove_search), size = 17.dp, tint = muted, onClick = remove)
    }
}
