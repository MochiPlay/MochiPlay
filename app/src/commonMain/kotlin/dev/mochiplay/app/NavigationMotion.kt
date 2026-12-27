package dev.mochiplay.app

import androidx.compose.animation.*
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import ui.feice.mochi.anim.mochiReduceMotion

private val NavigationEase = CubicBezierEasing(.2f, .8f, .2f, 1f)

@Composable
internal fun PageTransition(
    target: PageFrame,
    wide: Boolean,
    content: @Composable BoxScope.(Route, Boolean) -> Unit,
) {
    val states = rememberSaveableStateHolder()
    val reduced = mochiReduceMotion()
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val distance = with(LocalDensity.current) { (if (wide) 14.dp else 32.dp).roundToPx() }
    AnimatedContent(
        targetState = target,
        modifier = Modifier.fillMaxSize().clipToBounds(),
        contentKey = { it.stateKey },
        label = "Music navigation",
        transitionSpec = {
            val tabs = targetState.tab != initialState.tab
            val back = if (tabs) targetState.tab < initialState.tab else targetState.depth < initialState.depth
            val direction = if (back) -forward else forward
            val duration = when {
                wide -> 155
                tabs -> 200
                back -> 230
                else -> 260
            }
            val enter = fadeIn(tween(if (wide) duration else duration * 3 / 4, easing = NavigationEase))
            val exit = fadeOut(tween(duration * 2 / 3))
            val transform = when {
                reduced -> EnterTransition.None togetherWith ExitTransition.None
                wide && tabs -> enter togetherWith exit
                else -> {
                    val incoming = slideInHorizontally(tween(duration, easing = NavigationEase)) { width ->
                        direction * when {
                            wide || tabs -> distance
                            back -> width / 10
                            else -> width / 5
                        }
                    }
                    val outgoing = slideOutHorizontally(tween(duration, easing = NavigationEase)) { width ->
                        -direction * when {
                            wide || tabs -> distance / 2
                            back -> width / 5
                            else -> width / 10
                        }
                    }
                    (enter + incoming) togetherWith (exit + outgoing)
                }
            }
            transform.using(null)
        },
    ) { frame ->
        val active = frame == target
        // Share the animation key with the state holder: a rapid reversal reuses the exiting page.
        states.SaveableStateProvider(frame.stateKey) {
            val interaction = if (active) Modifier else Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false }
            Box(Modifier.fillMaxSize().then(interaction)) {
                content(frame.route, active)
                // A departing control must not receive a second click through the entering page.
                if (!active) Spacer(Modifier.matchParentSize().pointerInput(Unit) {})
            }
        }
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
