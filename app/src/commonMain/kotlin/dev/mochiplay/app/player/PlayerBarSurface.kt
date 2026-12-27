package dev.mochiplay.app.player

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ui.feice.mochi.effect.glass.LocalMochiBackdrop
import ui.feice.mochi.effect.glass.LocalMochiGlassDark
import ui.feice.mochi.effect.glass.MochiGlassContent
import ui.feice.mochi.effect.glass.MochiGlassSurface
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiGraphics
import ui.feice.mochi.theme.MochiGraphicsLevel
import ui.feice.mochi.theme.MochiTheme

internal data class PlayerBarColors(
    val primary: Color,
    val secondary: Color,
    val accent: Color,
    val track: Color,
    val glass: Boolean
)

/** Both bars sample the page beneath them. Only the foreground is clipped, never the glass rim or shadow. */
@Composable
internal fun PlayerBarSurface(
    modifier: Modifier,
    darkTheme: Boolean,
    highContrast: Boolean,
    cornerRadius: Dp? = null,
    interactionSource: InteractionSource? = null,
    content: @Composable (PlayerBarColors) -> Unit
) {
    val shape = remember(cornerRadius) { cornerRadius?.let { MochiRoundedRectangle(it) } ?: MochiCapsule }
    val backdrop = LocalMochiBackdrop.current
    val bar = MochiTheme.materials.bar
    val useGlass = !highContrast && bar != null && backdrop != null &&
        MochiGraphics.level >= MochiGraphicsLevel.High && (MochiGraphics.shaders || MochiGraphics.blur)
    // A transiently unavailable recorded layer must not reveal sharp text behind the controls.
    val material = remember(useGlass, bar, darkTheme) {
        if (useGlass) bar.copy(fallback = bar.fallbackColor(darkTheme).copy(alpha = 1f)) else null
    }
    val solidInk = if (darkTheme) Color.White else Color(0xFF111114)
    val panel = if (useGlass) modifier else modifier
        .shadow(
            elevation = if (highContrast) 2.dp else 10.dp,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = if (darkTheme) 0.4f else 0.10f),
            spotColor = Color.Black.copy(alpha = if (darkTheme) 0.45f else 0.14f)
        )
        .border(0.6.dp, solidInk.copy(alpha = if (highContrast) 0.28f else 0.10f), shape)

    MochiGlassSurface(
        modifier = panel,
        material = material,
        backdrop = backdrop,
        cornerRadius = cornerRadius,
        interactionSource = if (useGlass) interactionSource else null
    ) {
        val dark = if (useGlass) LocalMochiGlassDark.current else darkTheme
        val accent = MochiTheme.colorScheme.primary
        val colors = if (useGlass) {
            PlayerBarColors(
                primary = MochiGlassContent.label(dark),
                secondary = MochiGlassContent.secondary(dark),
                accent = MochiGlassContent.accent(accent, dark),
                track = MochiGlassContent.separator(dark),
                glass = true
            )
        } else {
            PlayerBarColors(
                primary = solidInk,
                secondary = solidInk.copy(alpha = if (highContrast) 0.82f else 0.65f),
                accent = accent,
                track = solidInk.copy(alpha = if (highContrast) 0.32f else 0.17f),
                glass = false
            )
        }
        Box(Modifier.fillMaxSize().clip(shape)) { content(colors) }
    }
}
