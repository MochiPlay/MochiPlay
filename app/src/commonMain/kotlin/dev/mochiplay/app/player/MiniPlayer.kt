package dev.mochiplay.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.Track
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/** Compact floating player. Tap or swipe up to expand; swipe horizontally to skip tracks. */
@Composable
fun MiniPlayerBar(
    track: Track?,
    playing: Boolean,
    onExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
    canNext: Boolean = true,
    canPrevious: Boolean = true,
    darkTheme: Boolean = MochiTheme.colorScheme.isDark,
    highContrast: Boolean = false,
    reduceMotion: Boolean = false,
    progressFraction: (() -> Float)? = null,
    surfaceModifier: Modifier = Modifier,
    artworkContent: @Composable (Track, Dp, Modifier) -> Unit = { t, r, m -> DefaultArtworkPlaceholder(t, r, m) }
) {
    AnimatedVisibility(
        visible = track != null,
        enter = fadeIn(tween(if (reduceMotion) 100 else 180)),
        exit = fadeOut(tween(if (reduceMotion) 90 else 160)),
        modifier = modifier
    ) {
        val current = rememberForExit(track) ?: return@AnimatedVisibility
        val motion = LocalPlayerMotion.current
        val density = LocalDensity.current
        val skipThresholdPx = with(density) { 64.dp.toPx() }
        val expandThresholdPx = with(density) { 44.dp.toPx() }
        var dragX by remember { mutableFloatStateOf(0f) }
        var swiping by remember { mutableStateOf(false) }
        val returning by remember { derivedStateOf { !swiping && dragX != 0f } }
        LaunchedEffect(returning, reduceMotion) {
            if (returning) {
                if (reduceMotion) dragX = 0f
                else animate(dragX, 0f, animationSpec = tween(150)) { value, _ -> if (!swiping) dragX = value }
            }
        }

        val interactionSource = remember { MutableInteractionSource() }
        PlayerBarSurface(
            modifier = Modifier.fillMaxWidth().height(56.dp).then(surfaceModifier),
            darkTheme = darkTheme,
            highContrast = highContrast,
            interactionSource = if (reduceMotion) null else interactionSource
        ) { colors ->
            val indication = if (colors.glass && !reduceMotion) null else LocalIndication.current

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .pointerInput(current.ref, canNext, canPrevious, reduceMotion, motion) {
                        var vertical: Boolean? = null
                        var lift = 0f
                        fun release() {
                            if (vertical == true) motion?.endDrag()
                            vertical = null
                            swiping = false
                            lift = 0f
                        }
                        try {
                            detectDragGestures(
                                onDragEnd = {
                                    when {
                                        lift >= expandThresholdPx -> onExpand()
                                        dragX < -skipThresholdPx && canNext -> onNext()
                                        dragX > skipThresholdPx && canPrevious -> onPrevious()
                                    }
                                    release()
                                },
                                onDragCancel = { release() },
                                onDrag = { change, delta ->
                                    change.consume()
                                    if (vertical == null) {
                                        vertical = abs(delta.y) > abs(delta.x)
                                        swiping = true
                                        dragX = 0f
                                    }
                                    if (vertical == true) {
                                        lift = (lift - delta.y).coerceAtLeast(0f)
                                        if (motion != null && !reduceMotion && !motion.bar.isEmpty) {
                                            motion.beginDrag()
                                            motion.progress = (lift / motion.travel).coerceAtMost(1f)
                                        }
                                    } else {
                                        dragX = (dragX + delta.x).coerceIn(-skipThresholdPx * 1.4f, skipThresholdPx * 1.4f)
                                    }
                                }
                            )
                        } finally {
                            release()
                        }
                    }
                    .clickable(
                        interactionSource = interactionSource,
                        indication = indication,
                        role = Role.Button,
                        onClick = onExpand
                    )
                    .semantics {
                        role = Role.Button
                        contentDescription = text(Res.string.player_mini_a11y, current.title, current.artist)
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(start = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Sliding track info area responds smoothly to horizontal swipe / track switch
                    TrackTransition(current, reduceMotion, Modifier.weight(1f)
                        .offset { IntOffset(if (reduceMotion) 0 else (dragX * 0.3f).roundToInt(), 0) }) { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            ) {
                                artworkContent(item, 10.dp, Modifier.size(40.dp))
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = item.title,
                                    color = colors.primary,
                                    style = MochiTheme.textStyles.subhead.copy(
                                        fontSize = 14.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = item.artist,
                                    color = colors.secondary,
                                    style = MochiTheme.textStyles.footnote.copy(
                                        fontSize = 12.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Normal
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(2.dp))

                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onPlayPause)
                            .semantics {
                                role = Role.Button
                                contentDescription = if (playing) text(Res.string.player_pause) else text(Res.string.player_play)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (playing) PauseSolidIcon(color = colors.primary, size = 22.dp)
                        else PlaySolidIcon(color = colors.primary, size = 22.dp)
                    }

                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .clickable(enabled = canNext, role = Role.Button, onClick = onNext)
                            .semantics {
                                role = Role.Button
                                contentDescription = if (canNext) text(Res.string.player_next) else text(Res.string.player_cannot_skip)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        NextSolidIcon(
                            color = if (canNext) colors.primary else colors.primary.copy(alpha = 0.3f),
                            size = 22.dp
                        )
                    }
                }

                // Keep a fixed footprint: a clock tick only redraws the hairline, never the glass bar's layout.
                if (progressFraction != null) {
                    val color = colors.primary.copy(alpha = if (colors.glass) 0.34f else 0.28f)
                    Spacer(
                        Modifier.align(Alignment.BottomStart).padding(horizontal = 24.dp).fillMaxWidth().height(1.5.dp)
                            .drawBehind {
                                val width = size.width * progressFraction().coerceIn(0f, 1f)
                                if (width > 0f) {
                                    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                                    drawRoundRect(color, Offset(left, 0f), Size(width, size.height), CornerRadius(size.height / 2f))
                                }
                            }
                    )
                }
            }
        }
    }
}
