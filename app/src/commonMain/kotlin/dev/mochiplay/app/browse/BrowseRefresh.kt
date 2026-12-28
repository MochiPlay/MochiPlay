package dev.mochiplay.app.browse

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.RefreshPageBackdropOnChange
import ui.feice.mochi.anim.mochiReduceMotion

private class RefreshMotion(val desktop: Boolean) {
    val progress = Animatable(0f)
}

private val LocalRefreshMotion = compositionLocalOf<RefreshMotion?> { null }

/** One clock for the updated cells, without remounting lists, editors, or the floating controls. */
@Composable
internal fun BrowseRefresh(revision: Int, active: Boolean, wide: Boolean, content: @Composable () -> Unit) {
    val initial = remember { revision }
    val reduced = mochiReduceMotion()
    var motion by remember(revision) {
        mutableStateOf(if (revision == initial || reduced || !active) null else RefreshMotion(wide))
    }
    LaunchedEffect(revision, reduced, active) {
        if (!reduced && active) {
            motion?.progress?.animateTo(1f, tween(if (wide) 180 else 240, easing = FastOutSlowInEasing))
        }
        motion = null
    }
    // Cell animations live in child layers. Publish the settled pixels once, not every frame.
    if (motion == null && revision != initial) RefreshPageBackdropOnChange(revision)
    CompositionLocalProvider(LocalRefreshMotion provides motion, content = content)
}

@Composable
internal fun Modifier.refreshItem(value: Any?): Modifier {
    val motion = LocalRefreshMotion.current
    // An unchanged cell retains the previous clock; only a new value joins the current transition.
    val changedDuring = remember(value) { motion }
    if (motion == null || changedDuring !== motion) return this
    return graphicsLayer {
        val remaining = 1f - motion.progress.value
        alpha = 1f - .68f * remaining
        translationY = (if (motion.desktop) 3.dp else 6.dp).toPx() * remaining
    }
}
