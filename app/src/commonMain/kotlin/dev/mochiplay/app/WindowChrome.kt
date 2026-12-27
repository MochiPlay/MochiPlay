package dev.mochiplay.app

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp

/** Client-side window decorations are optional; other hosts retain their own title bar. */
interface WindowChrome {
    val controlsInset: Dp
    val dragAreas: MutableMap<Any, Rect>

    @Composable
    fun Controls(modifier: Modifier)
}

val LocalWindowChrome = staticCompositionLocalOf<WindowChrome?> { null }

@Composable
internal fun Modifier.windowDragArea(): Modifier {
    val chrome = LocalWindowChrome.current ?: return this
    val key = remember(chrome) { Any() }
    DisposableEffect(chrome) { onDispose { chrome.dragAreas.remove(key) } }
    return onGloballyPositioned { chrome.dragAreas[key] = it.boundsInRoot() }
}
