package dev.mochiplay.app.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.i18n.*
import dev.mochiplay.lyrics.LyricsDocument
import dev.mochiplay.lyrics.LyricsLine
import dev.mochiplay.lyrics.LyricsPlayback
import dev.mochiplay.lyrics.LyricsStyle
import dev.mochiplay.lyrics.LyricsView
import ui.feice.mochi.basic.MochiActivityIndicator
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiChipDefaults
import ui.feice.mochi.basic.MochiChipGroup
import ui.feice.mochi.basic.MochiSliderDefaults
import ui.feice.mochi.basic.MochiVerticalSlider
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

/** Host-side lyric loading/availability state around the independent [LyricsView] component. */
@Immutable
sealed interface LyricsUiState {
    data object Loading : LyricsUiState
    data class Ready(val document: LyricsDocument) : LyricsUiState
    data class Unavailable(val reason: String? = null) : LyricsUiState
}

/** Optional vocal reduction control shown as the floating right-hand capsule pill (lyrics.png). */
@Immutable
data class VocalControlState(
    val level: Float,
    val enabled: Boolean = true
)

/** Optional capability-gated display toggles for translation, romanization, and text size. */
@Immutable
data class LyricsDisplayOptions(
    val showTranslation: Boolean = true,
    val showRomanization: Boolean = false,
    // Apple Music 7.1.0 `lyrics_line_text_size = 34sp`
    val fontSize: TextUnit = 34.sp,
    val fontFamily: FontFamily? = null,
    val canToggleTranslation: Boolean = false,
    val canToggleRomanization: Boolean = false,
    val canAdjustFontSize: Boolean = true,
    val fonts: dev.mochiplay.lyrics.LyricsFonts? = null,
)

/**
 * Full-bleed Apple Music-aligned lyrics host wrapping `:mochiplay-lyrics`'s [LyricsView].
 * Gives LyricsView a bounded height with ~20dp horizontal padding and zero large inner insets,
 * adds smooth top/bottom fade masks, optional capability-gated display chips, and the optional
 * vertical vocal-control capsule when supported by the active source.
 */
@Composable
fun LyricsPanel(
    state: LyricsUiState,
    playback: State<LyricsPlayback>,
    palette: PlayerThemePalette,
    displayOptions: LyricsDisplayOptions,
    onSeek: ((Long) -> Unit)?,
    modifier: Modifier = Modifier,
    onLongPress: ((LyricsLine) -> Unit)? = null,
    onToggleTranslation: (() -> Unit)? = null,
    onToggleRomanization: (() -> Unit)? = null,
    onCycleFontSize: (() -> Unit)? = null,
    vocalControl: VocalControlState? = null,
    onVocalLevelChange: ((Float) -> Unit)? = null,
    reduceMotion: Boolean = false,
    highContrast: Boolean = false,
    horizontalPadding: Dp = 24.dp,
    controlsVisible: Boolean = true
) {
    val readyDoc = (state as? LyricsUiState.Ready)?.document
    val showChipRow = readyDoc != null && readyDoc.lines.isNotEmpty() && (
        (displayOptions.canToggleTranslation && readyDoc.hasTranslation && onToggleTranslation != null) ||
            (displayOptions.canToggleRomanization && readyDoc.hasRomanization && onToggleRomanization != null) ||
            (displayOptions.canAdjustFontSize && onCycleFontSize != null)
        )

    Box(modifier = modifier.fillMaxSize()) {
        when (state) {
            is LyricsUiState.Loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        MochiActivityIndicator(size = 26.dp, color = palette.onBackgroundMuted)
                        Text(
                            text = text(Res.string.player_lyrics_loading),
                            color = palette.onBackgroundMuted,
                            style = MochiTheme.textStyles.subhead.copy(fontSize = 14.sp, lineHeight = 19.sp)
                        )
                    }
                }
            }

            is LyricsUiState.Unavailable -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = state.reason?.takeIf { it.isNotBlank() } ?: text(Res.string.player_lyrics_empty),
                        color = palette.onBackgroundMuted,
                        style = MochiTheme.textStyles.body.copy(
                            fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
                        )
                    )
                }
            }

            is LyricsUiState.Ready -> {
                if (state.document.lines.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = text(Res.string.player_lyrics_empty),
                            color = palette.onBackgroundMuted,
                            style = MochiTheme.textStyles.body.copy(
                                fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
                            )
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Bounded-height LyricsView with 20dp horizontal padding and smooth edge fade
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                                .drawWithCache {
                                    val mask = Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.06f to Color.Black,
                                        0.86f to Color.Black,
                                        1f to Color.Transparent
                                    )
                                    onDrawWithContent {
                                        drawContent()
                                        drawRect(mask, blendMode = BlendMode.DstIn)
                                    }
                                }
                        ) {
                            SyncedLyrics(
                                document = state.document,
                                playback = playback,
                                onSeek = onSeek,
                                onLongPress = onLongPress,
                                style = LyricsStyle(
                                    showTranslation = displayOptions.showTranslation,
                                    showRomanization = displayOptions.showRomanization,
                                    fontSize = displayOptions.fontSize,
                                    fontFamily = displayOptions.fontFamily ?: FontFamily.SansSerif,
                                    fonts = displayOptions.fonts,
                                    color = palette.onBackground,
                                    reduceMotion = reduceMotion,
                                    highContrast = highContrast
                                ),
                                modifier = Modifier.fillMaxSize().padding(horizontal = horizontalPadding)
                            )
                        }

                        if (showChipRow) {
                            LyricsControlsVisibility(controlsVisible, reduceMotion) {
                                MochiChipGroup(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 4.dp)
                                ) {
                                    if (displayOptions.canToggleTranslation && state.document.hasTranslation && onToggleTranslation != null) {
                                        LyricsOptionChip(
                                            label = text(Res.string.player_lyrics_chip_translation),
                                            active = displayOptions.showTranslation,
                                            palette = palette,
                                            contentDescription = if (displayOptions.showTranslation) text(Res.string.player_lyrics_translation_hide) else text(Res.string.player_lyrics_translation_show),
                                            onClick = onToggleTranslation
                                        )
                                    }
                                    if (displayOptions.canToggleRomanization && state.document.hasRomanization && onToggleRomanization != null) {
                                        LyricsOptionChip(
                                            label = text(Res.string.player_lyrics_chip_romanization),
                                            active = displayOptions.showRomanization,
                                            palette = palette,
                                            contentDescription = if (displayOptions.showRomanization) text(Res.string.player_lyrics_romanization_hide) else text(Res.string.player_lyrics_romanization_show),
                                            onClick = onToggleRomanization
                                        )
                                    }
                                    if (displayOptions.canAdjustFontSize && onCycleFontSize != null) {
                                        LyricsOptionChip(
                                            label = "A",
                                            active = displayOptions.fontSize.value > 34f,
                                            palette = palette,
                                            contentDescription = text(Res.string.player_lyrics_font_size),
                                            onClick = onCycleFontSize
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Optional vertical vocal-reduction pill matching lyrics.png (only when source supports VOCALS)
        if (controlsVisible && vocalControl != null && onVocalLevelChange != null) {
            VocalControlPill(
                state = vocalControl,
                palette = palette,
                onLevelChange = onVocalLevelChange,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = horizontalPadding, bottom = if (showChipRow) 62.dp else 18.dp)
            )
        }
    }
}

// Only the lyrics renderer subscribes to position samples, not the panel or its chips.
@Composable
private fun SyncedLyrics(
    document: LyricsDocument,
    playback: State<LyricsPlayback>,
    onSeek: ((Long) -> Unit)?,
    onLongPress: ((LyricsLine) -> Unit)?,
    style: LyricsStyle,
    modifier: Modifier
) {
    LyricsView(document = document, playback = playback.value, onSeek = onSeek,
        onLongPress = onLongPress, style = style, modifier = modifier)
}

@Composable
private fun LyricsOptionChip(
    label: String,
    active: Boolean,
    palette: PlayerThemePalette,
    contentDescription: String,
    onClick: () -> Unit
) {
    MochiChip(
        label = label,
        selected = active,
        onClick = onClick,
        modifier = Modifier.semantics { this.contentDescription = contentDescription },
        colors = MochiChipDefaults.colors().copy(
            container = palette.pillUnselectedSurface,
            content = palette.onBackground,
            selectedContainer = palette.pillSelectedSurface,
            selectedContent = palette.pillSelectedContent
        )
    )
}

@Composable
private fun VocalControlPill(
    state: VocalControlState,
    palette: PlayerThemePalette,
    onLevelChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        MochiVerticalSlider(
            value = state.level,
            onValueChange = onLevelChange,
            enabled = state.enabled,
            modifier = Modifier.height(100.dp).semantics { contentDescription = text(Res.string.player_vocal_level) },
            colors = MochiSliderDefaults.colors(
                activeTrack = palette.controlActive,
                inactiveTrack = palette.controlTrack
            )
        )
        MicVocalIcon(color = palette.onBackground, size = 20.dp)
    }
}
