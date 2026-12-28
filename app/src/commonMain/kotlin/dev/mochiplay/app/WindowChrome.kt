package dev.mochiplay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.compositeOver
import dev.mochiplay.app.player.AlbumColorScheme
import dev.mochiplay.app.player.PlayerThemePalette
import dev.mochiplay.i18n.*
import ui.feice.mochi.basic.MochiButtonColors
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.MochiGlassSurface
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.LocalTextStyle
import ui.feice.mochi.theme.MochiHostTheme
import ui.feice.mochi.theme.MochiTheme

/** Client-side window decorations are optional; other hosts retain their own title bar. */
interface WindowChrome {
    val controlsInset: Dp
    val hasFrostedBackdrop: Boolean get() = false

    @Composable
    fun DragArea(modifier: Modifier)

    @Composable
    fun Controls(modifier: Modifier)
}

val LocalWindowChrome = staticCompositionLocalOf<WindowChrome?> { null }

internal val LocalWindowControlPalettes = staticCompositionLocalOf<WindowControlPalettes?> { null }

internal data class WindowPalette(
    val surface: Color,
    val container: Color,
    val content: Color,
    val dark: Boolean,
    val backdrop: MochiBackdrop? = null,
)

// The controls live above navigation and modal scrims. Only their own composition observes
// these slots; changing artwork must not invalidate the window or recapture the page.
internal class WindowControlPalettes {
    private var page by mutableStateOf<MochiBackdrop?>(null)
    val backdrop get() = current?.backdrop ?: page

    @Composable
    fun Page(source: MochiBackdrop) {
        DisposableEffect(this, source) {
            page = source
            onDispose { if (page === source) page = null }
        }
    }
    private var album by mutableStateOf<State<WindowPalette>?>(null)
    private var player by mutableStateOf<State<WindowPalette>?>(null)
    val current get() = player?.value ?: album?.value

    @Composable
    fun Album(colors: AlbumColorScheme, backdrop: MochiBackdrop?) {
        val slot = rememberUpdatedState(WindowPalette(
            colors.topColor, colors.glassContainer, colors.onBackground, colors.isDark, backdrop,
        ))
        DisposableEffect(this) {
            album = slot
            onDispose { if (album === slot) album = null }
        }
    }

    @Composable
    fun Player(colors: PlayerThemePalette, backdrop: MochiBackdrop?) {
        val slot = rememberUpdatedState(WindowPalette(
            colors.topColor, colors.pillUnselectedSurface, colors.onBackground, dark = true, backdrop = backdrop,
        ))
        DisposableEffect(this) {
            player = slot
            onDispose { if (player === slot) player = null }
        }
    }
}

// Symmetric desktop margins also clear the native 15 dp resize corners.
internal val DesktopBarInset = 16.dp
internal val DesktopBarHeight = MochiButtonDefaults.BarItemSize + DesktopBarInset * 2

@Composable
internal fun topBarContentPadding(mobile: Dp): Dp =
    if (LocalWindowChrome.current != null) DesktopBarHeight else mobile

private val WindowButtonGap = 4.dp
val WindowControlsWidth = MochiButtonDefaults.BarItemSize * 3 + WindowButtonGap * 2

// Releasing over a neighboring button must cancel, especially when dragging off Close.
private val WindowButtonBehavior = MochiButtonDefaults.behavior(cancelSlop = 0.dp, follow = 0.dp)

@Composable
fun WindowControls(
    maximized: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palettes = LocalWindowControlPalettes.current
    val palette = palettes?.current
    val backdrop = palettes?.backdrop
    val style = if (MochiTheme.materials.controlGlass != null) MochiButtonStyle.Glass else LocalButtonStyle.current.control
    val transparent = style == MochiButtonStyle.Text || style == MochiButtonStyle.Outlined
    val background = if (palette == null && transparent) {
        Modifier.background(MochiTheme.colorScheme.surface, CircleShape)
    } else Modifier
    val buttonColors = windowButtonColors(style, palette)
    WindowButtonTheme(palette, style) {
        Row(modifier.then(background), horizontalArrangement = Arrangement.spacedBy(WindowButtonGap)) {
            WindowButton("minus", text(Res.string.window_minimize), style, buttonColors, backdrop, onMinimize)
            WindowButton(
                if (maximized) "copy" else "square",
                text(if (maximized) Res.string.window_restore else Res.string.window_maximize),
                style, buttonColors, backdrop, onToggleMaximize,
            )
            WindowButton("x", text(Res.string.window_close), style, buttonColors, backdrop, onClose, close = true)
        }
    }
}

@Composable
private fun windowButtonColors(style: MochiButtonStyle, palette: WindowPalette?): MochiButtonColors {
    val defaults = MochiButtonDefaults.colors(style)
    if (style.isGlass) return MochiButtonDefaults.barColors().let { colors ->
        if (palette == null) colors else colors.copy(content = palette.content)
    }
    if (palette == null) return defaults
    val ink = palette.content
    return defaults.copy(
        container = when (style) {
            MochiButtonStyle.Text, MochiButtonStyle.Outlined -> Color.Transparent
            MochiButtonStyle.Filled -> palette.container.compositeOver(palette.surface)
            else -> palette.container
        },
        content = ink,
        outline = if (style == MochiButtonStyle.Outlined) ink.copy(alpha = .36f) else Color.Transparent,
        pressedContainer = ink.copy(alpha = .1f),
        glow = ink.copy(alpha = .22f),
    )
}

@Composable
private fun WindowButtonTheme(palette: WindowPalette?, style: MochiButtonStyle, content: @Composable () -> Unit) {
    if (palette == null || !style.isGlass) {
        content()
        return
    }
    // Use the same tone and control material as the album toolbar.
    val scheme = MochiTheme.colorScheme
    val scoped = remember(scheme, palette.surface, palette.dark) {
        scheme.copy(isDark = palette.dark)
    }
    val materials = MochiTheme.materials
    val control = materials.controlGlass?.copy(fallback = palette.container, adaptive = false)
    MochiHostTheme(
        colors = scoped, textStyles = MochiTheme.textStyles, shapes = MochiTheme.shapes,
        motionScheme = MochiTheme.motionScheme, materials = materials.copy(control = control), shadows = MochiTheme.shadows,
        contentColor = palette.content, textStyle = LocalTextStyle.current, content = content,
    )
}

@Composable
private fun WindowButton(
    icon: String, label: String, style: MochiButtonStyle, buttonColors: MochiButtonColors,
    backdrop: MochiBackdrop?, onClick: () -> Unit, close: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val colors = MochiTheme.colorScheme
    val glass = if (style.isGlass) MochiTheme.materials.controlGlass else null
    Box {
        if (glass != null) {
            // Keep the bar's glass separate from its hit target: dragging off Close cancels immediately.
            MochiGlassSurface(Modifier.matchParentSize(), glass, backdrop, interactionSource = interaction) {}
        }
        MochiIconButton(
            onClick = onClick,
            modifier = Modifier.hoverable(interaction).semantics { contentDescription = label },
            style = if (glass != null) MochiButtonStyle.Text else style,
            colors = if (glass != null) buttonColors.copy(container = Color.Transparent) else buttonColors,
            size = MochiButtonDefaults.BarItemSize,
            behavior = WindowButtonBehavior,
        ) {
            val ink = LocalContentColor.current
            val fill = when {
                !hovered -> Color.Transparent
                close -> colors.error
                else -> ink.copy(alpha = .12f)
            }
            Box(Modifier.size(MochiButtonDefaults.BarItemSize).background(fill, CircleShape), contentAlignment = Alignment.Center) {
                Glyph(icon, size = if (close) 22.dp else 18.dp, filled = false,
                    tint = if (close && hovered) colors.onError else ink)
            }
        }
    }
}

internal val LocalPageDragEnabled = compositionLocalOf { true }

@Composable
internal fun WindowDragArea(modifier: Modifier) {
    val chrome = LocalWindowChrome.current
    if (chrome != null && LocalPageDragEnabled.current) chrome.DragArea(modifier)
    else androidx.compose.foundation.layout.Spacer(modifier)
}
