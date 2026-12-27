package dev.mochiplay.app.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.Track
import ui.feice.mochi.anim.LocalMochiReduceMotion
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiProgressBar
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.roundToLong

/** Tabular-friendly mm:ss or h:mm:ss formatter for player timestamps. */
fun formatTimeMs(ms: Long): String = formatSeconds(ms.coerceAtLeast(0L) / 1000L)

private fun formatSeconds(totalSec: Long): String {
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    val ss = if (s < 10) "0$s" else "$s"
    return if (h > 0L) {
        val mm = if (m < 10) "0$m" else "$m"
        "$h:$mm:$ss"
    } else {
        "$m:$ss"
    }
}

/** Negative remaining timestamp matching Apple Music (e.g. "-2:06"). */
fun formatRemainingTimeMs(positionMs: Long, durationMs: Long): String {
    val rem = (durationMs - positionMs).coerceAtLeast(0L)
    return "-${formatTimeMs(rem)}"
}

/** Elapsed and remaining seconds can cross their boundaries on different ticks. */
@Composable
internal fun playerTimestamp(positionMs: State<Long>, preview: () -> Long?, durationMs: Long? = null): String {
    val seconds by remember(positionMs, preview, durationMs) {
        derivedStateOf {
            val position = preview() ?: positionMs.value
            val time = if (durationMs == null) position else durationMs - position
            time.coerceAtLeast(0L) / 1000L
        }
    }
    return if (durationMs == null) formatSeconds(seconds) else "-${formatSeconds(seconds)}"
}

/** Fallback placeholder cover when caller has no image or art failed to load. */
@Composable
fun DefaultArtworkPlaceholder(
    track: Track,
    radius: Dp,
    modifier: Modifier = Modifier
) {
    val palette = remember(track.id) { extractPlayerPalette(seedKey = track.id) }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .background(
                Brush.linearGradient(
                    colors = listOf(palette.orbA, palette.midColor, palette.bottomColor)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        MusicNotePlaceholderIcon(color = Color.White.copy(alpha = 0.42f), size = 34.dp)
    }
}

/** Top drag indicator pill shared by Now Playing, Lyrics, and Queue sheets. */
@Composable
fun PlayerGrabHandle(
    modifier: Modifier = Modifier,
    color: Color = Color.White.copy(alpha = 0.36f)
) {
    Box(
        modifier = modifier
            .size(width = 38.dp, height = 4.5.dp)
            .clip(RoundedCornerShape(50))
            .background(color)
    )
}

/** Keep absolute seeking and a separate timestamp preview; commit to the player only on release. */
@Composable
fun PlayerProgressSlider(
    positionMs: State<Long>,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLive: Boolean = false,
    buffering: Boolean = false,
    reduceMotion: Boolean = false,
    trackColor: Color = Color.White.copy(alpha = 0.22f),
    activeColor: Color = Color.White.copy(alpha = 0.88f),
    restingHeight: Dp = 6.5.dp,
    activeHeight: Dp = 11.dp,
    onPreviewChange: ((Long?) -> Unit)? = null
) {
    val duration = durationMs.coerceAtLeast(0L)
    fun position(fraction: Float) = (fraction.toDouble() * duration).roundToLong()
    PlayerScrubBar(
        value = {
            when {
                isLive -> 1f
                duration > 0L -> (positionMs.value.toFloat() / duration).coerceIn(0f, 1f)
                else -> 0f
            }
        },
        label = if (isLive) text(Res.string.player_live_no_seek) else text(Res.string.player_progress),
        enabled = enabled && !isLive && duration > 0L,
        buffering = buffering && !isLive,
        reduceMotion = reduceMotion,
        trackColor = trackColor,
        activeColor = activeColor,
        restingHeight = restingHeight,
        activeHeight = activeHeight,
        onValueChange = { onSeek(position(it)) },
        onPreview = { fraction -> onPreviewChange?.invoke(fraction?.let(::position)) },
        modifier = modifier,
        gestureKey = duration
    )
}

/** The timeline and volume share the same thumb-less Mochi track. */
@Composable
private fun PlayerScrubBar(
    value: () -> Float,
    label: String,
    enabled: Boolean,
    reduceMotion: Boolean,
    trackColor: Color,
    activeColor: Color,
    restingHeight: Dp,
    activeHeight: Dp,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    buffering: Boolean = false,
    gestureKey: Any? = null,
    onPreview: ((Float?) -> Unit)? = null
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var preview by remember { mutableStateOf<Float?>(null) }
    val dragging by remember { derivedStateOf { preview != null } }
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnPreview by rememberUpdatedState(onPreview)
    val barHeight by animateDpAsState(
        targetValue = if (dragging) activeHeight else restingHeight,
        animationSpec = if (reduceMotion) tween(0) else spring(stiffness = Spring.StiffnessMediumLow)
    )
    val shimmer = if (buffering && !reduceMotion) {
        rememberInfiniteTransition().animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart)
        )
    } else null

    Box(
        modifier = modifier.fillMaxWidth().height(28.dp)
            .clearAndSetSemantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(preview ?: value(), 0f..1f)
                if (!enabled) disabled() else setProgress { target ->
                    latestOnChange(target.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(enabled, isRtl, gestureKey) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun update(x: Float): Float {
                        val fraction = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val next = if (isRtl) 1f - fraction else fraction
                        preview = next
                        // With a preview (seeking), defer committing; volume changes are live.
                        val showPreview = latestOnPreview
                        if (showPreview != null) showPreview(next) else latestOnChange(next)
                        return next
                    }
                    try {
                        var current = update(down.position.x)
                        val completed = drag(down.id) { change ->
                            change.consume()
                            current = update(change.position.x)
                        }
                        if (completed && latestOnPreview != null) latestOnChange(current)
                    } finally {
                        preview = null
                        latestOnPreview?.invoke(null)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // The fill must track the finger exactly; animate the track height separately.
        CompositionLocalProvider(LocalMochiReduceMotion provides true) {
            MochiProgressBar(
                progress = preview ?: value(),
                height = barHeight,
                color = if (dragging) activeColor.copy(alpha = 1f) else activeColor,
                trackColor = if (shimmer == null) trackColor else Color.Transparent,
                modifier = if (shimmer == null) Modifier else Modifier.clip(RoundedCornerShape(50)).drawWithCache {
                    val brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.22f), Color.Transparent),
                        startX = -size.width * 0.25f,
                        endX = size.width * 0.25f
                    )
                    onDrawBehind {
                        val center = shimmer.value * size.width
                        drawRect(trackColor)
                        translate(left = center) { drawRect(brush, topLeft = Offset(-center, 0f), size = size) }
                    }
                }
            )
        }
    }
}

/**
 * 3-slot metadata line that anchors start/end timestamps independently and keeps the center badge
 * mathematically centered at width / 2 with symmetric clearance on both sides so variable time
 * strings or badge lengths never shift the slider or each other.
 */
@Composable
internal fun PlayerTimeMetadataRow(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    center: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    minHeight: Dp = 28.dp,
    centerGap: Dp = 8.dp,
    minCenterWidth: Dp = 48.dp
) {
    Layout(
        contents = listOf(leading, trailing, center),
        modifier = modifier.fillMaxWidth().heightIn(min = minHeight)
    ) { (leadingMeasurables, trailingMeasurables, centerMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val leftPlaceable = leadingMeasurables.firstOrNull()?.measure(loose)
        val rightPlaceable = trailingMeasurables.firstOrNull()?.measure(loose)
        val sideReserved = maxOf(leftPlaceable?.width ?: 0, rightPlaceable?.width ?: 0)
        val gapPx = centerGap.roundToPx()
        val availableCenter = (constraints.maxWidth - (sideReserved + gapPx) * 2).coerceAtLeast(0)
        val centerPlaceable = if (availableCenter >= minCenterWidth.roundToPx()) {
            centerMeasurables.firstOrNull()?.measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = availableCenter,
                    minHeight = 0,
                    maxHeight = constraints.maxHeight
                )
            )
        } else null

        val layoutW = constraints.maxWidth
        val contentH = maxOf(
            leftPlaceable?.height ?: 0,
            rightPlaceable?.height ?: 0,
            centerPlaceable?.height ?: 0
        )
        val layoutH = contentH.coerceIn(constraints.minHeight, constraints.maxHeight)

        layout(layoutW, layoutH) {
            leftPlaceable?.placeRelative(0, (layoutH - leftPlaceable.height) / 2)
            rightPlaceable?.placeRelative(layoutW - rightPlaceable.width, (layoutH - rightPlaceable.height) / 2)
            centerPlaceable?.placeRelative(
                (layoutW - centerPlaceable.width) / 2,
                (layoutH - centerPlaceable.height) / 2
            )
        }
    }
}

/** Progress slider paired with Apple Music's centered 3-slot metadata line (elapsed / actual quality or mode / -remaining). */
@Composable
fun PlayerProgressSection(
    positionMs: State<Long>,
    durationMs: Long,
    format: AudioFormat?,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLive: Boolean = false,
    buffering: Boolean = false,
    reduceMotion: Boolean = false,
    modeHint: String? = null,
    palette: PlayerThemePalette,
    onQualityClick: (() -> Unit)? = null,
    resetKey: Any? = null,
    compact: Boolean = false
) {
    var previewMs by remember(resetKey) { mutableStateOf<Long?>(null) }
    val timeStyle = TextStyle(
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
        color = palette.onBackgroundSubtle
    )

    Column(modifier = modifier.fillMaxWidth()) {
        PlayerProgressSlider(
            positionMs = positionMs,
            durationMs = durationMs,
            onSeek = onSeek,
            enabled = enabled,
            isLive = isLive,
            buffering = buffering,
            reduceMotion = reduceMotion,
            trackColor = palette.controlTrack,
            activeColor = palette.controlActive,
            restingHeight = if (compact) 5.5.dp else 6.5.dp,
            activeHeight = if (compact) 9.5.dp else 11.dp,
            onPreviewChange = { previewMs = it },
            modifier = if (compact) Modifier.height(22.dp) else Modifier
        )
        PlayerTimeMetadataRow(
            minHeight = if (compact) 28.dp else 32.dp,
            modifier = Modifier.height(if (compact) 28.dp else 32.dp),
            leading = {
                Text(
                    text = if (isLive) text(Res.string.player_live) else playerTimestamp(positionMs, { previewMs }),
                    style = timeStyle,
                    maxLines = 1,
                    softWrap = false
                )
            },
            trailing = {
                Text(
                    text = if (isLive) "" else playerTimestamp(positionMs, { previewMs }, durationMs),
                    style = timeStyle,
                    maxLines = 1,
                    softWrap = false
                )
            },
            center = {
                if (format != null && (modeHint.isNullOrBlank() || resolveInlinePlayerBadge(format) != null)) {
                    PlayerInlineQualityBadge(
                        format = format,
                        contentColor = palette.onBackgroundSubtle.copy(alpha = 0.80f),
                        onClick = onQualityClick
                    )
                } else if (!modeHint.isNullOrBlank()) {
                    Text(
                        text = modeHint,
                        color = palette.onBackgroundSubtle.copy(alpha = 0.84f),
                        style = MochiTheme.textStyles.footnote.copy(
                            fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        )
    }
}

/**
 * Big solid white 3-button transport row with Apple Music spring press feedback.
 */
@Composable
fun PlayerTransportControls(
    playing: Boolean,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    canPlayPause: Boolean = true,
    canPrevious: Boolean = true,
    canNext: Boolean = true,
    iconColor: Color = Color.White,
    reduceMotion: Boolean = false,
    compact: Boolean = false
) {
    val skipHit = if (compact) 52.dp else 64.dp
    val skipIcon = if (compact) 28.dp else 34.dp
    val playHit = if (compact) 62.dp else 76.dp
    val playIcon = if (compact) 36.dp else 46.dp
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        SpringTransportButton(
            onClick = onPrevious,
            enabled = canPrevious,
            contentDescription = if (canPrevious) text(Res.string.player_previous) else text(Res.string.player_cannot_previous),
            hitSize = skipHit,
            reduceMotion = reduceMotion
        ) {
            PreviousSolidIcon(
                color = iconColor.copy(alpha = if (canPrevious) 1f else 0.34f),
                size = skipIcon
            )
        }

        SpringTransportButton(
            onClick = onPlayPause,
            enabled = canPlayPause,
            contentDescription = if (playing) text(Res.string.player_pause) else text(Res.string.player_play),
            hitSize = playHit,
            reduceMotion = reduceMotion
        ) {
            if (playing) {
                PauseSolidIcon(
                    color = iconColor.copy(alpha = if (canPlayPause) 1f else 0.34f),
                    size = playIcon
                )
            } else {
                PlaySolidIcon(
                    color = iconColor.copy(alpha = if (canPlayPause) 1f else 0.34f),
                    size = playIcon
                )
            }
        }

        SpringTransportButton(
            onClick = onNext,
            enabled = canNext,
            contentDescription = if (canNext) text(Res.string.player_next) else text(Res.string.player_cannot_next),
            hitSize = skipHit,
            reduceMotion = reduceMotion
        ) {
            NextSolidIcon(
                color = iconColor.copy(alpha = if (canNext) 1f else 0.34f),
                size = skipIcon
            )
        }
    }
}

@Composable
private fun SpringTransportButton(
    onClick: () -> Unit,
    enabled: Boolean,
    contentDescription: String,
    hitSize: Dp,
    reduceMotion: Boolean,
    content: @Composable () -> Unit
) {
    MochiIconButton(
        onClick = onClick,
        enabled = enabled,
        size = hitSize,
        style = MochiButtonStyle.Text,
        colors = MochiButtonDefaults.colors(MochiButtonStyle.Text).copy(
            pressedContainer = Color.White.copy(alpha = 0.14f)
        ),
        behavior = MochiButtonDefaults.behavior(
            pressScale = if (reduceMotion) 1f else 0.85f,
            follow = 0.dp,
            yieldToScroll = true
        ),
        modifier = Modifier.semantics { this.contentDescription = contentDescription },
        content = content
    )
}

/** Live volume with mute and step-up shortcuts. */
@Composable
fun PlayerVolumeSlider(
    volume: State<Float>,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconColor: Color = Color.White.copy(alpha = 0.56f),
    trackColor: Color = Color.White.copy(alpha = 0.22f),
    activeColor: Color = Color.White.copy(alpha = 0.86f),
    reduceMotion: Boolean = false,
    restingHeight: Dp = 6.dp,
    activeHeight: Dp = 10.dp,
    iconButtonSize: Dp = 28.dp,
    itemSpacing: Dp = 10.dp,
    preferCompactBar: Boolean = false,
    compact: Boolean = false
) {
    val label = text(Res.string.player_volume)
    val effectiveIconColor = if (enabled) iconColor else iconColor.copy(alpha = 0.35f)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(itemSpacing)
    ) {
        MochiIconButton(
            onClick = { onVolumeChange(0f) },
            enabled = enabled,
            size = iconButtonSize,
            style = MochiButtonStyle.Text,
            modifier = Modifier.semantics { contentDescription = text(Res.string.player_mute) }
        ) {
            SpeakerLowIcon(color = effectiveIconColor, size = if (preferCompactBar) 14.dp else 17.dp)
        }
        PlayerScrubBar(
            value = { volume.value.coerceIn(0f, 1f) },
            label = label,
            enabled = enabled,
            reduceMotion = reduceMotion,
            trackColor = trackColor,
            activeColor = activeColor,
            restingHeight = restingHeight,
            activeHeight = activeHeight,
            onValueChange = onVolumeChange,
            modifier = Modifier.weight(1f).height(if (preferCompactBar || compact) 24.dp else 36.dp)
        )
        MochiIconButton(
            onClick = { onVolumeChange((volume.value.coerceIn(0f, 1f) + 0.15f).coerceAtMost(1f)) },
            enabled = enabled,
            size = iconButtonSize,
            style = MochiButtonStyle.Text,
            modifier = Modifier.semantics { contentDescription = text(Res.string.player_volume_up) }
        ) {
            SpeakerHighIcon(color = effectiveIconColor, size = if (preferCompactBar) 16.dp else 19.dp)
        }
    }
}

/**
 * Bottom 3-button utility toolbar (Lyrics / Output Route / Queue) matching iOS 27.3.1.
 * Active Lyrics or Queue toggles sit inside a bright frosted circular pill.
 * Device route labels are never displayed as visible text; they stay in accessibility semantics
 * and inside the output/quality detail sheets.
 */
@Composable
fun PlayerBottomToolbar(
    activeMode: NowPlayingMode,
    palette: PlayerThemePalette,
    onLyricsClick: () -> Unit,
    onOutputClick: () -> Unit,
    onQueueClick: () -> Unit,
    modifier: Modifier = Modifier,
    lyricsSelected: Boolean = activeMode == NowPlayingMode.LYRICS,
    lyricsUnavailable: Boolean = false,
    canLyrics: Boolean = true,
    canOutput: Boolean = true,
    canQueue: Boolean = true,
    showQueueRepeatBadge: Boolean = false,
    routeLabel: String? = null,
    compact: Boolean = false
) {
    val buttonSize = if (compact) 40.dp else 44.dp
    val sideIconSize = if (compact) 21.dp else 24.dp
    val outputIconSize = if (compact) 21.dp else 24.dp
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Selected + unavailable: keep selected pill in dimmed disabled visual state, yet still
        // clickable so tapping again cancels the remembered Lyrics preference.
        val lyricsDimmedSelected = lyricsSelected && lyricsUnavailable
        val lyricsButtonEnabled = canLyrics || lyricsSelected
        ToolbarToggleCircle(
            active = lyricsSelected,
            enabled = lyricsButtonEnabled,
            dimmed = lyricsDimmedSelected,
            size = buttonSize,
            palette = palette,
            contentDescription = when {
                lyricsDimmedSelected -> text(Res.string.player_lyrics_none_track)
                !canLyrics -> text(Res.string.player_lyrics_none_track)
                lyricsSelected -> text(Res.string.player_lyrics_hide)
                else -> text(Res.string.player_lyrics_show)
            },
            onClick = onLyricsClick
        ) {
            if (lyricsSelected) {
                LyricsActiveIcon(
                    bubbleColor = palette.pillSelectedContent.copy(alpha = if (lyricsDimmedSelected) 0.55f else 1f),
                    quoteColor = palette.pillSelectedSurface.copy(alpha = if (lyricsDimmedSelected) 0.55f else 1f),
                    size = sideIconSize
                )
            } else {
                LyricsBubbleIcon(
                    filled = false,
                    color = Color.White.copy(alpha = if (canLyrics) 0.78f else 0.30f),
                    size = sideIconSize
                )
            }
        }

        val outputDescription = when {
            !canOutput -> text(Res.string.player_output_unsupported)
            !routeLabel.isNullOrBlank() -> text(Res.string.player_output_named, routeLabel)
            else -> text(Res.string.player_output)
        }
        ToolbarToggleCircle(
            active = false,
            enabled = canOutput,
            size = buttonSize,
            palette = palette,
            contentDescription = outputDescription,
            onClick = onOutputClick
        ) {
            OutputRouteIcon(
                color = Color.White.copy(alpha = if (canOutput) 0.78f else 0.30f),
                size = outputIconSize
            )
        }

        val queueActive = activeMode == NowPlayingMode.QUEUE
        Box(contentAlignment = Alignment.Center) {
            ToolbarToggleCircle(
                active = queueActive,
                enabled = canQueue,
                size = buttonSize,
                palette = palette,
                contentDescription = if (!canQueue) text(Res.string.player_queue_unavailable) else if (queueActive) text(Res.string.player_queue_close) else text(Res.string.player_queue_open),
                onClick = onQueueClick
            ) {
                QueueIcon(
                    color = if (queueActive) palette.pillSelectedContent
                    else Color.White.copy(alpha = if (canQueue) 0.78f else 0.30f),
                    size = sideIconSize
                )
            }
            if (showQueueRepeatBadge && !queueActive && canQueue) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-1).dp, y = 2.dp)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.24f)),
                    contentAlignment = Alignment.Center
                ) {
                    RepeatBadgeDotIcon(color = Color.White, size = 10.dp)
                }
            }
        }
    }
}

@Composable
private fun ToolbarToggleCircle(
    active: Boolean,
    enabled: Boolean,
    size: Dp,
    palette: PlayerThemePalette,
    contentDescription: String,
    onClick: () -> Unit,
    dimmed: Boolean = false,
    content: @Composable () -> Unit
) {
    val container = when {
        active && dimmed -> palette.pillSelectedSurface.copy(alpha = palette.pillSelectedSurface.alpha * 0.45f)
        active -> palette.pillSelectedSurface
        else -> Color.Transparent
    }
    MochiIconButton(
        onClick = onClick,
        enabled = enabled,
        size = size,
        style = MochiButtonStyle.Text,
        colors = MochiButtonDefaults.colors(MochiButtonStyle.Text).copy(
            container = container
        ),
        modifier = Modifier.semantics {
            selected = active
            this.contentDescription = contentDescription
        },
        content = content
    )
}

/** Shared compact metadata header used by Lyrics and Queue views (matching lyrics.png / queue.png). */
@Composable
fun PlayerCompactHeader(
    track: Track,
    isFavorite: Boolean,
    palette: PlayerThemePalette,
    onArtworkClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    canFavorite: Boolean = true,
    canMore: Boolean = true,
    onArtistClick: (() -> Unit)? = null,
    artworkContent: @Composable (Track, Dp, Modifier) -> Unit = { t, r, m -> DefaultArtworkPlaceholder(t, r, m) }
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onArtworkClick)
                .semantics { contentDescription = text(Res.string.player_back_to_artwork) }
        ) {
            artworkContent(track, 8.dp, Modifier.size(48.dp))
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = track.title,
                color = palette.onBackground,
                style = MochiTheme.textStyles.body.copy(
                    fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                color = palette.onBackgroundMuted,
                style = MochiTheme.textStyles.subhead.copy(
                    fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (onArtistClick != null) {
                    Modifier.clickable(onClick = onArtistClick)
                } else Modifier
            )
        }

        if (canFavorite) {
            FavoriteStarButton(
                isFavorite = isFavorite,
                onClick = onToggleFavorite,
                color = palette.onBackground,
                size = 22.dp
            )
        }
        if (canMore) {
            MochiIconButton(
                onClick = onMoreClick,
                style = MochiButtonStyle.Text,
                size = 40.dp,
                modifier = Modifier.semantics { contentDescription = text(Res.string.player_more_actions) }
            ) {
                MoreDotsIcon(color = palette.onBackground, size = 20.dp)
            }
        }
    }
}

@Composable
fun FavoriteStarButton(
    isFavorite: Boolean,
    onClick: () -> Unit,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    buttonSize: Dp = 40.dp,
    reduceMotion: Boolean = false
) {
    val popScale = remember { androidx.compose.animation.core.Animatable(1f) }
    var initialized by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(isFavorite) {
        if (!initialized) {
            initialized = true
            return@LaunchedEffect
        }
        if (!reduceMotion && isFavorite) {
            popScale.snapTo(1.24f)
            popScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.48f, stiffness = Spring.StiffnessMedium)
            )
        } else {
            popScale.snapTo(1f)
        }
    }
    MochiIconButton(
        onClick = onClick,
        size = buttonSize,
        style = MochiButtonStyle.Text,
        modifier = modifier.graphicsLayer {
            scaleX = popScale.value
            scaleY = scaleX
        }.semantics {
            selected = isFavorite
            contentDescription = if (isFavorite) text(Res.string.player_unfavorite) else text(Res.string.player_favorite)
        }
    ) {
        StarIcon(filled = isFavorite, color = color, size = size)
    }
}
