package dev.mochiplay.app.browse

import dev.mochiplay.i18n.*

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mochiplay.app.Art
import dev.mochiplay.app.Glyph
import dev.mochiplay.app.PageId
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.Concert
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole

@Composable
internal fun Browser.EventShelf(events: List<Concert>) {
    Shelf(text(Res.string.browse_upcoming_concerts), events.size, if (size.desktop) size.cell(size.videoColumns) else size.banner,
        { app.go(PageId.EVENTS) }) { EventCard(events[it]) }
}

@Composable
private fun Browser.EventCard(event: Concert) {
    Column(Modifier.fillMaxWidth().refreshItem(event).clip(RoundedCornerShape(10.dp)).browseClick { app.go(PageId.EVENT, event.id) }.padding(5.dp)) {
        Art(index.artist(event.artist)?.cover ?: event.cover, Modifier.fillMaxWidth().aspectRatio(1.85f), 10.dp)
        Label(event.date, Modifier.padding(top = 9.dp), 14, accent, FontWeight.SemiBold)
        Label(event.artist, Modifier.padding(top = 2.dp), size = 19, weight = FontWeight.Bold, lines = 2)
        Label(listOf(event.city, event.venue).caption(), Modifier.padding(top = 2.dp), size = 15, color = muted, lines = 2)
    }
}

internal fun LazyListScope.concerts(b: Browser, ui: SectionUi) = with(b) {
    val cities = index.events.map { it.city }.distinct()
    item {
        Heading(text(Res.string.browse_concerts))
        Selector(listOf("" to text(Res.string.browse_all_cities)) + cities.map { it to it }, ui.city) { ui.city = it }
        val nearby = cities.firstOrNull()
        if (nearby != null) {
            var preview by remember { mutableStateOf(false) }
            BrowseTextButton({ preview = true }, Modifier.padding(horizontal = (size.edge - 10.dp).coerceAtLeast(0.dp))) {
                Glyph("location", size = 18.dp, tint = accent)
                Label(text(Res.string.browse_nearby_concerts), color = accent)
            }
            MochiDialog(
                visible = preview, onDismissRequest = { preview = false }, dismissOnOutsideTap = true,
                title = text(Res.string.browse_location_prompt, nearby), message = text(Res.string.browse_location_note),
                actions = persistentListOf(
                    MochiDialogAction(text(Res.string.browse_choose_manually), MochiDialogActionRole.Cancel) {
                        app.toast(text(Res.string.browse_manual_location))
                    },
                    MochiDialogAction(text(Res.string.browse_use_city, nearby), MochiDialogActionRole.Primary) { ui.city = nearby },
                ),
            )
        }
    }
    val shows = index.events.filter { ui.city.isBlank() || it.city == ui.city }
    tiles(shows, size, if (size.desktop) size.videoColumns else 1) { EventCard(it) }
    if (shows.isEmpty()) item { EmptyPage("ticket", text(Res.string.browse_no_concerts)) }
}

internal fun LazyListScope.concertDetail(b: Browser) = with(b) {
    val event = index.events.firstOrNull { it.id == route.arg }
    if (event == null || !app.can(Action.EVENTS)) {
        item { EmptyPage("ticket", text(Res.string.browse_no_show_details)) }
        return@with
    }
    val songs = index.resolve(event.tracks)
    item {
        Heading(event.artist)
        Column(Modifier.fillMaxWidth().padding(horizontal = size.edge)) {
            val path = index.banners.firstOrNull { it.second.artist == event.artist }?.first ?: event.cover
            Art(path, Modifier.fillMaxWidth().aspectRatio(if (size.desktop) 3.2f else 1.65f), 14.dp)
            Label(event.date, Modifier.padding(top = 16.dp), 18, accent, FontWeight.SemiBold)
            Label(listOf(event.city, event.venue).caption(), Modifier.padding(top = 3.dp), size = 22, weight = FontWeight.Bold, lines = 3)
            if (app.can(Action.EXTERNAL_LINK)) {
                Spacer(Modifier.height(4.dp))
                TicketPreview(event)
            }
            if (index.artist(event.artist) != null) NavLine(event.artist, "mic") { app.go(PageId.ARTIST, event.artist) }
        }
        if (songs.isNotEmpty()) {
            SectionTitle(text(Res.string.browse_setlist))
            PlayButtons(songs, Modifier.padding(horizontal = size.edge, vertical = 8.dp))
        }
    }
    songRows(b, songs)
}

@Composable
private fun TicketPreview(event: Concert) {
    var preview by remember { mutableStateOf(false) }
    BrowseTextButton({ preview = true }, Modifier.offset(x = (-10).dp)) {
        Glyph("ticket", size = 19.dp, tint = accent)
        Label(text(Res.string.browse_ticket_preview), color = accent)
    }
    MochiDialog(
        visible = preview, onDismissRequest = { preview = false }, dismissOnOutsideTap = true,
        title = event.artist,
        message = listOf(event.date, listOf(event.city, event.venue).caption(), text(Res.string.browse_no_ticket_sales)).joinToString("\n"),
        actions = persistentListOf(MochiDialogAction(text(Res.string.browse_done), MochiDialogActionRole.Primary)),
    )
}
