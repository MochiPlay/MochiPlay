package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.basic.MochiHorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.app.Art
import dev.mochiplay.app.Glyph
import dev.mochiplay.app.PageId
import dev.mochiplay.app.player.*
import dev.mochiplay.app.rememberCoverBitmap
import dev.mochiplay.provider.*

internal fun Browser.currentRecord(): Record? = when (route.page) {
    PageId.ARTIST -> index.artist(route.arg)
    PageId.ALBUM -> index.albums.firstOrNull { it.title == route.arg }
    PageId.COLLECTION -> index.collections[route.arg]
    else -> null
}

internal fun LazyListScope.releasePage(
    b: Browser,
    albumScheme: AlbumColorScheme? = null,
    resolvedNote: String = "",
    listState: LazyListState? = null,
) = with(b) {
    val entry = currentRecord()
    if (entry == null) {
        item { EmptyPage("albums", text(Res.string.browse_not_found)) }
        return@with
    }
    val displayEntry = if (resolvedNote.isNotBlank() && entry.note.isBlank()) entry.copy(note = resolvedNote) else entry
    val tracks = displayEntry.tracks
    val artist = displayEntry.kind == Kind.ARTIST
    val album = displayEntry.kind == Kind.ALBUM
    val immersive = album && albumScheme != null
    val chart = entry in index.charts
    item("release-header") {
        Box(Modifier.fillMaxWidth().refreshItem(displayEntry)) {
            if (immersive) {
                ImmersiveAlbumHeader(displayEntry, albumScheme, listState)
            } else {
                ReleaseHeader(displayEntry)
            }
        }
    }
    if (tracks.isEmpty()) item { EmptyPage("musical-notes", text(Res.string.browse_empty_songs)) }
    if (artist && tracks.isNotEmpty()) item { SectionTitle(text(Res.string.browse_top_songs)) }
    if (album) {
        val discs = tracks.groupBy { it.disc.coerceAtLeast(1) }.entries.sortedBy { it.key }
        val orderedAll = discs.flatMap { (_, list) -> list.sortedWith(compareBy({ it.number }, { it.title })) }
        discs.forEach { (disc, rawList) ->
            val list = rawList.sortedWith(compareBy({ it.number }, { it.title }))
            if (discs.size > 1) item("disc-$disc") {
                Column(Modifier.fillMaxWidth().padding(horizontal = size.edge).padding(top = 14.dp, bottom = 6.dp)) {
                    Label(
                        text(Res.string.browse_disc, disc),
                        size = 15,
                        color = if (immersive) albumScheme.onMuted else LocalContentColor.current.copy(alpha = 0.78f),
                        weight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.fillMaxWidth().height(0.5.dp)
                            .background(if (immersive) albumScheme.divider else hairline),
                    )
                }
            }
            // Group classical multi-movement works sharing a common "Work: Movement" prefix (>= 2 tracks).
            val workCounts = list.mapNotNull { t ->
                val idx = t.title.indexOf(": ")
                if (idx > 0) t.title.substring(0, idx) else null
            }.groupingBy { it }.eachCount()
            var lastWork: String? = null
            list.forEach { song ->
                val colon = song.title.indexOf(": ")
                val candidateWork = if (colon > 0) song.title.substring(0, colon) else null
                val work = candidateWork?.takeIf { (workCounts[it] ?: 0) >= 2 }
                if (work != null && work != lastWork) {
                    item("work-$disc-$work") {
                        Label(
                            work,
                            Modifier.padding(horizontal = size.edge).padding(top = 12.dp, bottom = 4.dp),
                            size = 14,
                            color = if (immersive) albumScheme.onMuted else muted,
                            weight = FontWeight.SemiBold,
                            lines = 2,
                        )
                    }
                }
                lastWork = work
                val displaySong = if (work != null) song.copy(title = song.title.substring(colon + 2)) else song
                item("track-${song.id}-${song.disc}-${song.number}") {
                    // Per Apple Music 7.1.0 `AlbumPageController.getTrackSubTitle`: non-work tracks display artistName
                    // even when matching the album artist; work movements show movement credit + artist when available.
                    val byline = listOf(song.artist.takeIf { it.isNotBlank() }, song.credits["movement"]).caption()
                    if (immersive) {
                        AlbumTrackRow(displaySong, orderedAll, number = song.number, subtitle = byline, scheme = albumScheme)
                    } else {
                        SongRow(displaySong, orderedAll, number = song.number, album = true, subtitle = byline)
                    }
                }
            }
        }
    } else songRows(b, tracks, chart)
    if (tracks.isNotEmpty()) item {
        val total = tracks.sumOf { it.durationMs } / 1000
        val duration = if (total > 0) "${total / 60}:${(total % 60).toString().padStart(2, '0')}" else null
        val count = if (tracks.size == 1) text(Res.string.browse_single_song) else text(Res.string.browse_song_count, tracks.size)
        Label(
            listOf(count, duration).caption(),
            Modifier.padding(horizontal = size.edge, vertical = 14.dp),
            13,
            if (immersive) albumScheme.onSubtle else muted,
            tabular = true,
        )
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
            item {
                val onBg = if (immersive) albumScheme.onBackground else LocalContentColor.current
                CompositionLocalProvider(LocalContentColor provides onBg) {
                    SectionTitle(text(Res.string.browse_preview))
                }
            }
            songRows(b, previews)
        }
        val label = tracks.mapNotNull { it.credits["label"] }.distinct().singleOrNull()
        if (label != null) item {
            val onMuted = if (immersive) albumScheme.onMuted else muted
            CompositionLocalProvider(LocalContentColor provides onMuted) {
                Box(Modifier.padding(horizontal = size.edge)) { NavLine(label, "disc") { section("label:$label") } }
            }
        }
        if (tracks.size == 1 && app.can(Action.CREDITS, tracks.first())) item {
            val onBg = if (immersive) albumScheme.onBackground else LocalContentColor.current
            CompositionLocalProvider(LocalContentColor provides onBg) {
                Box(Modifier.padding(horizontal = size.edge)) { NavLine(text(Res.string.browse_credits), "reader") { app.go(PageId.CREDITS, tracks.first().id) } }
            }
        }
        item {
            val onBg = if (immersive) albumScheme.onBackground else LocalContentColor.current
            CompositionLocalProvider(LocalContentColor provides onBg) {
                RecordShelf(text(Res.string.browse_other_versions), versions)
            }
        }
        item {
            val onBg = if (immersive) albumScheme.onBackground else LocalContentColor.current
            CompositionLocalProvider(LocalContentColor provides onBg) {
                RecordShelf(text(Res.string.browse_more_albums), related)
            }
        }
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
private fun Browser.ImmersiveAlbumHeader(
    entry: Record,
    scheme: AlbumColorScheme,
    listState: LazyListState?,
) {
    val desktop = size.desktop
    val tracks = entry.tracks
    val first = tracks.firstOrNull()
    val genre = tracks.map { it.genre }.distinct().singleOrNull()?.takeIf { it.isNotBlank() }
    val year = first?.year?.takeIf { it > 0 }?.toString()
    val badges = remember(tracks) { resolveCatalogBadges(tracks.flatMap { it.variants }) }
    var noteExpanded by remember(entry.title) { mutableStateOf(false) }
    var badgeSheetOpen by remember(entry.title) { mutableStateOf(false) }
    val canDownload = tracks.any { app.can(Action.DOWNLOAD, it) }
    val coverBitmap = rememberCoverBitmap(entry.cover)
    val density = LocalDensity.current

    val scrollOffsetPx by remember(listState) {
        derivedStateOf {
            if (listState == null) 0f
            else if (listState.firstVisibleItemIndex > 0) 900f
            else listState.firstVisibleItemScrollOffset.toFloat()
        }
    }
    val collapse = (scrollOffsetPx / with(density) { 260.dp.toPx() }).coerceIn(0f, 1f)

    if (desktop) {
        val artSize = (size.inner * .33f).coerceAtMost(292.dp)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = size.edge).padding(top = 8.dp, bottom = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Art(entry.cover, Modifier.size(artSize).clip(RoundedCornerShape(13.dp)), 0.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(entry.title, Modifier.semantics { heading() }, 28, color = scheme.onBackground, weight = FontWeight.Bold, lines = 3)
                if (entry.subtitle.isNotBlank()) {
                    val target = index.artist(entry.subtitle)
                    val subtitleMod = if (target != null) Modifier.clip(RoundedCornerShape(6.dp)).browseClick { open(target) } else Modifier
                    Label(entry.subtitle, subtitleMod, 18, color = scheme.onMuted, weight = FontWeight.Normal, lines = 2)
                }
                AlbumMetaLine(genre, year, badges, centered = false, scheme = scheme) { badgeSheetOpen = true }
                AlbumActionButtons(tracks, canDownload, centered = false, scheme = scheme, Modifier.padding(top = 10.dp))
                if (entry.note.isNotBlank()) {
                    AlbumEditorialNote(entry.note, noteExpanded, centered = false, scheme = scheme) { noteExpanded = !noteExpanded }
                }
            }
        }
    } else {
        // Apple Music 7.1.0 Android `ep_collection_page_header.xml`:
        // Centered 1:1 rounded artwork (72dp horiz margin, 10dp radius, 10dp elevation)
        // with progressive blur, parallax, and fade on upward scroll.
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = statusTop + 56.dp + 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val coverShape = RoundedCornerShape(10.dp)
            val blurRadius = (collapse * 24f).dp
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 72.dp)
                    .widthIn(max = 264.dp)
                    .aspectRatio(1f)
                    .graphicsLayer {
                        val scale = 1f - collapse * 0.10f
                        scaleX = scale
                        scaleY = scale
                        translationY = scrollOffsetPx * 0.18f
                        alpha = (1f - collapse * 0.55f).coerceIn(0.25f, 1f)
                    }
                    .shadow(
                        (10f * (1f - collapse * 0.7f)).dp,
                        coverShape,
                        ambientColor = Color.Black.copy(alpha = if (scheme.isDark) 0.45f else 0.18f),
                        spotColor = Color.Black.copy(alpha = if (scheme.isDark) 0.55f else 0.22f),
                    )
                    .clip(coverShape)
                    .background(scheme.topColor),
            ) {
                val artMod = if (blurRadius > 0.5.dp) Modifier.fillMaxSize().blur(blurRadius) else Modifier.fillMaxSize()
                if (coverBitmap != null) {
                    Image(
                        coverBitmap,
                        contentDescription = entry.title,
                        modifier = artMod,
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Art(entry.cover, artMod, 0.dp)
                }
                if (collapse > 0.02f) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(scheme.topColor.copy(alpha = (collapse * 0.42f).coerceIn(0f, 0.42f))),
                    )
                }
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 15.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Label(
                    entry.title,
                    Modifier.semantics { heading() },
                    size = 20,
                    color = scheme.onBackground,
                    weight = FontWeight.SemiBold,
                    lines = 2,
                    align = TextAlign.Center,
                )
                if (entry.subtitle.isNotBlank()) {
                    val target = index.artist(entry.subtitle)
                    val subtitleMod = if (target != null) {
                        Modifier
                            .padding(top = 2.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .browseClick { open(target) }
                            .padding(horizontal = 4.dp)
                    } else Modifier.padding(top = 2.dp)
                    Label(
                        entry.subtitle,
                        subtitleMod,
                        size = 19,
                        color = scheme.onMuted,
                        weight = FontWeight.Normal,
                        lines = 2,
                        align = TextAlign.Center,
                    )
                }
                Box(Modifier.padding(top = 4.dp)) {
                    AlbumMetaLine(genre, year, badges, centered = true, scheme = scheme) { badgeSheetOpen = true }
                }
                AlbumActionButtons(tracks, canDownload, centered = true, scheme = scheme, Modifier.padding(top = 16.dp, bottom = 16.dp))
                if (entry.note.isNotBlank()) {
                    AlbumEditorialNote(entry.note, noteExpanded, centered = true, scheme = scheme, Modifier.padding(bottom = 16.dp)) {
                        noteExpanded = !noteExpanded
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(scheme.divider),
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    if (badgeSheetOpen) {
        QualityInfoModalSheet(
            entry.title,
            streamFormat = null,
            outputFormat = null,
            routeLabel = null,
            variants = tracks.flatMap { it.variants }.distinctBy { it.format },
            onDismiss = { badgeSheetOpen = false },
            darkSurface = scheme.isDark,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlbumMetaLine(
    genre: String?,
    year: String?,
    badges: List<QualityBadgeKind>,
    centered: Boolean,
    scheme: AlbumColorScheme,
    onBadgeClick: () -> Unit,
) {
    val metaColor = scheme.onMuted
    val parts = buildList {
        if (genre != null) add(genre)
        if (year != null) add(year)
    }
    if (parts.isEmpty() && badges.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(top = 2.dp),
    ) {
        if (parts.isNotEmpty()) {
            Label(
                parts.joinToString(" · "),
                size = 12,
                color = metaColor,
                weight = FontWeight.Normal,
                align = if (centered) TextAlign.Center else TextAlign.Start,
                lines = 1,
            )
        }
        badges.forEachIndexed { i, kind ->
            if (parts.isNotEmpty() || i > 0) {
                Label("·", size = 12, color = metaColor.copy(alpha = 0.55f))
            }
            Box(
                Modifier.clip(RoundedCornerShape(4.dp)).clickable(role = Role.Button, onClick = onBadgeClick),
                contentAlignment = Alignment.Center,
            ) {
                QualityBadge(
                    kind,
                    BadgePlacement.INLINE_PLAYER,
                    contentColor = metaColor,
                )
            }
        }
    }
}

@Composable
private fun Browser.AlbumActionButtons(
    tracks: List<Track>,
    canDownload: Boolean,
    centered: Boolean,
    scheme: AlbumColorScheme,
    modifier: Modifier = Modifier,
) {
    if (tracks.isEmpty()) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(scheme.actionSurface)
                .clickable(role = Role.Button) { play(tracks.shuffled().first(), tracks.shuffled()) }
                .semantics { contentDescription = text(Res.string.browse_shuffle) },
            contentAlignment = Alignment.Center,
        ) {
            Glyph("shuffle", size = 19.dp, tint = scheme.onBackground)
        }
        Row(
            Modifier
                .height(44.dp)
                .widthIn(min = 160.dp)
                .clip(CircleShape)
                .background(scheme.playContainer)
                .clickable(role = Role.Button) { play(tracks.first(), tracks) }
                .padding(horizontal = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            Glyph("play", size = 17.dp, tint = scheme.playContent)
            Label(text(Res.string.browse_play), size = 15, color = scheme.playContent, weight = FontWeight.SemiBold)
        }
        if (canDownload) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(scheme.actionSurface)
                    .clickable(role = Role.Button) { app.downloadAll(tracks) }
                    .semantics { contentDescription = text(Res.string.lists_download_playlist) },
                contentAlignment = Alignment.Center,
            ) {
                Glyph("arrow-down", size = 19.dp, tint = scheme.onBackground)
            }
        }
    }
}

@Composable
private fun AlbumEditorialNote(
    note: String,
    expanded: Boolean,
    centered: Boolean,
    scheme: AlbumColorScheme,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onToggle),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Label(
            note,
            Modifier.weight(1f),
            size = 13,
            color = scheme.onMuted,
            lines = if (expanded) 20 else 2,
            align = if (centered && expanded) TextAlign.Start else TextAlign.Start,
        )
        Label(
            if (expanded) "收起" else "更多",
            size = 13,
            color = scheme.onBackground,
            weight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun Browser.AlbumTrackRow(
    track: Track,
    context: List<Track>,
    number: Int?,
    subtitle: String,
    scheme: AlbumColorScheme,
) {
    val current = app.current?.ref == track.ref
    val favorite = track.id in library.favorites
    val titleColor = if (current) accent else scheme.onBackground
    val subColor = scheme.onMuted
    val rowPadding = size.edge
    val trailingShift = trailingIconShift.coerceAtMost((rowPadding - 2.dp).coerceAtLeast(0.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .refreshItem(track)
            .padding(start = rowPadding, end = (rowPadding - trailingShift).coerceAtLeast(0.dp))
            .clip(RoundedCornerShape(7.dp))
            .browseClick(text(Res.string.browse_play_track, track.title), { app.menu(track) }) {
                play(track, context)
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                if (current) Glyph("volume-high", tint = accent, size = 16.dp)
                else Label(number.toString(), size = 14, color = subColor, weight = FontWeight.Normal, tabular = true)
            }
        }
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(track.title, Modifier.weight(1f, fill = false), 16, titleColor, lines = 2)
                        if (track.explicit) Label(
                            text(Res.string.browse_explicit_mark),
                            Modifier.padding(start = 5.dp).background(subColor, RoundedCornerShape(3.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                .semantics { contentDescription = text(Res.string.browse_explicit) },
                            10,
                            if (scheme.isDark) Color(0xFF141416) else Color.White,
                            FontWeight.Bold,
                        )
                    }
                    if (subtitle.isNotBlank()) Label(subtitle, size = 13, color = subColor, lines = 1)
                }
                if (favorite) Glyph("star", Modifier.padding(start = 8.dp), 13.dp, accent)
                if (size.desktop) Label(track.durationLabel(), Modifier.padding(start = 10.dp), 13, subColor, tabular = true)
                IconAction("ellipsis-vertical", text(Res.string.browse_track_options, track.title), tint = scheme.onMuted, size = 18.dp) {
                    app.menu(track)
                }
            }
            MochiHorizontalDivider(Modifier.padding(end = trailingShift), color = scheme.divider, thickness = Dp.Hairline)
        }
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
    val artSize = if (desktop) (size.inner * .33f).coerceAtMost(292.dp) else (size.inner * .76f).coerceAtMost(320.dp)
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
            PlayButtons(tracks, Modifier.then(if (desktop) Modifier.widthIn(max = 430.dp) else Modifier.fillMaxWidth()).padding(top = 10.dp))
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
