package dev.mochiplay.app.offline

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.app.AppStore
import dev.mochiplay.app.Art
import dev.mochiplay.app.DialogId
import dev.mochiplay.app.Glyph
import dev.mochiplay.app.MusicButton
import dev.mochiplay.app.PageId
import dev.mochiplay.app.topBarContentPadding
import dev.mochiplay.app.browse.Arrow
import dev.mochiplay.app.browse.BrowseIconButton
import dev.mochiplay.app.browse.BrowseRow
import dev.mochiplay.app.browse.rowInset
import dev.mochiplay.app.browse.BrowseTextButton
import dev.mochiplay.app.browse.Choice
import dev.mochiplay.app.browse.ChoicePopup
import dev.mochiplay.app.browse.IconAction
import dev.mochiplay.app.browse.Options
import dev.mochiplay.app.browse.browseClick
import dev.mochiplay.app.settings.SettingSwitch
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Track
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiBarGroup
import ui.feice.mochi.basic.MochiBarGroupDropdownItem
import ui.feice.mochi.basic.MochiBarGroupItem
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogScrollContent
import ui.feice.mochi.basic.MochiProgressBar
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiStepSlider
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.roundToLong

// Mochi buttons use one line unless the content explicitly requests multiple lines.
private const val StorageTextLines = 12
private const val MB = 1024L * 1024
private val limits = listOf(128L, 512L, 2048L, 5120L, 10240L, 32768L).map { it * MB }

private fun sizeText(bytes: Long): String {
    val (unit, suffix) = when {
        bytes >= MB * 1024 -> MB * 1024 to Res.string.offline_gigabytes
        bytes >= MB -> MB to Res.string.offline_megabytes
        bytes >= 1024 -> 1024L to Res.string.offline_kilobytes
        else -> 1L to Res.string.offline_bytes
    }
    val tenths = (bytes.toDouble() / unit * 10).roundToLong()
    val amount = if (tenths % 10L == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    return text(suffix, amount)
}

private fun AudioVariant.title() = label ?: format.quality?.label ?: format.codec

private sealed interface Prompt {
    data object Settings : Prompt
    data class Remove(val track: Track) : Prompt
    data object Clear : Prompt
    data object CancelAll : Prompt
}

@Composable
fun DownloadsScreen(store: AppStore, wide: Boolean, modifier: Modifier = Modifier, bottomPadding: Dp = 0.dp) {
    val downloads = store.downloads
    val rows by downloads.items.collectAsState()
    val space by downloads.storage.collectAsState()
    val pending = rows.filter { it.pending }
    val saved = rows.filterNot { it.pending }
    val playable = rows.filter { it.saved != null && store.can(Action.OFFLINE_PLAY, it.track) }.map { it.track }
    var prompt by remember(store.provider, store.source.account, store.source.region) { mutableStateOf<Prompt?>(null) }
    var dialogVisible by remember(store.provider, store.source.account, store.source.region) { mutableStateOf(false) }
    fun show(action: Prompt) {
        prompt = action
        dialogVisible = true
    }
    val colors = MochiTheme.colorScheme
    val styles = MochiTheme.textStyles
    val primary = colors.primary
    val muted = LocalContentColor.current.copy(alpha = if (store.highContrast) .8f else .62f)
    val active = pending.any { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.WAITING }
    val paused = pending.any { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
    fun play(track: Track) {
        if (downloads.file(track) != null) store.play(track, playable)
        else store.toast(text(Res.string.offline_play_error))
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val desktop = wide && maxWidth >= 600.dp
        val edge = if (desktop) (maxWidth * .04f).coerceIn(26.dp, 60.dp) else if (maxWidth < 360.dp) 14.dp else 16.dp
        val barColors = MochiButtonDefaults.barColors()
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val collapse = dev.mochiplay.app.browse.rememberCollapseProgress(listState)
        var moreOpen by remember { mutableStateOf(false) }
        dev.mochiplay.app.browse.GlassTopBarScaffold(
            edge = edge,
            progress = collapse,
            title = text(Res.string.offline_downloaded),
            leading = {
                MochiBarIconButton(
                    onClick = { store.back() },
                    colors = barColors,
                    modifier = Modifier.semantics { contentDescription = text(Res.string.offline_back) },
                ) { Arrow(true, LocalContentColor.current, 22.dp) }
            },
            trailing = {
                if (rows.isNotEmpty()) {
                    val menuChoices = buildList {
                        if (active) add(Choice(text(Res.string.offline_pause_all), "pause") { downloads.pauseAll() })
                        if (paused) add(Choice(text(Res.string.offline_resume_all), "play") { downloads.resumeAll() })
                        if (pending.isNotEmpty()) add(Choice(text(Res.string.offline_cancel_all), "remove-circle") { show(Prompt.CancelAll) })
                        add(Choice(text(Res.string.offline_clear), "trash") { show(Prompt.Clear) })
                    }
                    val menuItems = remember(menuChoices) {
                        menuChoices.map { choice ->
                            ui.feice.mochi.basic.MochiItem(
                                label = choice.title,
                                destructive = choice.icon == "trash" || choice.icon == "remove-circle",
                                icon = choice.icon?.let { icon -> { tint -> Glyph(icon, size = 20.dp, tint = tint) } },
                            )
                        }.let { it.toImmutableList() }
                    }
                    MochiBarGroup(colors = barColors) {
                        MochiBarGroupItem(
                            onClick = { show(Prompt.Settings) },
                            modifier = Modifier.semantics { contentDescription = text(Res.string.offline_settings) },
                        ) { Glyph("options", size = 20.dp) }
                        MochiBarGroupDropdownItem(
                            expanded = moreOpen,
                            onExpandedChange = { moreOpen = it },
                            items = menuItems,
                            onItemClick = { menuChoices[it].action() },
                            modifier = Modifier.semantics { contentDescription = text(Res.string.offline_more) },
                        ) { Glyph("ellipsis-horizontal", size = 20.dp) }
                    }
                } else {
                    MochiBarIconButton(
                        onClick = { show(Prompt.Settings) },
                        colors = barColors,
                        modifier = Modifier.semantics { contentDescription = text(Res.string.offline_settings) },
                    ) { Glyph("options", size = 20.dp) }
                }
            },
        ) {
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val listEdge = edge - rowInset
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(listEdge, statusTop + topBarContentPadding(64.dp), listEdge, bottomPadding + 24.dp)) {
            item {
                Text(text(Res.string.offline_downloaded), Modifier.padding(horizontal = rowInset).semantics { heading() }, style = dev.mochiplay.app.browse.pageTitleStyle(),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val fraction = (space.used.toFloat() / space.budget).coerceIn(0f, 1f)
                val place = space.directories[space.directory] ?: text(Res.string.offline_location_unavailable)
                val amount = sizeText(space.used)
                val budget = sizeText(space.budget)
                val remaining = space.available?.let { sizeText(it) }
                MochiButton(onClick = { show(Prompt.Settings) }, style = MochiButtonStyle.Tonal,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = rowInset).padding(top = 10.dp, bottom = 12.dp),
                    contentPadding = PaddingValues(16.dp), cornerRadius = 16.dp,
                    behavior = MochiButtonDefaults.behavior(yieldToScroll = true)) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(place, Modifier.weight(1f), color = colors.onSurface, maxLines = StorageTextLines,
                                overflow = TextOverflow.Ellipsis,
                                style = styles.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text(Res.string.offline_used_total, amount, budget), color = muted, maxLines = StorageTextLines,
                                    style = styles.bodyLarge.copy(fontSize = 14.sp))
                                Spacer(Modifier.width(6.dp))
                                Arrow(tint = muted, size = 15.dp)
                            }
                        }
                        MochiProgressBar(fraction, Modifier.padding(vertical = 10.dp), height = 6.dp,
                            color = if (space.used > space.budget) colors.error else primary,
                            trackColor = muted.copy(alpha = .18f))
                        val policy = if (store.wifiOnly) text(Res.string.offline_wifi_only) else text(Res.string.offline_cellular_allowed)
                        val usage = if (remaining == null) policy else text(Res.string.offline_storage_summary, policy, remaining)
                        Text(usage, color = muted, maxLines = StorageTextLines, style = styles.bodyLarge.copy(fontSize = 13.sp))
                        if (space.used > space.budget) Text(text(Res.string.offline_limit_reached),
                            color = colors.error, style = styles.bodyLarge, maxLines = StorageTextLines)
                        space.error?.let { Text(it, color = colors.error, style = styles.bodyLarge, maxLines = StorageTextLines) }
                    }
                }
            }
            if (rows.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(horizontal = rowInset).padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph("arrow-down-circle", size = 56.dp, tint = muted, filled = false)
                    Spacer(Modifier.height(16.dp))
                    Text(text(Res.string.offline_empty), style = styles.titleLarge.copy(fontSize = 20.sp, lineHeight = 24.sp,
                        fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center))
                    Spacer(Modifier.height(6.dp))
                    Text(text(Res.string.offline_empty_detail), color = muted, style = styles.bodyLarge.copy(textAlign = TextAlign.Center))
                    if (store.can(Action.SEARCH)) MusicButton(text(Res.string.offline_search), { store.go(PageId.SEARCH) },
                        Modifier.padding(top = 20.dp).widthIn(max = 240.dp), icon = "search")
                }
            }
            for (group in listOf(pending, saved)) {
                if (group.isEmpty()) continue
                val queue = group === pending
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = rowInset).heightIn(min = 52.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (queue) text(Res.string.offline_queue) else text(Res.string.offline_music),
                            Modifier.weight(1f).semantics { heading() }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = styles.titleLarge.copy(fontSize = 21.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold))
                        if (queue && (active || paused)) {
                            val label = if (active) text(Res.string.offline_pause_all) else text(Res.string.offline_resume_all)
                            QueueButton(label, if (active) "pause" else "play") {
                                if (active) downloads.pauseAll() else downloads.resumeAll()
                            }
                        }
                        if (!queue && playable.isNotEmpty()) QueueButton(text(Res.string.offline_play_all), "play") { play(playable.first()) }
                    }
                }
                itemsIndexed(group, key = { _, row -> row.track.ref.toString() }) { index, row ->
                    DownloadRow(store, row, desktop, index < group.lastIndex, { play(row.track) }, { show(Prompt.Remove(row.track)) })
                }
            }
        }
        }
    }
    val dismiss = { dialogVisible = false }
    when (val action = prompt) {
        Prompt.Settings -> StorageDialog(store, space, dialogVisible, dismiss)
        is Prompt.Remove -> Confirm(dialogVisible, text(Res.string.offline_remove_question),
            text(Res.string.offline_remove_detail, action.track.title), dismiss) { downloads.remove(action.track) }
        Prompt.Clear -> Confirm(dialogVisible, text(Res.string.offline_clear_question),
            text(Res.string.offline_clear_detail), dismiss) { downloads.removeAll() }
        Prompt.CancelAll -> Confirm(dialogVisible, text(Res.string.offline_cancel_question),
            text(Res.string.offline_cancel_detail), dismiss) { downloads.cancelAll() }
        null -> Unit
    }
}

@Composable
private fun QueueButton(label: String, icon: String, onClick: () -> Unit) {
    BrowseTextButton(onClick) {
        Glyph(icon, size = 15.dp, tint = MochiTheme.colorScheme.primary)
        Text(label, style = MochiTheme.textStyles.subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DownloadRow(store: AppStore, row: DownloadItem, wide: Boolean, divider: Boolean, play: () -> Unit, remove: () -> Unit) {
    val track = row.track
    val downloads = store.downloads
    val colors = MochiTheme.colorScheme
    val styles = MochiTheme.textStyles
    val primary = colors.primary
    val muted = LocalContentColor.current.copy(alpha = if (store.highContrast) .8f else .62f)
    val error = row.status == DownloadStatus.FAILED || row.status == DownloadStatus.EXPIRED
    val playable = row.saved != null && store.can(Action.OFFLINE_PLAY, track)
    val label = when (row.status) {
        DownloadStatus.WAITING -> text(Res.string.offline_waiting)
        DownloadStatus.DOWNLOADING -> text(Res.string.offline_downloading)
        DownloadStatus.PAUSED -> text(Res.string.offline_paused)
        DownloadStatus.COMPLETED -> text(Res.string.offline_downloaded)
        DownloadStatus.FAILED -> text(Res.string.offline_failed)
        DownloadStatus.EXPIRED -> text(Res.string.offline_expired)
    }
    val amount = sizeText(row.bytes)
    val progress = if (row.pending && row.total != null) text(Res.string.offline_used_total, amount, sizeText(row.total)) else amount
    val variant = store.tracks.firstOrNull { it.ref == track.ref }?.variants?.firstOrNull {
        it.id == row.variant.id && it.format == row.variant.format
    } ?: row.variant
    val quality = variant.title()
    val compactTask = !wide && row.pending
    val byline = if (compactTask && quality != null) text(Res.string.offline_format_size, track.artist, quality) else track.artist
    val details = when {
        compactTask && row.bytes == 0L && row.total == null -> null
        compactTask || quality == null -> progress
        else -> text(Res.string.offline_format_size, quality, progress)
    }
    var menu by remember { mutableStateOf(false) }
    val choices = buildList {
        if (playable) add(Choice(text(Res.string.offline_play_saved), "play", action = play))
        if (row.pending) add(Choice(text(Res.string.offline_cancel_download), "remove-circle") { downloads.cancel(track) })
        if (store.can(Action.DOWNLOAD, track)) add(Choice(text(Res.string.offline_redownload), "arrow-down-circle") {
            store.pendingDownloads = emptyList()
            store.selected = track
            store.dialog = DialogId.DOWNLOAD
        })
        if (row.saved != null) add(Choice(text(Res.string.offline_remove), "trash", action = remove))
    }
    val coverSize = if (wide) 62.dp else 54.dp
    val gap = 12.dp
    BrowseRow(
        interaction = Modifier.browseClick(if (playable) text(Res.string.offline_play_saved) else text(Res.string.offline_more),
            { menu = true }) { if (playable) play() else menu = true }.padding(vertical = 9.dp),
        dividerStart = (coverSize + gap).takeIf { divider }, dividerColor = muted.copy(.18f),
    ) {
        Art(track.cover, Modifier.size(coverSize), 8.dp)
        Spacer(Modifier.width(gap))
        Column(Modifier.weight(1f)) {
            Text(track.title, style = styles.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (store.current?.ref == track.ref) primary else LocalContentColor.current)
            Text(byline, color = muted, style = styles.subhead.copy(fontSize = 14.sp, lineHeight = 19.sp),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!wide && details != null) Text(details, color = muted, style = styles.footnote,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (row.pending || row.message != null) Text(row.message ?: label, style = styles.footnote,
                color = if (error) colors.error else primary)
        }
        if (wide && details != null) Text(details, Modifier.widthIn(max = 250.dp).padding(horizontal = 10.dp),
            color = muted, style = styles.bodyLarge.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        when (row.status) {
            DownloadStatus.WAITING, DownloadStatus.DOWNLOADING -> if (row.pending) {
                BrowseIconButton({ downloads.pause(track) }, Modifier.semantics(mergeDescendants = true) {
                    contentDescription = text(Res.string.offline_pause)
                }) {
                    MochiProgressRing(row.progress, size = 28.dp, strokeWidth = 2.dp, color = primary) {
                        Glyph("pause", size = 13.dp, tint = primary)
                    }
                }
            }
            DownloadStatus.PAUSED -> IconAction("play-circle", text(Res.string.offline_resume), tint = primary, size = 28.dp) { downloads.resume(track) }
            DownloadStatus.FAILED -> IconAction("refresh", text(Res.string.offline_retry), tint = primary, size = 24.dp) { downloads.resume(track) }
            DownloadStatus.EXPIRED, DownloadStatus.COMPLETED -> Unit
        }
        Box {
            IconAction("ellipsis-horizontal", text(Res.string.offline_more)) { menu = true }
            ChoicePopup(menu, choices) { menu = false }
        }
    }
}

@Composable
private fun StorageDialog(store: AppStore, space: DownloadStorage, visible: Boolean, dismiss: () -> Unit) {
    var directory by remember(visible) { mutableStateOf(space.directory) }
    var budget by remember(visible) { mutableLongStateOf(space.budget) }
    var wifi by remember(visible) { mutableStateOf(store.wifiOnly) }
    val title = text(Res.string.offline_settings)
    MochiDialog(visible, onDismissRequest = dismiss, title = title, dismissOnOutsideTap = true,
        modifier = Modifier.fillMaxWidth().widthIn(max = 440.dp).semantics { paneTitle = title },
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.offline_cancel), MochiDialogActionRole.Cancel),
            MochiDialogAction(text(Res.string.offline_done), MochiDialogActionRole.Primary) {
                if (directory != space.directory) store.downloads.setDirectory(directory)
                if (budget != space.budget) store.downloads.setBudget(budget)
                if (wifi != store.wifiOnly) store.setWifiOnly(wifi)
            }
        )) {
        val colors = MochiTheme.colorScheme
        val styles = MochiTheme.textStyles
        MochiDialogScrollContent {
            MochiListCard { SettingSwitch(text(Res.string.offline_wifi_setting), wifi) { wifi = it } }
            if (!wifi) Text(text(Res.string.offline_data_warning), color = colors.error, style = styles.footnote)
            Text(text(Res.string.offline_new_location), Modifier.padding(top = 8.dp).semantics { heading() },
                color = colors.onSurface, style = styles.navTitle)
            MochiListCard(Modifier.selectableGroup()) {
                space.directories.forEach { (path, label) ->
                    MochiListRow(label, checked = path == directory, selected = path == directory,
                        role = Role.RadioButton, onClick = { directory = path })
                }
            }
            Text(text(Res.string.offline_location_detail), color = colors.onSurfaceVariant, style = styles.footnote)
            val limit = text(Res.string.offline_limit)
            val amount = sizeText(budget)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(limit, Modifier.weight(1f).semantics { heading() }, color = colors.onSurface, style = styles.navTitle)
                Text(amount, color = colors.primary, style = styles.navTitle)
            }
            val steps = remember(space.budget) { (limits + space.budget).distinct().sorted() }
            MochiStepSlider(value = steps.indexOf(budget), onValueChange = { budget = steps[it] }, count = steps.size,
                modifier = Modifier.semantics { contentDescription = limit; stateDescription = amount })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(sizeText(steps.first()), color = colors.onSurfaceVariant, style = styles.footnote)
                Text(sizeText(steps.last()), color = colors.onSurfaceVariant, style = styles.footnote)
            }
            if (space.used > budget) Text(text(Res.string.offline_limit_reached), color = colors.error, style = styles.footnote)
        }
    }
}

@Composable
private fun Confirm(visible: Boolean, title: String, body: String, dismiss: () -> Unit, accept: () -> Unit) {
    MochiDialog(visible, onDismissRequest = dismiss, title = title, message = body, dismissOnOutsideTap = true,
        modifier = Modifier.fillMaxWidth().widthIn(max = 400.dp).semantics { paneTitle = title },
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.offline_cancel), MochiDialogActionRole.Cancel),
            MochiDialogAction(text(Res.string.offline_confirm), MochiDialogActionRole.Destructive, onClick = accept)
        ))
}
