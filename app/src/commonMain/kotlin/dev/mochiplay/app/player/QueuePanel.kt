package dev.mochiplay.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.Track
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

enum class RepeatMode { OFF, ALL, ONE }

/** Unique entry in the playback queue so duplicate songs keep stable keys and drag identity. */
@Immutable
data class QueueItem(
    val uid: String,
    val track: Track,
    val isAutoplay: Boolean = false,
    val queueIndex: Int? = null
)

/** Capability-gated mode flags derived from the active Provider & current track. */
@Immutable
data class QueueCapabilities(
    val canShuffle: Boolean = true,
    val canRepeat: Boolean = true,
    val canAutoplay: Boolean = false,
    val canCrossfade: Boolean = false,
    val canReorder: Boolean = true,
    val canRemove: Boolean = true,
    val canClear: Boolean = true,
    val canAddToQueue: Boolean = false,
    val hasHistory: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val autoplayEnabled: Boolean = false,
    val crossfadeEnabled: Boolean = false,
    val crossfadeLabel: String? = null
)

private val queueRowInset = 8.dp
private val queueRowHeight = 58.dp
/**
 * Queue panel faithfully matching iOS 27.3.1 Apple Music (queue.png):
 * - Capability-filtered mode pill bar (Shuffle / Repeat / Autoplay / Transition)
 * - Collapsible listening history above the active queue
 * - Manual queue with drag-to-reorder handles and remove actions
 * - Optional "+ 将歌曲添加到队列" row
 * - "∞ 自动连播" section below manual items
 */
@Composable
fun QueuePanel(
    queue: List<QueueItem>,
    autoplayQueue: List<QueueItem>,
    history: List<QueueItem>,
    capabilities: QueueCapabilities,
    palette: PlayerThemePalette,
    onPlayItem: (QueueItem) -> Unit,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onRemove: (QueueItem) -> Unit,
    onClear: () -> Unit,
    onShuffleToggle: () -> Unit,
    onRepeatCycle: () -> Unit,
    onAutoplayToggle: () -> Unit,
    onCrossfadeToggle: () -> Unit,
    modifier: Modifier = Modifier,
    onAddToQueue: (() -> Unit)? = null,
    onHistoryItemClick: ((QueueItem) -> Unit)? = null,
    reduceMotion: Boolean = false,
    horizontalPadding: Dp = 24.dp,
    artworkContent: @Composable (Track, Dp, Modifier) -> Unit = { t, r, m -> DefaultArtworkPlaceholder(t, r, m) }
) {
    var historyExpanded by remember { mutableStateOf(false) }

    val listEdge = (horizontalPadding - queueRowInset).coerceAtLeast(4.dp)
    val rowHeightPx = with(LocalDensity.current) { queueRowHeight.toPx() }
    var draggedIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val latestLastIndex by rememberUpdatedState(queue.lastIndex)
    val latestOnMove by rememberUpdatedState(onMove)

    val showAnyPill = capabilities.canShuffle || capabilities.canRepeat || capabilities.canAutoplay || capabilities.canCrossfade

    Column(modifier = modifier.fillMaxSize()) {
        // Capability-filtered mode toggle pill row matching queue.png
        if (showAnyPill) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding)
                    .padding(top = 10.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (capabilities.canShuffle) {
                    QueueModePill(
                        active = capabilities.shuffleEnabled,
                        palette = palette,
                        contentDescription = if (capabilities.shuffleEnabled) text(Res.string.player_shuffle_off) else text(Res.string.player_shuffle_on),
                        onClick = onShuffleToggle,
                        modifier = Modifier.weight(1f)
                    ) { iconColor ->
                        ShuffleIcon(color = iconColor, size = 19.dp)
                    }
                }
                if (capabilities.canRepeat) {
                    val repActive = capabilities.repeatMode != RepeatMode.OFF
                    QueueModePill(
                        active = repActive,
                        palette = palette,
                        contentDescription = when (capabilities.repeatMode) {
                            RepeatMode.OFF -> text(Res.string.player_repeat_all)
                            RepeatMode.ALL -> text(Res.string.player_repeat_one)
                            RepeatMode.ONE -> text(Res.string.player_repeat_off)
                        },
                        onClick = onRepeatCycle,
                        modifier = Modifier.weight(1f)
                    ) { iconColor ->
                        RepeatIcon(
                            color = iconColor,
                            single = capabilities.repeatMode == RepeatMode.ONE,
                            size = 19.dp
                        )
                    }
                }
                if (capabilities.canAutoplay) {
                    QueueModePill(
                        active = capabilities.autoplayEnabled,
                        palette = palette,
                        contentDescription = if (capabilities.autoplayEnabled) text(Res.string.player_autoplay_off) else text(Res.string.player_autoplay_on),
                        onClick = onAutoplayToggle,
                        modifier = Modifier.weight(1f)
                    ) { iconColor ->
                        AutoplayIcon(color = iconColor, size = 21.dp)
                    }
                }
                if (capabilities.canCrossfade) {
                    QueueModePill(
                        active = capabilities.crossfadeEnabled,
                        palette = palette,
                        contentDescription = capabilities.crossfadeLabel ?: if (capabilities.crossfadeEnabled) text(Res.string.player_transition_off) else text(Res.string.player_transition_on),
                        onClick = onCrossfadeToggle,
                        modifier = Modifier.weight(1f)
                    ) { iconColor ->
                        CrossfadeIcon(color = iconColor, size = 20.dp)
                    }
                }
            }
        }

        // Scrollable list with subtle top & bottom fade masks
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithCache {
                    val mask = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.04f to Color.Black,
                        0.92f to Color.Black,
                        1f to Color.Transparent
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(mask, blendMode = BlendMode.DstIn)
                    }
                }
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = listEdge, end = listEdge, top = 4.dp, bottom = 22.dp)
            ) {
                // Collapsible History section
                if (capabilities.hasHistory && history.isNotEmpty()) {
                    item(key = "history_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) { historyExpanded = !historyExpanded }
                                .padding(horizontal = queueRowInset, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                HistoryIcon(color = palette.onBackgroundMuted, size = 16.dp)
                                Text(
                                    text = text(Res.string.player_history_title),
                                    color = palette.onBackgroundMuted,
                                    style = MochiTheme.textStyles.subhead.copy(
                                        fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold
                                    )
                                )
                            }
                            Text(
                                text = if (historyExpanded) text(Res.string.player_history_collapse) else text(Res.string.player_history_expand, history.size),
                                color = palette.onBackgroundSubtle,
                                style = MochiTheme.textStyles.footnote.copy(
                                    fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }

                    item(key = "history_body") {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = historyExpanded,
                            enter = if (reduceMotion) fadeIn() else expandVertically() + fadeIn(),
                            exit = if (reduceMotion) fadeOut() else shrinkVertically() + fadeOut()
                        ) {
                            Column(modifier = Modifier.padding(bottom = 10.dp)) {
                                history.take(10).forEach { item ->
                                    QueueTrackRow(
                                        item = item,
                                        palette = palette,
                                        dimmed = true,
                                        showDragHandle = false,
                                        showRemove = false,
                                        onClick = { onHistoryItemClick?.invoke(item) ?: onPlayItem(item) },
                                        onRemove = {},
                                        artworkContent = artworkContent
                                    )
                                }
                            }
                        }
                    }
                }

                // Queue section header
                item(key = "queue_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = queueRowInset).padding(top = 2.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = text(Res.string.player_queue_title),
                            color = palette.onBackground,
                            style = MochiTheme.textStyles.subhead.copy(
                                fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold
                            )
                        )
                        if (capabilities.canClear && queue.isNotEmpty()) {
                            MochiButton(
                                onClick = onClear,
                                style = MochiButtonStyle.Text,
                                minHeight = 36.dp,
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                behavior = MochiButtonDefaults.behavior(yieldToScroll = true),
                                modifier = Modifier.semantics { contentDescription = text(Res.string.player_queue_clear_a11y) }
                            ) {
                                Text(
                                    text = text(Res.string.player_queue_clear),
                                    color = palette.onBackgroundMuted,
                                    style = MochiTheme.textStyles.subhead.copy(
                                        fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium
                                    )
                                )
                            }
                        }
                    }
                }

                if (queue.isEmpty()) {
                    item(key = "queue_empty") {
                        Text(
                            text = if (autoplayQueue.isNotEmpty()) text(Res.string.player_queue_empty_manual) else text(Res.string.player_queue_empty),
                            color = palette.onBackgroundSubtle,
                            style = MochiTheme.textStyles.footnote.copy(fontSize = 13.5.sp, lineHeight = 18.sp),
                            modifier = Modifier.padding(horizontal = queueRowInset, vertical = 12.dp)
                        )
                    }
                } else {
                    itemsIndexed(queue, key = { _, it -> "q_${it.uid}" }) { index, item ->
                        val currentIndex by rememberUpdatedState(index)
                        val isDragging = draggedIndex == index
                        val dragModifier = if (capabilities.canReorder) {
                            Modifier.pointerInput(item.uid) {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        draggedIndex = currentIndex
                                        dragOffsetY = 0f
                                    },
                                    onDragEnd = {
                                        draggedIndex = -1
                                        dragOffsetY = 0f
                                    },
                                    onDragCancel = {
                                        draggedIndex = -1
                                        dragOffsetY = 0f
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        if (draggedIndex !in 0..latestLastIndex) return@detectVerticalDragGestures
                                        dragOffsetY += dragAmount
                                        val deltaSlots = (dragOffsetY / rowHeightPx).toInt()
                                        if (deltaSlots != 0) {
                                            val target = (draggedIndex + deltaSlots).coerceIn(0, latestLastIndex)
                                            if (target != draggedIndex) {
                                                latestOnMove(draggedIndex, target)
                                                dragOffsetY -= (target - draggedIndex) * rowHeightPx
                                                draggedIndex = target
                                            }
                                        }
                                    }
                                )
                            }
                        } else Modifier

                        QueueTrackRow(
                            item = item,
                            palette = palette,
                            dimmed = false,
                            showDragHandle = capabilities.canReorder,
                            showRemove = capabilities.canRemove,
                            dragModifier = dragModifier,
                            onClick = { onPlayItem(item) },
                            onRemove = { onRemove(item) },
                            artworkContent = artworkContent,
                            modifier = Modifier
                                .zIndex(if (isDragging) 10f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    scaleX = if (isDragging) 1.02f else 1f
                                    scaleY = if (isDragging) 1.02f else 1f
                                }
                                .let { m ->
                                    if (isDragging) m.background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                                    else m
                                }
                        )
                    }
                }

                // "+ 将歌曲添加到队列" row matching queue.png
                if (capabilities.canAddToQueue && onAddToQueue != null) {
                    item(key = "add_to_queue") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(60.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button, onClick = onAddToQueue)
                                .padding(horizontal = queueRowInset, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                PlusIcon(color = palette.onBackground, size = 22.dp)
                            }
                            Text(
                                text = text(Res.string.player_queue_add),
                                color = palette.onBackground,
                                style = MochiTheme.textStyles.subhead.copy(
                                    fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                }

                // Autoplay section matching queue.png
                if (capabilities.canAutoplay && (capabilities.autoplayEnabled || autoplayQueue.isNotEmpty())) {
                    item(key = "autoplay_header") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = queueRowInset).padding(top = 18.dp, bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AutoplayIcon(color = palette.onBackground, size = 16.dp)
                                Text(
                                    text = text(Res.string.player_autoplay_title),
                                    color = palette.onBackground,
                                    style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                            Text(
                                text = text(Res.string.player_autoplay_subtitle),
                                color = palette.onBackgroundMuted,
                                style = MochiTheme.textStyles.footnote
                            )
                        }
                    }

                    itemsIndexed(autoplayQueue, key = { _, it -> "auto_${it.uid}" }) { _, item ->
                        QueueTrackRow(
                            item = item,
                            palette = palette,
                            dimmed = true,
                            showDragHandle = false,
                            showRemove = false,
                            onClick = { onPlayItem(item) },
                            onRemove = {},
                            artworkContent = artworkContent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueModePill(
    active: Boolean,
    palette: PlayerThemePalette,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Color) -> Unit
) {
    val bg = if (active) palette.pillSelectedSurface else palette.pillUnselectedSurface
    val iconColor = if (active) palette.pillSelectedContent else palette.onBackground
    MochiButton(
        onClick = onClick,
        minHeight = 38.dp,
        contentPadding = PaddingValues(0.dp),
        colors = MochiButtonDefaults.colors(MochiButtonStyle.Tonal).copy(
            container = bg,
            content = iconColor,
            pressedContainer = bg.copy(alpha = (bg.alpha + 0.12f).coerceAtMost(1f))
        ),
        style = MochiButtonStyle.Tonal,
        modifier = modifier.semantics {
            selected = active
            this.contentDescription = contentDescription
        }
    ) {
        content(iconColor)
    }
}

@Composable
private fun QueueTrackRow(
    item: QueueItem,
    palette: PlayerThemePalette,
    dimmed: Boolean,
    showDragHandle: Boolean,
    showRemove: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    artworkContent: @Composable (Track, Dp, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    dragModifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(queueRowHeight)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .alpha(if (dimmed) 0.72f else 1f)
            .padding(horizontal = queueRowInset, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(8.dp))
        ) {
            artworkContent(item.track, 8.dp, Modifier.size(46.dp))
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = item.track.title,
                color = palette.onBackground,
                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.track.artist,
                color = palette.onBackgroundMuted,
                style = MochiTheme.textStyles.footnote,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (showRemove) {
            MochiIconButton(
                onClick = onRemove,
                size = 36.dp,
                style = MochiButtonStyle.Text,
                behavior = MochiButtonDefaults.behavior(yieldToScroll = true),
                modifier = Modifier.semantics { contentDescription = text(Res.string.player_queue_remove_a11y, item.track.title) }
            ) {
                TrashIcon(color = palette.onBackgroundSubtle, size = 16.dp)
            }
        }

        if (showDragHandle) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .then(dragModifier)
                    .semantics { contentDescription = text(Res.string.player_queue_reorder_a11y, item.track.title) },
                contentAlignment = Alignment.Center
            ) {
                DragHandleIcon(color = palette.onBackgroundSubtle, size = 20.dp)
            }
        }
    }
}
