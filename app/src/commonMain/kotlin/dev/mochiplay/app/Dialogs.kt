package dev.mochiplay.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.lists.ListDialog
import dev.mochiplay.app.player.QualityDialog
import dev.mochiplay.app.player.summaryLine
import dev.mochiplay.app.player.OutputPathRows
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.*
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListSectionFooter
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme

@Composable
fun AppDialogs(store: AppStore) {
    if (store.sharingOutput && (store.current == null || !store.can(Action.CAST, store.current))) {
        LaunchedEffect(store) { store.sharingOutput = false }
    }
    key(store.provider.id, store.source.account, store.source.region) {
        // MochiDialog owns its exit animation and needs to observe visible = false.
        SourceDialog(store)
        ImportDialog(store)
        val selected = store.selected
        if (selected != null && store.consent && selected.ref.provider == store.provider.id) {
            key(selected.ref) { ReportDialog(store, selected) }
        } else if (store.dialog == DialogId.REPORT || store.dialog == DialogId.TRACK) {
            LaunchedEffect(store.dialog) { store.dialog = null }
        }
        val sheet = when (val mode = store.dialog) {
            DialogId.ADD_TO_LIST, DialogId.CREATE_LIST -> { ListDialog(store); null }
            DialogId.QUALITY -> { QualityDialog(store); null }
            DialogId.TRACK, DialogId.SLEEP, DialogId.OUTPUT, DialogId.DOWNLOAD -> mode
            DialogId.TERMS, DialogId.REVOKE, DialogId.IMPORT, DialogId.REPORT, null -> null
        }
        AppSheet(store, sheet)
    }
}

/** Keep the outgoing body until Mochi finishes hiding it, without holding on to another source's selection. */
@Composable
private fun AppSheet(store: AppStore, requested: DialogId?) {
    var presented by remember { mutableStateOf<DialogId?>(null) }
    val mode = presented ?: requested ?: return
    // Keep the chosen height stable until the outgoing sheet finishes hiding.
    val singleEdition = remember(mode) {
        mode == DialogId.DOWNLOAD && store.pendingDownloads.isEmpty() &&
            store.selected?.variants?.count { it.offline } == 1
    }
    val state = key(mode) {
        // Mochi measures to the tallest detent. A pinned footer needs to fit the starting one.
        when {
            singleEdition -> rememberMochiSheetState(detents = listOf(MochiSheetDetent.Medium))
            mode == DialogId.SLEEP -> rememberMochiSheetState()
            else -> rememberMochiSheetState(detents = listOf(MochiSheetDetent.Large))
        }
    }
    LaunchedEffect(state, requested) {
        if (requested == mode) {
            presented = mode
            state.show()
        } else state.hide()
    }
    MochiSheet(
        state = state, presentation = MochiSheetPresentation.Adaptive,
        centeredMaxWidth = if (mode == DialogId.DOWNLOAD) 520.dp else 448.dp,
        centeredMaxHeight = when (mode) {
            DialogId.SLEEP -> 496.dp
            DialogId.OUTPUT -> 680.dp
            DialogId.DOWNLOAD -> if (singleEdition) 360.dp else MochiSheetDefaults.CenteredMaxHeight
            else -> MochiSheetDefaults.CenteredMaxHeight
        },
        onDismiss = {
            if (store.dialog == mode) store.dialog = null
            if (mode == DialogId.DOWNLOAD && store.dialog != DialogId.DOWNLOAD) store.pendingDownloads = emptyList()
            presented = null
        }
    ) {
        key(mode, store.selected?.ref) {
            when (mode) {
                DialogId.TRACK -> store.selected?.let { TrackDialog(store, it) }
                DialogId.OUTPUT -> OutputDialog(store)
                DialogId.SLEEP -> SleepDialog(store)
                DialogId.DOWNLOAD -> DownloadDialog(store)
                else -> Unit
            }
        }
    }
}

@Composable
internal fun PanelHeader(title: String, dismiss: () -> Unit) {
    val close = text(Res.string.dialogs_close)
    MochiSheetHeader(title, Modifier.semantics { paneTitle = title }, actions = {
        MochiBarIconButton(dismiss, Modifier.semantics { contentDescription = close }) {
            Glyph("close", tint = LocalContentColor.current)
        }
    })
}

@Composable
internal fun ColumnScope.DialogPanel(
    title: String, dismiss: () -> Unit, footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    MochiSheetScaffold(header = { PanelHeader(title, dismiss) }, modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    if (footer != null) PanelFooter(footer)
}

@Composable
internal fun PanelFooter(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)) {
        content()
    }
}

@Composable
internal fun DialogTrack(track: Track, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Art(track.cover, Modifier.size(54.dp), 9.dp)
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MochiTheme.textStyles.navTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val byline = listOf(track.artist, track.album).filter(String::isNotBlank).distinct().joinToString(" · ")
            if (byline.isNotEmpty()) Text(byline, style = MochiTheme.textStyles.footnote, maxLines = 2,
                overflow = TextOverflow.Ellipsis, color = MochiTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DialogAction(
    title: String, icon: String, detail: String? = null, destructive: Boolean = false,
    filled: Boolean = false, onClick: () -> Unit
) {
    MochiListRow(title, onClick = onClick, subtitle = detail, destructive = destructive, trailing = {
        Glyph(icon, size = 21.dp, tint = if (destructive) MochiTheme.colorScheme.error else MochiTheme.colorScheme.onSurface,
            filled = filled)
    })
}

@Composable
internal fun DialogUnavailable(store: AppStore, status: Availability) {
    MochiListSectionFooter(status.message.ifBlank { text(Res.string.dialogs_unavailable) })
    if (status.reason in setOf(Reason.AUTH, Reason.SUBSCRIPTION) && store.provider.account != null) {
        MochiListSection { DialogAction(text(Res.string.dialogs_account), "person-circle") { store.go(PageId.ACCOUNT) } }
    }
}

@Composable
private fun ColumnScope.SleepDialog(store: AppStore) {
    val current = store.current
    val status = store.status(Action.SLEEP_TIMER, current)
    val options = buildMap {
        put("", text(Res.string.dialogs_off))
        for (duration in listOf(15, 30, 45, 60)) put(duration.toString(), text(Res.string.dialogs_minutes, duration))
        if (current?.ref?.kind == Kind.EPISODE) put("episode", text(Res.string.dialogs_end_episode))
        else if (current != null && !current.live) {
            put("song", text(if (current.video) Res.string.dialogs_end_video else Res.string.dialogs_end_song))
            if (current.album.isNotBlank() && !current.video) put("album", text(Res.string.dialogs_end_album))
        }
    }
    DialogPanel(text(Res.string.dialogs_sleep), { store.dialog = null }) {
        if (!status.enabled) DialogUnavailable(store, status)
        if (status.enabled || store.sleep.isNotEmpty()) MochiListSection(Modifier.selectableGroup(), animateHeight = false) {
            options.forEach { (value, label) ->
                if (status.enabled || value.isEmpty()) {
                    val checked = store.sleep == value
                    MochiListRow(label, checked = checked, selected = checked, role = Role.RadioButton, onClick = {
                        if (value.isEmpty() || store.can(Action.SLEEP_TIMER, store.current)) store.setSleep(value)
                        store.dialog = null
                    })
                }
            }
        }
    }
}

@Composable
private fun ImportDialog(store: AppStore) {
    val status = store.status(Action.IMPORT)
    val available = status.enabled && store.provider.imports != null
    val message = when {
        !available -> status.message.ifBlank { text(Res.string.dialogs_unavailable) }
        store.can(Action.LYRICS) -> text(Res.string.dialogs_import_lyrics)
        else -> null
    }
    val actions = buildList {
        if (available) {
            add(MochiDialogAction(text(Res.string.dialogs_import_files)) { store.importMusic() })
            add(MochiDialogAction(text(Res.string.dialogs_import_folder)) { store.importMusic(directory = true) })
        }
        add(MochiDialogAction(text(Res.string.dialogs_close), MochiDialogActionRole.Cancel))
    }
    MochiConfirmationDialog(visible = store.dialog == DialogId.IMPORT,
        onDismissRequest = { if (store.dialog == DialogId.IMPORT) store.dialog = null },
        actions = actions.toImmutableList(), title = text(Res.string.dialogs_import), message = message)
}

internal fun PlaybackState.outputPathLabel(): String? = listOfNotNull(outputBackend, outputExclusive?.let {
    text(if (it) Res.string.output_exclusive else Res.string.output_shared)
}).joinToString(" · ").ifBlank { null }

@Composable
private fun ColumnScope.OutputDialog(store: AppStore) {
    val track = store.current
    val cast = store.status(Action.CAST, track)
    val system = store.platform.canSelectOutput
    val route = store.playback.route?.takeIf(String::isNotBlank) ?: text(Res.string.dialogs_device)
    val modes = store.outputModes
    val state = store.playback
    val backend = state.outputPathLabel()
    DialogPanel(text(Res.string.dialogs_output), { store.dialog = null }) {
        if (track != null && cast.enabled) {
            MochiListSection(Modifier.selectableGroup(), footer = text(Res.string.dialogs_simulation), animateHeight = false) {
                MochiListRow(route, subtitle = backend, checked = !store.sharingOutput,
                    selected = !store.sharingOutput, role = Role.RadioButton,
                    leading = { Glyph("headset", tint = LocalContentColor.current) }, onClick = { store.sharingOutput = false })
                MochiListRow(text(Res.string.dialogs_speaker), checked = store.sharingOutput,
                    selected = store.sharingOutput, role = Role.RadioButton,
                    leading = { Glyph("radio", tint = LocalContentColor.current) }, onClick = {
                        if (store.current == track && store.can(Action.CAST, track)) store.sharingOutput = true
                    })
            }
        } else {
            val reason = if (Action.CAST in store.source.capabilities.actions && !cast.enabled)
                cast.message.ifBlank { text(Res.string.dialogs_cast_restricted) } else null
            MochiListSection(footer = reason, animateHeight = false) { MochiListRow(route, subtitle = backend) }
        }
        if (!store.sharingOutput && track != null) {
            MochiListSection(footer = if (state.output != null) text(Res.string.output_boundary) else null, animateHeight = false) {
                MochiListRow(text(Res.string.player_quality_section_stream),
                    subtitle = state.format?.summaryLine() ?: text(Res.string.player_spec_not_reported))
                OutputPathRows(state.format, state.output, state.outputFloat, state.error, state.decoded, state.decodedFloat)
            }
        }
        if (!store.sharingOutput && modes.isNotEmpty()) OutputModePicker(store, modes)
        if (system) MochiListSection(animateHeight = false) {
            DialogAction(text(Res.string.dialogs_output_system), "options") {
                store.sharingOutput = false
                store.dialog = null
                store.platform.selectOutput()
            }
        }
    }
}

@Composable
private fun OutputModePicker(store: AppStore, modes: List<OutputMode>) {
    var confirm by remember { mutableStateOf(false) }
    val note = when (store.outputMode) {
        OutputMode.STANDARD -> null
        OutputMode.HIFI -> text(Res.string.output_hifi_note)
        OutputMode.EXCLUSIVE -> text(Res.string.output_exclusive_note)
    }
    MochiListSection(footer = note, animateHeight = false) {
        PreferenceMenu(text(Res.string.output_mode), store.outputMode, modes.associateWith { mode ->
            text(when (mode) {
                OutputMode.STANDARD -> Res.string.output_standard
                OutputMode.HIFI -> Res.string.output_hifi
                OutputMode.EXCLUSIVE -> Res.string.output_exclusive
            })
        }) { mode ->
            if (mode == OutputMode.EXCLUSIVE) confirm = true else store.selectOutputMode(mode)
        }
    }
    val ready = store.playback.volume == 1f
    MochiConfirmationDialog(
        visible = confirm, onDismissRequest = { confirm = false },
        title = text(Res.string.output_exclusive_confirm),
        message = text(if (ready) Res.string.output_exclusive_note else Res.string.output_volume_required),
        actions = buildList {
            if (ready) add(MochiDialogAction(text(Res.string.output_exclusive_confirm), MochiDialogActionRole.Primary) {
                store.selectOutputMode(OutputMode.EXCLUSIVE)
            })
            add(MochiDialogAction(text(Res.string.player_cancel), MochiDialogActionRole.Cancel))
        }.toImmutableList()
    )
}

@Composable
private fun ReportDialog(store: AppStore, track: Track) {
    val visible = store.dialog == DialogId.REPORT
    val status = store.status(Action.REPORT, track)
    val available = status.enabled && store.provider.community != null
    var draft by remember { mutableStateOf("") }
    LaunchedEffect(visible) { if (visible) draft = "" }
    MochiDialog(visible, onDismissRequest = { if (store.dialog == DialogId.REPORT) store.dialog = null },
        title = text(Res.string.dialogs_report), dismissOnOutsideTap = true,
        modifier = Modifier.fillMaxWidth().widthIn(max = 430.dp),
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.dialogs_close), MochiDialogActionRole.Cancel),
            MochiDialogAction(text(Res.string.dialogs_submit), MochiDialogActionRole.Primary,
                enabled = available && draft.isNotBlank()) {
                if (store.can(Action.REPORT, track) && draft.isNotBlank()) store.report(track, draft.trim())
            }
        )) {
        MochiDialogScrollContent {
            DialogTrack(track, Modifier.padding(bottom = 12.dp))
            if (available) {
                val issue = text(Res.string.dialogs_issue)
                MochiListSectionHeader(issue)
                MochiTextField(draft, { draft = it }, Modifier.fillMaxWidth().semantics { contentDescription = issue },
                    singleLine = false, maxLines = 6, placeholder = text(Res.string.dialogs_issue_hint),
                    supportingText = text(Res.string.dialogs_report_to, store.provider.name))
            } else DialogUnavailable(store, status)
        }
    }
}
