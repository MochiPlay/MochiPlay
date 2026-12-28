package dev.mochiplay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import dev.mochiplay.app.browse.Arrow
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogScrollContent
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

internal fun TermsBundle.isApplicable(): Boolean = version.isNotBlank() && operator.isNotBlank() &&
    effective.isNotBlank() && summary.isNotBlank() && text.isNotBlank()

@Composable
fun ConnectScreen(store: AppStore) = TermsPage(store, connecting = true, bottom = 0.dp)

@Composable
fun TermsScreen(store: AppStore, bottom: Dp) {
    if (LocalWindowChrome.current == null) {
        TermsPage(store, connecting = false, bottom = bottom)
        return
    }
    dev.mochiplay.app.browse.GlassTopBarScaffold(edge = DesktopBarInset, leading = {
        ui.feice.mochi.basic.MochiBarIconButton(
            onClick = { store.back() },
            modifier = Modifier.semantics { contentDescription = text(Res.string.sources_back) },
        ) { Arrow(back = true, tint = ui.feice.mochi.theme.LocalContentColor.current, size = 22.dp) }
    }) { TermsPage(store, connecting = false, bottom = bottom) }
}

@Composable
private fun TermsPage(store: AppStore, connecting: Boolean, bottom: Dp) {
    val colors = MochiTheme.colorScheme
    val background = MochiDefaults.groupedBackground()
    val insets = if (connecting) Modifier.safeDrawingPadding() else Modifier
    val scroll = rememberScrollState()
    val provider = store.provider
    val state = store.source
    var attempt by remember(provider) { mutableIntStateOf(0) }
    val terms = key(attempt) { store.terms }
    var declined by remember(provider, state.account, state.region, terms) { mutableStateOf(false) }
    var agreed by remember(provider, state.account, state.region, terms) { mutableStateOf(false) }
    val muted = if (store.highContrast) colors.onSurface else colors.onSurfaceVariant
    BoxWithConstraints(Modifier.fillMaxSize().background(background).then(insets), contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 820.dp && !declined
        val edge = when { split -> 32.dp; maxWidth < 360.dp -> 14.dp; else -> 20.dp }
        val gap = if (split) 24.dp else 16.dp
        Column(Modifier.widthIn(max = if (split) 980.dp else 600.dp).fillMaxWidth()
            .verticalScroll(scroll).heightIn(min = if (connecting) maxHeight else 0.dp)
            .padding(start = edge, end = edge, top = when {
                LocalWindowChrome.current != null -> DesktopBarHeight
                connecting -> gap
                else -> 12.dp
            }, bottom = bottom + 24.dp),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically)) {
            val heading: @Composable () -> Unit = {
                SourceHeading(store, connecting)
                if (connecting && split) MochiListSection(animateHeight = false) { LanguageMenu(store) }
                if (!connecting && split) Features(store, muted)
            }
            val detail: @Composable () -> Unit = {
                if (declined) {
                    Text(text(Res.string.sources_declined, provider.name), Modifier.padding(16.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }, color = muted, style = MochiTheme.textStyles.body)
                    MusicButton(text(Res.string.sources_review_again), { declined = false }, Modifier.fillMaxWidth(), icon = "reader")
                } else {
                    TermsCard(store, terms, connecting, muted, agreed, onCheck = { agreed = it }, onRetry = {
                        attempt++
                        if (!store.terms.isApplicable()) store.toast(text(Res.string.sources_unavailable, provider.name))
                    })
                    if (connecting) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (terms.isApplicable()) MusicButton(text(Res.string.sources_accept), {
                                if (!agreed || declined || store.consent) return@MusicButton
                                val current = provider.state.value
                                if (current.account == state.account && current.region == state.region && store.terms == terms) {
                                    store.accept()
                                } else store.refreshSession()
                            }, Modifier.fillMaxWidth(), enabled = agreed)
                            MochiButton({ declined = true; agreed = false }, Modifier.fillMaxWidth(),
                                style = MochiButtonStyle.Text, minHeight = 48.dp,
                                behavior = MochiButtonDefaults.behavior(yieldToScroll = true)) {
                                Text(text(Res.string.sources_decline), style = MochiTheme.textStyles.body)
                            }
                        }
                    } else if (!split) Features(store, muted)
                }
            }
            if (split) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(.86f), Arrangement.spacedBy(gap)) { heading() }
                    Column(Modifier.weight(1.06f), Arrangement.spacedBy(gap)) { detail() }
                }
            } else {
                heading()
                detail()
                if (connecting) MochiListSection(animateHeight = false) { LanguageMenu(store) }
            }
        }
    }
}

@Composable
private fun TermsCard(store: AppStore, terms: TermsBundle, connecting: Boolean, muted: Color, agreed: Boolean,
                      onCheck: (Boolean) -> Unit, onRetry: () -> Unit) {
    val name = store.provider.name
    val valid = terms.isApplicable()
    MochiListSection(animateHeight = false) {
        Column(Modifier.padding(horizontal = 16.dp).padding(top = 17.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(name, Modifier.semantics { heading() }, style = MochiTheme.textStyles.titleLarge.copy(fontWeight = FontWeight.Bold))
            if (valid) {
                Text(terms.summary, Modifier.padding(vertical = 3.dp), style = MochiTheme.textStyles.body)
                TermsInfo(store, terms, muted, full = !connecting)
            } else Text(text(Res.string.sources_unavailable, name), color = MochiTheme.colorScheme.error)
        }
        if (valid) {
            SourceLink(text(Res.string.sources_read), "reader") { store.dialog = DialogId.TERMS }
        }
        when {
            !connecting -> SourceLink(text(Res.string.sources_revoke), "remove-circle", destructive = true) {
                store.dialog = DialogId.REVOKE
            }
            valid -> Agreement(text(Res.string.sources_agree, name), agreed, onCheck)
            else -> SourceLink(text(Res.string.sources_retry), "refresh", onClick = onRetry)
        }
    }
}

@Composable
private fun SourceHeading(store: AppStore, connecting: Boolean) {
    if (connecting) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Glyph("musical-notes", size = 28.dp, tint = MochiTheme.colorScheme.primary)
            Text(text(Res.string.sources_brand), style = MochiTheme.textStyles.titleLarge.copy(
                fontWeight = FontWeight.Bold, letterSpacing = (-.6).sp))
        }
    } else if (LocalWindowChrome.current == null) {
        MochiIconButton({ store.back() }, Modifier.semantics { contentDescription = text(Res.string.sources_back) },
            size = 48.dp, colors = MochiButtonDefaults.barColors()) {
            Arrow(back = true, tint = MochiTheme.colorScheme.primary, size = 22.dp)
        }
    }
    Text(PageId.TERMS.label, Modifier.semantics { heading() }, style = dev.mochiplay.app.browse.pageTitleStyle())
}

// Before consent only read advertised capabilities. For the active source also apply live access rules.
private fun featureLabels(store: AppStore, provider: MusicProvider, state: SourceState): List<String> {
    val caps = state.capabilities
    fun available(action: Action) = if (store.consent && store.provider == provider) store.can(action)
        else caps.status(action).enabled
    return buildList {
        if (provider.imports != null && available(Action.IMPORT)) add(text(Res.string.sources_files))
        if (provider.catalog != null && available(Action.RADIO)) add(text(Res.string.sources_radio))
        if (provider.offline != null && available(Action.DOWNLOAD)) add(text(Res.string.sources_downloads))
        if (provider.community != null && available(Action.COLLABORATE)) add(text(Res.string.sources_collaboration))
        if (provider.library != null && available(Action.LIBRARY) && caps.actions.none { it in libraryEdits }) {
            add(text(Res.string.sources_read_only))
        }
        if (provider.library != null && available(Action.CREATE_LIST)) add(text(Res.string.sources_playlists))
        if (provider.lyrics != null && available(Action.LYRICS)) add(text(Res.string.sources_lyrics))
        if (provider.playback != null && caps.selection == Selection.AUTOMATIC) add(text(Res.string.sources_automatic))
        else if (provider.playback != null && available(Action.QUALITY)) add(text(Res.string.sources_quality))
        if (provider.catalog != null && available(Action.SEARCH)) add(text(Res.string.sources_search))
        if (provider.playback != null && available(Action.VIDEO)) add(text(Res.string.sources_video))
    }
}

private val libraryEdits = setOf(Action.SAVE, Action.UNSAVE, Action.CREATE_LIST, Action.RENAME_LIST,
    Action.DELETE_LIST, Action.ADD_TRACK, Action.REMOVE_TRACK, Action.REORDER_LIST, Action.EDIT_COVER,
    Action.FOLDERS, Action.FAVORITE, Action.UNFAVORITE, Action.DISLIKE, Action.UNDISLIKE, Action.RATE, Action.PIN)

private fun featureLine(labels: List<String>): String = when (labels.size) {
    1 -> labels.first()
    2 -> text(Res.string.sources_features_pair, labels[0], labels[1])
    else -> text(Res.string.sources_features_trio, labels[0], labels[1], labels[2])
}

@Composable
private fun Features(store: AppStore, muted: Color) {
    val features = featureLabels(store, store.provider, store.source)
    val blocked = buildMap {
        if (store.provider.offline != null) put(Action.DOWNLOAD, text(Res.string.sources_downloads))
        if (store.provider.playback != null) put(Action.QUALITY, text(Res.string.sources_quality))
        if (store.provider.community != null) put(Action.COLLABORATE, text(Res.string.sources_collaboration))
    }.mapNotNull { (action, name) ->
        val status = store.status(action)
        if (status.visible && !status.enabled && status.message.isNotBlank()) status.message to name else null
    }.groupBy({ it.first }, { it.second })
    val account = store.provider.account != null && (store.can(Action.SIGN_IN) || store.can(Action.SWITCH_ACCOUNT))
    if (features.isEmpty() && blocked.isEmpty() && !account) return
    MochiListSection(animateHeight = false) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(text(Res.string.sources_features), Modifier.semantics { heading() }, style = MochiTheme.textStyles.navTitle)
            features.chunked(3).forEach { SourceNote(featureLine(it), muted) }
            blocked.forEach { (message, labels) ->
                SourceNote(text(Res.string.sources_feature_limit, featureLine(labels), message), muted)
            }
        }
        if (account) {
            SourceLink(text(Res.string.sources_manage), "person-circle") { store.go(PageId.ACCOUNT) }
        }
    }
}

@Composable
private fun SourceNote(value: String, color: Color) {
    Text(value, color = color, style = MochiTheme.textStyles.bodyMedium)
}

@Composable
private fun SourceLink(label: String, icon: String, destructive: Boolean = false, onClick: () -> Unit) {
    val tint = if (destructive) MochiTheme.colorScheme.error else MochiTheme.colorScheme.primary
    MochiListRow(title = label, onClick = onClick, destructive = destructive, chevron = !destructive,
        colors = MochiListDefaults.colors(content = tint), leading = { Glyph(icon, tint = tint, filled = false) })
}

@Composable
private fun Agreement(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // Agreement text must wrap rather than ellipsize like a list row title.
    Row(Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand)
        .toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        MochiCheckbox(checked, null, Modifier.clearAndSetSemantics {})
        Text(label, style = MochiTheme.textStyles.subhead)
    }
}

@Composable
private fun TermsInfo(store: AppStore, terms: TermsBundle, muted: Color, full: Boolean) {
    val state = store.source
    if (state.account.isNotBlank()) SourceNote(text(Res.string.sources_account, state.name.ifBlank { state.account }), muted)
    if (full) {
        SourceNote(text(Res.string.sources_operator, terms.operator), muted)
        SourceNote(text(Res.string.sources_region, state.region, I18n.languages.getValue(store.language)), muted)
    }
    SourceNote(text(Res.string.sources_revision, terms.version, terms.effective), muted)
    if (store.consent) store.readPref("accepted")?.let { SourceNote(text(Res.string.sources_accepted, it.substringBefore('T')), muted) }
}

@Composable
fun SourceDialog(store: AppStore) {
    val mode = store.dialog
    val provider = store.provider
    val state = store.source
    val termsTitle = text(Res.string.sources_terms, provider.name)
    // Mochi keeps the body mounted until the closing animation finishes. Its action bar stays outside the scroll viewport.
    MochiDialog(
        visible = mode == DialogId.TERMS,
        onDismissRequest = { if (store.dialog == DialogId.TERMS) store.dialog = null },
        title = termsTitle, dismissOnOutsideTap = true,
        modifier = Modifier.width(624.dp).semantics { paneTitle = termsTitle },
        actions = persistentListOf(MochiDialogAction(text(Res.string.sources_done), MochiDialogActionRole.Primary))
    ) {
        val terms = store.terms
        val colors = MochiTheme.colorScheme
        val muted = if (store.highContrast) colors.onSurface else colors.onSurfaceVariant
        MochiDialogScrollContent {
            if (!terms.isApplicable()) {
                Text(text(Res.string.sources_unavailable, provider.name), color = colors.error)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TermsInfo(store, terms, muted, full = true)
                }
                Text(terms.text, Modifier.padding(vertical = 12.dp), style = MochiTheme.textStyles.body)
                TermsSection(store, text(Res.string.sources_original), terms.original)
                TermsSection(store, text(Res.string.sources_privacy), terms.privacy)
                SourceNote(text(Res.string.sources_withdraw_info), muted)
            }
        }
    }
    val revokeTitle = text(Res.string.sources_revoke_title, provider.name)
    val message = when {
        provider.imports != null -> text(Res.string.sources_revoke_local)
        state.account.isNotBlank() -> text(Res.string.sources_revoke_profile, state.name.ifBlank { state.account })
        else -> text(Res.string.sources_revoke_device)
    }
    MochiDialog(
        visible = mode == DialogId.REVOKE,
        onDismissRequest = { if (store.dialog == DialogId.REVOKE) store.dialog = null },
        title = revokeTitle, message = message,
        modifier = Modifier.width(488.dp).semantics { paneTitle = revokeTitle },
        actions = persistentListOf(
            MochiDialogAction(text(Res.string.sources_remove), MochiDialogActionRole.Destructive) {
                if (store.dialog == DialogId.REVOKE && store.consent) store.revoke()
            },
            MochiDialogAction(text(Res.string.sources_read)) { store.dialog = DialogId.TERMS },
            MochiDialogAction(text(Res.string.sources_cancel), MochiDialogActionRole.Cancel)
        )
    )
}

@Composable
private fun TermsSection(store: AppStore, label: String, content: String?) {
    if (content.isNullOrBlank()) return
    val value = content.trim()
    if (value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)) {
        MochiListSection(Modifier.padding(bottom = 10.dp), animateHeight = false) {
            MochiListRow(label, subtitle = value, onClick = { store.platform.openLink(value) },
                trailing = { Glyph("open", tint = MochiTheme.colorScheme.primary, filled = false) })
        }
    } else {
        Text(label, Modifier.semantics { heading() }, style = MochiTheme.textStyles.navTitle)
        Text(value, Modifier.padding(top = 4.dp, bottom = 12.dp), style = MochiTheme.textStyles.body)
    }
}
