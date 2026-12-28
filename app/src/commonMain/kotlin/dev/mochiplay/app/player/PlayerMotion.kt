package dev.mochiplay.app.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.mochiplay.app.AppStore
import dev.mochiplay.provider.Track
import ui.feice.mochi.anim.mochiReduceMotion
import kotlin.math.abs
import kotlin.math.roundToInt

private val playerEase = CubicBezierEasing(0.22f, 0.72f, 0.24f, 1f)
internal val LocalPlayerMotion = compositionLocalOf<PlayerMotion?> { null }
private val LocalPlayerQueueIndex = compositionLocalOf { 0 }

/** One progress value for both fingers and timed transitions: 0 = bar, 1 = full screen. */
@Stable
internal class PlayerMotion {
    var bar by mutableStateOf(Rect.Zero)
    var origin by mutableStateOf(Offset.Zero)
    var progress by mutableFloatStateOf(0f)
    var dragging by mutableStateOf(false)
        private set
    var release by mutableIntStateOf(0)
        private set
    val sheetPresent by derivedStateOf { progress > 0f }

    fun beginDrag() { dragging = true }

    fun endDrag() {
        dragging = false
        // A short, cancelled flick can start and finish between two compositions.
        release++
    }

    val travel get() = (bar.top - origin.y).coerceAtLeast(1f)

    suspend fun settle(expanded: Boolean, reduced: Boolean) {
        val target = if (expanded) 1f else 0f
        val remaining = abs(target - progress)
        if (remaining == 0f) return
        val duration = if (reduced) 100 else ((if (expanded) 340 else 290) * remaining).roundToInt()
        val generation = release
        animate(progress, target, animationSpec = tween(duration, easing = playerEase)) { value, _ ->
            if (!dragging && generation == release) progress = value
        }
    }
}

/** Only retain the last committed value for the lifetime of the animated content. */
@Composable
internal fun <T : Any> rememberForExit(value: T?): T? {
    val last = remember { object { var snapshot = value } }
    if (value != null) SideEffect { last.snapshot = value }
    return value ?: last.snapshot
}

@Composable
internal fun AppStore.displayedTrack(): Track? =
    if (LocalPlayerMotion.current == null) current else rememberForExit(current)

@Composable
internal fun playerBottomPadding(wide: Boolean, visible: Boolean): State<Dp> {
    val height = if (wide) 78.dp else 72.dp
    return animateDpAsState(if (visible) height else 0.dp,
        tween(if (mochiReduceMotion()) 0 else if (visible) 230 else 180, easing = playerEase))
}

private fun Modifier.blockInput() = clearAndSetSemantics { }.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

@Composable
internal fun PlayerBarHost(store: AppStore, motion: PlayerMotion, wide: Boolean, modifier: Modifier, persistent: Boolean = false) {
    val reduced = mochiReduceMotion()
    val current = store.current
    if (persistent && current == null) {
        // Leave the exit snapshot behind when the desktop queue is cleared.
        DesktopBar(store, modifier)
        return
    }
    AnimatedVisibility(
        visible = current != null || motion.sheetPresent,
        modifier = modifier,
        enter = if (reduced) fadeIn(tween(100)) else fadeIn(tween(170)) +
            slideInVertically(tween(230, easing = playerEase)) { it / 2 },
        exit = if (reduced) fadeOut(tween(90)) else fadeOut(tween(160)) +
            slideOutVertically(tween(180, easing = playerEase)) { it / 3 }
    ) {
        val input = if (current == null) Modifier.blockInput() else Modifier
        CompositionLocalProvider(LocalPlayerMotion provides motion, LocalPlayerQueueIndex provides store.queueIndex) {
            if (wide) DesktopBar(store, input) else MiniPlayer(store, input)
        }
    }
}

@Composable
internal fun playerBarAnchor(): Modifier {
    val motion = LocalPlayerMotion.current ?: return Modifier
    return Modifier.onGloballyPositioned { motion.bar = it.boundsInRoot() }
}

/** Clip a full-size player instead of remeasuring the lyrics, queue and artwork on every frame. */
private class PlayerClip(val width: Float, val height: Float, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val inset = (size.width - width) / 2f
        return Outline.Rounded(RoundRect(Rect(inset, 0f, inset + width, height), CornerRadius(radius)))
    }
}

@Composable
internal fun PlayerOverlay(store: AppStore, motion: PlayerMotion, wide: Boolean) {
    val expanded = store.showPlayer && store.current != null
    val reduced = mochiReduceMotion()
    LaunchedEffect(expanded, motion.dragging, motion.release, reduced) {
        if (!motion.dragging) motion.settle(expanded, reduced)
    }
    if (!expanded && !motion.sheetPresent) return
    Box(Modifier.fillMaxSize().onGloballyPositioned { motion.origin = it.positionInRoot() }
        .then(if (expanded) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier.blockInput())) {
        CompositionLocalProvider(LocalPlayerMotion provides motion, LocalPlayerQueueIndex provides store.queueIndex) {
            PlayerScreen(store, Modifier.fillMaxSize().graphicsLayer {
                val p = motion.progress
                val bar = motion.bar
                if (reduced || bar.isEmpty || size.isEmpty()) {
                    alpha = p
                } else {
                    val collapse = 1f - p
                    val scale = lerp(1f, (bar.width / size.width).coerceIn(0.92f, 1f), collapse)
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    scaleX = scale
                    scaleY = scale
                    translationX = (bar.center.x - motion.origin.x - size.width / 2f) * collapse
                    translationY = motion.travel * collapse
                    alpha = (p / 0.28f).coerceIn(0f, 1f)
                    clip = collapse > 0f
                    if (clip) {
                        val radius = if (wide) 24.dp.toPx() else bar.height / 2f
                        shape = PlayerClip(lerp(size.width, bar.width, collapse) / scale,
                            lerp(size.height, bar.height, collapse) / scale,
                            radius * (collapse * 5f).coerceAtMost(1f) / scale)
                    }
                }
            })
        }
    }
}

private data class TrackPosition(val track: Track, val index: Int)

@Composable
internal fun TrackTransition(
    track: Track,
    reduced: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (Track) -> Unit
) {
    val distance = with(LocalDensity.current) { 26.dp.roundToPx() }
    AnimatedContent(
        targetState = TrackPosition(track, LocalPlayerQueueIndex.current),
        contentKey = { it.track.ref },
        modifier = modifier.clipToBounds(),
        transitionSpec = {
            val offset = if (targetState.index < initialState.index) -distance else distance
            val transition = if (reduced) fadeIn(tween(90)) togetherWith fadeOut(tween(90))
            else (fadeIn(tween(180)) + slideInHorizontally(tween(230, easing = playerEase)) { offset }) togetherWith
                (fadeOut(tween(140)) + slideOutHorizontally(tween(190, easing = playerEase)) { -offset })
            transition.using(null)
        }
    ) { content(it.track) }
}
