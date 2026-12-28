package dev.mochiplay.app

import androidx.compose.animation.*
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.ui.MotionDurationScale
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropSource

private val LocalPageBackdropRefresh = compositionLocalOf<MutableIntState?> { null }

/** Refresh the bar's recording when a nested graphics layer changes independently of navigation. */
@Composable
internal fun RefreshPageBackdropOnChange(key: Any?) {
    val refresh = LocalPageBackdropRefresh.current ?: return
    SideEffect(refresh, key) { refresh.intValue++ }
}

private val NavigationEase = CubicBezierEasing(.2f, .8f, .2f, 1f)
private val PhonePageEase = CubicBezierEasing(.32f, .08f, .24f, 1f)

private class MovingPage(val frame: PageFrame, alpha: Float, x: Float) {
    var opacity by mutableFloatStateOf(alpha)
    var offset by mutableFloatStateOf(x)
    var parked by mutableStateOf(false)
}

// Search owns a text field and query effects; dispose it and detail pages as before.
private val PageFrame.canPark get() = depth == 0 && route.page == tab && tab != PageId.SEARCH
private fun PageFrame.precedes(other: PageFrame) = if (tab != other.tab) tab < other.tab else depth < other.depth

@Composable
internal fun PageTransition(
    target: PageFrame,
    wide: Boolean,
    backdrop: MochiBackdrop?,
    shownTab: MutableState<PageId>,
    content: @Composable BoxScope.(Route, Boolean) -> Unit,
) {
    val states = rememberSaveableStateHolder()
    val reduced = mochiReduceMotion()
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val refresh = if (backdrop != null) remember { mutableIntStateOf(0) } else null
    val modifier = Modifier.fillMaxSize().clipToBounds().then(
        if (refresh == null) Modifier else Modifier.mochiBackdropSource(backdrop).drawBehind { refresh.intValue }
    )
    @Composable fun Page(frame: PageFrame, layer: Modifier = Modifier) {
        val active = frame == target
        states.SaveableStateProvider(frame.stateKey) {
            val interaction = if (active) Modifier else Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false }
            Box(Modifier.fillMaxSize().then(layer).then(interaction)) {
                CompositionLocalProvider(
                    LocalPageBackdropRefresh provides if (active) refresh else null,
                    LocalWindowControlPalettes provides if (active) LocalWindowControlPalettes.current else null,
                ) {
                    content(frame.route, active)
                }
                if (!active) Spacer(Modifier.matchParentSize().pointerInput(Unit) {})
            }
        }
    }
    if (wide) {
        val transition = updateTransition(target, label = "Desktop navigation")
        SideEffect { shownTab.value = target.tab }
        val distance = with(LocalDensity.current) { 14.dp.roundToPx() }
        transition.AnimatedContent(
            modifier = modifier.drawBehind { transition.playTimeNanos; transition.currentState },
            contentKey = { it.stateKey },
            transitionSpec = {
                val direction = if (targetState.precedes(initialState)) -forward else forward
                val enter = fadeIn(tween(155, easing = NavigationEase))
                val exit = fadeOut(tween(103))
                val transform = when {
                    reduced -> EnterTransition.None togetherWith ExitTransition.None
                    targetState.tab != initialState.tab -> enter togetherWith exit
                    else -> (enter + slideInHorizontally(tween(155, easing = NavigationEase)) { direction * distance }) togetherWith
                        (exit + slideOutHorizontally(tween(155, easing = NavigationEase)) { -direction * distance / 2 })
                }
                transform.using(null)
            },
        ) { Page(it) }
        return
    }

    // Keep the live layer on reversal. An interrupted transition must never turn an
    // unpainted destination into a fully visible outgoing page or discard both pages.
    val pages = remember { mutableStateListOf(MovingPage(target, 1f, 0f)) }
    val tabDistance = with(LocalDensity.current) { 32.dp.toPx() }
    Box(modifier.drawBehind { pages.forEach { it.opacity } }) {
        for (page in pages) key(page.frame.stateKey) {
            // Don't measure or place a parked page. Alpha alone would leave it in hit testing.
            Page(page.frame, Modifier.zIndex(if (page.frame == target) 1f else 0f).layout { measurable, constraints ->
                if (page.parked) layout(constraints.maxWidth, constraints.maxHeight) {} else {
                    val child = measurable.measure(constraints)
                    layout(child.width, child.height) { child.place(0, 0) }
                }
            }.graphicsLayer {
                alpha = page.opacity
                translationX = page.offset * size.width
            })
        }
    }
    val width = LocalWindowInfo.current.containerSize.width.coerceAtLeast(1)
    LaunchedEffect(target, reduced) {
        val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val outgoing = pages.filter { it.frame != target && it.opacity > 0f }.maxByOrNull { it.opacity }
        val previous = outgoing?.frame ?: target
        val tabs = target.tab != previous.tab
        val back = target.precedes(previous)
        val direction = if (back) -forward else forward
        val distance = if (tabs) tabDistance / width else if (back) .1f else .2f
        val incoming = pages.firstOrNull { it.frame == target } ?: MovingPage(target, 0f, direction * distance)
        // Keep at most one previously visited root in addition to the current page.
        if (incoming.parked) {
            incoming.offset = direction * distance
            incoming.parked = false
        }
        pages.removeAll { it !== incoming && it !== outgoing }
        if (incoming !in pages) pages.add(incoming)
        if (outgoing != null && !reduced && scale > 0f) {
            val startAlpha = incoming.opacity
            val startX = incoming.offset
            val oldAlpha = outgoing.opacity
            val oldX = outgoing.offset
            val exitX = -direction * (if (tabs) distance / 2 else if (back) .2f else .1f)
            val duration = (if (tabs) 250 else if (back) 230 else 260) * 1_000_000f * scale
            // Allow the incoming list to lay out before advancing either animation.
            var last = withFrameNanos { it }
            shownTab.value = target.tab
            var elapsed = 0L
            while (elapsed < duration) {
                val now = withFrameNanos { it }
                elapsed += (now - last).coerceAtMost(32_000_000L)
                last = now
                val progress = PhonePageEase.transform((elapsed / duration).coerceAtMost(1f))
                incoming.opacity = startAlpha + (1f - startAlpha) * progress
                incoming.offset = startX * (1f - progress)
                outgoing.opacity = oldAlpha * (1f - progress)
                outgoing.offset = oldX + (exitX - oldX) * progress
            }
        }
        if (outgoing != null) {
            if (outgoing.frame.canPark) {
                outgoing.opacity = 0f
                outgoing.parked = true
            } else pages.remove(outgoing)
        }
        incoming.opacity = 1f
        incoming.offset = 0f
        shownTab.value = target.tab
    }
}

@Composable
internal fun NavigationGlyph(icon: String, tint: Color, selected: Boolean, size: Dp, sidebar: Boolean = false) {
    val reduced = mochiReduceMotion()
    val progress by animateFloatAsState(
        if (selected) 1f else 0f,
        tween(if (reduced) 0 else if (sidebar) 145 else 185, easing = NavigationEase),
        label = "Navigation icon",
    )
    Glyph(icon, modifier = Modifier.graphicsLayer {
        if (!reduced) {
            scaleX = .96f + progress * .08f
            scaleY = scaleX
            if (!sidebar) translationY = -1.dp.toPx() * progress
        }
    }, size = size, tint = tint, filled = selected)
}
