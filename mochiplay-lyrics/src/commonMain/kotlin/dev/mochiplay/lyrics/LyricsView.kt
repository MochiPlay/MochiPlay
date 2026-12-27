package dev.mochiplay.lyrics

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.mochiplay.lyrics.resources.Res
import dev.mochiplay.lyrics.resources.instrumental_break
import dev.mochiplay.lyrics.resources.play_from_line
import dev.mochiplay.lyrics.resources.select_lyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.sin

// Official Apple Music 7.1.0 Android animation curves:
// `Lkka.i0` = PathInterpolator(0.25f, 0.1f, 0.25f, 1.0f) — smooth scroll & transition settle
// `PlayerLyricsViewFragment.i1` = PathInterpolator(0.75f, 0.0f, 0.25f, 1.0f) — highlight focus emphasis
private val AppleScrollEasing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1.0f)
private val AppleFocusEasing = CubicBezierEasing(0.75f, 0.0f, 0.25f, 1.0f)

/**
 * Transparent, virtualized lyrics viewport. Provide a bounded height and remember the parsed
 * document across position updates. Null callbacks remove the corresponding interactions.
 */
@Composable
fun LyricsView(
    document: LyricsDocument,
    playback: LyricsPlayback,
    onSeek: ((Long) -> Unit)? = null,
    onLongPress: ((LyricsLine) -> Unit)? = null,
    style: LyricsStyle = LyricsStyle(),
    modifier: Modifier = Modifier,
) = key(document) {
    val timeline = remember { Timeline(document, playback) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = timeline.focus.anchor)
    var visible by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf(false) }
    val scrolling = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) browsing = true
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(visible, playback) {
        if (!visible || !document.isSynced) return@LaunchedEffect
        timeline.update(playback)
        while (playback.advancing) {
            val wait = timeline.untilFrameMs()
            if (wait == Long.MAX_VALUE) break
            if (wait > 0) delay((wait / playback.speed).toLong())
            // Some hosts use a different time origin for their Compose frame clock.
            withFrameNanos { timeline.update(playback) }
        }
    }
    LaunchedEffect(browsing) {
        if (browsing && document.isSynced) {
            snapshotFlow { list.isScrollInProgress }.collectLatest { moving ->
                if (!moving) {
                    delay(2_500)
                    browsing = false
                }
            }
        }
    }
    val focus = timeline.focus
    val hasDuet = remember(document) { document.lines.any { it.side == LyricsSide.Right } }
    LaunchedEffect(focus.anchor, browsing, style.reduceMotion) {
        if (browsing || !document.isSynced) return@LaunchedEffect
        val anchor = focus.anchor
        val target = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchor }
        if (style.reduceMotion || target == null) list.scrollToItem(anchor)
        else if (target.offset != 0) {
            list.animateScrollBy(
                target.offset.toFloat(),
                tween(durationMillis = 520, easing = AppleScrollEasing),
            )
        }
    }
    BoxWithConstraints(
        modifier.fillMaxSize().onGloballyPositioned { visible = !it.boundsInWindow().isEmpty },
    ) {
        val top = if (document.isSynced) maxHeight * .16f else 16.dp
        val bottom = if (document.isSynced) (maxHeight - top - 56.dp).coerceAtLeast(20.dp) else 28.dp
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrolling),
            state = list,
            contentPadding = PaddingValues(top = top, bottom = bottom),
        ) {
            itemsIndexed(timeline.rows) { index, row ->
                val active = index in focus.singing
                if (row.line == null) {
                    Interlude(row, timeline.time, active, style)
                } else {
                    LyricRow(
                        line = row.line,
                        time = timeline.time,
                        active = active,
                        distance = abs(focus.anchor - index),
                        hasDuet = hasDuet,
                        browsing = browsing || !document.isSynced,
                        style = style,
                        onSeek = onSeek?.let { seek -> { ms -> browsing = false; seek(ms) } },
                        onLongPress = onLongPress,
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricRow(
    line: LyricsLine,
    time: LongState,
    active: Boolean,
    distance: Int,
    hasDuet: Boolean,
    browsing: Boolean,
    style: LyricsStyle,
    onSeek: ((Long) -> Unit)?,
    onLongPress: ((LyricsLine) -> Unit)?,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val reading = browsing || hovered || pressed || line.startMs == null
    val intensity = when {
        active || hovered || line.startMs == null -> 1f
        reading || style.highContrast -> 0.80f
        // Match the unlit mask before the first word so focus never dims an incoming line.
        line.words.isNotEmpty() -> 0.18f
        distance == 0 -> 0.62f
        distance == 1 -> 0.44f
        distance == 2 -> 0.30f
        else -> 0.22f
    }
    val opacity by animateFloatAsState(
        targetValue = intensity,
        // The syllable mask already fades each word; a second entrance fade hides the first beat.
        animationSpec = if (style.reduceMotion || (active && line.words.isNotEmpty())) snap()
            else tween(durationMillis = 500, easing = AppleFocusEasing),
    )
    val right = line.side == LyricsSide.Right
    val backing = line.voice == LyricsVoice.Background
    // Apple Music 7.1.0: `lyrics_line_scale_highlight = 1.0`, `lyrics_line_scale_normal = 0.98`
    val scale by animateFloatAsState(
        targetValue = when {
            style.reduceMotion -> 1f
            pressed -> 0.95f
            active || reading -> 1f
            else -> 0.98f
        },
        animationSpec = if (style.reduceMotion) snap() else tween(durationMillis = 500, easing = AppleFocusEasing),
    )
    // Player lyrics: Title0Emphasized, Title2ShortEmphasized, Title3Emphasized and SubheadBoldShort.
    val scaleSize = style.fontSize.value / 34f
    val static = line.startMs == null
    val baseSize = when {
        static -> (17f * scaleSize).sp
        backing -> (22f * scaleSize).sp
        else -> style.fontSize
    }
    val annotationSize = ((if (backing) 14f else 20f) * scaleSize).sp
    val weight = if (static) FontWeight.Normal else FontWeight.Bold
    val main = style.typeset(line.text, line.language, baseSize, weight)
    val mainStyle = TextStyle(
        color = style.color,
        fontSize = baseSize,
        fontFamily = main.family ?: FontFamily.SansSerif,
        localeList = main.locales,
        lineHeight = 1.18.em,
        letterSpacing = (-0.015).em,
        fontWeight = weight,
        textAlign = if (right) TextAlign.Right else TextAlign.Left,
        textDirection = TextDirection.Content,
    )
    val actions = lineActions(line, interaction, onSeek, onLongPress)
    // Apple Music 7.1.0: `lyrics_karaoke_duet_line_width_percent = 0.85`
    val widthFraction = if (hasDuet) 0.85f else 1f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(actions)
            .padding(
                top = if (backing) 14.dp else 10.dp,
                bottom = 14.dp,
            ),
        contentAlignment = if (right) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(widthFraction)
                .heightIn(min = 44.dp)
                .semantics(mergeDescendants = true) { if (line.startMs != null) selected = active }
                .graphicsLayer {
                    alpha = opacity
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(if (right) 1f else 0f, 0.5f)
                    // Intentionally NO TileMode.Decal BlurEffect here: Android HW renderEffect blurs
                    // leave ghosting/clipping seams at item bounds during scroll.
                },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SingingText(line, time, active, mainStyle, style, text = main.text)
            if (style.showRomanization && line.romanization != null) {
                AnnotationText(line.romanization, line.romanizationLanguage, annotationSize, mainStyle, style, 0.72f)
            }
            if (style.showTranslation && line.translation != null) {
                AnnotationText(line.translation, line.translationLanguage, annotationSize, mainStyle, style, 0.80f)
            }
        }
    }
}

@Composable
private fun AnnotationText(
    value: String, language: String?, size: androidx.compose.ui.unit.TextUnit,
    main: TextStyle, style: LyricsStyle, alpha: Float,
) {
    val annotation = style.typeset(value, language, size, FontWeight.Bold)
    BasicText(
        annotation.text,
        Modifier.fillMaxWidth(),
        style = main.copy(
            fontSize = size,
            fontFamily = annotation.family ?: FontFamily.SansSerif,
            localeList = annotation.locales,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.em,
            color = style.color.copy(alpha = style.color.alpha * if (style.highContrast) 1f else alpha),
        ),
    )
}

@Composable
private fun lineActions(
    line: LyricsLine,
    interaction: MutableInteractionSource,
    onSeek: ((Long) -> Unit)?,
    onLongPress: ((LyricsLine) -> Unit)?,
): Modifier {
    val longPress by rememberUpdatedState(onLongPress)
    val selectLabel = if (onLongPress != null) stringResource(Res.string.select_lyrics) else null
    val menu = if (onLongPress == null) Modifier else Modifier.pointerInput(line) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    longPress?.invoke(line)
                }
            }
        }
    }
    return when {
        onSeek != null && line.startMs != null -> menu.combinedClickable(
            interactionSource = interaction,
            indication = null,
            onClickLabel = stringResource(Res.string.play_from_line),
            onLongClickLabel = selectLabel,
            onLongClick = onLongPress?.let { { it(line) } },
            onClick = { onSeek(line.startMs) },
        )
        onLongPress != null -> menu.semantics {
            onLongClick(selectLabel) { onLongPress(line); true }
        }.pointerInput(line) {
            detectTapGestures(onLongPress = { longPress?.invoke(line) })
        }
        else -> Modifier
    }
}

@Composable
private fun Interlude(row: Timeline.Row, time: LongState, active: Boolean, style: LyricsStyle) {
    val label = stringResource(Res.string.instrumental_break)
    // Official Apple Music 7.1.0: `lyrics_instrumental_dot_size = 10dp`, `margin_horiz = 6dp`
    Canvas(Modifier.fillMaxWidth().height(52.dp).semantics { contentDescription = label }) {
        val span = (row.end - row.start).coerceAtLeast(1L)
        val progress = if (active) ((time.longValue - row.start).toFloat() / span).coerceIn(0f, 1f) else 0f
        repeat(3) { index ->
            val pulse = if (style.reduceMotion || !active) 0f else sin((progress * 6f - index * 0.45f) * 3.14159f)
            val fill = (progress * 3f - index).coerceIn(0f, 1f)
            drawCircle(
                style.color,
                radius = (5f + pulse * 1.0f).dp.toPx(),
                center = Offset((6 + 18 * index).dp.toPx(), size.height / 2),
                alpha = if (active) 0.36f + 0.64f * fill else 0.25f,
            )
        }
    }
}
