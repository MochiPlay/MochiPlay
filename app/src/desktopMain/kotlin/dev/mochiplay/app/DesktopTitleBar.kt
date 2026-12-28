package dev.mochiplay.app

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import java.awt.Rectangle

@Composable
fun FrameWindowScope.ProvideDesktopChrome(state: WindowState, onClose: () -> Unit, content: @Composable () -> Unit) {
    val close = rememberUpdatedState(onClose)
    val chrome = remember(window, state) {
        object : WindowChrome {
            override val controlsInset = WindowControlsWidth

            @Composable
            override fun DragArea(modifier: Modifier) {
                val caption = modifier.pointerInput(state) {
                    detectTapGestures(onDoubleTap = { toggleMaximize(state) })
                }
                if (state.placement == WindowPlacement.Maximized) Box(caption)
                else WindowDraggableArea(caption) {}
            }

            @Composable
            override fun Controls(modifier: Modifier) {
                WindowControls(
                    maximized = state.placement == WindowPlacement.Maximized,
                    onMinimize = { state.isMinimized = true },
                    onToggleMaximize = { toggleMaximize(state) },
                    onClose = close.value,
                    modifier = modifier,
                )
            }
        }
    }
    CompositionLocalProvider(LocalWindowChrome provides chrome, content = content)
}

private fun FrameWindowScope.toggleMaximize(state: WindowState) {
    if (state.placement == WindowPlacement.Maximized) {
        state.placement = WindowPlacement.Floating
        return
    }
    // Both bounds and insets are in AWT user space. The peer applies the monitor's DPI once.
    val display = window.graphicsConfiguration
    val bounds = display.bounds
    val insets = window.toolkit.getScreenInsets(display)
    window.maximizedBounds = Rectangle(
        bounds.x + insets.left, bounds.y + insets.top,
        bounds.width - insets.left - insets.right, bounds.height - insets.top - insets.bottom
    )
    state.placement = WindowPlacement.Maximized
}
