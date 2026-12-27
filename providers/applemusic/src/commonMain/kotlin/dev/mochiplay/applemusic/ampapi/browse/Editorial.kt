package dev.mochiplay.applemusic.ampapi.browse

import dev.mochiplay.applemusic.ampapi.*
import kotlinx.serialization.json.JsonObject

data class EditorialOptions(val subscriber: Boolean = false, val language: String = "")

private fun EditorialOptions.roomParams() = mapped(language) + mapOf(
    "omit[resource:artists]" to "autos", "relate[songs]" to "albums", "include[albums]" to "artists", "include[songs]" to "artists",
    "fields[albums]" to "artistName,artistUrl,artwork,contentRating,editorialArtwork,editorialNotes,name,playParams,releaseDate,url,trackCount",
    "extend[albums]" to "artistUrl", "art[url]" to "f",
)

suspend fun BrowseClient.grouping(nameOrId: String, options: EditorialOptions = EditorialOptions(), storefront: String = client.storefront): Page {
    val target = nameOrId.trim()
    require(target.isNotEmpty())
    var path = "/v1/editorial/${storefrontCode(storefront)}/groupings"
    val params = mapped(options.language).apply {
        if (isCatalogId(target)) path += "/$target" else put("name", target)
        put("tabs", if (options.subscriber) "subscriber" else "nonsubscriber")
        put("art[url]", "f")
        put("extend", "editorialArtwork,artistUrl,plainEditorialNotes")
        put("omit[resource:artists]", "autos")
        put("relate[songs]", "albums")
        put("include[albums]", "artists")
        put("include[songs]", "artists")
        put("include[music-videos]", "artists")
        put("include[stations]", "events,radio-show")
        put("include[groupings]", "curator")
        put("extend[station-events]", "editorialVideo")
        put("fields[artists]", "name,url,artwork,editorialArtwork,genreNames,plainEditorialNotes")
        put("fields[albums]", "artistName,artistUrl,artwork,contentRating,editorialArtwork,plainEditorialNotes,name,playParams,releaseDate,url,trackCount")
    }
    val root = fetch(path, params).first(path)
    return Page(root.name, root.related("tabs").flatMap { it.related("children").ifEmpty { listOf(it) } }.editorialSections())
}

suspend fun BrowseClient.room(roomId: String, options: EditorialOptions = EditorialOptions(), storefront: String = client.storefront): Page {
    val path = "/v1/editorial/${storefrontCode(storefront)}/rooms/${segment(roomId.trim())}"
    val room = fetch(path, options.roomParams()).first(path)
    return room.relationship("contents").gridPage(room.id, room.attributes.display("title"))
}

suspend fun BrowseClient.roomNext(nextPath: String, options: EditorialOptions = EditorialOptions()): Page {
    require(nextPath.isNotBlank())
    val doc = fetch(continueNextUrl(nextPath, options.roomParams()))
    return doc.page(doc.raw).gridPage()
}

suspend fun BrowseClient.multiRoom(multiRoomId: String, options: EditorialOptions = EditorialOptions(), storefront: String = client.storefront): Page {
    val path = "/v1/editorial/${storefrontCode(storefront)}/multirooms/${segment(multiRoomId.trim())}"
    val params = mapped(options.language) + mapOf("extend" to "editorialArtwork,uber,lockupStyle", "art[url]" to "f")
    val root = fetch(path, params).first(path)
    val uber = root.attributes.obj("uber")
    val art = uber.obj("masterArt")
    val colors = art.takeIf { it.isNotEmpty() }?.palette()?.let {
        it.copy(textColor1 = it.textColor1.ifBlank { uber.str("titleTextColor") }.ifBlank { uber.str("primaryTextColor") })
    }
    return Page(root.attributes.display("title"), root.related("children").editorialSections(), wideUrl = art.str("url"), colors = colors)
}

suspend fun BrowseClient.curator(curatorId: String, options: EditorialOptions = EditorialOptions(), storefront: String = client.storefront): Page {
    val path = "/v1/catalog/${storefrontCode(storefront)}"
    val id = curatorId.trim()
    require(id.isNotEmpty())
    val params = mapped(options.language) + mapOf("include" to "grouping,playlists", "extend" to "editorialArtwork", "art[url]" to "f")
    val primary = params + mapOf("ids[apple-curators]" to id, "extend[apple-curators]" to "playlistCount", "omit[resource]" to "autos")
    val curator = fetch(path, primary).data.firstOrNull() ?: fetch(path, params + ("ids[curators]" to id)).first("$path/curators/${segment(id)}")
    val a = curator.attributes
    val art = a.art("bannerUber", "epicStageWide", "musicFullscreenStatic16x9", "subscriptionHero")
    val groupingId = curator.firstId("grouping")
    val linked = if (groupingId.isBlank()) null else optional { grouping(groupingId, options, storefront) }
    val sections = linked?.sections.orEmpty().ifEmpty {
        val items = curator.related("playlists").items()
        if (items.isEmpty()) emptyList() else listOf(Section(title = "Playlists", style = ShelfStyle.GRID, items = items))
    }
    return Page(curator.name, sections, description = a.obj("plainEditorialNotes").brief().ifBlank { a.obj("editorialNotes").brief() },
        wideUrl = art?.str("url").orEmpty(), imageUrl = if (art == null) curator.artworkUrl else "", colors = art?.palette() ?: curator.artworkColors)
}

internal fun JsonObject.description() = str("description").plain().ifBlank { obj("description").longText() }

// Traverse only container nodes; a resource can be referenced by more than one parent.
internal fun List<Resource>.leaves(container: (Resource) -> Boolean): List<Resource> = buildList {
    val pending = ArrayDeque(this@leaves)
    val visited = mutableSetOf<Pair<String, String>>()
    while (pending.isNotEmpty()) {
        val node = pending.removeFirst()
        if (!container(node)) add(node)
        else if (node.id.isEmpty() || visited.add(node.type to node.id)) {
            for (child in node.related("children").asReversed()) pending.addFirst(child)
        }
    }
}

private fun List<Resource>.editorialSections(): List<Section> = leaves { it.attributes.str("editorialElementKind") == "382" }.mapNotNull { node ->
    val a = node.attributes
    val title = node.name.ifBlank { a.display("title") }
    val section = when (val kind = a.str("editorialElementKind")) {
        "316" -> Section(node.id, title, ShelfStyle.HERO, node.related("children").mapNotNull { it.hero() })
        "317", "320", "383" -> Section(node.id, title, ShelfStyle.HERO, listOfNotNull(node.hero()))
        "326", "345", "327", "385", "386", "394" -> {
            val items = node.related("contents").items()
            val style = when (kind) {
                "327" -> ShelfStyle.TRACKS
                "385", "386", "394" -> ShelfStyle.BRICK
                else -> items.shelf()
            }
            val more = node.firstId("room").takeIf { it.isNotBlank() }?.let { StoreTarget(StoreTargetKind.ROOM, it) }
            Section(node.id, title, style, items, moreTarget = more)
        }
        "391", "322" -> Section(node.id, title, ShelfStyle.LINKS, a.arr("links").filterIsInstance<JsonObject>().map { link ->
            Item(ItemKind.LINK, title = link.str("label"), url = link.str("url"), target = parseStoreLink(link.str("url")))
        })
        "488" -> Section(node.id, title, ShelfStyle.LIVE, (node.related("contents") + node.related("children").flatMap { it.related("contents") }).items())
        "404" -> Section(node.id, title, ShelfStyle.TEXT, subtitle = a.description())
        else -> return@mapNotNull null
    }
    section.takeIf { it.items.isNotEmpty() || it.subtitle.isNotBlank() }
}

private fun JsonObject.heroArt() = art("subscriptionHero", "superHeroWide", "storeFlowcase", "bannerUber", "epicStageWide", "centeredFullscreenBackground")

private fun Resource.hero(): Item? {
    val a = attributes
    val content = related("contents").firstOrNull()
    val mapped = content?.browseItem()
    val tag = a.str("designTag")
    val badge = a.str("designBadge")
    val item = mapped ?: run {
        val link = a.obj("link").str("url").ifBlank { return null }
        Item(ItemKind.LINK, id, title = tag.ifBlank { name }.ifBlank { badge }, url = link, target = parseStoreLink(link))
    }
    val art = a.obj("artwork").takeIf { it.str("url").isNotBlank() } ?: a.heroArt() ?: content?.attributes?.heroArt()
    val clip = content?.attributes?.motion("motionWideVideo21x9", "motionMediumVideo16x9", "motionArtistWide16x9", "motionArtistFullscreen16x9", "motionDetailTall")
    return item.copy(badge = badge, note = if (mapped == null) item.note else tag.ifBlank { item.note },
        wideUrl = art?.str("url") ?: item.wideUrl, colors = art?.palette() ?: item.colors, videoUrl = clip?.str("video").orEmpty().ifBlank { item.videoUrl })
}
