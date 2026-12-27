package dev.mochiplay.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.player.formatFileSize
import dev.mochiplay.app.player.summaryLine
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiLazySheetScaffold
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListSectionFooter

private fun AudioVariant.title() = label?.takeIf(String::isNotBlank) ?: format.quality?.label
    ?: text(Res.string.dialogs_source_version)

private fun AudioVariant.details(): String = listOfNotNull(
    format.summaryLine(), format.spatial?.takeUnless { it == Spatial.STEREO }?.label, formatFileSize(bytes)
).joinToString(" · ")

private fun AppStore.downloadWarning(track: Track, candidate: AudioVariant): String? {
    val exact = readPref("download:${track.id}")
    return when {
        exact != null -> if (exact == candidate.id) null else text(Res.string.dialogs_missing_version)
        candidate.format.quality == null -> text(Res.string.dialogs_unknown_quality)
        candidate.format.quality != downloadQuality -> text(Res.string.dialogs_missing_quality, downloadQuality.label)
        else -> null
    }
}

@Composable
internal fun ColumnScope.DownloadDialog(store: AppStore) {
    // The host clears the proposal after the sheet's closing animation, not while it is on screen.
    val batch = store.pendingDownloads
    val track = store.selected
    val dismiss = { store.dialog = null }
    when {
        batch.isNotEmpty() -> BatchDownload(store, batch, dismiss)
        track != null -> SingleDownload(store, track, dismiss)
        else -> LaunchedEffect(store) { dismiss() }
    }
}

@Composable
private fun NetworkNote(store: AppStore) {
    when {
        store.network == Network.CELLULAR && store.wifiOnly -> MochiListSectionFooter(text(Res.string.dialogs_wait_wifi))
        store.network == Network.CELLULAR -> MochiListSectionFooter(text(Res.string.dialogs_mobile))
    }
}

@Composable
private fun EditionPicker(choices: List<AudioVariant>, selected: AudioVariant, choose: (AudioVariant) -> Unit) {
    MochiListSection(Modifier.selectableGroup(), animateHeight = false) {
        for (variant in choices) {
            val checked = variant == selected
            MochiListRow(variant.title(), subtitle = variant.details(), selected = checked, checked = checked,
                role = Role.RadioButton, onClick = { choose(variant) })
        }
    }
}

@Composable
private fun ColumnScope.SingleDownload(store: AppStore, track: Track, dismiss: () -> Unit) {
    val current = store.track(track.id)?.takeIf { it.ref == track.ref } ?: track
    val status = store.status(Action.DOWNLOAD, current)
    val options = current.variants.filter { it.offline }
    val prefKey = "download:${current.id}"
    val exact = remember(current.ref) { store.readPref(prefKey) }
    val fallback = options.find { it.id == exact } ?: options.find { it.format.quality == store.downloadQuality }
        ?: options.firstOrNull()
    val title = text(Res.string.dialogs_download)
    if (!status.enabled || store.provider.offline == null || fallback == null) {
        DialogPanel(title, dismiss) { DialogUnavailable(store, status) }
        return
    }
    val selectable = options.size > 1 && store.can(Action.DOWNLOAD_QUALITY, current)
    var chosen by remember(current, fallback, selectable) { mutableStateOf<AudioVariant>(fallback) }
    var persist by remember(chosen) { mutableStateOf(false) }
    val rows by store.downloads.items.collectAsState()
    val saved = rows.firstOrNull { it.track.ref == current.ref }?.saved
    val submit: @Composable () -> Unit = {
        MusicButton(title, {
            if (store.dialog == DialogId.DOWNLOAD && store.can(Action.DOWNLOAD, current) &&
                (chosen == fallback || store.can(Action.DOWNLOAD_QUALITY, current))) {
                if (persist) store.writePref(prefKey, chosen.id)
                store.downloads.enqueue(current, chosen)
                dismiss()
                store.toast(text(Res.string.dialogs_queued))
            }
        }, Modifier.fillMaxWidth(), icon = "arrow-down-circle")
    }
    DialogPanel(title, dismiss, footer = if (selectable) submit else null) {
        DialogTrack(current, Modifier.padding(horizontal = 5.dp))
        store.downloadWarning(current, fallback)?.let { MochiListSectionFooter(it) }
        if (selectable) {
            EditionPicker(options, chosen) { chosen = it }
            if (chosen.id != exact) MochiListSection(animateHeight = false) {
                MochiListRow(text(Res.string.dialogs_remember), role = Role.Switch, toggleableState = ToggleableState(persist),
                    onClick = { persist = !persist }, trailing = {
                        MochiSwitch(persist, null, Modifier.clearAndSetSemantics {}, gel = if (store.reduceMotion) 0f else .6f)
                    })
            }
        } else MochiListSection(animateHeight = false) { MochiListRow(chosen.title(), subtitle = chosen.details()) }
        if (saved != null) MochiListSectionFooter(text(Res.string.dialogs_replace, saved.title()))
        NetworkNote(store)
        if (!selectable) Box(Modifier.fillMaxWidth().padding(top = 4.dp)) { submit() }
    }
}

/** A batch is a proposal, not a new preference. Keep the exact variants shown until confirmation. */
@Composable
private fun ColumnScope.BatchDownload(store: AppStore, pending: List<Pair<Track, AudioVariant>>, dismiss: () -> Unit) {
    val changed = remember(pending) { mutableStateMapOf<MediaRef, AudioVariant>() }
    val skipped = remember(pending) { mutableStateMapOf<MediaRef, Boolean>() }
    var expanded by remember(pending) { mutableStateOf<MediaRef?>(null) }
    val catalog = remember(store.catalog) { store.tracks.associateBy { it.ref } }
    val proposed = remember(pending, catalog) {
        pending.map { (original, variant) -> (catalog[original.ref] ?: original) to variant }
    }
    val chosen = proposed.filterNot { it.first.ref in skipped }.map { (track, variant) -> track to (changed[track.ref] ?: variant) }
    fun allowed(track: Track, edition: AudioVariant) = store.provider.offline != null && store.can(Action.DOWNLOAD, track) &&
        edition.offline && edition in track.variants && (track.ref !in changed || store.can(Action.DOWNLOAD_QUALITY, track))
    fun ready() = chosen.isNotEmpty() && chosen.all { (track, variant) -> allowed(track, variant) }

    MochiLazySheetScaffold(header = { PanelHeader(text(Res.string.dialogs_review), dismiss) },
        modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            MochiListSectionFooter(text(Res.string.dialogs_review_hint))
            NetworkNote(store)
        }
        items(proposed) { (track, suggested) ->
            val included = track.ref !in skipped
            val selected = changed[track.ref] ?: suggested
            val options = track.variants.filter { it.offline }
            val editable = included && options.size > 1 && store.can(Action.DOWNLOAD_QUALITY, track) && store.can(Action.DOWNLOAD, track)
            val valid = allowed(track, selected)
            val note = when {
                !included -> null
                !valid -> store.status(Action.DOWNLOAD, track).message.ifBlank { text(Res.string.dialogs_skip_unavailable) }
                else -> store.downloadWarning(track, suggested)
            }
            val open = expanded == track.ref
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MochiListSection(footer = note, animateHeight = false) {
                    MochiListRow(track.title, subtitle = track.artist, role = Role.Checkbox,
                        toggleableState = ToggleableState(included),
                        trailing = { MochiCheckbox(included, null, Modifier.clearAndSetSemantics {}) }, onClick = {
                            if (included) skipped[track.ref] = true else skipped.remove(track.ref)
                        })
                    if (included && valid) MochiListRow(selected.title(), subtitle = selected.details())
                    if (editable) DialogAction(text(if (open) Res.string.dialogs_done else Res.string.dialogs_change_version),
                        if (open) "chevron-up" else "chevron-down") { expanded = if (open) null else track.ref }
                }
                if (editable && open) EditionPicker(options, selected) {
                    if (it == suggested) changed.remove(track.ref) else changed[track.ref] = it
                    expanded = null
                }
            }
        }
    }
    PanelFooter {
        MusicButton(text(Res.string.dialogs_download_count, chosen.size), {
            if (store.dialog == DialogId.DOWNLOAD && ready()) {
                chosen.forEach { (track, variant) -> store.downloads.enqueue(track, variant) }
                dismiss()
                store.toast(text(Res.string.dialogs_queued))
            }
        }, Modifier.fillMaxWidth(), enabled = ready(), icon = "arrow-down-circle")
    }
}
