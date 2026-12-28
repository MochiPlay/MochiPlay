package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.Art
import dev.mochiplay.app.ArtBitmap
import dev.mochiplay.app.rememberCoverBitmap
import dev.mochiplay.app.Glyph
import dev.mochiplay.app.MusicButton
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.Kind
import dev.mochiplay.provider.Track

private val featureShape = RoundedCornerShape(14.dp)
private val albumShape = RoundedCornerShape(8.dp)

@Composable
private fun BoxScope.Scrim() {
    val start = if (LocalBrowseSize.current.highContrast) .06f else .32f
    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
        0f to Color.Transparent, start to Color.Transparent, .76f to Color.Black.copy(alpha = .51f),
        1f to Color.Black.copy(alpha = .83f))))
}

/** The full-bleed photo and the artist/record collage deliberately use different crops. */
@Composable
internal fun Browser.Feature(record: Record, image: String?, kicker: String) {
    key(record.pin) {
        val artist = record.kind == Kind.ARTIST
        val artwork = rememberCoverBitmap(if (artist) record.cover else image ?: record.cover)
        val secondary = if (artist) rememberCoverBitmap(record.tracks.firstOrNull()?.cover) else null
        val caption = if (artist) record.subtitle else remember(record.tracks) {
            record.tracks.asSequence().map { it.artist }.distinct().take(4).joinToString(" · ")
        }
        ChoiceContext(recordOptions(record, includeOpen = true)) {
            FeatureArtwork(record, image, kicker, caption, artwork, secondary)
        }
    }
}

@Composable
private fun Browser.FeatureArtwork(
    record: Record, image: String?, kicker: String, caption: String, artwork: ImageBitmap?, secondary: ImageBitmap?,
) {
    val artist = record.kind == Kind.ARTIST
    Box(Modifier.fillMaxWidth().refreshItem(record to image).aspectRatio(.75f).clip(featureShape)
        .background(Color(0xFF263449)).browseClick { open(record) }) {
        if (artist) {
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color(0xFF1D2535), Color(0xFF6682A3)))))
            Box(Modifier.fillMaxWidth().aspectRatio(1f).padding(18.dp)) {
                ArtBitmap(artwork, Modifier.align(Alignment.TopCenter).fillMaxWidth(.83f).aspectRatio(1f).clip(CircleShape), 0.dp)
                ArtBitmap(secondary, Modifier.align(Alignment.BottomEnd).fillMaxWidth(.42f)
                    .aspectRatio(1f).clip(CircleShape).border(3.dp, Color(0xFF1E2632), CircleShape), 0.dp)
            }
        } else if (image != null) {
            ArtBitmap(artwork, Modifier.matchParentSize(), 0.dp)
        } else {
            // A square release may contain typography right up to its edges.
            ArtBitmap(artwork, Modifier.fillMaxWidth().aspectRatio(1f), 0.dp)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                .46f to Color.Transparent, .75f to Color(0xFF202633))))
        }
        Scrim()
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp)) {
            Label(kicker, size = 13, color = Color.White.copy(alpha = .86f), weight = FontWeight.Medium)
            Spacer(Modifier.height(3.dp))
            Label(record.title, size = 21, color = Color.White, weight = FontWeight.Bold, lines = 2)
            if (caption.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Label(caption, size = 13, color = Color.White.copy(alpha = .91f), lines = 2)
            }
        }
    }
}

@Composable
internal fun Browser.EditorialBanner(path: String, song: Track) {
    val release = index.album(song)
    Column(Modifier.fillMaxWidth().refreshItem(path to song).clip(RoundedCornerShape(14.dp))
        .browseClick(menu = { app.menu(song) }) { if (release != null) open(release) else play(song) }
        .padding(12.dp)) {
        Label(listOf(text(Res.string.browse_editor_recommendation), song.genre).caption(),
            Modifier.padding(bottom = 2.dp), size = 12, color = muted, weight = FontWeight.SemiBold)
        Label(release?.title ?: song.title, size = 22, weight = FontWeight.Medium)
        Label(song.artist, size = 16, color = muted)
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().aspectRatio(1.45f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1A1D24))) {
            Art(path, Modifier.matchParentSize().graphicsLayer { alpha = .22f }, 0.dp)
            Art(path, Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(1f), 6.dp)
        }
    }
}

@Composable
internal fun Browser.BroadcastCard(station: Track) {
    Box(Modifier.fillMaxWidth().refreshItem(station).aspectRatio(1.52f).clip(featureShape)
        .browseClick(text(Res.string.browse_listen_to, station.title), { app.menu(station) }) { play(station) }) {
        Art(station.cover, Modifier.matchParentSize(), 0.dp)
        Scrim()
        Row(Modifier.align(Alignment.TopStart).padding(14.dp).background(Color(0xFFD62E46), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph("radio", size = 14.dp, tint = Color.White)
            Label(text(Res.string.browse_live), Modifier.padding(start = 4.dp), size = 12, color = Color.White, weight = FontWeight.Bold)
        }
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Label(station.album, size = 13, color = Color.White, weight = FontWeight.SemiBold)
                Label(station.title, size = 22, color = Color.White, weight = FontWeight.Bold)
                Label(station.artist, size = 14, color = Color.White)
            }
            Box(Modifier.size(42.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
                PlayGlyph(size = 22.dp, tint = Color.Black)
            }
        }
    }
}

@Composable
internal fun ArtworkTile(
    title: String, subtitle: String, cover: String?, artist: Boolean = false, video: Boolean = false,
    pin: Boolean = false, landscape: Boolean = video, menu: (() -> Unit)? = null,
    artwork: ImageBitmap? = rememberCoverBitmap(cover), click: () -> Unit,
) {
    val centered = artist || pin
    val align = if (centered) TextAlign.Center else TextAlign.Start
    Column(Modifier.fillMaxWidth().refreshItem(Triple(title, subtitle, cover)).clip(albumShape)
        .browseClick(menu = menu, onClick = click).padding(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (landscape) 16f / 9 else 1f)
            .clip(if (artist) CircleShape else albumShape)) {
            ArtBitmap(artwork, Modifier.matchParentSize(), 0.dp)
            if (video) Box(Modifier.align(Alignment.BottomStart).padding(9.dp).size(32.dp)
                .background(Color.Black.copy(alpha = .54f), CircleShape), contentAlignment = Alignment.Center) {
                PlayGlyph(tint = Color.White, size = 18.dp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Label(title, Modifier.fillMaxWidth(), if (pin) 13 else 15, weight = FontWeight.Medium, align = align)
        if (subtitle.isNotEmpty() && !pin && !artist) Label(subtitle, Modifier.fillMaxWidth(), 14, muted)
    }
}

@Composable
internal fun Browser.RecordTile(record: Record, onOpen: () -> Unit = { open(record) }) {
    key(record.pin) {
        // Mochi composes the tile again in the overlay. Keep one loader even if this cover left the cache.
        val artwork = rememberCoverBitmap(record.cover)
        ChoiceContext(recordOptions(record, includeOpen = true)) {
            ArtworkTile(record.title, record.subtitle, record.cover, artist = record.kind == Kind.ARTIST,
                artwork = artwork, click = onOpen)
        }
    }
}

@Composable
internal fun Browser.TrackTile(track: Track, context: List<Track>) {
    ArtworkTile(track.title, track.artist, track.cover, video = track.video,
        landscape = track.video && context.all { it.video },
        menu = { app.menu(track) }) { play(track, context) }
}

@Composable
internal fun Browser.RecordShelf(title: String, records: List<Record>, onOpen: (() -> Unit)? = null) {
    Shelf(title, records.size, size.square, onOpen) { RecordTile(records[it]) }
}

@Composable
internal fun Browser.TrackShelf(title: String, tracks: List<Track>, onOpen: (() -> Unit)? = null) {
    val width = if (tracks.all { it.video }) {
        if (size.desktop) size.cell(size.videoColumns) else (size.inner * .80f).coerceAtMost(360.dp)
    } else size.square
    Shelf(title, tracks.size, width, onOpen) { TrackTile(tracks[it], tracks) }
}

@Composable
internal fun Browser.SongShelf(title: String, tracks: List<Track>, rank: Boolean = false, onOpen: (() -> Unit)? = null) {
    val groups = tracks.chunked(4)
    Shelf(title, groups.size, size.songColumn, onOpen) { column ->
        Column {
            groups[column].forEachIndexed { i, track ->
                SongRow(track, tracks, number = if (rank) column * 4 + i + 1 else null, compact = true,
                    divider = i < groups[column].lastIndex)
            }
        }
    }
}

@Composable
internal fun Browser.SongRow(
    track: Track, context: List<Track>, number: Int? = null, album: Boolean = false,
    compact: Boolean = false, subtitle: String = track.artist, displayTitle: String = track.title,
    divider: Boolean = true, onPlay: (() -> Unit)? = null,
) {
    val current = app.current?.ref == track.ref
    val color = if (current) accent else LocalContentColor.current
    val favorite = track.id in library.favorites
    val extra = size.desktop && !compact && !album && !track.live
    val coverSize = if (compact) 46.dp else 50.dp
    val coverGap = if (compact) 10.dp else 12.dp
    val numberWidth = if (number == null) 0.dp else 32.dp
    val titleStart = if (album) numberWidth else coverSize + coverGap + numberWidth
    BrowseRow(
        modifier = Modifier.refreshItem(track), edge = if (compact) rowInset else size.edge,
        interaction = Modifier.browseClick(text(Res.string.browse_play_track, track.title), { app.menu(track) }) {
            if (onPlay == null) play(track, context) else onPlay()
        },
        minHeight = when { album -> 54.dp; compact -> 60.dp; else -> 66.dp },
        dividerStart = titleStart.takeIf { divider },
    ) {
        if (!album) {
            Art(track.cover, Modifier.size(coverSize), 6.dp)
            Spacer(Modifier.width(coverGap))
        }
        if (number != null) {
            Box(Modifier.width(numberWidth), contentAlignment = Alignment.CenterStart) {
                if (current) Glyph("volume-high", tint = accent, size = 18.dp)
                else Label(number.toString(), size = 15, color = if (album) muted else color, weight = FontWeight.Medium, tabular = true)
            }
        }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(displayTitle, Modifier.weight(1f, fill = false), if (compact) 15 else 16, color, lines = if (album) 2 else 1)
                if (track.explicit) Label(text(Res.string.browse_explicit_mark), Modifier.padding(start = 4.dp).background(muted, RoundedCornerShape(3.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp).semantics { contentDescription = text(Res.string.browse_explicit) }, 10, MochiTheme.colorScheme.surface, FontWeight.Bold)
            }
            if (subtitle.isNotBlank()) Label(subtitle, size = 14, color = muted, lines = if (compact) 1 else 2)
        }
        if (extra && track.album.isNotBlank()) {
            val release = index.album(track)
            Box(Modifier.weight(.73f).padding(start = 6.dp).then(
                if (release == null) Modifier else Modifier.clip(RoundedCornerShape(8.dp)).browseClick { open(release) }.heightIn(min = 48.dp))
                .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart) {
                Label(track.album, size = 14, color = muted)
            }
        }
        if (favorite) Glyph("star", Modifier.padding(start = 8.dp).semantics { contentDescription = text(Res.string.browse_favorite) }, 14.dp, accent)
        if (track.preview) Label(text(Res.string.browse_preview), Modifier.padding(start = 8.dp), size = 12, color = muted)
        if ((size.desktop && !compact) || track.live) Label(track.durationLabel(), Modifier.padding(start = 10.dp), 13, muted, tabular = true)
        IconAction("ellipsis-horizontal", text(Res.string.browse_track_options, track.title), tint = color, size = 19.dp) { app.menu(track) }
    }
}

internal fun LazyListScope.songRows(browser: Browser, tracks: List<Track>, ranked: Boolean = false) {
    items(tracks.size) { i ->
        browser.SongRow(tracks[i], tracks, number = if (ranked) i + 1 else null, divider = i < tracks.lastIndex)
    }
}

private val swatches = listOf(0xFFBE3652, 0xFF795CCA, 0xFF009180, 0xFFBD7407,
    0xFF246BBE, 0xFFBD4E9D, 0xFF486684, 0xFF23794D, 0xFFAC4C22, 0xFF5D61C7)

@Composable
internal fun GenreTile(title: String, path: String?, position: Int, onOpen: () -> Unit) {
    val color = Color(swatches[position % swatches.size])
    Box(Modifier.fillMaxWidth().refreshItem(title to path).aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp)).background(color)
        .browseClick(onClick = onOpen)) {
        if (path != null) Art(path, Modifier.matchParentSize().graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
            alpha = .83f
        }.drawWithContent {
            drawContent()
            drawRect(color, blendMode = BlendMode.Color)
            drawRect(color.copy(alpha = .55f), blendMode = BlendMode.Multiply)
        }, 0.dp)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent,
            Color.Black.copy(alpha = if (LocalBrowseSize.current.highContrast) .76f else .45f)))))
        Label(title, Modifier.align(Alignment.BottomStart).padding(12.dp), 17, Color.White, FontWeight.Bold, lines = 2)
    }
}

@Composable
internal fun Browser.PlayButtons(tracks: List<Track>, modifier: Modifier = Modifier) {
    val first = tracks.firstOrNull() ?: return
    if (!app.status(Action.PLAY, first).visible) return
    Box(modifier) {
        Row(Modifier.then(if (size.desktop) Modifier.widthIn(max = 430.dp) else Modifier).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MusicButton(text(Res.string.browse_play), { playAll(tracks) }, Modifier.weight(1f), icon = "play")
            if (tracks.size > 1 && app.can(Action.SHUFFLE, first)) {
                MusicButton(text(Res.string.browse_shuffle), { playAll(tracks, true) }, Modifier.weight(1f), icon = "shuffle")
            }
        }
    }
}
