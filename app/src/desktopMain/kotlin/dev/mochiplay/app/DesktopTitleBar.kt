package dev.mochiplay.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import dev.mochiplay.i18n.*
import org.jetbrains.compose.resources.stringResource
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme
import java.awt.Rectangle

@Composable
fun FrameWindowScope.DesktopTitleBar(state: WindowState, icon: Painter, onClose: () -> Unit) {
    val colors = MochiTheme.colorScheme
    val maximized = state.placement == WindowPlacement.Maximized
    val focused = LocalWindowInfo.current.isWindowFocused
    val toggle = { toggleMaximize(state) }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically) {
            // Only the caption receives drag and double-click events, never the window buttons.
            val caption = Modifier.weight(1f).fillMaxHeight().pointerInput(window, state) {
                detectTapGestures(onDoubleTap = { toggle() })
            }
            val brand: @Composable () -> Unit = {
                Row(Modifier.fillMaxHeight().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Image(icon, null, Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(Res.string.desktop_app_name), maxLines = 1,
                        color = if (focused) colors.onSurface else colors.onSurfaceVariant,
                        style = MochiTheme.textStyles.subhead.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-.25).sp))
                }
            }
            if (maximized) Box(caption) { brand() } else WindowDraggableArea(caption) { brand() }
            WindowButton("minus", stringResource(Res.string.window_minimize)) { state.isMinimized = true }
            if (maximized) WindowButton("copy", stringResource(Res.string.window_restore), onClick = toggle)
            else WindowButton("square", stringResource(Res.string.window_maximize), onClick = toggle)
            WindowButton("x", stringResource(Res.string.window_close), close = true, onClick = onClose)
        }
        Spacer(Modifier.fillMaxWidth().height(with(LocalDensity.current) { 1.toDp() }).background(colors.outlineVariant))
    }
}

@Composable
private fun WindowButton(icon: String, label: String, close: Boolean = false, onClick: () -> Unit) {
    val colors = MochiTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val background = when {
        !hovered -> Color.Transparent
        close -> colors.error
        else -> colors.onSurface.copy(alpha = .09f)
    }
    MochiIconButton(onClick, Modifier.width(48.dp).fillMaxHeight().hoverable(interaction)
        .background(background).semantics { contentDescription = label }, style = MochiButtonStyle.Text) {
        Glyph(icon, size = if (close) 21.dp else 17.dp, filled = false,
            tint = if (close && hovered) colors.onError else colors.onSurface)
    }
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
