package dev.mochiplay.app.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.Glyph
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.icons.MochiIonicon

@Composable
fun PlaySolidIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp
) {
    Glyph(name = "play", modifier = modifier, size = size, tint = color, filled = true)
}

@Composable
fun PauseSolidIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp
) {
    Glyph(name = "pause", modifier = modifier, size = size, tint = color, filled = true)
}

@Composable
fun NextSolidIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp
) {
    Glyph(name = "fast-forward", modifier = modifier, size = size, tint = color, filled = true)
}

@Composable
fun PreviousSolidIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp
) {
    Glyph(name = "rewind", modifier = modifier, size = size, tint = color, filled = true)
}

@Composable
fun StarIcon(
    filled: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp
) {
    Glyph(name = "star", modifier = modifier, size = size, tint = color, filled = filled)
}

@Composable
fun MoreDotsIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp
) {
    // Filled falls back to 1.5x stroke so the r=1 circles render as solid dots; optical=false
    // prevents IconStore from inflating the flat row of dots by ~1.29x.
    MochiIonicon(
        name = "ellipsis",
        modifier = modifier,
        style = MochiIconStyle.Filled,
        tint = color,
        size = size,
        optical = false
    )
}

@Composable
fun SpeakerLowIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp
) {
    // Compensate for IconStore's optical upscaling of the narrow wave-free speaker (sc~1.29)
    // so its cone visually matches SpeakerHighIcon's volume-2@fill cone (sc~0.94) beside the slider.
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Glyph(name = "volume", size = size * 0.78f, tint = color, filled = true)
    }
}

@Composable
fun SpeakerHighIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 17.dp
) {
    Glyph(name = "volume-2", modifier = modifier, size = size, tint = color, filled = true)
}

/** Speech-bubble lyrics icon with double quotes matching Apple Music's lyrics toggle. */
@Composable
fun LyricsBubbleIcon(
    filled: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 23.dp
) {
    if (filled) {
        Glyph(name = "message-square", modifier = modifier, size = size, tint = color, filled = true)
    } else {
        // message-square-quote has no @fill variant; Filled uses 1.5x stroke to match OutputRouteIcon
        // and QueueIcon weight in the bottom player toolbar.
        Glyph(name = "message-square-quote", modifier = modifier, size = size, tint = color, filled = true)
    }
}

/** Lyrics icon variant that draws contrasting quote marks inside a solid bubble. */
@Composable
fun LyricsActiveIcon(
    bubbleColor: Color,
    quoteColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 23.dp
) {
    // Composite native message-square@fill + outline quote because message-square-quote@fill
    // does not exist in mochi-icons 0.7.0. optical=true on the bubble keeps its scale (0.866)
    // identical to LyricsBubbleIcon when toggling active state.
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        MochiIonicon(
            name = "message-square",
            style = MochiIconStyle.Filled,
            tint = bubbleColor,
            size = size,
            optical = true
        )
        MochiIonicon(
            name = "quote",
            modifier = Modifier.offset(y = -size * 0.05f),
            style = MochiIconStyle.Outline,
            tint = quoteColor,
            size = size * 0.40f,
            optical = false
        )
    }
}

@Composable
fun OutputRouteIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 23.dp
) {
    Glyph("speaker", modifier, size, tint = color, filled = false)
}

/** Three bulleted horizontal lines matching Apple Music's queue button. */
@Composable
fun QueueIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 23.dp
) {
    // Filled falls back to 1.5x stroke so bulleted lines match OutputRouteIcon and LyricsBubbleIcon.
    Glyph(name = "list", modifier = modifier, size = size, tint = color, filled = true)
}

@Composable
fun ShuffleIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    Glyph(name = "shuffle", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun RepeatIcon(
    color: Color,
    single: Boolean = false,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    Glyph(
        name = if (single) "repeat-1" else "repeat",
        modifier = modifier,
        size = size,
        tint = color,
        filled = false
    )
}

@Composable
fun AutoplayIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    Glyph(name = "infinity", modifier = modifier, size = size, tint = color, filled = false)
}

/** Overlapping dual-circle transition/crossfade glyph. */
@Composable
fun CrossfadeIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    Glyph(name = "blend", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun DragHandleIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    // Canonical Lucide name for "reorder-three" used in PlaylistDetail.
    Glyph(name = "menu", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun PlusIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    Glyph(name = "plus", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun HistoryIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp
) {
    // Canonical Lucide name for the "history" alias.
    Glyph(name = "rotate-ccw-clock", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun CheckIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp
) {
    Glyph(name = "check", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun CloseIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp
) {
    Glyph(name = "x", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun ExpandIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp
) {
    Glyph(name = "maximize-2", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun ChevronDownIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp
) {
    Glyph(name = "chevron-down", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun MicVocalIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    Glyph(name = "mic-vocal", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun MusicNotePlaceholderIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp
) {
    // Canonical Lucide name for "musical-notes" used in Visuals.kt Art() placeholder.
    Glyph(name = "eighth-notes", modifier = modifier, size = size, tint = color, filled = true)
}

@Composable
fun TrashIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp
) {
    Glyph(name = "trash", modifier = modifier, size = size, tint = color, filled = false)
}

@Composable
fun RepeatBadgeDotIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 10.dp
) {
    RepeatIcon(color = color, single = false, modifier = modifier, size = size)
}
