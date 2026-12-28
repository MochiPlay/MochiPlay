package dev.mochiplay.app.browse

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.DesktopBarHeight
import dev.mochiplay.app.DesktopBarInset
import dev.mochiplay.app.LocalWindowChrome
import dev.mochiplay.app.RefreshPageBackdropOnChange
import dev.mochiplay.app.WindowDragArea
import ui.feice.mochi.effect.glass.LocalMochiBackdrop
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBarBackdrop
import ui.feice.mochi.theme.MochiTheme

/** Kept as a no-op helper for callers that pass scroll progress. */
@Composable
internal fun rememberCollapseProgress(listState: LazyListState, threshold: Dp = 44.dp): () -> Float = { 0f }

/** Kept as a no-op helper for callers that pass scroll progress. */
@Composable
internal fun rememberCollapseProgress(scrollState: ScrollState, threshold: Dp = 44.dp): () -> Float = { 0f }

/**
 * Edge-to-edge screen shell with pure floating controls (no collapsed title, no progressive blur,
 * no hard top stripe). Material strictly follows Settings (`MochiTheme.materials`).
 *
 * [LocalMochiBackdrop] is provided only to the floating overlay so every button, search capsule,
 * and filter bar refracts the scrolling content beneath with zero feedback cycles.
 */
@Composable
internal fun GlassTopBarScaffold(
    edge: Dp,
    progress: () -> Float = { 0f },
    modifier: Modifier = Modifier,
    title: String = "",
    barHeight: Dp = 54.dp,
    extraTopHeight: Dp = 0.dp,
    showCollapsedTitle: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    floatingBottom: (@Composable () -> Unit)? = null,
    showTopRow: Boolean = leading != null,
    backgroundBrush: androidx.compose.ui.graphics.Brush? = null,
    backdropColor: androidx.compose.ui.graphics.Color? = null,
    topScrim: (@Composable BoxScope.() -> Unit)? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val scheme = MochiTheme.colorScheme
    val glassEnabled = MochiTheme.materials.bar != null
    val backdrop: MochiBackdrop? = if (glassEnabled) rememberMochiBarBackdrop(backdropColor ?: scheme.background) else null
    if (backdrop != null) dev.mochiplay.app.LocalWindowControlPalettes.current?.Page(backdrop)
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // The album palette can resolve and animate after navigation has settled.
    RefreshPageBackdropOnChange(backgroundBrush ?: scheme.background)

    Box(modifier.fillMaxSize()) {
        val bg = if (backgroundBrush != null) Modifier.background(backgroundBrush) else Modifier.background(scheme.background)
        val sourceModifier = if (backdrop != null) {
            Modifier.fillMaxSize().then(bg).mochiBackdropSource(backdrop)
        } else {
            Modifier.fillMaxSize().then(bg)
        }
        Box(sourceModifier, content = content)
        if (topScrim != null) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth(), content = topScrim)
        }

        CompositionLocalProvider(LocalMochiBackdrop provides backdrop) {
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(top = statusTop),
            ) {
                val chrome = LocalWindowChrome.current
                val rowHeight = if (chrome == null) barHeight else DesktopBarHeight
                val rowEdge = if (chrome == null) edge else DesktopBarInset
                if (showTopRow) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(rowHeight)
                            .padding(horizontal = rowEdge),
                    ) {
                        Row(
                            Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (leading != null) leading()
                            WindowDragArea(Modifier.weight(1f).fillMaxHeight())
                            trailing()
                            if (chrome != null) Spacer(Modifier.width(chrome.controlsInset + 10.dp))
                        }
                    }
                }
                if (!showTopRow && floatingBottom == null && chrome != null) {
                    WindowDragArea(Modifier.fillMaxWidth().height(rowHeight))
                }
                if (floatingBottom != null) {
                    floatingBottom()
                }
            }
            overlay()
        }
    }
}
