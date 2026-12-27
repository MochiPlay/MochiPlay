package dev.mochiplay.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.Track
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

/** Floating desktop controls use the same transport, progress, volume and quality badges as Now Playing. */
@Composable
fun DesktopPlayerBar(
    track: Track?,
    playing: Boolean,
    positionMs: State<Long>,
    durationMs: Long,
    volume: State<Float>,
    streamFormat: AudioFormat?,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onExpand: () -> Unit,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onOutputClick: () -> Unit,
    onQualityClick: () -> Unit,
    modifier: Modifier = Modifier,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    shuffleEnabled: Boolean = false,
    repeatMode: RepeatMode = RepeatMode.OFF,
    onShuffleToggle: (() -> Unit)? = null,
    onRepeatCycle: (() -> Unit)? = null,
    lyricsOpen: Boolean = false,
    queueOpen: Boolean = false,
    canLyrics: Boolean = true,
    canQueue: Boolean = true,
    canOutput: Boolean = true,
    canSeek: Boolean = true,
    canVolume: Boolean = true,
    buffering: Boolean = false,
    routeLabel: String? = null,
    darkTheme: Boolean = MochiTheme.colorScheme.isDark,
    highContrast: Boolean = false,
    reduceMotion: Boolean = false,
    surfaceModifier: Modifier = Modifier,
    artworkContent: @Composable (Track, Dp, Modifier) -> Unit = { t, r, m -> DefaultArtworkPlaceholder(t, r, m) }
) {
    val isLive = track?.live == true

    var previewMs by remember(track?.ref) { mutableStateOf<Long?>(null) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        val barHeight = 78.dp
        PlayerBarSurface(
            modifier = Modifier.widthIn(max = 1180.dp).fillMaxWidth().height(barHeight).then(surfaceModifier),
            darkTheme = darkTheme,
            highContrast = highContrast,
            cornerRadius = 24.dp
        ) { colors ->
            val primaryColor = colors.primary
            val mutedColor = colors.secondary
            val accentBlue = colors.accent

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    // This bar floats above interactive rows. Keep taps on blank space on the bar.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(horizontal = 12.dp)
            ) {
                val sectionGap = when {
                    maxWidth >= 720.dp -> 16.dp
                    maxWidth >= 480.dp -> 10.dp
                    else -> 6.dp
                }
                val contentWidth = (maxWidth - sectionGap * 2).coerceAtLeast(0.dp)
                val sideButtonSize = if (maxWidth >= 520.dp) 32.dp else 28.dp
                val transportButtonSize = if (maxWidth >= 480.dp) 32.dp else 28.dp
                val transportGap = if (maxWidth >= 720.dp) 8.dp else 4.dp
                val showSecondaryTransport = maxWidth >= 680.dp && (onShuffleToggle != null || onRepeatCycle != null)
                val showMoreInline = maxWidth >= 900.dp
                val showFavorite = maxWidth >= 560.dp
                val showExpandButton = maxWidth >= 520.dp
                val coverSize = when {
                    maxWidth >= 640.dp -> 48.dp
                    maxWidth >= 420.dp -> 42.dp
                    else -> 36.dp
                }
                val coverRadius = if (coverSize >= 48.dp) 12.dp else 10.dp

                // Equal left/right widths keep transport and progress strictly centered at bar width / 2.
                val transportCount = if (showSecondaryTransport) 5 else 3
                val minCenterWidth = transportButtonSize * transportCount + transportGap * (transportCount - 1)
                val minRightButtons = if (showExpandButton) 4 else 3
                val minSideForVolume = sideButtonSize * minRightButtons + 6.dp + 120.dp
                val minSideWithoutVolume = sideButtonSize * minRightButtons
                val maxSafeSide = ((contentWidth - minCenterWidth) / 2f).coerceAtLeast(0.dp)
                val showVolume = canVolume && maxWidth >= 820.dp && maxSafeSide >= minSideForVolume
                val desiredSide = maxOf(
                    contentWidth * 0.28f,
                    if (showVolume) minSideForVolume else minSideWithoutVolume
                )
                val sideWidth = minOf(desiredSide, maxSafeSide).coerceAtMost(308.dp)
                val centerWidth = (contentWidth - sideWidth * 2).coerceAtLeast(0.dp)
                val volumeWidth = (sideWidth - sideButtonSize * minRightButtons - 6.dp).coerceIn(112.dp, 148.dp)
                val showQuality = centerWidth >= 160.dp && streamFormat != null

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(barHeight),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(sectionGap)
                ) {
                    // Left: Track info & cover (12dp radius + 12dp inset = 24dp concentric outer radius)
                    Row(
                        modifier = Modifier.width(sideWidth),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (showExpandButton) 8.dp else 6.dp)
                    ) {
                        if (track != null) {
                            TrackTransition(track, reduceMotion, Modifier.weight(1f)
                                .clickable(role = Role.Button, onClick = onExpand)
                                .semantics { contentDescription = text(Res.string.player_expand) }) { item ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(if (showExpandButton) 8.dp else 6.dp)) {
                                    artworkContent(item, coverRadius, Modifier.size(coverSize).clip(RoundedCornerShape(coverRadius)))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = item.title,
                                            color = primaryColor,
                                            style = MochiTheme.textStyles.subhead.copy(
                                                fontSize = 13.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = item.artist,
                                            color = mutedColor,
                                            style = MochiTheme.textStyles.footnote.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (showFavorite && onToggleFavorite != null) {
                                FavoriteStarButton(
                                    isFavorite = isFavorite,
                                    onClick = onToggleFavorite,
                                    color = if (isFavorite) accentBlue else mutedColor,
                                    size = 18.dp,
                                    buttonSize = sideButtonSize,
                                    reduceMotion = reduceMotion
                                )
                            }
                            if (showMoreInline && onMoreClick != null) {
                                DesktopBarIconButton(
                                    size = sideButtonSize,
                                    contentDescription = text(Res.string.player_more_actions),
                                    onClick = onMoreClick
                                ) {
                                    MoreDotsIcon(color = mutedColor, size = 18.dp)
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(coverSize)
                                    .clip(RoundedCornerShape(coverRadius))
                                    .background(colors.track),
                                contentAlignment = Alignment.Center
                            ) {
                                MusicNotePlaceholderIcon(color = mutedColor.copy(alpha = 0.6f), size = 22.dp)
                            }
                            Text(
                                text = text(Res.string.player_not_playing),
                                color = mutedColor,
                                style = MochiTheme.textStyles.footnote,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Center: Transport buttons + full-width progress bar + separate centered metadata row
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically)
                    ) {
                        Row(
                            modifier = Modifier.height(transportButtonSize),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(transportGap)
                        ) {
                            if (showSecondaryTransport && onShuffleToggle != null) {
                                DesktopBarIconButton(
                                    size = transportButtonSize,
                                    active = shuffleEnabled,
                                    accentColor = accentBlue,
                                    contentDescription = if (shuffleEnabled) text(Res.string.player_shuffle_off) else text(Res.string.player_shuffle_on),
                                    onClick = onShuffleToggle
                                ) {
                                    ShuffleIcon(
                                        color = if (shuffleEnabled) accentBlue else mutedColor,
                                        size = 16.dp
                                    )
                                }
                            } else if (showSecondaryTransport) Spacer(Modifier.width(transportButtonSize))
                            DesktopBarIconButton(
                                size = transportButtonSize,
                                enabled = track != null && !isLive,
                                contentDescription = text(Res.string.player_previous),
                                onClick = onPrevious
                            ) {
                                PreviousSolidIcon(
                                    color = primaryColor.copy(alpha = if (track != null && !isLive) 1f else 0.30f),
                                    size = 19.dp
                                )
                            }
                            DesktopBarIconButton(
                                size = transportButtonSize,
                                enabled = track != null,
                                contentDescription = if (playing) text(Res.string.player_pause) else text(Res.string.player_play),
                                onClick = onPlayPause
                            ) {
                                if (playing) {
                                    PauseSolidIcon(
                                        color = primaryColor.copy(alpha = if (track != null) 1f else 0.30f),
                                        size = 22.dp
                                    )
                                } else {
                                    PlaySolidIcon(
                                        color = primaryColor.copy(alpha = if (track != null) 1f else 0.30f),
                                        size = 22.dp
                                    )
                                }
                            }
                            DesktopBarIconButton(
                                size = transportButtonSize,
                                enabled = track != null && !isLive,
                                contentDescription = text(Res.string.player_next),
                                onClick = onNext
                            ) {
                                NextSolidIcon(
                                    color = primaryColor.copy(alpha = if (track != null && !isLive) 1f else 0.30f),
                                    size = 19.dp
                                )
                            }
                            if (showSecondaryTransport && onRepeatCycle != null) {
                                val repOn = repeatMode != RepeatMode.OFF
                                DesktopBarIconButton(
                                    size = transportButtonSize,
                                    active = repOn,
                                    accentColor = accentBlue,
                                    contentDescription = when (repeatMode) {
                                        RepeatMode.OFF -> text(Res.string.player_repeat_all)
                                        RepeatMode.ALL -> text(Res.string.player_repeat_one)
                                        RepeatMode.ONE -> text(Res.string.player_repeat_off)
                                    },
                                    onClick = onRepeatCycle
                                ) {
                                    RepeatIcon(
                                        color = if (repOn) accentBlue else mutedColor,
                                        single = repeatMode == RepeatMode.ONE,
                                        size = 16.dp
                                    )
                                }
                            } else if (showSecondaryTransport) Spacer(Modifier.width(transportButtonSize))
                        }

                        PlayerProgressSlider(
                            positionMs = positionMs,
                            durationMs = durationMs,
                            onSeek = onSeek,
                            enabled = track != null && canSeek,
                            isLive = isLive,
                            buffering = buffering,
                            reduceMotion = reduceMotion,
                            trackColor = colors.track,
                            activeColor = primaryColor,
                            restingHeight = 4.dp,
                            activeHeight = 6.5.dp,
                            onPreviewChange = { previewMs = it },
                            modifier = Modifier.fillMaxWidth().height(16.dp)
                        )

                        val timeStyle = TextStyle(
                            fontSize = 11.sp,
                            fontFeatureSettings = "tnum",
                            color = mutedColor
                        )
                        PlayerTimeMetadataRow(
                            minHeight = 24.dp,
                            centerGap = 8.dp,
                            modifier = Modifier.height(24.dp),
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
                                    text = if (isLive || track == null) "" else playerTimestamp(positionMs, { previewMs }, durationMs),
                                    style = timeStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            center = {
                                if (showQuality) {
                                    PlayerInlineQualityBadge(
                                        format = streamFormat,
                                        contentColor = mutedColor,
                                        onClick = onQualityClick
                                    )
                                }
                            }
                        )
                    }

                    // Right: Lyrics, Queue, Output, Volume, Expand
                    Row(
                        modifier = Modifier.width(sideWidth),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End
                    ) {
                        DesktopBarIconButton(
                            size = sideButtonSize,
                            active = lyricsOpen,
                            enabled = canLyrics && track != null,
                            accentColor = accentBlue,
                            contentDescription = if (lyricsOpen) text(Res.string.player_lyrics_panel_hide) else text(Res.string.player_lyrics_panel_show),
                            onClick = onToggleLyrics
                        ) {
                            LyricsBubbleIcon(
                                filled = false,
                                color = when {
                                    !canLyrics || track == null -> mutedColor.copy(alpha = 0.35f)
                                    lyricsOpen -> accentBlue
                                    else -> mutedColor
                                },
                                size = 19.dp
                            )
                        }

                        DesktopBarIconButton(
                            size = sideButtonSize,
                            active = queueOpen,
                            enabled = canQueue,
                            accentColor = accentBlue,
                            contentDescription = if (queueOpen) text(Res.string.player_queue_panel_hide) else text(Res.string.player_queue_panel_show),
                            onClick = onToggleQueue
                        ) {
                            QueueIcon(
                                color = when {
                                    !canQueue -> mutedColor.copy(alpha = 0.35f)
                                    queueOpen -> accentBlue
                                    else -> mutedColor
                                },
                                size = 19.dp
                            )
                        }

                        DesktopBarIconButton(
                            size = sideButtonSize,
                            enabled = canOutput,
                            contentDescription = if (!routeLabel.isNullOrBlank()) text(Res.string.player_output_named, routeLabel) else text(Res.string.player_output_short),
                            onClick = onOutputClick
                        ) {
                            OutputRouteIcon(
                                color = if (canOutput) mutedColor else mutedColor.copy(alpha = 0.35f),
                                size = 19.dp
                            )
                        }

                        if (showVolume) {
                            Spacer(Modifier.width(6.dp))
                            PlayerVolumeSlider(
                                volume = volume,
                                onVolumeChange = onVolumeChange,
                                iconColor = mutedColor,
                                trackColor = colors.track,
                                activeColor = primaryColor,
                                reduceMotion = reduceMotion,
                                restingHeight = 4.dp,
                                activeHeight = 6.5.dp,
                                iconButtonSize = 22.dp,
                                itemSpacing = 6.dp,
                                preferCompactBar = true,
                                modifier = Modifier.width(volumeWidth)
                            )
                        }

                        if (showExpandButton) {
                            DesktopBarIconButton(
                                size = sideButtonSize,
                                enabled = track != null,
                                contentDescription = text(Res.string.player_fullscreen),
                                onClick = onExpand
                            ) {
                                ExpandIcon(
                                    color = if (track != null) mutedColor else mutedColor.copy(alpha = 0.35f),
                                    size = 18.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopBarIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    enabled: Boolean = true,
    active: Boolean = false,
    accentColor: Color = Color.White,
    content: @Composable () -> Unit
) {
    val bg = if (active) accentColor.copy(alpha = 0.14f) else Color.Transparent
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                role = Role.Button
                selected = active
                this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}
