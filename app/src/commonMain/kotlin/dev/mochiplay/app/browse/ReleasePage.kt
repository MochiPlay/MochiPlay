package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.basic.MochiHorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.Art
import dev.mochiplay.app.PageId
import dev.mochiplay.app.player.*
import dev.mochiplay.provider.*

internal fun Browser.currentRecord(): Record? = when (route.page) {
    PageId.ARTIST -> index.artist(route.arg)
    PageId.ALBUM -> index.albums.firstOrNull { it.title == route.arg }
    PageId.COLLECTION -> index.collections[route.arg]
    else -> null
}

internal fun LazyListScope.releasePage(b: Browser) = with(b) {
    val entry = currentRecord()
    if (entry == null) {
        item { EmptyPage("albums", text(Res.string.browse_not_found)) }
        return@with
    }
    val tracks = entry.tracks
    val artist = entry.kind == Kind.ARTIST
    val album = entry.kind == Kind.ALBUM
    val chart = entry in index.charts
    item { ReleaseHeader(entry) }
    if (tracks.isEmpty()) item { EmptyPage("musical-notes", text(Res.string.browse_empty_songs)) }
    if (artist && tracks.isNotEmpty()) item { SectionTitle(text(Res.string.browse_top_songs)) }
    if (album) {
        val discs = tracks.groupBy { it.disc }
        discs.forEach { (disc, list) ->
            if (discs.size > 1) item { SectionTitle(text(Res.string.browse_disc, disc)) }
            items(list.size) { i ->
                val song = list[i]
                val byline = listOf(song.artist.takeUnless { it == entry.subtitle }, song.credits["movement"]).caption()
                SongRow(song, tracks, number = song.number, album = true, subtitle = byline)
            }
        }
    } else songRows(b, tracks, chart)
    if (tracks.isNotEmpty()) item {
        val total = tracks.sumOf { it.durationMs } / 1000
        val duration = if (total > 0) "${total / 60}:${(total % 60).toString().padStart(2, '0')}" else null
        val count = if (tracks.size == 1) text(Res.string.browse_single_song) else text(Res.string.browse_song_count, tracks.size)
        Label(listOf(count, duration).caption(), Modifier.padding(horizontal = size.edge, vertical = 14.dp), 14, muted, tabular = true)
    }
    if (artist) {
        val albums = index.albums.filter { release -> release.tracks.any { it.artist == entry.title } }
        item { RecordShelf(text(Res.string.browse_albums), albums) }
        if (app.can(Action.EVENTS)) item { EventShelf(index.events.filter { it.artist == entry.title }) }
    }
    if (album) {
        val recordings = tracks.map { it.title to it.artist }.toSet()
        val versions = index.albums.filter { release -> release.title != entry.title && release.tracks.any { it.title to it.artist in recordings } }
        val related = index.albums.filter { it.title != entry.title && it.subtitle == entry.subtitle && it !in versions }
        val previews = app.tracks.filter { it.preview && it.album == entry.title && app.can(Action.PREVIEW, it) }
        if (previews.isNotEmpty()) {
            item { SectionTitle(text(Res.string.browse_preview)) }
            songRows(b, previews)
        }
        val label = tracks.mapNotNull { it.credits["label"] }.distinct().singleOrNull()
        if (label != null) item {
            Box(Modifier.padding(horizontal = size.edge)) { NavLine(label, "disc") { section("label:$label") } }
        }
        if (tracks.size == 1 && app.can(Action.CREDITS, tracks.first())) item {
            Box(Modifier.padding(horizontal = size.edge)) { NavLine(text(Res.string.browse_credits), "reader") { app.go(PageId.CREDITS, tracks.first().id) } }
        }
        item { RecordShelf(text(Res.string.browse_other_versions), versions) }
        item { RecordShelf(text(Res.string.browse_more_albums), related) }
    }
    if (app.can(Action.VIDEO)) {
        val videos = index.videos.filter { if (artist) it.artist == entry.title else it.album == entry.title }
        item { TrackShelf(text(Res.string.browse_music_videos), videos) }
    }
    if (entry.kind == Kind.PLAYLIST) {
        val genres = tracks.map { it.genre }.toSet()
        val related = index.editorial.filter { it != entry && it.tracks.any { t -> t.genre in genres } }
        item { RecordShelf(text(Res.string.browse_similar), related) }
    }
}

@Composable
private fun Browser.ReleaseHeader(entry: Record) {
    val artist = entry.kind == Kind.ARTIST
    val album = entry.kind == Kind.ALBUM
    val desktop = size.desktop
    val alignment = if (desktop) Alignment.Start else Alignment.CenterHorizontally
    val textAlign = if (desktop) TextAlign.Start else TextAlign.Center
    val tracks = entry.tracks
    val first = tracks.firstOrNull()
    val category = if (album) listOf(tracks.map { it.genre }.distinct().singleOrNull(), first?.year?.toString()).caption() else ""
    val artSize = if (desktop) (size.inner * .33f).coerceAtMost(292.dp) else (size.inner * .73f).coerceAtMost(286.dp)
    @Composable fun Cover() {
        Art(entry.cover, Modifier.size(artSize).clip(if (artist) CircleShape else RoundedCornerShape(13.dp)), 0.dp)
    }
    @Composable fun Info(modifier: Modifier) {
        Column(modifier, horizontalAlignment = alignment, verticalArrangement = Arrangement.spacedBy(if (desktop) 6.dp else 4.dp)) {
            Label(entry.title, Modifier.semantics { heading() }, if (desktop || artist) 29 else 23,
                weight = FontWeight.Bold, lines = 4, align = textAlign)
            if (entry.subtitle.isNotBlank()) {
                val target = if (album) index.artist(entry.subtitle) else null
                val action: (() -> Unit)? = when {
                    target != null -> ({ open(target) })
                    entry.kind == Kind.PLAYLIST && entry in index.editorial -> ({ section("curator:${entry.subtitle}") })
                    artist && first?.credits?.get("label") == entry.subtitle -> ({ section("label:${entry.subtitle}") })
                    else -> null
                }
                if (action != null) BrowseTextButton(action) {
                    Label(entry.subtitle, Modifier.weight(1f, fill = false), size = 18, color = accent, lines = 2)
                    Arrow(tint = accent, size = 15.dp)
                } else Label(entry.subtitle, size = 17, color = muted, align = textAlign, lines = 2)
            }
            if (category.isNotBlank()) Label(category, size = 14, color = muted, align = textAlign, lines = 2)
            if (entry.note.isNotBlank() && entry.note != category) {
                Label(entry.note, Modifier.padding(top = 4.dp), 15, muted, lines = 5, align = textAlign)
            }
            if (album && first != null) CatalogBadges(entry.title, tracks.flatMap { it.variants }, centered = !desktop)
            PlayButtons(tracks, Modifier.widthIn(max = 430.dp).padding(top = 10.dp))
        }
    }
    val panel = Modifier.fillMaxWidth().padding(horizontal = size.edge).padding(top = 6.dp, bottom = 16.dp)
    if (desktop) Row(panel, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Cover(); Info(Modifier.weight(1f))
    } else Column(panel, horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(); Spacer(Modifier.height(15.dp)); Info(Modifier.fillMaxWidth())
    }
}

@Composable
private fun CatalogBadges(title: String, variants: List<AudioVariant>, credits: Boolean = false, centered: Boolean = false) {
    val badges = remember(variants) { resolveCatalogBadges(variants) }
    if (badges.isEmpty()) return
    var open by remember(title) { mutableStateOf(false) }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        badges.forEach { kind ->
            Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(6.dp)).browseClick { open = true },
                contentAlignment = Alignment.Center) {
                QualityBadge(kind, if (credits) BadgePlacement.CREDITS else BadgePlacement.ALBUM_HEADER, contentColor = muted)
            }
        }
    }
    if (open) QualityInfoModalSheet(title, streamFormat = null, outputFormat = null, routeLabel = null,
        variants = variants.distinctBy { it.format }, onDismiss = { open = false },
        darkSurface = MochiTheme.colorScheme.isDark)
}

private fun roleLabel(id: String) = when (id) {
    "composer" -> text(Res.string.browse_composed_by)
    "lyrics" -> text(Res.string.browse_written_by)
    "arranger" -> text(Res.string.browse_arranger)
    "producer" -> text(Res.string.browse_producer)
    "label" -> text(Res.string.browse_label)
    "bpm" -> text(Res.string.browse_tempo)
    "work" -> text(Res.string.browse_work)
    "movement" -> text(Res.string.browse_movement)
    "originalAlbum" -> text(Res.string.browse_original_album)
    "airtime" -> text(Res.string.browse_airtime)
    "station" -> text(Res.string.browse_station)
    "nowPlaying" -> text(Res.string.browse_now_playing)
    "track" -> text(Res.string.browse_track)
    else -> id
}

internal fun LazyListScope.credits(b: Browser) = with(b) {
    val song = app.track(route.arg)
    if (song == null || !app.can(Action.CREDITS, song)) {
        item { EmptyPage("reader", text(Res.string.browse_no_credits)) }
        return@with
    }
    item {
        Heading(text(Res.string.browse_credits))
        Row(Modifier.fillMaxWidth().padding(horizontal = size.edge, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Art(song.cover, Modifier.size(94.dp), 9.dp)
            Column(Modifier.weight(1f)) {
                Label(song.title, size = 21, weight = FontWeight.SemiBold, lines = 2)
                Label(song.artist, size = 16, color = muted)
                CatalogBadges(song.title, song.variants, credits = true)
            }
        }
    }
    song.credits.forEach { (role, name) -> item {
        val target: (() -> Unit)? = when (role) {
            "label" -> ({ section("label:$name") })
            "originalAlbum" -> ({ app.go(PageId.ALBUM, name) })
            "composer", "lyrics", "arranger", "producer" -> ({ index.artist(name)?.let { open(it) } ?: section("credit:$name") })
            else -> null
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = size.edge)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(8.dp))
                .then(if (target == null) Modifier else Modifier.browseClick(onClick = target))
                .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(roleLabel(role), size = 14, color = muted)
                    Label(name, size = 18, weight = FontWeight.Medium, lines = 3)
                }
                if (target != null) Arrow()
            }
            MochiHorizontalDivider(color = hairline)
        }
    } }
    if (song.credits.isEmpty()) item { EmptyPage("reader", text(Res.string.browse_no_credits)) }
    if (app.can(Action.REPORT, song)) item {
        BrowseTextButton({ app.selected = song; app.dialog = dev.mochiplay.app.DialogId.REPORT },
            Modifier.padding(horizontal = (size.edge - 10.dp).coerceAtLeast(0.dp), vertical = 6.dp)) {
            Label(text(Res.string.browse_report), color = accent)
        }
    }
}
