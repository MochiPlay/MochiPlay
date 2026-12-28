package dev.mochiplay.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiDropdown
import ui.feice.mochi.basic.MochiDropdownDefaults
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiItemLayout
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.Text as MochiText
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import dev.mochiplay.app.player.LyricsFontStatus
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.MochiDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.mochiplay.app.*
import dev.mochiplay.app.player.LosslessWaveformIcon
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.Quality
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListLeadingStyle
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection

@Composable
fun SettingsScreen(store: AppStore, wide: Boolean, modifier: Modifier = Modifier, bottomPadding: Dp = 0.dp,
                   page: PageId = store.page) {
    if (page != PageId.SETTINGS && page != PageId.ACCOUNT) return
    val account = page == PageId.ACCOUNT
    // Keep the active prompt mounted when resizing switches the page between one and two columns.
    var signingIn by remember(page, store.provider.id) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val backdrop = MochiDefaults.groupedBackground()
    val collapse = dev.mochiplay.app.browse.rememberCollapseProgress(scroll)
    BoxWithConstraints(modifier.fillMaxSize().background(backdrop), contentAlignment = Alignment.TopCenter) {
        val split = wide && maxWidth >= 840.dp
        val edge = if (wide && maxWidth >= 600.dp) 32.dp else if (maxWidth < 360.dp) 14.dp else 16.dp
        val gap = Arrangement.spacedBy(20.dp)
        val limit = Modifier.widthIn(max = if (split) 1160.dp else 740.dp)
        val desktop = LocalWindowChrome.current != null
        Box((if (desktop) Modifier else limit).fillMaxSize()) {
            dev.mochiplay.app.browse.GlassTopBarScaffold(
                edge = edge,
                progress = collapse,
                title = page.label,
                leading = {
                    MochiBarIconButton(
                        onClick = { store.back() },
                        colors = MochiButtonDefaults.barColors(),
                        modifier = Modifier.semantics { contentDescription = text(Res.string.settings_back) },
                    ) {
                        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                        Glyph("chevron-forward", Modifier.scale(if (rtl) 1f else -1f, 1f), 22.dp, tint = LocalContentColor.current)
                    }
                },
            ) {
                val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                Column(Modifier.align(Alignment.TopCenter).then(if (desktop) limit else Modifier).fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(start = edge, end = edge, top = statusTop + topBarContentPadding(64.dp), bottom = bottomPadding + 32.dp), gap) {
                    MochiText(page.label, Modifier.semantics { heading() }, style = dev.mochiplay.app.browse.pageTitleStyle(),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    key(page, store.provider.id, store.source.account, store.source.region) {
                        val first: @Composable () -> Unit = {
                            if (account) AccountIdentity(store, onSignIn = { signingIn = true }) else {
                                AccountAndTermsSettings(store)
                                PlaybackSettings(store)
                                DownloadSettings(store)
                            }
                        }
                        val second: @Composable () -> Unit = {
                            if (account) AccountServices(store) else {
                                PersonalSettings(store)
                                AppearanceSettings(store)
                            }
                        }
                        if (split) {
                            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(28.dp)) {
                                Column(Modifier.weight(1f), gap) { first() }
                                Column(Modifier.weight(1f), gap) { second() }
                            }
                        } else {
                            first()
                            second()
                        }
                    }
                }
            }
        }
    }
    if (signingIn) InteractiveSignInDialog(store) { signingIn = false }
}

@Composable
private fun AccountAndTermsSettings(store: AppStore) {
    MochiListSection(animateHeight = false) {
        if (store.provider.account != null) IdentityRow(store) { store.go(PageId.ACCOUNT) }
        MochiListRow(PageId.TERMS.label, value = store.provider.name,
            leading = { Tile("document-text", Color(0xFF258BFF)) }, leadingStyle = MochiListLeadingStyle.Tile,
            chevron = true, onClick = { store.go(PageId.TERMS) })
        if (store.can(Action.IMPORT)) {
            MochiListRow(text(Res.string.settings_import), leading = { Tile("folder", Color(0xFFF69C19)) },
                leadingStyle = MochiListLeadingStyle.Tile, chevron = true, onClick = { store.dialog = DialogId.IMPORT })
        }
    }
}

@Composable
internal fun IdentityRow(store: AppStore, onClick: (() -> Unit)?) {
    val state = store.source
    val name = state.name.ifBlank { store.provider.account?.accounts?.get(state.account).orEmpty() }
    val initial = name.trim().take(1)
    val signedIn = state.account.isNotBlank()
    MochiListRow(
        title = if (signedIn) name.ifBlank { state.account } else text(Res.string.settings_sign_in),
        subtitle = if (signedIn) text(Res.string.settings_account_summary, store.provider.name, planTitle(state)) else store.provider.name,
        leading = {
            Box(Modifier.size(50.dp).background(Brush.verticalGradient(
                listOf(Color(0xFF93ADD8), Color(0xFF536A99))), CircleShape), contentAlignment = Alignment.Center) {
                if (initial.isNotEmpty() && signedIn) MochiText(initial, color = Color.White,
                    style = MochiTheme.textStyles.titleLarge.copy(fontWeight = FontWeight.Medium, fontSize = 22.sp),
                    maxLines = 1, softWrap = false)
                else Glyph("person", size = 25.dp, tint = Color.White)
            }
        },
        leadingStyle = MochiListLeadingStyle.Tile, leadingSize = 50.dp, chevron = onClick != null,
        onClick = onClick,
        modifier = Modifier.heightIn(min = 78.dp)
    )
}

@Composable
private fun PersonalSettings(store: AppStore) {
    val signedIn = store.source.account.isNotBlank()
    val profile = signedIn && store.provider.account != null
    val recommendations = profile && store.can(Action.RECOMMENDATIONS)
    val controls = profile && store.can(Action.PARENTAL_CONTROL)
    val notifications = store.provider.community != null && store.can(Action.NOTIFICATIONS)
    val friends = store.provider.community != null && store.can(Action.SOCIAL)
    val history = store.can(Action.HISTORY)
    val canSaveFavorites = store.can(Action.FAVORITE) && store.can(Action.SAVE)
    if (!(recommendations || controls || notifications || friends || history || canSaveFavorites)) return
    MochiListSection(header = text(Res.string.settings_privacy), animateHeight = false) {
        if (friends) MochiListRow(PageId.SOCIAL.label, leading = { Tile("people", Color(0xFF377AEF)) },
            leadingStyle = MochiListLeadingStyle.Tile, chevron = true, onClick = { store.go(PageId.SOCIAL) })
        if (notifications) IconSettingSwitch(text(Res.string.settings_notifications), "notifications", Color(0xFFFF3B30),
            store.community.notifications) {
            store.social(Action.NOTIFICATIONS, "", it.toString())
        }
        if (recommendations) IconSettingSwitch(text(Res.string.settings_recommendations), "sparkles", Color(0xFFAF52DE),
            store.source.recommendations) {
            store.account(Action.RECOMMENDATIONS, it.toString())
        }
        if (canSaveFavorites) IconSettingSwitch(text(Res.string.settings_save_favorites), "star", Color(0xFFFF2D55),
            store.saveFavorites) {
            store.saveFavorites = it
            store.persistSettings()
        }
        if (controls) IconSettingSwitch(text(Res.string.settings_explicit), "shield-checkmark", Color(0xFF5856D6),
            store.source.parentalControl) {
            store.account(Action.PARENTAL_CONTROL, if (it) "on" else "off")
        }
        if (history) MochiListRow(PageId.HISTORY.label, leading = { Tile("time", Color(0xFF30B0C7)) },
            leadingStyle = MochiListLeadingStyle.Tile, chevron = true, onClick = { store.go(PageId.HISTORY) })
    }
}

@Composable
private fun AppearanceSettings(store: AppStore) {
    MochiListSection(header = text(Res.string.settings_accessibility), animateHeight = false) {
        LanguageMenu(store)
        PreferenceMenu(text(Res.string.settings_theme), store.theme, mapOf(
            "system" to text(Res.string.settings_system), "light" to text(Res.string.settings_light),
            "dark" to text(Res.string.settings_dark)
        ), "contrast") {
            store.theme = it
            store.persistSettings()
        }
        AppearanceOptions(store)
        SettingSwitch(text(Res.string.settings_reduce_motion), store.reduceMotion, "accessibility") {
            store.reduceMotion = it
            store.persistSettings()
        }
        SettingSwitch(text(Res.string.settings_high_contrast), store.highContrast, "eye") {
            store.highContrast = it
            store.persistSettings()
        }
        if (store.can(Action.LYRICS)) {
            SettingSwitch(text(Res.string.settings_large_lyrics), store.largeLyrics, "text") {
                store.largeLyrics = it
                store.persistSettings()
            }
            LyricsFontSettingRow(store)
        }
    }
}

@Composable
private fun LyricsFontSettingRow(store: AppStore) {
    var confirmDownload by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val status = store.lyricsFontStatus
    val statusText = when (status) {
        LyricsFontStatus.NotDownloaded -> "未下载"
        is LyricsFontStatus.Downloading -> "下载中 ${(status.progress * 100).toInt()}%"
        LyricsFontStatus.Ready -> "已下载"
        is LyricsFontStatus.Failed -> "失败，点击重试"
    }
    MochiListRow(
        title = "界面与歌词字体（Apple SF Pro）",
        leading = { Glyph("text", tint = MochiTheme.colorScheme.primary) },
        trailing = {
            MochiText(
                statusText,
                style = MochiTheme.textStyles.subhead.copy(
                    color = MochiTheme.colorScheme.onBackground.copy(alpha = 0.62f),
                ),
            )
        },
        onClick = {
            when (status) {
                LyricsFontStatus.NotDownloaded, is LyricsFontStatus.Failed -> confirmDownload = true
                LyricsFontStatus.Ready -> confirmDelete = true
                is LyricsFontStatus.Downloading -> Unit
            }
        },
    )
    MochiDialog(
        visible = confirmDownload,
        onDismissRequest = { confirmDownload = false },
        title = "下载 Apple SF Pro 字体",
        message = dev.mochiplay.app.player.fontDownloadMessage,
        actions = persistentListOf(
            MochiDialogAction("取消", MochiDialogActionRole.Cancel),
            MochiDialogAction("同意并下载", MochiDialogActionRole.Primary) { store.downloadLyricsFont() },
        ),
    )
    MochiDialog(
        visible = confirmDelete,
        onDismissRequest = { confirmDelete = false },
        title = "移除 SF Pro 字体",
        message = "删除下载的四款 SF Pro Display 并停用歌词的 Apple 字体。另行导入的字体文件会保留。",
        actions = persistentListOf(
            MochiDialogAction("取消", MochiDialogActionRole.Cancel),
            MochiDialogAction("删除", MochiDialogActionRole.Destructive) { store.removeLyricsFont() },
        ),
    )
}

@Composable
internal fun Tile(icon: String, color: Color) {
    Box(Modifier.size(30.dp).background(color, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
        Glyph(icon, size = 19.dp, tint = Color.White)
    }
}

@Composable
internal fun SettingSwitch(title: String, checked: Boolean, icon: String? = null, onChange: (Boolean) -> Unit) {
    MochiListRow(title, onClick = { onChange(!checked) }, role = Role.Switch, toggleableState = ToggleableState(checked),
        leading = icon?.let { { Glyph(it, tint = MochiTheme.colorScheme.primary) } },
        trailing = { MochiSwitch(checked, null, Modifier.clearAndSetSemantics {}) })
}

@Composable
internal fun IconSettingSwitch(title: String, icon: String, color: Color, checked: Boolean, onChange: (Boolean) -> Unit) {
    MochiListRow(title, leading = { Tile(icon, color) }, leadingStyle = MochiListLeadingStyle.Tile,
        onClick = { onChange(!checked) }, role = Role.Switch, toggleableState = ToggleableState(checked),
        trailing = { MochiSwitch(checked, null, Modifier.clearAndSetSemantics {}) })
}

@Composable
internal fun <T> SelectSetting(
    title: String, current: T, choices: Map<T, String>,
    leading: (@Composable () -> Unit)? = null,
    onSelect: (T) -> Unit
) {
    if (current !is Quality && current in choices) {
        PreferenceMenu(title, current, choices, select = onSelect)
        return
    }
    var open by remember { mutableStateOf(false) }
    val keys = choices.keys.toList()
    val items = choices.map { (value, label) ->
        val lossless = value == Quality.LOSSLESS || value == Quality.HI_RES
        MochiItem(label, icon = if (lossless) ({ tint -> LosslessWaveformIcon(color = tint, height = 13.dp) }) else null)
    }.toImmutableList()
    MochiListRow(title, leading = leading, leadingStyle = MochiListLeadingStyle.Tile,
        modifier = Modifier.heightIn(min = 50.dp), trailing = {
        MochiDropdown(
            expanded = open, onExpandedChange = { open = it }, items = items,
            selectedIndex = keys.indexOf(current),
            onItemClick = { index -> if (keys[index] != current) onSelect(keys[index]) },
            behavior = MochiDropdownDefaults.behavior(align = MochiAlign.End, itemLayout = MochiItemLayout.Ios),
            buttonMinHeight = 36.dp, buttonPadding = PaddingValues(horizontal = 12.dp), menuWidth = 264.dp
        ) {
            MochiText(choices[current] ?: text(Res.string.settings_unavailable), Modifier.weight(1f, fill = false),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(6.dp))
            Glyph("chevron-expand", size = 14.dp, tint = LocalContentColor.current)
        }
    })
}
