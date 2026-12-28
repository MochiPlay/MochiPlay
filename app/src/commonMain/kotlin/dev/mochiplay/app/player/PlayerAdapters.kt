package dev.mochiplay.app.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import dev.mochiplay.app.outputPathLabel
import dev.mochiplay.i18n.*
import dev.mochiplay.lyrics.LyricsFormat
import dev.mochiplay.lyrics.LyricsLine
import dev.mochiplay.lyrics.LyricsParser
import dev.mochiplay.lyrics.LyricsPlayback
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Selection
import dev.mochiplay.provider.Track
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.anim.mochiReduceMotion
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

/** Freeze the last sample for exit. Frequent position and volume changes only reach their consumers. */
@Composable
private fun PlaybackBinding(store: AppStore, content: @Composable (PlayerPlayback) -> Unit) {
    val sample = rememberForExit(store.playback.takeIf { store.current != null }) ?: store.playback
    content(PlayerPlayback(
        positionMs = rememberUpdatedState(sample.positionMs),
        volume = rememberUpdatedState(sample.volume),
        playing = sample.playing,
        durationMs = sample.durationMs,
        buffering = sample.buffering,
        rate = sample.rate,
        format = sample.format,
        output = sample.output,
        route = sample.route
    ))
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
) = PlaybackBinding(store) { playback ->
    val track = store.displayedTrack() ?: return@PlaybackBinding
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
    val canOutput = store.outputModes.isNotEmpty() || store.platform.canSelectOutput || store.can(Action.CAST, track)
    val canTranslation = store.can(Action.TRANSLATION, track)
    val canRomanization = store.can(Action.ROMANIZATION, track)
    val canShareLyrics = store.can(Action.SHARE_LYRICS, track) && store.source.capabilities.shareLimit > 0
    val canReportLyrics = store.can(Action.REPORT, track)

    // The clock is needed only by mounted lyrics, not by the cover or queue.
    val seekSerial = store.seekSerial
    val lyricsPlayback = remember(track.ref, playback.positionMs, playback.playing, playback.buffering, playback.rate, seekSerial) {
        derivedStateOf {
            LyricsPlayback(
                positionMs = playback.positionMs.value,
                isPlaying = playback.playing,
                isBuffering = playback.buffering,
                speed = playback.rate,
                seekSerial = seekSerial
            )
        }
    }

    val rawLyrics = store.lyrics
    val lyricsState = when {
        !canLyrics -> LyricsUiState.Unavailable(store.status(Action.LYRICS, track).message.ifBlank { null })
        store.lyricsLoadedForRef != track.ref -> LyricsUiState.Loading
        rawLyrics == null -> LyricsUiState.Unavailable(null)
        else -> {
            // Reset before launching, so a previous song cannot flash or open the wrong mode.
            val language = store.language
            val parsed = remember(track.ref, rawLyrics, language, durationMs.takeIf { it > 0L }) {
                mutableStateOf<LyricsUiState>(LyricsUiState.Loading)
            }
            LaunchedEffect(parsed) {
                parsed.value = withContext(Dispatchers.Default) {
                    val rev = "${rawLyrics.text.hashCode()}_${rawLyrics.translation?.hashCode() ?: 0}_${rawLyrics.romanization?.hashCode() ?: 0}"
                    val doc = LyricsParser.parse(
                        text = rawLyrics.text,
                        trackId = track.id,
                        revision = rev,
                        durationMs = durationMs.takeIf { it > 0L },
                        format = LyricsFormat.Auto,
                        translation = rawLyrics.translation,
                        romanization = rawLyrics.romanization,
                        preferredLanguage = language,
                    )
                    if (doc.lines.isEmpty()) LyricsUiState.Unavailable(null)
                    else LyricsUiState.Ready(doc)
                }
            }
            parsed.value
        }
    }
    val lyricsSettled = lyricsState !is LyricsUiState.Loading
    val hasLyrics = lyricsState is LyricsUiState.Ready
    val lyricsUnavailable = lyricsSettled && !hasLyrics

    // Synchronize the displayed player page with the remembered preference and current track lyrics availability:
    // - Remembered LYRICS: auto-open LYRICS on tracks with lyrics; fall back to ART on tracks without lyrics.
    // - Remembered QUEUE: restore QUEUE when available.
    // - Remembered ART: keep ART.
    LaunchedEffect(track.ref, store.preferredPlayerMode, hasLyrics, lyricsSettled, store.showPlayer, canQueue) {
        if (!store.showPlayer) return@LaunchedEffect
        val target = when (store.preferredPlayerMode) {
            PlayerMode.LYRICS -> when {
                hasLyrics -> PlayerMode.LYRICS
                lyricsSettled -> PlayerMode.ART
                else -> store.playerMode // keep current while loading
            }
            PlayerMode.QUEUE -> if (canQueue) PlayerMode.QUEUE else PlayerMode.ART
            PlayerMode.ART -> PlayerMode.ART
        }
        if (store.playerMode != target) {
            store.playerMode = target
        }
    }

    // LazyColumn needs keys for visible rows only. Avoid building a list and reverse map for
    // the entire library when the player opens or the current queue index advances.
    val queue = store.queue
    val startUpcoming = (store.queueIndex + 1).coerceIn(0, queue.size)
    val upcomingItems = remember(queue, startUpcoming) {
        object : AbstractList<QueueItem>() {
            override val size = queue.size - startUpcoming
            override fun get(index: Int): QueueItem {
                if (index !in indices) throw IndexOutOfBoundsException("Queue item $index")
                val absolute = startUpcoming + index
                val item = queue[absolute]
                return QueueItem(uid = "${absolute}_${item.id}", track = item, queueIndex = absolute)
            }
        }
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
        canCrossfade = store.canCrossfade,
        canReorder = store.can(Action.REORDER_QUEUE, track),
        canRemove = canQueue,
        canClear = canQueue,
        canAddToQueue = false,
        hasHistory = store.can(Action.HISTORY) && historyItems.isNotEmpty(),
        shuffleEnabled = store.shuffle,
        repeatMode = store.repeatMode.toRepeatMode(),
        autoplayEnabled = store.autoplay,
        crossfadeEnabled = store.crossfadeEnabled
    )

    val uiState = NowPlayingUiState(
        track = track,
        playback = playback,
        lyricsPlayback = lyricsPlayback,
        lyricsState = lyricsState,
        lyricsOptions = LyricsDisplayOptions(
            showTranslation = showTranslation && canTranslation,
            showRomanization = showRomanization && canRomanization,
            fontSize = if (store.largeLyrics) 40.sp else 34.sp,
            fontFamily = store.lyricsFontFamily,
            fonts = if (store.lyricsFontFamily != null && hasLyrics) rememberPlayerFonts(store.platform.filesDir) else null,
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
        lyricsSelected = store.preferredPlayerMode == PlayerMode.LYRICS,
        lyricsUnavailable = lyricsUnavailable,
        routeLabel = playback.route?.takeIf { it.isNotBlank() },
        canLyrics = canLyrics,
        canQueue = canQueue,
        canOutput = canOutput,
        canFavorite = canFavorite,
        canMore = true,
        canSeek = canSeek,
        canVolume = store.canAdjustVolume,
        canPrevious = canSkip,
        canNext = canSkip,
        reduceMotion = mochiReduceMotion(),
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
        onModeChange = { mode -> store.rememberPlayerMode(mode.toPlayerMode()) },
        onLyricsClick = {
            if (store.preferredPlayerMode == PlayerMode.LYRICS) {
                store.rememberPlayerMode(PlayerMode.ART)
            } else {
                store.rememberPlayerMode(PlayerMode.LYRICS)
                if (lyricsSettled && !hasLyrics) {
                    store.playerMode = PlayerMode.ART
                }
            }
        },
        onToggleArtworkLayout = if (!track.artworkVideo.isNullOrBlank()) {
            { preferImmersive = !preferImmersive }
        } else null,
        onShuffleToggle = { store.toggleShuffle() },
        onRepeatCycle = { store.cycleRepeat() },
        onAutoplayToggle = { store.toggleAutoplay() },
        onCrossfadeToggle = { store.setCrossfadeEnabled(!store.crossfadeEnabled) },
        onQueueItemClick = { item ->
            item.queueIndex?.let { store.playIndex(it) }
        },
        onQueueMove = { fromUpcoming, toUpcoming ->
            store.move(startUpcoming + fromUpcoming, startUpcoming + toUpcoming)
        },
        onQueueRemove = { item ->
            item.queueIndex?.let { store.remove(it) }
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

    // A session reset also clears the queue, lyrics and playback position. Keep the visible
    // snapshot until the sheet reaches the bar, without running a second player during exit.
    val displayed = rememberForExit(uiState.takeIf { store.current != null }) ?: uiState
    NowPlayingSheet(
        state = displayed,
        actions = actions,
        modifier = modifier,
        expanded = store.showPlayer && store.current != null,
        artworkContent = { t, r, immersive, m ->
            // Do not compose overlapping native video surfaces during track changes.
            if (t.video || displayed.track.ref != t.ref) {
                StoreArtwork(track = t, radius = r, immersive = immersive, store = store, modifier = m)
            } else {
                TrackTransition(t, displayed.reduceMotion, m) { item ->
                    StoreArtwork(track = item, radius = r, immersive = immersive, store = store,
                        modifier = Modifier.fillMaxSize())
                }
            }
        }
    )

    // First-time user-consented Apple SF Pro Display lyrics font prompt
    val shouldPromptFont =
        store.showPlayer && store.current != null && store.playerMode == PlayerMode.LYRICS &&
            canLyrics &&
            !store.lyricsFontPrompted &&
            store.lyricsFontStatus is LyricsFontStatus.NotDownloaded
    MochiDialog(
        visible = shouldPromptFont,
        onDismissRequest = { store.markLyricsFontPrompted() },
        title = "下载 Apple SF Pro 字体",
        message = fontDownloadMessage,
        actions = persistentListOf(
            MochiDialogAction("暂不下载", MochiDialogActionRole.Cancel) { store.markLyricsFontPrompted() },
            MochiDialogAction("同意并下载", MochiDialogActionRole.Primary) { store.downloadLyricsFont() },
        ),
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
) = PlaybackBinding(store) { playback ->
    val track = store.displayedTrack()
    val duration = track?.let { if (playback.durationMs > 0L) playback.durationMs else it.durationMs } ?: 0L

    MiniPlayerBar(
        track = track,
        playing = playback.playing,
        canNext = track != null && store.can(Action.SKIP, track),
        canPrevious = track != null && store.can(Action.SKIP, track),
        darkTheme = MochiTheme.colorScheme.isDark,
        highContrast = store.highContrast,
        reduceMotion = mochiReduceMotion(),
        progressFraction = if (track != null && !track.live && duration > 0L) {
            { (playback.positionMs.value.toFloat() / duration).coerceIn(0f, 1f) }
        } else null,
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
) = PlaybackBinding(store) { playback ->
    val track = store.displayedTrack()
    val duration = track?.let { if (playback.durationMs > 0L) playback.durationMs else it.durationMs } ?: 0L
    val canLyrics = track != null && store.can(Action.LYRICS, track)
    val canQueue = store.can(Action.QUEUE, track)
    val canOutput = store.outputModes.isNotEmpty() || store.platform.canSelectOutput || store.can(Action.CAST, track)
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
        canVolume = store.canAdjustVolume,
        buffering = playback.buffering,
        routeLabel = playback.route?.takeIf { it.isNotBlank() },
        darkTheme = MochiTheme.colorScheme.isDark,
        highContrast = store.highContrast,
        reduceMotion = mochiReduceMotion(),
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
                store.rememberPlayerMode(PlayerMode.LYRICS)
                store.showPlayer = true
            }
        },
        onToggleQueue = {
            if (store.showPlayer && store.playerMode == PlayerMode.QUEUE) {
                store.showPlayer = false
            } else {
                store.rememberPlayerMode(PlayerMode.QUEUE)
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
    val stream by remember(store) { derivedStateOf { store.playback.format } }
    val output by remember(store) { derivedStateOf { store.playback.output } }
    val route by remember(store) { derivedStateOf {
        listOfNotNull(store.playback.route, store.playback.outputPathLabel()).joinToString(" · ").ifBlank { null }
    } }
    val matchingVariantId = remember(track?.variants, stream, store.chosen, selection) {
        if (stream == null || track == null) null
        else store.chosen?.takeIf { variant ->
            val actual = stream?.quality
            val requested = variant.format.quality
            val lossless = requested == Quality.LOSSLESS || requested == Quality.HI_RES
            val matchesTier = !lossless || actual == requested
            matchesTier && (selection == Selection.FIXED || selection == Selection.EXACT || variant.format == stream) &&
                track.variants.any { it.id == variant.id }
        }?.id ?: track.variants.singleOrNull { it.format == stream }?.id
    }

    val isDark = MochiTheme.colorScheme.isDark
    QualityInfoModalSheet(
        trackTitle = track?.title ?: text(Res.string.player_no_active_track),
        streamFormat = stream,
        outputFormat = output,
        routeLabel = route,
        decoded = store.playback.decoded, decodedFloat = store.playback.decodedFloat,
        outputFloat = store.playback.outputFloat,
        outputError = store.playback.error,
        variants = track?.variants.orEmpty(),
        darkSurface = isDark,
        onSelectVariant = if (canSelect) store::selectVariant else null,
        selectedVariantId = matchingVariantId,
        onDismiss = { if (store.dialog == DialogId.QUALITY) store.dialog = null }
    )
}
