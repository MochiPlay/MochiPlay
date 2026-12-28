package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.app.Glyph
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiContextMenu
import ui.feice.mochi.basic.MochiDropdown
import ui.feice.mochi.basic.MochiDropdownDefaults
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiIconDropdown
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiItemLayout
import ui.feice.mochi.basic.MochiTrigger
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.LocalTextStyle
import ui.feice.mochi.theme.MochiTheme
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Measure the content pane, not the window: a queue or a sidebar can take part of it. */
internal class BrowseSize(width: Dp, wide: Boolean, val highContrast: Boolean, val reduceMotion: Boolean) {
    val desktop = wide && width >= 600.dp
    val edge = when {
        desktop -> (width * .04f).coerceIn(26.dp, 60.dp)
        width < 360.dp -> 14.dp
        else -> 16.dp
    }
    val gap = if (desktop) 18.dp else 10.dp
    val inner = (width - edge * 2).coerceAtLeast(1.dp)
    fun columns(target: Dp, minimum: Int = 2) = ((inner + gap) / (target + gap)).roundToInt().coerceAtLeast(minimum)
    fun cell(count: Int) = ((inner + gap) / count - gap).coerceAtLeast(1.dp)
    val squareColumns = if (desktop) columns(174.dp, 3) else if (inner > 460.dp) 3 else 2
    val videoColumns = if (desktop) columns(264.dp) else 2
    val square = if (desktop) cell(squareColumns) else (inner * .465f).coerceAtMost(240.dp)
    val portrait = if (desktop) cell(columns(237.dp, 2)) else (inner * .72f).coerceAtMost(340.dp)
    val banner = if (desktop) cell(columns(420.dp)) else (inner * .96f).coerceAtMost(500.dp)
    val songColumn = if (desktop) cell(columns(380.dp)) else (inner * .96f).coerceAtMost(480.dp)
}

internal val LocalBrowseSize = staticCompositionLocalOf<BrowseSize> { error("BrowseScreen provides layout metrics") }
internal val muted: Color @Composable get() = LocalContentColor.current.copy(alpha = if (LocalBrowseSize.current.highContrast) .79f else .60f)
internal val hairline: Color @Composable get() = LocalContentColor.current.copy(alpha = if (LocalBrowseSize.current.highContrast) .32f else .14f)
internal val well: Color @Composable get() = LocalContentColor.current.copy(alpha = .07f)
internal val accent: Color @Composable get() = MochiTheme.colorScheme.primary

internal val rowInset = 8.dp
internal val rowShape = RoundedCornerShape(12.dp)

/** Keep the content on the page grid, borrowing the inner gutter from both margins.
 * The divider sits between hit targets, outside their rounded clip and hover indication. */
@Composable
internal fun BrowseRow(
    modifier: Modifier = Modifier,
    edge: Dp = rowInset,
    interaction: Modifier = Modifier,
    minHeight: Dp = 56.dp,
    dividerStart: Dp? = null,
    dividerColor: Color = hairline,
    content: @Composable RowScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = (edge - rowInset).coerceAtLeast(0.dp))) {
        Row(Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(rowShape).then(interaction)
            .heightIn(min = minHeight).padding(horizontal = rowInset),
            verticalAlignment = Alignment.CenterVertically, content = content)
        if (dividerStart != null) {
            MochiHorizontalDivider(Modifier.padding(start = rowInset + dividerStart, end = rowInset),
                thickness = Dp.Hairline, color = dividerColor)
        }
    }
}

/** Unified Apple Music-aligned large title style used across Home, Library, and sub-pages. */
@Composable
internal fun pageTitleStyle() = MochiTheme.textStyles.largeTitle.copy(
    fontSize = 34.sp,
    lineHeight = 41.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = (-0.4).sp,
)

@Composable
internal fun Label(
    text: String, modifier: Modifier = Modifier, size: Int = 16, color: Color = LocalContentColor.current,
    weight: FontWeight = LocalTextStyle.current.fontWeight ?: FontWeight.Normal, lines: Int = 1, align: TextAlign? = null,
    tabular: Boolean = false,
) {
    val style = LocalTextStyle.current
    Text(
        text, modifier, color = color,
        style = style.copy(fontWeight = weight, fontSize = size.sp, lineHeight = (size * 1.26f).sp,
            textAlign = align ?: style.textAlign,
            fontFeatureSettings = if (tabular) "tnum" else style.fontFeatureSettings),
        maxLines = lines, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun Arrow(back: Boolean = false, tint: Color = muted, size: Dp = 17.dp, modifier: Modifier = Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Glyph("chevron-forward", modifier.scale(if (back != rtl) -1f else 1f, 1f), size, tint)
}

@Composable
internal fun PlayGlyph(size: Dp, tint: Color) {
    Glyph("play", Modifier.offset(x = size * 0.06f), size, tint)
}

@Composable
private fun browsePress() = if (mochiReduceMotion()) {
    MochiButtonDefaults.behavior(pressScale = 1f, follow = 0.dp, maxGrow = 0.dp, yieldToScroll = true)
} else MochiButtonDefaults.behavior(yieldToScroll = true)

@Composable
internal fun BrowseIconButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit,
) {
    val tint = LocalContentColor.current
    val colors = MochiButtonDefaults.colors(MochiButtonStyle.Text).copy(content = tint, disabledContent = tint.copy(alpha = .24f))
    MochiIconButton(onClick, modifier, enabled, style = MochiButtonStyle.Text, colors = colors, size = 48.dp,
        behavior = browsePress(), content = content)
}

@Composable
internal fun BrowseTextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit,
) {
    MochiButton(onClick, modifier, style = MochiButtonStyle.Text, contentPadding = PaddingValues(horizontal = 10.dp),
        minHeight = 48.dp, behavior = browsePress(), content = content)
}

@Composable
internal fun IconAction(
    icon: String, label: String, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current,
    size: Dp = 22.dp, enabled: Boolean = true, onClick: () -> Unit,
) {
    BrowseIconButton(onClick, modifier.semantics { contentDescription = label }, enabled = enabled) {
        Glyph(icon, size = size, tint = if (enabled) tint else tint.copy(alpha = .24f))
    }
}

internal class Choice(val title: String, val icon: String? = null, val selected: Boolean = false, val action: () -> Unit)

private val choiceWidth = 286.dp
private val choiceBehavior = MochiDropdownDefaults.behavior(itemLayout = MochiItemLayout.Ios, liquidCover = false)
private val iconBehavior = MochiDropdownDefaults.iconBehavior().copy(itemLayout = MochiItemLayout.Ios, trigger = MochiTrigger.LongPress)

internal fun List<Choice>.menuItems() = map { choice ->
    MochiItem(
        label = choice.title,
        checked = choice.selected,
        destructive = choice.icon == "trash" || choice.icon == "remove-circle",
        icon = if (choice.icon == null) null else ({ tint -> Glyph(choice.icon, size = 20.dp, tint = tint) }),
    )
}.toImmutableList()

@Composable
internal fun Options(
    choices: List<Choice>, icon: String = "ellipsis-horizontal", label: String = text(Res.string.browse_options),
    modifier: Modifier = Modifier,
) {
    if (choices.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val tint = LocalContentColor.current
    MochiIconDropdown(
        expanded = expanded, onExpandedChange = { expanded = it },
        items = choices.menuItems(), onItemClick = { choices[it].action() },
        selectedIndex = choices.indexOfFirst { it.selected },
        modifier = modifier.semantics { contentDescription = label }.onSecondaryPress { expanded = true },
        behavior = iconBehavior, menuWidth = choiceWidth, size = 48.dp,
        colors = MochiDropdownDefaults.iconDropdownColors(buttonColor = Color.Transparent, buttonContentColor = tint),
    ) { Glyph(icon, size = 22.dp, tint = tint) }
}

/** External controls already draw their own button. Anchor only the open menu, without a second focus target. */
@Composable
internal fun ChoicePopup(expanded: Boolean, choices: List<Choice>, dismiss: () -> Unit) {
    if (!expanded) return
    if (choices.isEmpty()) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    MochiDropdown(
        expanded = true, onExpandedChange = { if (!it) dismiss() },
        items = choices.menuItems(), onItemClick = { choices[it].action() },
        selectedIndex = choices.indexOfFirst { it.selected }, behavior = choiceBehavior, menuWidth = choiceWidth,
        modifier = Modifier.clearAndSetSemantics {}, colors = MochiDropdownDefaults.dropdownColors(buttonColor = Color.Transparent),
        buttonPadding = PaddingValues(0.dp), buttonMinWidth = 1.dp, buttonMinHeight = 1.dp,
    ) {}
}

/** Mochi 0.7 handles long press and accessibility; a desktop secondary press opens the same items at the pointer. */
@Composable
internal fun ChoiceContext(choices: List<Choice>, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var pointer by remember { mutableStateOf<IntOffset?>(null) }
    val items = remember(choices) { choices.menuItems() }
    Box(modifier) {
        MochiContextMenu(
            items = items, onItemClick = { choices[it].action() },
            modifier = if (choices.isEmpty()) Modifier else Modifier.onSecondaryPress { pointer = it },
            enabled = pointer == null, behavior = choiceBehavior, menuWidth = choiceWidth,
            // Keep the menu's own glass and gestures, but avoid a second, full-window live blur on phones.
            blurBackdrop = LocalBrowseSize.current.desktop,
            shape = RoundedCornerShape(8.dp), cornerRadius = 8.dp, content = content,
        )
        pointer?.let { position ->
            Box(Modifier.absoluteOffset { position }) { ChoicePopup(true, choices) { pointer = null } }
        }
    }
}

private fun Modifier.onSecondaryPress(open: (IntOffset) -> Unit) = pointerInput(open) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                val p = event.changes.first().position
                event.changes.forEach { it.consume() }
                open(IntOffset(p.x.roundToInt(), p.y.roundToInt()))
            }
        }
    }
}

/** Right click and touch & hold always lead to the same action. */
@Composable
internal fun Modifier.browseClick(
    label: String? = null, menu: (() -> Unit)? = null, onClick: () -> Unit,
): Modifier {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val secondary = if (menu == null) Modifier else Modifier.onSecondaryPress { menu() }
    val hoverTint = well
    return this.then(secondary).pointerHoverIcon(PointerIcon.Hand)
        .drawWithContent {
            drawContent()
            if (hovered) drawRect(hoverTint)
        }
        .combinedClickable(interactionSource = interactions, indication = LocalIndication.current,
            role = Role.Button, onClickLabel = label, onLongClick = menu,
            onLongClickLabel = if (menu != null) text(Res.string.browse_options) else null, onClick = onClick)
}

@Composable
internal fun SectionTitle(
    title: String, onOpen: (() -> Unit)? = null, trailing: @Composable RowScope.() -> Unit = {},
) {
    val m = LocalBrowseSize.current
    Row(Modifier.fillMaxWidth().padding(start = m.edge - rowInset, end = m.edge).padding(top = 15.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).semantics { heading() }
            .then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier).padding(horizontal = rowInset),
            verticalAlignment = Alignment.CenterVertically) {
            Label(title, Modifier.weight(1f, fill = false), if (m.desktop) 22 else 20, weight = FontWeight.Bold, lines = 2)
            if (onOpen != null) {
                Spacer(Modifier.width(4.dp))
                Arrow(size = 18.dp)
            }
        }
        trailing()
    }
}

/** On desktop, use the same panel width for the paging step and for sizing the cards. */
@Composable
internal fun Shelf(
    title: String?, count: Int, width: Dp, onOpen: (() -> Unit)? = null,
    content: @Composable (Int) -> Unit,
) {
    if (count == 0) return
    val m = LocalBrowseSize.current
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val page = ((m.inner + m.gap) / (width + m.gap)).roundToInt().coerceAtLeast(1)
    fun pageBy(direction: Int) {
        val target = (state.firstVisibleItemIndex + direction * page).coerceIn(0, count - 1)
        scope.launch {
            if (m.reduceMotion) state.scrollToItem(target) else state.animateScrollToItem(target)
        }
    }
    Column {
        if (title != null) SectionTitle(title, onOpen) {
            if (m.desktop && page < count) {
                Row(Modifier.offset(x = 9.dp)) {
                    listOf(-1, 1).forEach { direction ->
                        val back = direction < 0
                        val enabled = if (back) state.canScrollBackward else state.canScrollForward
                        BrowseIconButton({ pageBy(direction) }, Modifier.size(48.dp).semantics {
                            contentDescription = if (back) text(Res.string.browse_previous_page) else text(Res.string.browse_next_page)
                        }, enabled = enabled) {
                            Box(Modifier.size(30.dp).background(well, CircleShape), contentAlignment = Alignment.Center) {
                                Arrow(back, LocalContentColor.current, modifier = Modifier.offset(x = if (back) (-1).dp else 1.dp))
                            }
                        }
                    }
                }
            }
        }
        LazyRow(Modifier.fillMaxWidth(), state = state, contentPadding = PaddingValues(horizontal = m.edge),
            horizontalArrangement = Arrangement.spacedBy(m.gap)) {
            items(count) { index -> Box(Modifier.width(width)) { content(index) } }
        }
    }
}

/** A lazy vertical grid sharing the page scroll; no nested vertical scrolling. */
internal fun <T> LazyListScope.tiles(
    items: List<T>, m: BrowseSize, columns: Int, spacing: Dp = 16.dp, edge: Dp = m.edge,
    content: @Composable (T) -> Unit,
) {
    items((items.size + columns - 1) / columns) { row ->
        Row(Modifier.fillMaxWidth().padding(horizontal = edge).padding(bottom = spacing),
            horizontalArrangement = Arrangement.spacedBy(m.gap)) {
            repeat(columns) { column ->
                Box(Modifier.weight(1f)) { items.getOrNull(row * columns + column)?.let { content(it) } }
            }
        }
    }
}

@Composable
internal fun EmptyPage(icon: String, title: String, subtitle: String = "", actions: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 66.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph(icon, size = 52.dp, tint = muted)
        Label(title, size = 21, weight = FontWeight.Bold, lines = 3, align = TextAlign.Center)
        if (subtitle.isNotBlank()) Label(subtitle, size = 15, color = muted, lines = 5, align = TextAlign.Center)
        Column(Modifier.padding(top = 12.dp).widthIn(max = 320.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            actions()
        }
    }
}

@Composable
internal fun NavLine(label: String, icon: String, subtitle: String = "", tabularSubtitle: Boolean = false, onClick: () -> Unit) {
    BrowseRow(interaction = Modifier.browseClick(onClick = onClick), dividerStart = 42.dp) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { Glyph(icon, size = 23.dp) }
        Spacer(Modifier.width(14.dp))
        Label(label, Modifier.weight(1f).padding(vertical = 8.dp), size = 18, lines = 2)
        if (subtitle.isNotBlank()) Label(subtitle, Modifier.padding(start = 8.dp), size = 14, color = muted, tabular = tabularSubtitle)
        Spacer(Modifier.width(5.dp))
        Arrow()
    }
}
