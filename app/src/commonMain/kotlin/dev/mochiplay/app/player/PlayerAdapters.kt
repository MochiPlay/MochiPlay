package dev.mochiplay.app.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.app.AppStore
import dev.mochiplay.app.Art
import dev.mochiplay.app.DialogId
import dev.mochiplay.app.PageId
import dev.mochiplay.app.PlayerMode
import dev.mochiplay.i18n.*
import dev.mochiplay.lyrics.LyricsFormat
import dev.mochiplay.lyrics.LyricsLine
import dev.mochiplay.lyrics.LyricsParser
import dev.mochiplay.lyrics.LyricsPlayback
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.Selection
import dev.mochiplay.provider.Track
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.theme.MochiTheme

private fun PlayerMode.toNowPlayingMode(): NowPlayingMode = when (this) {
    PlayerMode.ART -> NowPlayingMode.ARTWORK
    PlayerMode.LYRICS -> NowPlayingMode.LYRICS
    PlayerMode.QUEUE -> NowPlayingMode.QUEUE
}

private fun NowPlayingMode.toPlayerMode(): PlayerMode = when (this) {
    NowPlayingMode.ARTWORK -> PlayerMode.ART
    NowPlayingMode.LYRICS -> PlayerMode.LYRICS
    NowPlayingMode.QUEUE -> PlayerMode.QUEUE
}

private fun Int.toRepeatMode(): RepeatMode = when (this) {
    1 -> RepeatMode.ALL
    2 -> RepeatMode.ONE
    else -> RepeatMode.OFF
}

private fun String.isVideoMediaPath(): Boolean {
    val clean = substringBefore('?').substringBefore('#').lowercase()
    return clean.endsWith(".mp4") || clean.endsWith(".mov") || clean.endsWith(".webm") ||
        clean.endsWith(".mkv") || clean.endsWith(".m4v")
}

@Composable
private fun StoreArtwork(
    track: Track,
    radius: Dp,
    immersive: Boolean,
    store: AppStore,
    modifier: Modifier = Modifier
) {
    val artVideoPath = track.artworkVideo?.takeIf { it.isNotBlank() }
    val showLiveVideo = track.video && immersive
    if (showLiveVideo) {
        Box(modifier = modifier.clip(RoundedCornerShape(radius))) {
            Art(path = track.cover, modifier = Modifier.matchParentSize(), radius = radius)
            store.platform.Video(modifier = Modifier.matchParentSize())
        }
    } else {
        val targetPath = if (immersive && artVideoPath != null && !artVideoPath.isVideoMediaPath()) artVideoPath else track.cover
        Art(path = targetPath, modifier = modifier, radius = radius)
    }
}

/**
 * Full-screen Now Playing entry point connected directly to [AppStore].
 * Honors provider capabilities, reuses shared [Art], parses TTML/LRC/Plain via `:mochiplay-lyrics`,
 * and delegates quality inspection to [QualityDialog] via `store.quality()`.
 */
@Composable
fun PlayerScreen(
    store: AppStore,
    modifier: Modifier = Modifier
) {
    val track = store.current ?: return
    val playback = store.playback
    val durationMs = if (playback.durationMs > 0L) playback.durationMs else track.durationMs

    var preferImmersive by remember(track.id) { mutableStateOf(track.video || !track.artworkVideo.isNullOrBlank()) }
    var showTranslation by remember(track.id) { mutableStateOf(true) }
    var showRomanization by remember(track.id) { mutableStateOf(false) }
    var selectedLine by remember(track.ref) { mutableStateOf<LyricsLine?>(null) }
    var lineMenuOpen by remember(track.ref) { mutableStateOf(false) }

    val canLyrics = store.can(Action.LYRICS, track)
    val canQueue = store.can(Action.QUEUE, track)
    val canSeek = store.can(Action.SEEK, track)
    val canSkip = store.can(Action.SKIP, track)
    val canFavorite = store.can(Action.FAVORITE, track)
    val canOutput = store.platform.canSelectOutput || store.can(Action.CAST, track)
    val canTranslation = store.can(Action.TRANSLATION, track)
    val canRomanization = store.can(Action.ROMANIZATION, track)
    val canShareLyrics = store.can(Action.SHARE_LYRICS, track) && store.source.capabilities.shareLimit > 0
    val canReportLyrics = store.can(Action.REPORT, track)

    // Sample monotonic clock ONLY when actual playback snapshot fields change (never per-frame)
    val lyricsPlayback = remember(
        track.id,
        playback.positionMs,
        playback.playing,
        playback.buffering,
        playback.rate,
        store.seekSerial
    ) {
        LyricsPlayback(
            positionMs = playback.positionMs,
            isPlaying = playback.playing,
            isBuffering = playback.buffering,
            speed = playback.rate,
            seekSerial = store.seekSerial
        )
    }

    val rawLyrics = store.lyrics
    val waitingForLyrics = canLyrics && rawLyrics == null && playback.buffering
    val lyricsState = remember(track.ref, rawLyrics, canLyrics, waitingForLyrics) {
        when {
            !canLyrics -> {
                val msg = store.status(Action.LYRICS, track).message.ifBlank { null }
                LyricsUiState.Unavailable(msg)
            }
            waitingForLyrics -> LyricsUiState.Loading
            rawLyrics == null -> LyricsUiState.Unavailable(null)
            else -> {
                val rev = "${rawLyrics.text.hashCode()}_${rawLyrics.translation?.hashCode() ?: 0}_${rawLyrics.romanization?.hashCode() ?: 0}"
                val doc = LyricsParser.parse(
                    text = rawLyrics.text,
                    trackId = track.id,
                    revision = rev,
                    durationMs = durationMs.takeIf { it > 0L },
                    format = LyricsFormat.Auto,
                    translation = rawLyrics.translation,
                    romanization = rawLyrics.romanization
                )
                if (doc.lines.isEmpty()) LyricsUiState.Unavailable(null)
                else LyricsUiState.Ready(doc)
            }
        }
    }

    // Build upcoming queue relative to store.queueIndex so duplicate tracks retain exact absolute index
    val startUpcoming = (store.queueIndex + 1).coerceAtLeast(0).coerceAtMost(store.queue.size)
    val upcomingItems = remember(store.queue, startUpcoming) {
        store.queue.subList(startUpcoming, store.queue.size).mapIndexed { offset, t ->
            val absIdx = startUpcoming + offset
            QueueItem(uid = "${absIdx}_${t.id}", track = t)
        }
    }
    val uidToAbsIndex = remember(upcomingItems, startUpcoming) {
        upcomingItems.mapIndexed { offset, item -> item.uid to (startUpcoming + offset) }.toMap()
    }
    val historyItems = remember(store.library.history, store.tracks) {
        store.library.history.mapIndexedNotNull { idx, id ->
            store.track(id)?.let { t -> QueueItem(uid = "h_${idx}_${t.id}", track = t) }
        }
    }

    val artworkLayout = if (preferImmersive && (track.video || !track.artworkVideo.isNullOrBlank())) {
        ArtworkLayout.IMMERSIVE
    } else {
        ArtworkLayout.SQUARE
    }

    val queueCapabilities = QueueCapabilities(
        canShuffle = store.can(Action.SHUFFLE, track),
        canRepeat = store.can(Action.REPEAT, track),
        canAutoplay = store.can(Action.AUTOPLAY, track),
        canCrossfade = false,
        canReorder = store.can(Action.REORDER_QUEUE, track),
        canRemove = canQueue,
        canClear = canQueue,
        canAddToQueue = false,
        hasHistory = store.can(Action.HISTORY) && historyItems.isNotEmpty(),
        shuffleEnabled = store.shuffle,
        repeatMode = store.repeatMode.toRepeatMode(),
        autoplayEnabled = store.autoplay
    )

    val uiState = NowPlayingUiState(
        track = track,
        playback = playback,
        positionMs = playback.positionMs,
        lyricsPlayback = lyricsPlayback,
        lyricsState = lyricsState,
        lyricsOptions = LyricsDisplayOptions(
            showTranslation = showTranslation && canTranslation,
            showRomanization = showRomanization && canRomanization,
            fontSize = if (store.largeLyrics) 34.sp else 28.sp,
            canToggleTranslation = canTranslation,
            canToggleRomanization = canRomanization,
            canAdjustFontSize = true
        ),
        queue = upcomingItems,
        autoplayQueue = emptyList(),
        history = historyItems,
        queueCapabilities = queueCapabilities,
        isFavorite = track.id in store.library.favorites,
        artworkLayout = artworkLayout,
        activeMode = store.playerMode.toNowPlayingMode(),
        routeLabel = playback.route?.takeIf { it.isNotBlank() },
        canLyrics = canLyrics,
        canQueue = canQueue,
        canOutput = canOutput,
        canFavorite = canFavorite,
        canMore = true,
        canSeek = canSeek,
        canVolume = true,
        canPrevious = canSkip,
        canNext = canSkip,
        reduceMotion = store.reduceMotion,
        highContrast = store.highContrast
    )

    val actions = NowPlayingActions(
        onDismiss = { store.showPlayer = false },
        onPlayPause = { store.toggle() },
        onPrevious = { store.previous() },
        onNext = { store.next() },
        onSeek = { ms -> store.seek(ms) },
        onVolumeChange = { v -> store.volume(v) },
        onToggleFavorite = { store.favorite(track) },
        onMoreClick = { store.menu(track) },
        onOutputClick = { store.output() },
        onModeChange = { mode -> store.playerMode = mode.toPlayerMode() },
        onToggleArtworkLayout = if (!track.artworkVideo.isNullOrBlank()) {
            { preferImmersive = !preferImmersive }
        } else null,
        onShuffleToggle = { store.toggleShuffle() },
        onRepeatCycle = { store.cycleRepeat() },
        onAutoplayToggle = { store.toggleAutoplay() },
        onQueueItemClick = { item ->
            uidToAbsIndex[item.uid]?.let { abs -> store.playIndex(abs) }
        },
        onQueueMove = { fromUpcoming, toUpcoming ->
            store.move(startUpcoming + fromUpcoming, startUpcoming + toUpcoming)
        },
        onQueueRemove = { item ->
            uidToAbsIndex[item.uid]?.let { abs -> store.remove(abs) }
        },
        onQueueClear = { store.clearQueue() },
        onHistoryItemClick = { item -> store.play(item.track) },
        onLyricsLongPress = if (canShareLyrics || canReportLyrics) {
            { line ->
                selectedLine = line
                lineMenuOpen = true
            }
        } else null,
        onToggleTranslation = if (canTranslation) {
            { showTranslation = !showTranslation }
        } else null,
        onToggleRomanization = if (canRomanization) {
            { showRomanization = !showRomanization }
        } else null,
        onCycleLyricsFontSize = {
            store.largeLyrics = !store.largeLyrics
            store.persistSettings()
        },
        onArtistClick = if (track.artist.isNotBlank()) {
            {
                store.showPlayer = false
                store.go(PageId.ARTIST, track.artist)
            }
        } else null,
        onQualityClick = { store.quality() }
    )

    NowPlayingSheet(
        state = uiState,
        actions = actions,
        modifier = modifier,
        artworkContent = { t, r, immersive, m ->
            StoreArtwork(track = t, radius = r, immersive = immersive, store = store, modifier = m)
        }
    )

    selectedLine?.let { line ->
        LyricsLineActions(store, track, line, canShareLyrics, canReportLyrics, lineMenuOpen) {
            lineMenuOpen = false
        }
    }
}

@Composable
private fun LyricsLineActions(
    store: AppStore,
    track: Track,
    line: LyricsLine,
    canShareLyrics: Boolean,
    canReportLyrics: Boolean,
    visible: Boolean,
    onDismiss: () -> Unit
) {
    var reportOpen by remember(line) { mutableStateOf(false) }
    var issueText by remember(line) { mutableStateOf("") }
    val limit = store.source.capabilities.shareLimit
    val message = if (canShareLyrics && line.text.length > limit) {
        line.text + "\n\n" + text(Res.string.player_lyrics_share_limit_hint, limit)
    } else line.text
    // LyricsView delivers a line, not an anchor. Mochi's source-less action menu handles cancel and back.
    MochiConfirmationDialog(
        visible = visible && (canShareLyrics || canReportLyrics),
        onDismissRequest = onDismiss,
        title = text(Res.string.player_lyrics_actions_title),
        message = message,
        actions = buildList {
            if (canShareLyrics) {
                add(MochiDialogAction(text(Res.string.player_lyrics_share_line), MochiDialogActionRole.Primary) {
                    val excerpt = line.text.take(limit).dropLastWhile { it.isHighSurrogate() }
                    store.share("$excerpt\n— ${track.title} · ${track.artist}")
                })
            }
            if (canReportLyrics) {
                add(MochiDialogAction(text(Res.string.player_lyrics_report_line)) {
                    issueText = ""
                    reportOpen = true
                })
            }
            add(MochiDialogAction(text(Res.string.player_close), MochiDialogActionRole.Cancel))
        }.toImmutableList()
    )
    MochiDialog(
        visible = reportOpen && canReportLyrics,
        onDismissRequest = { reportOpen = false },
        title = text(Res.string.player_lyrics_report_line),
        message = text(Res.string.player_lyrics_report_preview, line.text),
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.player_cancel), MochiDialogActionRole.Cancel),
            MochiDialogAction(text(Res.string.player_submit), MochiDialogActionRole.Primary) {
                val report = if (issueText.isBlank()) text(Res.string.player_lyrics_report_default, line.text)
                else text(Res.string.player_lyrics_report_preview, line.text) + "\n" + issueText.trim()
                store.report(track, report)
            }
        )
    ) {
        MochiTextField(
            value = issueText,
            onValueChange = { issueText = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = text(Res.string.player_lyrics_report_placeholder),
            singleLine = false,
            maxLines = 3
        )
    }
}

/** Floating pill mini player entry point bound directly to [AppStore]. */
@Composable
fun MiniPlayer(
    store: AppStore,
    modifier: Modifier = Modifier
) {
    val track = store.current
    val playback = store.playback
    val duration = track?.let { if (playback.durationMs > 0L) playback.durationMs else it.durationMs } ?: 0L
    val progress = if (track != null && !track.live && duration > 0L) {
        (playback.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else null

    MiniPlayerBar(
        track = track,
        playing = playback.playing,
        canNext = track != null && store.can(Action.SKIP, track),
        canPrevious = track != null && store.can(Action.SKIP, track),
        darkTheme = MochiTheme.colorScheme.isDark,
        highContrast = store.highContrast,
        reduceMotion = store.reduceMotion,
        progressFraction = progress,
        onExpand = { store.showPlayer = true },
        onPlayPause = { store.toggle() },
        onNext = { store.next() },
        onPrevious = { store.previous() },
        modifier = modifier,
        artworkContent = { t, r, m -> Art(path = t.cover, modifier = m, radius = r) }
    )
}

/** Wide-screen / desktop persistent bottom playback bar bound directly to [AppStore]. */
@Composable
fun DesktopBar(
    store: AppStore,
    modifier: Modifier = Modifier
) {
    val track = store.current
    val playback = store.playback
    val duration = track?.let { if (playback.durationMs > 0L) playback.durationMs else it.durationMs } ?: 0L
    val canLyrics = track != null && store.can(Action.LYRICS, track)
    val canQueue = store.can(Action.QUEUE, track)
    val canOutput = store.platform.canSelectOutput || store.can(Action.CAST, track)
    val canSeek = track != null && store.can(Action.SEEK, track)
    val canShuffle = store.can(Action.SHUFFLE, track)
    val canRepeat = store.can(Action.REPEAT, track)
    val canFavorite = track != null && store.can(Action.FAVORITE, track)

    DesktopPlayerBar(
        track = track,
        playing = playback.playing,
        positionMs = playback.positionMs,
        durationMs = duration,
        volume = playback.volume,
        streamFormat = playback.format,
        isFavorite = track != null && track.id in store.library.favorites,
        shuffleEnabled = store.shuffle,
        repeatMode = store.repeatMode.toRepeatMode(),
        lyricsOpen = store.showPlayer && store.playerMode == PlayerMode.LYRICS,
        queueOpen = store.showPlayer && store.playerMode == PlayerMode.QUEUE,
        canLyrics = canLyrics,
        canQueue = canQueue,
        canOutput = canOutput,
        canSeek = canSeek,
        canVolume = true,
        buffering = playback.buffering,
        routeLabel = playback.route?.takeIf { it.isNotBlank() },
        darkTheme = MochiTheme.colorScheme.isDark,
        highContrast = store.highContrast,
        reduceMotion = store.reduceMotion,
        onPlayPause = { store.toggle() },
        onPrevious = { store.previous() },
        onNext = { store.next() },
        onSeek = { ms -> store.seek(ms) },
        onVolumeChange = { v -> store.volume(v) },
        onExpand = { store.showPlayer = true },
        onToggleLyrics = {
            if (store.showPlayer && store.playerMode == PlayerMode.LYRICS) {
                store.showPlayer = false
            } else {
                store.playerMode = PlayerMode.LYRICS
                store.showPlayer = true
            }
        },
        onToggleQueue = {
            if (store.showPlayer && store.playerMode == PlayerMode.QUEUE) {
                store.showPlayer = false
            } else {
                store.playerMode = PlayerMode.QUEUE
                store.showPlayer = true
            }
        },
        onOutputClick = { store.output() },
        onQualityClick = { store.quality() },
        onToggleFavorite = if (canFavorite) {
            { store.favorite(track) }
        } else null,
        onMoreClick = if (track != null) {
            { store.menu(track) }
        } else null,
        onShuffleToggle = if (canShuffle) {
            { store.toggleShuffle() }
        } else null,
        onRepeatCycle = if (canRepeat) {
            { store.cycleRepeat() }
        } else null,
        modifier = modifier,
        artworkContent = { t, r, m -> Art(path = t.cover, modifier = m, radius = r) }
    )
}

/**
 * Modal audio quality sheet invoked when `store.dialog == DialogId.QUALITY`.
 * Clearly separates confirmed active stream, device output, and catalog-available variants.
 * Exposes variant selection ONLY when provider allows `Action.QUALITY` and non-automatic selection.
 */
@Composable
fun QualityDialog(store: AppStore) {
    val track = store.current
    val selection = store.source.capabilities.selection
    val canSelect = track != null && store.can(Action.QUALITY, track) && selection != Selection.AUTOMATIC

    // A fixed version is identified by its catalog ID, not the decoder's measured bitrate or codec spelling.
    // With adaptive selection the requested version need not be the one being played.
    val stream = store.playback.format
    val matchingVariantId = remember(track?.variants, stream, store.chosen, selection) {
        if (stream == null || track == null) null
        else store.chosen?.takeIf { variant ->
            (selection == Selection.FIXED || selection == Selection.EXACT || variant.format == stream) &&
                track.variants.any { it.id == variant.id }
        }?.id ?: track.variants.singleOrNull { it.format == stream }?.id
    }

    val isDark = MochiTheme.colorScheme.isDark
    QualityInfoModalSheet(
        trackTitle = track?.title ?: text(Res.string.player_no_active_track),
        streamFormat = store.playback.format,
        outputFormat = store.playback.output,
        routeLabel = store.playback.route,
        variants = track?.variants.orEmpty(),
        darkSurface = isDark,
        onSelectVariant = if (canSelect) store::selectVariant else null,
        selectedVariantId = matchingVariantId,
        onDismiss = { if (store.dialog == DialogId.QUALITY) store.dialog = null }
    )
}
