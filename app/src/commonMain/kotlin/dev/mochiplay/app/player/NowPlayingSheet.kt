package dev.mochiplay.app.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.app.DesktopBarInset
import dev.mochiplay.app.LocalWindowChrome
import dev.mochiplay.i18n.*
import dev.mochiplay.lyrics.LyricsLine
import dev.mochiplay.lyrics.LyricsPlayback
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Track
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.Text
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.icons.MochiIonicon
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBarBackdrop
import ui.feice.mochi.theme.MochiTheme

enum class NowPlayingMode { ARTWORK, LYRICS, QUEUE }
enum class ArtworkLayout { SQUARE, IMMERSIVE }

@Stable
data class PlayerPlayback(
    val positionMs: State<Long>,
    val volume: State<Float>,
    val playing: Boolean,
    val durationMs: Long,
    val buffering: Boolean,
    val rate: Float,
    val format: AudioFormat?,
    val output: AudioFormat?,
    val route: String?
)

@Stable
data class NowPlayingUiState(
    val track: Track,
    val playback: PlayerPlayback,
    val lyricsPlayback: State<LyricsPlayback>,
    val lyricsState: LyricsUiState = LyricsUiState.Unavailable(),
    val lyricsOptions: LyricsDisplayOptions = LyricsDisplayOptions(),
    val vocalControl: VocalControlState? = null,
    val queue: List<QueueItem> = emptyList(),
    val autoplayQueue: List<QueueItem> = emptyList(),
    val history: List<QueueItem> = emptyList(),
    val queueCapabilities: QueueCapabilities = QueueCapabilities(),
    val isFavorite: Boolean = false,
    val artworkLayout: ArtworkLayout = if (!track.artworkVideo.isNullOrBlank()) ArtworkLayout.IMMERSIVE else ArtworkLayout.SQUARE,
    val activeMode: NowPlayingMode = NowPlayingMode.ARTWORK,
    val lyricsSelected: Boolean = activeMode == NowPlayingMode.LYRICS,
    val lyricsUnavailable: Boolean = false,
    val routeLabel: String? = null,
    val modeHint: String? = null,
    val canLyrics: Boolean = true,
    val canQueue: Boolean = true,
    val canOutput: Boolean = true,
    val canFavorite: Boolean = true,
    val canMore: Boolean = true,
    val canSeek: Boolean = true,
    val canVolume: Boolean = true,
    val canPrevious: Boolean = true,
    val canNext: Boolean = true,
    val reduceMotion: Boolean = false,
    val highContrast: Boolean = false,
    val artworkBitmap: ImageBitmap? = null,
    val artworkSeedColor: Color? = null,
    val selectedVariantId: String? = null
)

@Immutable
data class NowPlayingActions(
    val onDismiss: () -> Unit,
    val onPlayPause: () -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val onSeek: (Long) -> Unit,
    val onVolumeChange: (Float) -> Unit,
    val onToggleFavorite: () -> Unit,
    val onMoreClick: () -> Unit,
    val onOutputClick: () -> Unit,
    val onModeChange: (NowPlayingMode) -> Unit,
    val onLyricsClick: (() -> Unit)? = null,
    val onToggleArtworkLayout: (() -> Unit)? = null,
    val onShuffleToggle: () -> Unit = {},
    val onRepeatCycle: () -> Unit = {},
    val onAutoplayToggle: () -> Unit = {},
    val onCrossfadeToggle: () -> Unit = {},
    val onQueueItemClick: (QueueItem) -> Unit = {},
    val onQueueMove: (Int, Int) -> Unit = { _, _ -> },
    val onQueueRemove: (QueueItem) -> Unit = {},
    val onQueueClear: () -> Unit = {},
    val onAddToQueue: (() -> Unit)? = null,
    val onHistoryItemClick: ((QueueItem) -> Unit)? = null,
    val onLyricsLongPress: ((LyricsLine) -> Unit)? = null,
    val onToggleTranslation: (() -> Unit)? = null,
    val onToggleRomanization: (() -> Unit)? = null,
    val onCycleLyricsFontSize: (() -> Unit)? = null,
    val onVocalLevelChange: ((Float) -> Unit)? = null,
    val onSelectVariant: ((AudioVariant) -> Unit)? = null,
    val onArtistClick: (() -> Unit)? = null,
    val onQualityClick: (() -> Unit)? = null
)

/**
 * Full-screen iOS 27.3.1 Apple Music Now Playing sheet supporting:
 * - Both SQUARE (spring-scaled cover) and IMMERSIVE (top full-bleed dissolving cover) layouts
 * - Seamless ARTWORK / LYRICS / QUEUE mode switching with anchored bottom transport controls
 * - Vertical drag follows the same rounded transition as button and back dismissal
 * - Built-in QualityInfoModalSheet when tapping the inline confirmed-stream badge
 */
@Composable
fun NowPlayingSheet(
    state: NowPlayingUiState,
    actions: NowPlayingActions,
    modifier: Modifier = Modifier,
    expanded: Boolean = true,
    artworkContent: @Composable (Track, Dp, Boolean, Modifier) -> Unit = { t, r, _, m ->
        DefaultArtworkPlaceholder(t, r, m)
    }
) {
    val palette = rememberPlayerPalette(
        seedKey = state.track.id,
        seedColor = state.artworkSeedColor,
        bitmap = state.artworkBitmap,
        highContrast = state.highContrast
    )

    val controls = dev.mochiplay.app.LocalWindowControlPalettes.current
    val backdrop = if (expanded && controls != null) rememberMochiBarBackdrop(palette.topColor) else null
    if (expanded) controls?.Player(palette, backdrop)

    var showQualitySheet by remember { mutableStateOf(false) }
    val handleQualityClick: () -> Unit = {
        val cb = actions.onQualityClick
        if (cb != null) cb() else showQualitySheet = true
    }

    val motion = LocalPlayerMotion.current
    val dismissThresholdPx = with(LocalDensity.current) { 140.dp.toPx() }

    val durationMs = if (state.playback.durationMs > 0L) state.playback.durationMs else state.track.durationMs
    val isLive = state.track.live
    val showRepeatBadgeOnToolbar = state.queueCapabilities.repeatMode != RepeatMode.OFF ||
        state.queueCapabilities.autoplayEnabled

    val latestOnDismiss by rememberUpdatedState(actions.onDismiss)
    val verticalDismissModifier = Modifier.pointerInput(motion, state.reduceMotion, dismissThresholdPx) {
        var distance = 0f
        var start = 1f
        var active = false
        try {
            detectVerticalDragGestures(
                onDragStart = {
                    distance = 0f
                    start = motion?.progress ?: 1f
                    active = true
                    motion?.beginDrag()
                },
                onDragEnd = {
                    // Keep the release progress. The overlay settles from here, never via full screen.
                    if (distance >= dismissThresholdPx) latestOnDismiss()
                    active = false
                    motion?.endDrag()
                },
                onDragCancel = {
                    active = false
                    motion?.endDrag()
                },
                onVerticalDrag = { change, delta ->
                    change.consume()
                    distance = (distance + delta).coerceAtLeast(0f)
                    if (motion != null && !state.reduceMotion && !motion.bar.isEmpty) {
                        motion.progress = (start - distance / motion.travel).coerceIn(0f, 1f)
                    }
                }
            )
        } finally {
            if (active) motion?.endDrag()
        }
    }

    Box(modifier.fillMaxSize()) {
        PlayerDynamicBackground(
            palette = palette,
            modifier = Modifier.mochiBackdropSource(backdrop),
            animateOrbs = !state.reduceMotion,
            highContrast = state.highContrast
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val wideSplit = maxWidth >= 820.dp && maxWidth > maxHeight
                if (wideSplit) {
                    WideNowPlayingContent(
                        state = state,
                        actions = actions,
                        palette = palette,
                        durationMs = durationMs,
                        isLive = isLive,
                        showRepeatBadgeOnToolbar = showRepeatBadgeOnToolbar,
                        onQualityClick = handleQualityClick,
                        verticalDismissModifier = verticalDismissModifier,
                        artworkContent = artworkContent
                    )
                } else {
                    val compactWidth = maxWidth < 360.dp
                    val compactHeight = maxHeight < 640.dp
                    val veryCompactHeight = maxHeight < 460.dp
                    val contentHorizontal = if (compactWidth) 16.dp else 24.dp
                    val controlHorizontal = if (compactWidth) 20.dp else 28.dp
                    val isImmersiveArtwork = state.activeMode == NowPlayingMode.ARTWORK &&
                        state.artworkLayout == ArtworkLayout.IMMERSIVE

                    // Full-bleed edge-to-edge portrait cover backdrop for IMMERSIVE mode (immersive.png)
                    if (isImmersiveArtwork) {
                        ImmersiveArtworkBackdrop(
                            track = state.track,
                            onClick = actions.onToggleArtworkLayout,
                            artworkContent = artworkContent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(verticalDismissModifier)
                        )
                    }

                    val autoHide = expanded && state.activeMode == NowPlayingMode.LYRICS
                    val controlsVisible = remember(autoHide) { mutableStateOf(true) }
                    val activity = if (autoHide) Modifier.observeLyricsActivity(controlsVisible) else Modifier
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(activity)
                            .statusBarsPadding()
                            .navigationBarsPadding()
                    ) {
                        if (LocalWindowChrome.current != null) {
                            PlayerDismissBar(actions.onDismiss, palette, verticalDismissModifier, compactHeight)
                        } else Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(verticalDismissModifier)
                                .clickable(role = Role.Button, onClick = actions.onDismiss)
                                .padding(vertical = if (compactHeight) 6.dp else 10.dp)
                                .semantics { contentDescription = text(Res.string.player_dismiss_hint) },
                            contentAlignment = Alignment.Center
                        ) {
                            PlayerGrabHandle(
                                color = if (isImmersiveArtwork) Color.White.copy(alpha = 0.45f)
                                else Color.White.copy(alpha = 0.34f)
                            )
                        }

                        // Upper dynamic area: Artwork (Square / Immersive) OR Lyrics OR Queue
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            AnimatedContent(
                                targetState = state.activeMode,
                                transitionSpec = {
                                    if (state.reduceMotion) fadeIn(tween(120)) togetherWith fadeOut(tween(100))
                                    else fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                                },
                                modifier = Modifier.fillMaxSize()
                            ) { mode ->
                                when (mode) {
                                    NowPlayingMode.ARTWORK -> {
                                        if (state.artworkLayout == ArtworkLayout.IMMERSIVE) {
                                            // Artwork rendered edge-to-edge above; push metadata down to transition zone
                                            Column(
                                                modifier = Modifier.fillMaxSize(),
                                                verticalArrangement = Arrangement.Bottom
                                            ) {
                                                Spacer(Modifier.weight(1f))
                                                NowPlayingMetadataRow(
                                                    track = state.track,
                                                    isFavorite = state.isFavorite,
                                                    palette = palette,
                                                    canFavorite = state.canFavorite,
                                                    canMore = state.canMore,
                                                    reduceMotion = state.reduceMotion,
                                                    onToggleFavorite = actions.onToggleFavorite,
                                                    onMoreClick = actions.onMoreClick,
                                                    onArtistClick = actions.onArtistClick,
                                                    modifier = Modifier
                                                        .padding(horizontal = controlHorizontal)
                                                        .padding(bottom = if (compactHeight) 8.dp else 12.dp)
                                                )
                                            }
                                        } else {
                                            // SQUARE artwork layout (square.png)
                                            SquareArtworkStage(
                                                track = state.track,
                                                playing = state.playback.playing,
                                                isFavorite = state.isFavorite,
                                                palette = palette,
                                                canFavorite = state.canFavorite,
                                                canMore = state.canMore,
                                                reduceMotion = state.reduceMotion,
                                                horizontalPadding = controlHorizontal,
                                                compactHeight = compactHeight,
                                                onToggleFavorite = actions.onToggleFavorite,
                                                onMoreClick = actions.onMoreClick,
                                                onArtistClick = actions.onArtistClick,
                                                onArtworkClick = actions.onToggleArtworkLayout,
                                                artworkContent = artworkContent,
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .then(verticalDismissModifier)
                                            )
                                        }
                                    }

                                    NowPlayingMode.LYRICS -> {
                                        Column(modifier = Modifier.fillMaxSize()) {
                                            PlayerCompactHeader(
                                                track = state.track,
                                                isFavorite = state.isFavorite,
                                                palette = palette,
                                                canFavorite = state.canFavorite,
                                                canMore = state.canMore,
                                                onArtworkClick = { actions.onModeChange(NowPlayingMode.ARTWORK) },
                                                onToggleFavorite = actions.onToggleFavorite,
                                                onMoreClick = actions.onMoreClick,
                                                onArtistClick = actions.onArtistClick,
                                                artworkContent = { t, r, m -> artworkContent(t, r, false, m) },
                                                modifier = Modifier
                                                    .padding(horizontal = contentHorizontal)
                                                    .padding(top = 2.dp, bottom = if (compactHeight) 6.dp else 10.dp)
                                                    .then(verticalDismissModifier)
                                            )
                                            LyricsPanel(
                                                state = state.lyricsState,
                                                playback = state.lyricsPlayback,
                                                palette = palette,
                                                displayOptions = state.lyricsOptions,
                                                onSeek = if (state.canSeek && !isLive) actions.onSeek else null,
                                                onLongPress = actions.onLyricsLongPress,
                                                onToggleTranslation = actions.onToggleTranslation,
                                                onToggleRomanization = actions.onToggleRomanization,
                                                onCycleFontSize = actions.onCycleLyricsFontSize,
                                                vocalControl = state.vocalControl,
                                                onVocalLevelChange = actions.onVocalLevelChange,
                                                reduceMotion = state.reduceMotion,
                                                highContrast = state.highContrast,
                                                controlsVisible = controlsVisible.value,
                                                horizontalPadding = contentHorizontal,
                                                modifier = Modifier.weight(1f).fillMaxWidth()
                                            )
                                        }
                                    }

                                    NowPlayingMode.QUEUE -> {
                                        Column(modifier = Modifier.fillMaxSize()) {
                                            PlayerCompactHeader(
                                                track = state.track,
                                                isFavorite = state.isFavorite,
                                                palette = palette,
                                                canFavorite = state.canFavorite,
                                                canMore = state.canMore,
                                                onArtworkClick = { actions.onModeChange(NowPlayingMode.ARTWORK) },
                                                onToggleFavorite = actions.onToggleFavorite,
                                                onMoreClick = actions.onMoreClick,
                                                onArtistClick = actions.onArtistClick,
                                                artworkContent = { t, r, m -> artworkContent(t, r, false, m) },
                                                modifier = Modifier
                                                    .padding(horizontal = contentHorizontal)
                                                    .padding(top = 2.dp, bottom = 4.dp)
                                                    .then(verticalDismissModifier)
                                            )
                                            QueuePanel(
                                                queue = state.queue,
                                                autoplayQueue = state.autoplayQueue,
                                                history = state.history,
                                                capabilities = state.queueCapabilities,
                                                palette = palette,
                                                onPlayItem = actions.onQueueItemClick,
                                                onMove = actions.onQueueMove,
                                                onRemove = actions.onQueueRemove,
                                                onClear = actions.onQueueClear,
                                                onShuffleToggle = actions.onShuffleToggle,
                                                onRepeatCycle = actions.onRepeatCycle,
                                                onAutoplayToggle = actions.onAutoplayToggle,
                                                onCrossfadeToggle = actions.onCrossfadeToggle,
                                                onAddToQueue = actions.onAddToQueue,
                                                onHistoryItemClick = actions.onHistoryItemClick,
                                                reduceMotion = state.reduceMotion,
                                                horizontalPadding = contentHorizontal,
                                                artworkContent = { t, r, m -> artworkContent(t, r, false, m) },
                                                modifier = Modifier.weight(1f).fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        LyricsControlsVisibility(controlsVisible.value, state.reduceMotion) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = controlHorizontal)
                                    .padding(bottom = if (compactHeight) 8.dp else 14.dp),
                                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 4.dp else 10.dp)
                            ) {
                                PlayerProgressSection(
                                    positionMs = state.playback.positionMs,
                                    durationMs = durationMs,
                                    format = state.playback.format,
                                    onSeek = actions.onSeek,
                                    enabled = state.canSeek,
                                    isLive = isLive,
                                    buffering = state.playback.buffering,
                                    reduceMotion = state.reduceMotion,
                                    modeHint = state.modeHint,
                                    palette = palette,
                                    onQualityClick = handleQualityClick,
                                    resetKey = state.track.ref,
                                    compact = compactHeight
                                )

                                if (!compactHeight) Spacer(Modifier.height(2.dp))

                                PlayerTransportControls(
                                    playing = state.playback.playing,
                                    onPlayPause = actions.onPlayPause,
                                    onPrevious = actions.onPrevious,
                                    onNext = actions.onNext,
                                    canPrevious = state.canPrevious && !isLive,
                                    canNext = state.canNext && !isLive,
                                    iconColor = palette.onBackground,
                                    reduceMotion = state.reduceMotion,
                                    compact = compactHeight
                                )

                                if (!veryCompactHeight) {
                                    if (!compactHeight) Spacer(Modifier.height(4.dp))

                                    PlayerVolumeSlider(
                                        volume = state.playback.volume,
                                        onVolumeChange = actions.onVolumeChange,
                                        enabled = state.canVolume,
                                        iconColor = palette.onBackgroundSubtle,
                                        trackColor = palette.controlTrack,
                                        activeColor = palette.controlActive,
                                        reduceMotion = state.reduceMotion,
                                        compact = compactHeight
                                    )
                                }

                                if (!compactHeight) Spacer(Modifier.height(2.dp))

                                PlayerBottomToolbar(
                                    activeMode = state.activeMode,
                                    lyricsSelected = state.lyricsSelected,
                                    lyricsUnavailable = state.lyricsUnavailable,
                                    palette = palette,
                                    canLyrics = state.canLyrics,
                                    canOutput = state.canOutput,
                                    canQueue = state.canQueue,
                                    showQueueRepeatBadge = showRepeatBadgeOnToolbar,
                                    routeLabel = state.routeLabel,
                                    compact = compactHeight,
                                    onLyricsClick = {
                                        if (actions.onLyricsClick != null) actions.onLyricsClick.invoke()
                                        else actions.onModeChange(
                                            if (state.activeMode == NowPlayingMode.LYRICS) NowPlayingMode.ARTWORK
                                            else NowPlayingMode.LYRICS
                                        )
                                    },
                                    onOutputClick = actions.onOutputClick,
                                    onQueueClick = {
                                        actions.onModeChange(
                                            if (state.activeMode == NowPlayingMode.QUEUE) NowPlayingMode.ARTWORK
                                            else NowPlayingMode.QUEUE
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showQualitySheet) {
        QualityInfoModalSheet(
            trackTitle = state.track.title,
            streamFormat = state.playback.format,
            outputFormat = state.playback.output,
            routeLabel = state.routeLabel ?: state.playback.route,
            variants = state.track.variants,
            containerColor = palette.bottomColor,
            darkSurface = true,
            onSelectVariant = actions.onSelectVariant,
            selectedVariantId = state.selectedVariantId,
            onDismiss = { showQualitySheet = false }
        )
    }
}

private const val LyricsControlsIdleMs = 5_000L

@Composable
private fun Modifier.observeLyricsActivity(controlsVisible: MutableState<Boolean>): Modifier {
    // Only actual input resets the timeout, never playback ticks or automatic lyric scrolling.
    val touches = remember { Channel<Boolean>(Channel.CONFLATED) }
    LaunchedEffect(touches) {
        touches.receiveAsFlow().onStart { emit(false) }.collectLatest { pressed ->
            controlsVisible.value = true
            if (!pressed) {
                delay(LyricsControlsIdleMs)
                controlsVisible.value = false
            }
        }
    }
    return pointerInput(touches) {
        awaitPointerEventScope {
            while (true) {
                // Observe before child gestures without consuming lyric taps, drags or slider input.
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Scroll || event.changes.any { it.pressed != it.previousPressed }) {
                    touches.trySend(event.changes.any { it.pressed })
                }
            }
        }
    }
}

@Composable
internal fun LyricsControlsVisibility(visible: Boolean, reduceMotion: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = if (reduceMotion) fadeIn(tween(100)) else
            expandVertically(tween(240), expandFrom = Alignment.Top) + fadeIn(tween(180)),
        exit = if (reduceMotion) fadeOut(tween(90)) else
            shrinkVertically(tween(240), shrinkTowards = Alignment.Top) + fadeOut(tween(160))
    ) { content() }
}

@Composable
private fun PlayerDismissBar(
    onDismiss: () -> Unit,
    palette: PlayerThemePalette,
    verticalDismissModifier: Modifier,
    compactHeight: Boolean
) {
    val desktopChrome = LocalWindowChrome.current != null
    Row(
        modifier = Modifier.fillMaxWidth().then(verticalDismissModifier).padding(
            horizontal = if (desktopChrome) DesktopBarInset else 24.dp,
            vertical = if (desktopChrome) DesktopBarInset else if (compactHeight) 6.dp else 8.dp,
        ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MochiIconButton(
            onClick = onDismiss,
            size = if (desktopChrome) MochiButtonDefaults.BarItemSize else 40.dp,
            style = MochiButtonStyle.Tonal,
            colors = MochiButtonDefaults.colors(MochiButtonStyle.Tonal).copy(
                container = Color.White.copy(alpha = 0.14f),
                content = palette.onBackground
            ),
            modifier = Modifier.semantics { contentDescription = text(Res.string.player_close_fullscreen) }
        ) {
            MochiIonicon(
                name = "chevron-forward",
                modifier = Modifier.rotate(90f),
                style = MochiIconStyle.Outline,
                tint = palette.onBackground,
                size = 20.dp
            )
        }
    }
}

@Composable
private fun WideNowPlayingContent(
    state: NowPlayingUiState,
    actions: NowPlayingActions,
    palette: PlayerThemePalette,
    durationMs: Long,
    isLive: Boolean,
    showRepeatBadgeOnToolbar: Boolean,
    onQualityClick: () -> Unit,
    verticalDismissModifier: Modifier,
    artworkContent: @Composable (Track, Dp, Boolean, Modifier) -> Unit
) {
    val showRightPane = state.activeMode == NowPlayingMode.LYRICS || state.activeMode == NowPlayingMode.QUEUE

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compactHeight = maxHeight < 640.dp
        val veryCompactHeight = maxHeight < 460.dp
        val wideHorizontal = if (maxWidth < 960.dp) 28.dp else 40.dp
        val paneGap = if (maxWidth < 960.dp) 28.dp else 48.dp
        val leftContentMax = if (showRightPane) 440.dp else 520.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            PlayerDismissBar(actions.onDismiss, palette, verticalDismissModifier, compactHeight)

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = wideHorizontal)
                    .padding(bottom = if (compactHeight) 10.dp else 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(paneGap)
            ) {
                // Left column: artwork + metadata + progress + transport + volume + toolbar
                Column(
                    modifier = Modifier
                        .weight(if (showRightPane) 0.44f else 1f)
                        .fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val artScale by animateFloatAsState(
                        targetValue = if (state.playback.playing) 1f else 0.86f,
                        animationSpec = if (state.reduceMotion) tween(0) else spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessLow)
                    )
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val side = minOf(maxWidth, maxHeight, leftContentMax)
                        Box(
                            modifier = Modifier
                                .size(side)
                                .artworkLayer({ artScale }) { if (state.playback.playing) 24.dp else 8.dp }
                                .let { m ->
                                    if (actions.onToggleArtworkLayout != null) m.clickable { actions.onToggleArtworkLayout.invoke() }
                                    else m
                                }
                        ) {
                            artworkContent(
                                state.track,
                                14.dp,
                                state.artworkLayout == ArtworkLayout.IMMERSIVE,
                                Modifier.fillMaxSize().aspectRatio(1f)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .widthIn(max = leftContentMax)
                            .fillMaxWidth()
                            .padding(top = if (compactHeight) 8.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compactHeight) 4.dp else 8.dp)
                    ) {
                        NowPlayingMetadataRow(
                            track = state.track,
                            isFavorite = state.isFavorite,
                            palette = palette,
                            canFavorite = state.canFavorite,
                            canMore = state.canMore,
                            reduceMotion = state.reduceMotion,
                            onToggleFavorite = actions.onToggleFavorite,
                            onMoreClick = actions.onMoreClick,
                            onArtistClick = actions.onArtistClick
                        )
                        PlayerProgressSection(
                            positionMs = state.playback.positionMs,
                            durationMs = durationMs,
                            format = state.playback.format,
                            onSeek = actions.onSeek,
                            enabled = state.canSeek,
                            isLive = isLive,
                            buffering = state.playback.buffering,
                            reduceMotion = state.reduceMotion,
                            modeHint = state.modeHint,
                            palette = palette,
                            onQualityClick = onQualityClick,
                            resetKey = state.track.ref,
                            compact = compactHeight
                        )
                        PlayerTransportControls(
                            playing = state.playback.playing,
                            onPlayPause = actions.onPlayPause,
                            onPrevious = actions.onPrevious,
                            onNext = actions.onNext,
                            canPrevious = state.canPrevious && !isLive,
                            canNext = state.canNext && !isLive,
                            iconColor = palette.onBackground,
                            reduceMotion = state.reduceMotion,
                            compact = compactHeight
                        )
                        if (!veryCompactHeight) {
                            PlayerVolumeSlider(
                                volume = state.playback.volume,
                                onVolumeChange = actions.onVolumeChange,
                                enabled = state.canVolume,
                                iconColor = palette.onBackgroundSubtle,
                                trackColor = palette.controlTrack,
                                activeColor = palette.controlActive,
                                reduceMotion = state.reduceMotion,
                                compact = compactHeight
                            )
                        }
                        PlayerBottomToolbar(
                            activeMode = state.activeMode,
                            lyricsSelected = state.lyricsSelected,
                            lyricsUnavailable = state.lyricsUnavailable,
                            palette = palette,
                            canLyrics = state.canLyrics,
                            canOutput = state.canOutput,
                            canQueue = state.canQueue,
                            showQueueRepeatBadge = showRepeatBadgeOnToolbar,
                            routeLabel = state.routeLabel,
                            compact = compactHeight,
                            onLyricsClick = {
                                if (actions.onLyricsClick != null) actions.onLyricsClick.invoke()
                                else actions.onModeChange(
                                    if (state.activeMode == NowPlayingMode.LYRICS) NowPlayingMode.ARTWORK
                                    else NowPlayingMode.LYRICS
                                )
                            },
                            onOutputClick = actions.onOutputClick,
                            onQueueClick = {
                                actions.onModeChange(
                                    if (state.activeMode == NowPlayingMode.QUEUE) NowPlayingMode.ARTWORK
                                    else NowPlayingMode.QUEUE
                                )
                            }
                        )
                    }
                }

                // Right column: expanded Lyrics or Queue side-by-side on wide screens
                if (showRightPane) {
                    AnimatedContent(
                        targetState = state.activeMode,
                        transitionSpec = {
                            if (state.reduceMotion) fadeIn(tween(120)) togetherWith fadeOut(tween(100))
                            else fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                        },
                        modifier = Modifier
                            .weight(0.56f)
                            .fillMaxSize()
                    ) { mode ->
                        if (mode == NowPlayingMode.LYRICS) {
                            LyricsPanel(
                                state = state.lyricsState,
                                playback = state.lyricsPlayback,
                                palette = palette,
                                displayOptions = state.lyricsOptions,
                                onSeek = if (state.canSeek && !isLive) actions.onSeek else null,
                                onLongPress = actions.onLyricsLongPress,
                                onToggleTranslation = actions.onToggleTranslation,
                                onToggleRomanization = actions.onToggleRomanization,
                                onCycleFontSize = actions.onCycleLyricsFontSize,
                                vocalControl = state.vocalControl,
                                onVocalLevelChange = actions.onVocalLevelChange,
                                reduceMotion = state.reduceMotion,
                                highContrast = state.highContrast,
                                horizontalPadding = 8.dp
                            )
                        } else {
                            QueuePanel(
                                queue = state.queue,
                                autoplayQueue = state.autoplayQueue,
                                history = state.history,
                                capabilities = state.queueCapabilities,
                                palette = palette,
                                onPlayItem = actions.onQueueItemClick,
                                onMove = actions.onQueueMove,
                                onRemove = actions.onQueueRemove,
                                onClear = actions.onQueueClear,
                                onShuffleToggle = actions.onShuffleToggle,
                                onRepeatCycle = actions.onRepeatCycle,
                                onAutoplayToggle = actions.onAutoplayToggle,
                                onCrossfadeToggle = actions.onCrossfadeToggle,
                                onAddToQueue = actions.onAddToQueue,
                                onHistoryItemClick = actions.onHistoryItemClick,
                                reduceMotion = state.reduceMotion,
                                horizontalPadding = 8.dp,
                                artworkContent = { t, r, m -> artworkContent(t, r, false, m) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SquareArtworkStage(
    track: Track,
    playing: Boolean,
    isFavorite: Boolean,
    palette: PlayerThemePalette,
    canFavorite: Boolean,
    canMore: Boolean,
    reduceMotion: Boolean,
    horizontalPadding: Dp,
    compactHeight: Boolean,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    onArtistClick: (() -> Unit)?,
    onArtworkClick: (() -> Unit)?,
    artworkContent: @Composable (Track, Dp, Boolean, Modifier) -> Unit,
    modifier: Modifier = Modifier
) {
    // Signature Apple Music spring scale: slightly shrinks when paused, expands with rich shadow when playing
    val artScale by animateFloatAsState(
        targetValue = if (playing) 1f else 0.85f,
        animationSpec = if (reduceMotion) tween(0) else spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessLow)
    )
    val shadowDp by animateDpAsState(
        targetValue = if (playing) 24.dp else 8.dp,
        animationSpec = tween(320)
    )

    Column(
        modifier = modifier.padding(horizontal = horizontalPadding),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            val side = minOf(maxWidth, maxHeight).coerceAtMost(420.dp)
            Box(
                modifier = Modifier
                    .size(side)
                    .artworkLayer({ artScale }) { shadowDp }
                    .let { m ->
                        if (onArtworkClick != null) m.clickable(onClick = onArtworkClick) else m
                    }
            ) {
                artworkContent(track, 14.dp, false, Modifier.fillMaxSize().aspectRatio(1f))
            }
        }

        Spacer(Modifier.height(if (compactHeight) 8.dp else 14.dp))

        NowPlayingMetadataRow(
            track = track,
            isFavorite = isFavorite,
            palette = palette,
            canFavorite = canFavorite,
            canMore = canMore,
            reduceMotion = reduceMotion,
            onToggleFavorite = onToggleFavorite,
            onMoreClick = onMoreClick,
            onArtistClick = onArtistClick,
            modifier = Modifier.padding(bottom = if (compactHeight) 8.dp else 12.dp)
        )
    }
}

private val ArtworkShape = RoundedCornerShape(14.dp)

private fun Modifier.artworkLayer(scale: () -> Float, elevation: () -> Dp) = graphicsLayer {
    scaleX = scale()
    scaleY = scaleX
    shadowElevation = elevation().toPx()
    shape = ArtworkShape
    ambientShadowColor = Color.Black.copy(alpha = 0.48f)
    spotShadowColor = Color.Black.copy(alpha = 0.56f)
    clip = true
}

@Composable
private fun ImmersiveArtworkBackdrop(
    track: Track,
    onClick: (() -> Unit)?,
    artworkContent: @Composable (Track, Dp, Boolean, Modifier) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val coverHeight = maxHeight * 0.68f
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(coverHeight)
                // Offscreen alpha mask dissolves art cleanly into live animated background orbs with zero seam
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithCache {
                    val mask = Brush.verticalGradient(
                        0.0f to Color.Black,
                        0.50f to Color.Black,
                        0.78f to Color.Black.copy(alpha = 0.42f),
                        1.0f to Color.Transparent
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(mask, blendMode = BlendMode.DstIn)
                    }
                }
                .let { m ->
                    if (onClick != null) m.clickable(onClick = onClick) else m
                }
        ) {
            artworkContent(track, 0.dp, true, Modifier.fillMaxSize())

            // Gentle top vignette so status bar / grab handle stay legible
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.34f),
                            1.0f to Color.Transparent
                        )
                    )
            )

            // Soft legibility scrim behind the metadata transition band for bright covers
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(coverHeight * 0.48f)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.55f to Color.Black.copy(alpha = 0.28f),
                            1.0f to Color.Black.copy(alpha = 0.36f)
                        )
                    )
            )
        }
    }
}

@Composable
private fun NowPlayingMetadataRow(
    track: Track,
    isFavorite: Boolean,
    palette: PlayerThemePalette,
    canFavorite: Boolean,
    canMore: Boolean,
    reduceMotion: Boolean,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    onArtistClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        TrackTransition(track, reduceMotion,
            Modifier.weight(1f).padding(end = 6.dp)) { item ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    color = palette.onBackground,
                    style = MochiTheme.textStyles.titleLarge.copy(
                        fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.artist,
                    color = palette.onBackgroundMuted,
                    style = MochiTheme.textStyles.body.copy(
                        fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (onArtistClick != null) Modifier.clickable(onClick = onArtistClick) else Modifier
                )
            }
        }

        if (canFavorite) {
            FavoriteStarButton(
                isFavorite = isFavorite,
                onClick = onToggleFavorite,
                color = palette.onBackground,
                size = 24.dp,
                reduceMotion = reduceMotion
            )
        }
        if (canMore) {
            MochiIconButton(
                onClick = onMoreClick,
                size = 40.dp,
                style = MochiButtonStyle.Text,
                modifier = Modifier.semantics { contentDescription = text(Res.string.player_more_actions) }
            ) {
                MoreDotsIcon(color = palette.onBackground, size = 22.dp)
            }
        }
    }
}
