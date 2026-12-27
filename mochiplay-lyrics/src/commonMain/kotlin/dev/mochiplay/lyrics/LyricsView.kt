package dev.mochiplay.lyrics

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.mochiplay.lyrics.resources.Res
import dev.mochiplay.lyrics.resources.instrumental_break
import dev.mochiplay.lyrics.resources.play_from_line
import dev.mochiplay.lyrics.resources.select_lyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.sin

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
    LaunchedEffect(focus.anchor, browsing, style.reduceMotion) {
        if (browsing || !document.isSynced) return@LaunchedEffect
        val anchor = focus.anchor
        val target = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchor }
        if (style.reduceMotion || target == null) list.scrollToItem(anchor)
        else if (target.offset != 0) list.animateScrollBy(target.offset.toFloat(), spring(.93f, 155f))
    }
    BoxWithConstraints(
        modifier.fillMaxSize().onGloballyPositioned { visible = !it.boundsInWindow().isEmpty },
    ) {
        val top = if (document.isSynced) maxHeight * .14f else 14.dp
        val bottom = if (document.isSynced) (maxHeight - top - 48.dp).coerceAtLeast(16.dp) else 24.dp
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
        reading || style.highContrast -> .78f
        distance == 0 -> .60f
        distance == 1 -> .47f
        distance == 2 -> .34f
        else -> .24f
    }
    val opacity by animateFloatAsState(
        intensity,
        if (style.reduceMotion) snap() else spring(.95f, 245f),
    )
    val right = line.side == LyricsSide.Right
    val backing = line.voice == LyricsVoice.Background
    val scale by animateFloatAsState(
        when {
            style.reduceMotion -> 1f
            pressed -> .93f
            active || reading -> 1f
            else -> .955f
        },
        spring(.85f, 240f),
    )
    val baseSize = style.fontSize * (if (backing) .74f else 1f)
    val mainStyle = TextStyle(
        color = style.color,
        fontSize = baseSize,
        localeList = remember(line) { line.language?.let(::LocaleList) },
        lineHeight = 1.21.em,
        letterSpacing = (-.018).em,
        fontWeight = if (backing) FontWeight.SemiBold else FontWeight.Bold,
        textAlign = if (right) TextAlign.Right else TextAlign.Left,
        textDirection = TextDirection.Content,
    )
    val actions = lineActions(line, interaction, onSeek, onLongPress)
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) { if (line.startMs != null) selected = active }
            .then(actions)
            .graphicsLayer {
                alpha = opacity
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(if (right) 1f else 0f, .5f)
                val blur = if (style.reduceMotion || style.highContrast || reading) 0f
                    else ((.62f - opacity) * 5f).coerceIn(0f, 1.9f).dp.toPx()
                renderEffect = if (blur > .15f) BlurEffect(blur, blur, TileMode.Decal) else null
            }
            .padding(vertical = if (backing) 5.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        SingingText(line, time, active, mainStyle, style)
        if (style.showRomanization && line.romanization != null) {
            BasicText(
                line.romanization,
                Modifier.fillMaxWidth(),
                style = mainStyle.copy(
                    fontSize = baseSize * .57f,
                    localeList = remember(line) { line.romanizationLanguage?.let(::LocaleList) },
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.em,
                    color = style.color.copy(alpha = style.color.alpha * if (style.highContrast) 1f else .77f),
                ),
            )
        }
        if (style.showTranslation && line.translation != null) {
            BasicText(
                line.translation,
                Modifier.fillMaxWidth(),
                style = mainStyle.copy(
                    fontSize = baseSize * .66f,
                    localeList = remember(line) { line.translationLanguage?.let(::LocaleList) },
                    fontWeight = FontWeight.SemiBold,
                    color = style.color.copy(alpha = style.color.alpha * if (style.highContrast) 1f else .83f),
                ),
            )
        }
    }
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
    Canvas(Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = label }) {
        val progress = if (active) (time.longValue - row.start).toFloat() / (row.end - row.start) else 0f
        repeat(3) { index ->
            val pulse = if (style.reduceMotion || !active) 0f else sin((progress * 8f - index * .45f) * 3.14159f)
            val fill = (progress * 3f - index).coerceIn(0f, 1f)
            drawCircle(
                style.color,
                radius = (4f + pulse * .75f).dp.toPx(),
                center = Offset((6 + 15 * index).dp.toPx(), size.height / 2),
                alpha = if (active) .4f + .6f * fill else .25f,
            )
        }
    }
}
