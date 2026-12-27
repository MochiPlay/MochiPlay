package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.basic.MochiProgressBar
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
fun BrowseScreen(store: AppStore, wide: Boolean, modifier: Modifier = Modifier, bottomPadding: Dp = 0.dp) {
    val pages = rememberSaveableStateHolder()
    // A lazy item provider can outlive this composition during navigation. Freeze its route and UI state together.
    val page = store.page
    val route = Route(page, store.arg)
    val scopeKey = listOf(store.provider.id, store.source.account, store.source.region, store.tab, page, route.arg).joinToString("\u0000")
    val catalog = remember(store.catalog) { CatalogIndex(store.catalog, store.tracks) }
    var lastScroll by remember { mutableIntStateOf(store.scrollToTopSerial) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val metrics = remember(maxWidth, wide, store.highContrast, store.reduceMotion) {
            BrowseSize(maxWidth, wide, store.highContrast, store.reduceMotion)
        }
        val browser = remember(store, catalog, metrics, store.library, route) { Browser(store, catalog, metrics, route) }
        CompositionLocalProvider(LocalBrowseSize provides metrics) {
            pages.SaveableStateProvider(scopeKey) {
                val list = rememberLazyListState()
                val sectionUi = rememberSectionUi()
                LaunchedEffect(store.scrollToTopSerial) {
                    if (lastScroll != store.scrollToTopSerial) {
                        lastScroll = store.scrollToTopSerial
                        if (store.reduceMotion) list.scrollToItem(0) else list.animateScrollToItem(0)
                    }
                }
                val root = page <= PageId.SEARCH
                Column(Modifier.fillMaxSize()) {
                    if (!root) browser.BackBar()
                    if (store.loading) MochiProgressBar(Modifier.fillMaxWidth())
                    val search = if (page == PageId.SEARCH) browser.searchState(list) else null
                    val library = if (page == PageId.LIBRARY) browser.libraryState() else null
                    LazyColumn(Modifier.fillMaxSize(), state = list,
                        contentPadding = PaddingValues(bottom = bottomPadding + 32.dp)) {
                        if (root) item("page-title") { browser.PageHeading(library) }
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
                            page == PageId.ARTIST || page == PageId.ALBUM || page == PageId.COLLECTION -> releasePage(browser)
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
private fun Browser.BackBar() {
    Row(Modifier.fillMaxWidth().padding(horizontal = (size.edge - trailingIconShift).coerceAtLeast(0.dp)).heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BrowseIconButton({ app.back() }, Modifier.semantics { contentDescription = text(Res.string.browse_back) }) {
            Arrow(back = true, tint = LocalContentColor.current, size = 22.dp, modifier = Modifier.offset(x = (-1).dp))
        }
        Spacer(Modifier.weight(1f))
        val record = currentRecord()
        if (record != null) {
            if (record.kind == Kind.ARTIST) {
                val favorite = record.pin in library.favorites
                val action = if (favorite) Action.UNFAVORITE else Action.FAVORITE
                if (app.can(action)) BrowseIconButton({
                    app.update(action) { lib -> lib.copy(favorites = if (favorite) lib.favorites - record.pin else lib.favorites + record.pin) }
                }, Modifier.semantics { contentDescription = if (favorite) text(Res.string.browse_unfavorite_artist) else text(Res.string.browse_favorite_artist) }) {
                    Glyph("star", tint = accent, filled = favorite)
                }
            }
            Options(recordOptions(record))
        }
        if (route.page == PageId.HISTORY && history.isNotEmpty() && app.can(Action.HISTORY)) {
            IconAction("trash", text(Res.string.browse_clear)) { app.clearHistory() }
        }
        if (route.page == PageId.CREDITS) app.track(route.arg)?.let { track ->
            IconAction("ellipsis-horizontal", text(Res.string.browse_options)) { app.menu(track) }
        }
    }
}

@Composable
private fun Browser.PageHeading(libraryState: LibraryUi?) {
    val endInset = (size.edge - if (!size.desktop) 7.dp else 0.dp).coerceAtLeast(0.dp)
    Row(Modifier.fillMaxWidth().padding(start = size.edge, end = endInset, top = if (size.desktop) 22.dp else 8.dp)
        .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(route.page.label, Modifier.weight(1f).semantics { heading() }, 34, weight = FontWeight.Bold, lines = 2)
        Spacer(Modifier.width(8.dp))
        if (libraryState != null) LibraryActions(libraryState)
        if (!size.desktop) {
            if (libraryState != null) Spacer(Modifier.width(6.dp))
            val account = app.provider.account != null
            BrowseIconButton(
                onClick = { app.go(if (account) PageId.ACCOUNT else PageId.SETTINGS) },
                modifier = Modifier.semantics { contentDescription = if (account) text(Res.string.browse_account) else text(Res.string.browse_settings) },
            ) {
                val name = app.source.name.takeIf { app.source.account.isNotBlank() }.orEmpty()
                if (name.isNotEmpty()) Box(Modifier.size(34.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
                    Label(name.take(1), size = 16, color = MochiTheme.colorScheme.onPrimary, weight = FontWeight.SemiBold)
                } else Glyph(if (account) "person-circle" else "settings", size = if (account) 30.dp else 26.dp, tint = muted)
            }
        }
    }
}

@Composable
internal fun Browser.Heading(title: String, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = size.edge).padding(top = 3.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Label(title, Modifier.weight(1f).semantics { heading() }, 32, weight = FontWeight.Bold, lines = 3)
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
