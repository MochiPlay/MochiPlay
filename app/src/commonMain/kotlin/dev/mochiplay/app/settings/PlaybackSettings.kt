package dev.mochiplay.app.settings

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import dev.mochiplay.app.AppStore
import dev.mochiplay.app.DialogId
import dev.mochiplay.app.PageId
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import ui.feice.mochi.list.MochiListLeadingStyle
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.list.MochiListPickerRow
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection

@Composable
internal fun PlaybackSettings(store: AppStore) {
    val timer = store.can(Action.SLEEP_TIMER)
    val autoplay = store.can(Action.AUTOPLAY)
    val automatic = store.source.capabilities.selection == Selection.AUTOMATIC
    val quality = store.status(Action.QUALITY)
    val canCrossfade = store.canCrossfade
    val canPreload = store.provider.playback != null
    if (!timer && !autoplay && !automatic && !quality.visible && !canCrossfade && !canPreload) return
    val spatialNote = if (quality.enabled) text(Res.string.settings_spatial_audio_note) else null
    MochiListSection(header = text(Res.string.settings_playback), footer = spatialNote, animateHeight = false) {
        if (timer) {
            val sleep = when (val setting = store.sleep) {
                "song" -> text(Res.string.settings_end_song)
                "album" -> text(Res.string.settings_end_album)
                "episode" -> text(Res.string.settings_end_episode)
                "" -> text(Res.string.settings_off)
                else -> text(Res.string.settings_minutes, setting)
            }
            MochiListRow(text(Res.string.settings_sleep), value = sleep,
                leading = { Tile("moon", Color(0xFF6554CF)) }, leadingStyle = MochiListLeadingStyle.Tile,
                chevron = true, onClick = { store.dialog = DialogId.SLEEP })
        }
        if (autoplay) IconSettingSwitch(text(Res.string.settings_autoplay), "infinite", Color(0xFFFF2D55), store.autoplay) {
            store.toggleAutoplay()
        }
        if (canCrossfade) {
            IconSettingSwitch(text(Res.string.settings_crossfade), "blend", Color(0xFFAF52DE),
                store.crossfadeEnabled, store::setCrossfadeEnabled)
            if (store.crossfadeEnabled) {
                MochiListPickerRow(
                    title = text(Res.string.settings_crossfade_duration),
                    options = (1..12).map { text(Res.string.settings_seconds, it) }.toImmutableList(),
                    selectedIndex = store.crossfadeSeconds - 1,
                    onSelect = { store.setCrossfadeSeconds(it + 1) },
                    leading = { Tile("timer", Color(0xFFAF52DE)) },
                    leadingStyle = MochiListLeadingStyle.Tile
                )
            }
        }
        if (canPreload) {
            IconSettingSwitch(text(Res.string.settings_preload_next), "skip-forward", Color(0xFF30B0C7),
                store.preloadNext, store::setPreloadNext)
        }
        when {
            automatic -> MochiListRow(text(Res.string.settings_quality), value = text(Res.string.settings_automatic),
                leading = { Tile("options", Color(0xFF0A84FF)) }, leadingStyle = MochiListLeadingStyle.Tile)
            quality.enabled -> {
                IconSettingSwitch(text(Res.string.settings_spatial_audio), "audio-lines", Color(0xFF5856D6), store.spatialAudio) {
                    store.setSpatialAudioEnabled(it)
                }
                QualitySetting(store, Network.WIFI, text(Res.string.settings_wifi), "wifi", Color(0xFF0A84FF), store.wifiQuality) {
                    store.wifiQuality = it
                }
                QualitySetting(store, Network.CELLULAR, text(Res.string.settings_mobile), "cellular", Color(0xFF34C759), store.mobileQuality) {
                    store.mobileQuality = it
                }
            }
            quality.visible -> Requirement(store, text(Res.string.settings_quality), "options", Color(0xFF0A84FF), quality)
        }
    }
}

@Composable
internal fun DownloadSettings(store: AppStore) {
    val access = store.status(Action.DOWNLOAD)
    if (!access.visible || store.provider.offline == null) return
    val downloads = text(Res.string.settings_downloads)
    MochiListSection(header = downloads, animateHeight = false) {
        if (access.enabled) {
            if (store.can(Action.DOWNLOAD_QUALITY)) {
                QualitySetting(store, null, text(Res.string.settings_download_quality), "options", Color(0xFF0A84FF), store.downloadQuality) {
                    store.downloadQuality = it
                }
            }
            WifiDownloadPolicy(store)
            if (store.can(Action.SAVE)) {
                IconSettingSwitch(text(Res.string.settings_auto_download), "cloud-download", Color(0xFFF69C19), store.autoDownload) {
                    store.autoDownload = it
                    store.persistSettings()
                }
            }
            if (store.can(Action.PIN)) {
                IconSettingSwitch(text(Res.string.settings_download_pins), "pin", Color(0xFFFF2D55), store.downloadPinned) {
                    store.downloadPinned = it
                    store.persistSettings()
                }
            }
        } else Requirement(store, downloads, "arrow-down-circle", Color(0xFF168562), access)
        if (store.canManageDownloads) {
            MochiListRow(text(Res.string.settings_manage_downloads), chevron = true,
                leading = { Tile("arrow-down-circle", Color(0xFF168562)) }, leadingStyle = MochiListLeadingStyle.Tile,
                onClick = { store.go(PageId.DOWNLOADS) })
        }
    }
}

@Composable
private fun WifiDownloadPolicy(store: AppStore) {
    var confirm by remember(store.wifiOnly) { mutableStateOf(false) }
    IconSettingSwitch(text(Res.string.settings_wifi_only), "wifi", Color(0xFF0A84FF), store.wifiOnly) { wifiOnly ->
        if (wifiOnly) store.setWifiOnly(true) else confirm = !confirm
    }
    MochiConfirmationDialog(
        visible = confirm, onDismissRequest = { confirm = false },
        title = text(Res.string.settings_allow_cellular), message = text(Res.string.settings_cellular_warning),
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.settings_allow_cellular), MochiDialogActionRole.Primary) { store.setWifiOnly(false) },
            MochiDialogAction(text(Res.string.settings_cancel), MochiDialogActionRole.Cancel)
        )
    )
}

@Composable
private fun Requirement(store: AppStore, title: String, icon: String, color: Color, availability: Availability) {
    val account = store.provider.account != null && availability.reason in setOf(Reason.AUTH, Reason.SUBSCRIPTION)
    MochiListRow(title, subtitle = availability.message.ifBlank { text(Res.string.settings_unavailable) },
        leading = { Tile(icon, color) }, leadingStyle = MochiListLeadingStyle.Tile,
        loading = availability.reason == Reason.UNKNOWN, chevron = account,
        onClick = if (account) ({ store.go(PageId.ACCOUNT) }) else null)
}

/** Stream settings use their own network context. A catalog-only or download-only edition is not a stream choice. */
@Composable
private fun QualitySetting(
    store: AppStore, network: Network?, title: String, icon: String, color: Color, current: Quality, update: (Quality) -> Unit
) {
    if (store.loading) {
        MochiListRow(title, leading = { Tile(icon, color) }, leadingStyle = MochiListLeadingStyle.Tile, loading = true)
        return
    }
    store.problem?.let { problem ->
        MochiListRow(title, subtitle = problem, value = text(Res.string.settings_retry),
            leading = { Tile(icon, color) }, leadingStyle = MochiListLeadingStyle.Tile, onClick = { store.reload() })
        return
    }
    val provider = store.provider
    val route by remember(store) { derivedStateOf { store.playback.route } }
    val target = network ?: store.network
    val selectable = remember(store.catalog, store.source, provider, target, network, route) {
        val download = network == null
        val action = if (download) Action.DOWNLOAD else Action.PLAY
        val quality = if (download) Action.DOWNLOAD_QUALITY else Action.QUALITY
        val allowed = mutableSetOf<Quality>()
        for (track in store.tracks) {
            val context = Context(track, target, route)
            if (!provider.availability(quality, context).enabled || !provider.availability(action, context).enabled) continue
            for (variant in track.variants) {
                val available = if (download) variant.offline else variant.stream
                if (available) variant.format.quality?.let(allowed::add)
            }
        }
        Quality.entries.filter { it in allowed }
    }
    if (selectable.size < 2) return
    val displayed = current.takeIf { it in selectable }
        ?: selectable.lastOrNull { it.ordinal <= current.ordinal }
        ?: selectable.first()
    SelectSetting(title, displayed, selectable.associateWith { it.label }, leading = { Tile(icon, color) }) {
        update(it)
        store.persistSettings()
    }
}
