package dev.mochiplay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.anim.mochiReduceMotion
import dev.mochiplay.app.settings.SettingSwitch
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.i18n.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import ui.feice.mochi.basic.*
import ui.feice.mochi.effect.glass.*
import ui.feice.mochi.theme.LocalContentColor as MochiContentColor
import ui.feice.mochi.theme.MochiGlass
import ui.feice.mochi.theme.MochiGlassStyle
import ui.feice.mochi.theme.MochiTheme

enum class ThemeStyle(val label: StringResource) {
    MOCHI(Res.string.app_theme_mochi), IOS(Res.string.app_theme_ios)
}
enum class ButtonStyle(val label: StringResource, val control: MochiButtonStyle) {
    FILLED(Res.string.app_filled, MochiButtonStyle.Filled),
    TONAL(Res.string.app_tonal, MochiButtonStyle.Tonal),
    OUTLINED(Res.string.app_outlined, MochiButtonStyle.Outlined),
    PLAIN(Res.string.app_plain, MochiButtonStyle.Text),
    GLASS(Res.string.app_glass, MochiButtonStyle.Glass),
    TINTED(Res.string.app_tinted, MochiButtonStyle.ProminentGlass)
}

enum class GlassStyle(val label: StringResource, val material: MochiGlass) {
    LIQUID(Res.string.app_liquid, MochiGlass()),
    THICK(Res.string.app_thick, MochiGlass(style = MochiGlassStyle.Thick)),
    FROSTED(Res.string.app_frosted, MochiGlass(style = MochiGlassStyle.Frosted)),
    SOLID(Res.string.app_solid, MochiGlass())
}

enum class TabStyle(val label: StringResource) {
    LABELS(Res.string.app_labels), SELECTED(Res.string.app_selected), ICONS(Res.string.app_icons);

    fun behavior(reduced: Boolean): MochiTabBarBehavior {
        val gel = if (reduced) 0f else .6f
        val scale = if (reduced) 1f else 1.12f
        return if (this == LABELS) MochiTabBarDefaults.behavior(gel = gel, pressScale = scale)
        else MochiTabBarDefaults.iconOnlyBehavior(gel = gel, pressScale = scale, selectedLabelOnly = this == SELECTED)
    }
}

internal val LocalButtonStyle = compositionLocalOf { ButtonStyle.FILLED }

@Composable
fun MusicButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                enabled: Boolean = true, icon: String? = null) {
    val style = LocalButtonStyle.current.control
    val reduced = mochiReduceMotion()
    val behavior = if (reduced) MochiButtonDefaults.behavior(pressScale = 1f, follow = 0.dp, maxGrow = 0.dp)
        else MochiButtonDefaults.behavior(yieldToScroll = true)
    // Inline controls and the page must not sample the same graphics layer recursively.
    val backdrop = if (style.isGlass) rememberMochiBarBackdrop(MochiTheme.colorScheme.surfaceVariant) else null
    Box(modifier, contentAlignment = Alignment.Center) {
        if (backdrop != null) Box(Modifier.matchParentSize().clip(RoundedCornerShape(50))
            .mochiBackdropSource(backdrop).background(MochiTheme.colorScheme.surfaceVariant))
        CompositionLocalProvider(LocalMochiBackdrop provides backdrop) {
            MochiButton(onClick, Modifier.fillMaxWidth(), enabled, style = style, behavior = behavior,
                minHeight = 48.dp, contentPadding = PaddingValues(horizontal = 12.dp)) {
                val color = MochiContentColor.current
                if (icon != null) {
                    Glyph(icon, size = 18.dp, tint = color)
                    Spacer(Modifier.width(6.dp))
                }
                MochiText(label, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

@Composable
fun AppearanceOptions(store: AppStore) {
    val colors = MochiTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        PreferenceMenu(stringResource(Res.string.app_theme_style), store.themeStyle,
            ThemeStyle.entries.associateWith { stringResource(it.label) }, "color-palette") {
            store.themeStyle = it
            store.persistSettings()
        }
        PreferenceMenu(stringResource(Res.string.app_button_style), store.buttonStyle,
            ButtonStyle.entries.associateWith { stringResource(it.label) }, "shapes") {
            store.buttonStyle = it
            store.persistSettings()
        }
        PreferenceMenu(stringResource(Res.string.app_material), store.glassStyle,
            GlassStyle.entries.associateWith { stringResource(it.label) }, "layers") {
            store.glassStyle = it
            store.persistSettings()
        }
        PreferenceMenu(stringResource(Res.string.app_tab_style), store.tabStyle,
            TabStyle.entries.associateWith { stringResource(it.label) }, "apps") {
            store.tabStyle = it
            store.persistSettings()
        }
        SettingSwitch(stringResource(Res.string.app_reduce_transparency), store.reduceTransparency, "layers-2") {
            store.reduceTransparency = it
            store.persistSettings()
        }
        if (!store.glassEnabled && store.glassStyle != GlassStyle.SOLID) {
            MochiText(stringResource(Res.string.app_solid_notice), Modifier.padding(horizontal = 16.dp),
                color = colors.onSurfaceVariant, style = MochiTheme.textStyles.body.copy(fontSize = 13.sp))
        }
        val backdrop = rememberMochiBarBackdrop(colors.surface)
        val art = store.current?.cover ?: store.tracks.firstOrNull { it.cover != null }?.cover
        Box(Modifier.fillMaxWidth().padding(14.dp).height(100.dp).clip(RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().mochiBackdropSource(backdrop)
                .background(Brush.linearGradient(listOf(Color(0xff8155d1), Color(0xfff78176), Color(0xffffc074))))) {
                if (art != null) Art(art, Modifier.matchParentSize(), 0.dp)
            }
            CompositionLocalProvider(LocalMochiBackdrop provides backdrop) {
                val solid = if (MochiTheme.materials.bar == null) Modifier.background(colors.surface, RoundedCornerShape(50)) else Modifier
                MochiGlassSurface(Modifier.padding(horizontal = 14.dp).widthIn(max = 370.dp).fillMaxWidth().then(solid), cornerRadius = 32.dp) {
                    Row(Modifier.padding(start = 18.dp, end = 8.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        val ink = if (MochiTheme.materials.bar != null && backdrop != null) MochiGlassContent.label(LocalMochiGlassDark.current) else colors.onSurface
                        MochiText(stringResource(Res.string.app_preview), Modifier.weight(1f), color = ink,
                            style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.Medium))
                        MusicButton(stringResource(store.buttonStyle.label), {
                            store.buttonStyle = ButtonStyle.entries[(store.buttonStyle.ordinal + 1) % ButtonStyle.entries.size]
                            store.persistSettings()
                        }, Modifier.weight(1.55f), icon = "musical-note")
                    }
                }
            }
        }
    }
}
