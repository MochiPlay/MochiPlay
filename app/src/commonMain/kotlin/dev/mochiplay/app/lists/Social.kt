package dev.mochiplay.app.lists

import dev.mochiplay.i18n.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ui.feice.mochi.basic.MochiAvatar
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiListTextFieldRow
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.*
import dev.mochiplay.app.browse.*
import dev.mochiplay.provider.*
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection

@Composable
internal fun Friends(store: AppStore, bottom: Dp) {
    val c = store.community
    val m = LocalBrowseSize.current
    val profile = c.profile.ifBlank { store.source.name }
    val requests = c.people.filter { it.id in c.requests && it.id !in c.blocked }
    val people = c.people.filterNot { it.id in c.blocked || it in requests }
    val listening = people.mapNotNull { person ->
        if (!person.following) null else person.playing?.let(store::track)?.let { person to it }
    }
    var edit by remember { mutableStateOf(false) }
    var addMusic by remember { mutableStateOf(false) }
    var clearQueue by remember { mutableStateOf(false) }
    var block by remember { mutableStateOf<Person?>(null) }
    val inset = Modifier.padding(horizontal = m.edge)
    val trailingEnd = (m.edge - 13.dp).coerceAtLeast(0.dp)
    val rowInset = Modifier.padding(start = m.edge, end = trailingEnd)
    Column(Modifier.fillMaxSize()) {
        TopLine(store) {
            if (store.can(Action.SOCIAL)) {
                val editLabel = text(Res.string.lists_edit_profile)
                MochiBarIconButton({ edit = true }, Modifier.semantics { contentDescription = editLabel }) {
                    Glyph("pencil", size = 20.dp, tint = LocalContentColor.current)
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom + 24.dp)) {
            item {
                LargeTitle(text(Res.string.lists_friends))
                Row(inset.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (profile.isNotBlank()) MochiAvatar(profile.take(1), size = 68.dp)
                    else MochiAvatar(size = 68.dp) { Glyph("person", size = 28.dp, tint = muted) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label(profile.ifBlank { text(Res.string.lists_profile) }, size = 22, weight = FontWeight.Bold)
                        val following = c.people.count { it.following }
                        val followers = c.people.count { it.approved }
                        Label(text(Res.string.lists_follow_counts, following, followers), size = 14, color = muted, lines = 2)
                    }
                }
            }
            if (listening.isNotEmpty()) item {
                Shelf(text(Res.string.lists_friends_listening), listening.size, m.square) { i ->
                    val (person, track) = listening[i]
                    Column(Modifier.clip(RoundedCornerShape(10.dp)).browseClick(menu = { store.menu(track) }) { store.play(track) }) {
                        Box {
                            Art(track.cover, Modifier.fillMaxWidth().aspectRatio(1f), 10.dp)
                            if (person.avatar != null) Art(person.avatar, Modifier.align(Alignment.BottomStart).padding(8.dp)
                                .background(MochiTheme.colorScheme.surface, CircleShape).padding(2.dp).size(32.dp), 16.dp)
                        }
                        Label(track.title, Modifier.padding(top = 6.dp), 15, weight = FontWeight.Medium)
                        Label(person.name, size = 14, color = muted)
                    }
                }
            }
            if (requests.isNotEmpty() && store.can(Action.APPROVE)) {
                item { SectionTitle(text(Res.string.lists_follow_requests)) }
                val cols = if (m.desktop) m.columns(340.dp, 1) else 1
                tiles(requests, m, cols, 8.dp) { person ->
                    Column {
                        Participant(person) {
                            IconAction("checkmark-circle", text(Res.string.lists_approve), tint = accent) { store.social(Action.APPROVE, person.id) }
                            IconAction("close-circle", text(Res.string.lists_decline), tint = muted) { store.social(Action.APPROVE, person.id, "reject") }
                        }
                        if (cols == 1) MochiHorizontalDivider(Modifier.padding(start = 56.dp), Dp.Hairline, hairline)
                    }
                }
            }
            if (store.can(Action.GROUP_PLAY)) {
                val queue = c.queue.mapNotNull(store::track)
                item {
                    SectionTitle(text(Res.string.lists_listen_together)) {
                        Toggle(text(Res.string.lists_listen_together), c.sharing) { store.social(Action.GROUP_PLAY, "", it.toString()) }
                    }
                    if (!c.sharing) Label(text(Res.string.lists_group_description), inset, 15, muted, lines = 3)
                    else Row(rowInset.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Label(text(Res.string.lists_shared_queue), Modifier.weight(1f), 17, weight = FontWeight.SemiBold)
                        if (queue.isNotEmpty()) IconAction("play", text(Res.string.lists_play_shared_queue), tint = accent) { store.play(queue.first(), queue) }
                        IconAction("add", text(Res.string.lists_add_music), tint = accent) { addMusic = true }
                        if (queue.isNotEmpty()) IconAction("trash", text(Res.string.lists_clear_queue), tint = muted) { clearQueue = true }
                    }
                }
                if (c.sharing) {
                    itemsIndexed(queue) { index, track ->
                        Row(rowInset.fillMaxWidth().heightIn(min = 62.dp), verticalAlignment = Alignment.CenterVertically) {
                            TrackInfo(track, Modifier.weight(1f).browseClick(menu = { store.menu(track) }) {
                                store.play(track, queue, index)
                            }, store.current?.id == track.id && (store.queue != queue || store.queueIndex == index))
                            IconAction("remove-circle", text(Res.string.lists_remove_from_queue), tint = muted) { store.social(Action.GROUP_PLAY, track.id, "remove") }
                        }
                        MochiHorizontalDivider(Modifier.padding(start = m.edge + 56.dp, end = m.edge), Dp.Hairline, hairline)
                    }
                    if (queue.isEmpty()) item {
                        MusicButton(text(Res.string.lists_add_music), { addMusic = true },
                            Modifier.padding(horizontal = m.edge, vertical = 10.dp).widthIn(max = 280.dp), icon = "add")
                    }
                }
            }
            if (people.isNotEmpty()) {
                item { SectionTitle(text(Res.string.lists_find_friends)) }
                val cols = if (m.desktop) m.columns(340.dp, 1) else 1
                tiles(people, m, cols, 8.dp) { person ->
                    val status = when {
                        person.following && person.approved -> text(Res.string.lists_follow_each_other)
                        person.approved -> text(Res.string.lists_follows_you)
                        person.following -> text(Res.string.lists_following)
                        else -> ""
                    }
                    Column {
                        Participant(person, status) {
                            if (store.can(Action.FOLLOW) && !person.following) {
                                InlineAction(if (person.requested) text(Res.string.lists_requested) else text(Res.string.lists_follow), {
                                    store.social(Action.FOLLOW, person.id, if (person.requested) "unfollow" else "follow")
                                })
                            }
                            ListOptions(buildList {
                                if (store.can(Action.FOLLOW)) {
                                    if (person.requested) add(ListMenuItem(text(Res.string.lists_cancel_request), "close") { store.social(Action.FOLLOW, person.id, "unfollow") })
                                    if (person.following) add(ListMenuItem(text(Res.string.lists_unfollow), "person-remove") { store.social(Action.FOLLOW, person.id, "unfollow") })
                                    if (person.approved) add(ListMenuItem(text(Res.string.lists_remove_follower), "remove-circle", destructive = true) { store.social(Action.FOLLOW, person.id, "remove") })
                                }
                                if (store.can(Action.BLOCK)) add(ListMenuItem(text(Res.string.lists_block), "ban", destructive = true, divider = isNotEmpty()) { block = person })
                            })
                        }
                        if (cols == 1) MochiHorizontalDivider(Modifier.padding(start = 56.dp), Dp.Hairline, hairline)
                    }
                }
            }
            if (c.blocked.isNotEmpty() && store.can(Action.BLOCK)) {
                item { SectionTitle(text(Res.string.lists_blocked)) }
                val cols = if (m.desktop) m.columns(340.dp, 1) else 1
                tiles(c.people.filter { it.id in c.blocked }, m, cols, 8.dp) { person ->
                    Column {
                        Participant(person) { InlineAction(text(Res.string.lists_unblock), { store.social(Action.BLOCK, person.id) }) }
                        if (cols == 1) MochiHorizontalDivider(Modifier.padding(start = 56.dp), Dp.Hairline, hairline)
                    }
                }
            }
            if (c.reports.isNotEmpty()) item {
                SectionTitle(text(Res.string.lists_my_feedback))
                val reports = c.reports.asReversed()
                reports.forEachIndexed { index, report ->
                    val song = store.track(report.substringBefore(':'))
                    Column(inset.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (song != null) Label(song.title, weight = FontWeight.Medium)
                        Label(report.substringAfter(": "), size = 14, color = muted, lines = 4)
                    }
                    if (index < reports.lastIndex) MochiHorizontalDivider(inset, Dp.Hairline, hairline)
                }
            }
        }
    }
    if (addMusic && c.sharing) TrackPicker(store, { addMusic = false })
    if (clearQueue) Confirm(text(Res.string.lists_clear_shared_title), text(Res.string.lists_clear_shared_message), text(Res.string.lists_clear), { clearQueue = false }) {
        store.social(Action.GROUP_PLAY, "", "clear")
    }
    block?.let { person ->
        Confirm(text(Res.string.lists_block_name, person.name), text(Res.string.lists_block_message), text(Res.string.lists_block), { block = null }) {
            store.social(Action.BLOCK, person.id)
        }
    }
    if (edit) {
        var name by remember { mutableStateOf(profile) }
        var hidden by remember { mutableStateOf(c.privateProfile) }
        var notifications by remember { mutableStateOf(c.notifications) }
        val nicknamePlaceholder = text(Res.string.lists_nickname)
        Form(text(Res.string.lists_edit_profile), { edit = false }, enabled = name.isNotBlank(), initial = MochiSheetDetent.Medium, save = {
            if (name.trim() != profile) store.social(Action.SOCIAL, "profile", name.trim())
            if (hidden != c.privateProfile) store.social(Action.SOCIAL, "private", hidden.toString())
            if (notifications != c.notifications) store.social(Action.NOTIFICATIONS, "", notifications.toString())
        }) {
            MochiListSection(animateHeight = false) {
                MochiListTextFieldRow(
                    name, { name = it },
                    Modifier.semantics { contentDescription = nicknamePlaceholder },
                    placeholder = nicknamePlaceholder,
                    singleLine = true,
                )
            }
            MochiListSection(animateHeight = false) {
                val approval = text(Res.string.lists_approve_followers)
                MochiListRow(
                    approval,
                    onClick = { hidden = !hidden },
                    role = Role.Switch,
                    toggleableState = ToggleableState(hidden),
                    trailing = { MochiSwitch(hidden, null, Modifier.clearAndSetSemantics {}) },
                )
                if (store.can(Action.NOTIFICATIONS)) {
                    val label = text(Res.string.lists_notifications)
                    MochiListRow(
                        label,
                        onClick = { notifications = !notifications },
                        role = Role.Switch,
                        toggleableState = ToggleableState(notifications),
                        trailing = { MochiSwitch(notifications, null, Modifier.clearAndSetSemantics {}) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        MochiSwitch(value, change, Modifier.semantics { contentDescription = label })
    }
}
