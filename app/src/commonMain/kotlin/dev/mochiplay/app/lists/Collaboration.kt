package dev.mochiplay.app.lists

import dev.mochiplay.i18n.*

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import ui.feice.mochi.basic.MochiAvatar
import ui.feice.mochi.basic.MochiHorizontalDivider
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.*
import dev.mochiplay.app.browse.*
import dev.mochiplay.provider.*
import io.github.alexzhirkevich.qrose.rememberQrCodePainter

@Composable
internal fun Participant(
    person: Person,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            person.avatar != null -> MochiAvatar(size = 44.dp) { Art(person.avatar, Modifier.fillMaxSize(), 0.dp) }
            person.name.isNotBlank() -> MochiAvatar(person.name.take(1), size = 44.dp)
            else -> MochiAvatar(size = 44.dp) { Glyph("person", size = 20.dp, tint = muted) }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Label(person.name, weight = FontWeight.Medium)
            if (subtitle.isNotEmpty()) Label(subtitle, size = 14, color = muted, lines = 2)
        }
        trailing()
    }
}

@Composable
internal fun Collaboration(store: AppStore, list: Playlist, close: () -> Unit) {
    val c = store.community
    val members = c.members[list.id].orEmpty()
    val owner = store.role(list.id) == "owner"
    val canApprove = owner && store.allowed(Action.APPROVE, list)
    val people = c.people.associateBy { it.id }
    val requests = c.requests.filter { it.startsWith("${list.id}:") }.map { it.substringAfter(':') }
    var ending by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf(false) }
    val link = c.invite?.takeIf { it.substringAfterLast('/') == list.id }
    val title = if (members.isEmpty()) text(Res.string.lists_collaborative_playlist) else text(Res.string.lists_manage_collaboration)
    fun roleMenu(id: String, role: String?): List<ListMenuItem> {
        if (!canApprove || id == store.source.account) return emptyList()
        return listOf(
            ListMenuItem(text(Res.string.lists_editor), "pencil", role == "editor") { store.social(Action.APPROVE, list.id, "$id:editor") },
            ListMenuItem(text(Res.string.lists_listener), "headset", role == "listener") { store.social(Action.APPROVE, list.id, "$id:listener") },
            ListMenuItem(
                if (role == null) text(Res.string.lists_decline) else text(Res.string.lists_remove_member),
                "remove-circle",
                destructive = true,
                divider = true,
            ) {
                store.social(Action.APPROVE, list.id, "$id:remove")
            }
        )
    }
    Form(title, close) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ListCover(store, list, Modifier.width(64.dp), 10.dp)
            Label(list.title, Modifier.weight(1f), 19, weight = FontWeight.SemiBold, lines = 2)
        }
        if (members.isEmpty()) {
            Label(text(Res.string.lists_collaboration_explanation), color = muted, lines = 5)
            if (store.allowed(Action.COLLABORATE, list)) MusicButton(text(Res.string.lists_start_collaboration),
                { store.social(Action.COLLABORATE, list.id) }, Modifier.fillMaxWidth(), icon = "people")
            return@Form
        }
        if (owner && store.allowed(Action.INVITE, list)) {
            MochiListSection(animateHeight = false) {
                if (link == null) {
                    MochiListRow(text(Res.string.lists_create_invite), leading = { Glyph("link", size = 20.dp, tint = accent) },
                        onClick = { store.social(Action.INVITE, list.id) })
                } else {
                    MochiListRow(if (qr) text(Res.string.lists_hide_qr) else text(Res.string.lists_show_qr),
                        leading = { Glyph("qr-code", size = 20.dp, tint = accent) }, onClick = { qr = !qr })
                    if (qr) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            Image(rememberQrCodePainter(link) {}, text(Res.string.lists_invite_qr),
                                Modifier.size(200.dp).background(Color.White, RoundedCornerShape(16.dp)).padding(18.dp))
                        }
                    }
                    SelectionContainer {
                        Label(link, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), size = 14, color = muted, lines = 4)
                    }
                    if (store.can(Action.SHARE)) {
                        MochiListRow(text(Res.string.lists_share_invite),
                            leading = { Glyph("share", size = 20.dp, tint = accent) }, onClick = { store.share(link) })
                    }
                }
            }
        }
        if (requests.isNotEmpty() && canApprove) {
            val requestPeople = requests.mapNotNull { id -> people[id]?.let { id to it } }
            if (requestPeople.isNotEmpty()) {
                MochiListSection(header = text(Res.string.lists_pending), animateHeight = false) {
                    requestPeople.forEachIndexed { index, (id, person) ->
                        Participant(person, modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
                            ListOptions(roleMenu(id, null), "ellipsis-horizontal", text(Res.string.lists_review_request))
                        }
                        if (index < requestPeople.lastIndex) {
                            MochiHorizontalDivider(Modifier.padding(start = 72.dp, end = 16.dp), Dp.Hairline, hairline)
                        }
                    }
                }
            }
        }
        MochiListSection(header = text(Res.string.lists_collaborators), animateHeight = false) {
            members.forEachIndexed { index, id ->
                val role = c.roles["${list.id}:$id"]
                val user = people[id] ?: Person(id, if (id == store.source.account) text(Res.string.lists_you) else id)
                val roleLabel = when (role) {
                    "owner" -> text(Res.string.lists_owner)
                    "editor" -> text(Res.string.lists_editor)
                    else -> text(Res.string.lists_listener)
                }
                val menu = roleMenu(id, role)
                Participant(
                    user,
                    roleLabel,
                    modifier = Modifier.padding(start = 16.dp, end = if (menu.isEmpty()) 16.dp else 4.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    ListOptions(menu, label = text(Res.string.lists_member_access))
                }
                if (index < members.size - 1) {
                    MochiHorizontalDivider(Modifier.padding(start = 72.dp, end = 16.dp), Dp.Hairline, hairline)
                }
            }
        }
        if (owner && store.allowed(Action.INVITE, list)) {
            val candidates = c.people.filterNot { it.id in members || it.id in requests || it.id in c.blocked }
            if (candidates.isNotEmpty()) {
                MochiListSection(header = text(Res.string.lists_invite_friends), animateHeight = false) {
                    candidates.forEachIndexed { index, person ->
                        Participant(person, modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
                            IconAction("person-add", text(Res.string.lists_invite), tint = accent) {
                                store.social(Action.INVITE, list.id, person.id)
                            }
                        }
                        if (index < candidates.lastIndex) {
                            MochiHorizontalDivider(Modifier.padding(start = 72.dp, end = 16.dp), Dp.Hairline, hairline)
                        }
                    }
                }
            }
        }
        val leave = if (owner) text(Res.string.lists_end_collaboration) else text(Res.string.lists_leave_collaboration)
        val action = if (owner) Action.END_COLLABORATION else Action.LEAVE
        if (store.allowed(action, list)) {
            MochiListSection(animateHeight = false) {
                MochiListRow(leave, destructive = true, onClick = { ending = true })
            }
        }
        if (ending) Confirm(leave, if (owner) text(Res.string.lists_end_consequence) else text(Res.string.lists_leave_consequence),
            leave, { ending = false }) {
            store.social(action, list.id)
            close()
            if (!owner) store.back()
        }
    }
}

@Composable
internal fun Reaction(store: AppStore, list: Playlist, track: Track) {
    val key = "${list.id}:${track.id}"
    val active = store.community.reactions[key]
    val reactions = listOf("heart" to text(Res.string.lists_react_love), "flame" to text(Res.string.lists_react_fire), "thumbs-up" to text(Res.string.lists_react_like), "star" to text(Res.string.lists_react_favorite))
    val glyph = active?.takeIf { id -> reactions.any { it.first == id } }
    ListOptions(
        buildList {
            reactions.forEach { (icon, name) ->
                add(ListMenuItem(name, icon, icon == active) { store.social(Action.REACT, key, if (icon == active) "" else icon) })
            }
            if (active != null) add(ListMenuItem(text(Res.string.lists_clear_reaction), "close-circle", destructive = true, divider = true) {
                store.social(Action.REACT, key)
            })
        },
        icon = glyph ?: "happy",
        label = text(Res.string.lists_song_reaction),
        tint = if (glyph != null) accent else null,
    )
}
