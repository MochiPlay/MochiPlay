package dev.mochiplay.applemusic.ampapi.browse

import dev.mochiplay.applemusic.ampapi.*

data class SearchGroup(
    val key: String, val name: String, val style: ShelfStyle, val items: List<Item>, val next: String, val nextOffset: Int,
)

data class BrowseSearchResult(
    val term: String, val groups: List<SearchGroup>, val nextOffset: Map<String, Int>, val inLibrary: Map<String, Map<String, Boolean>>,
)

private val groupStyles = mapOf(
    "top" to ShelfStyle.SQUARE, "artist" to ShelfStyle.CIRCLE, "album" to ShelfStyle.SQUARE,
    "song" to ShelfStyle.TRACKS, "playlist" to ShelfStyle.SQUARE, "radio_episode" to ShelfStyle.SQUARE,
    "station" to ShelfStyle.SQUARE, "music_video" to ShelfStyle.BRICK, "video_extra" to ShelfStyle.BRICK,
    "category" to ShelfStyle.BRICK, "songs" to ShelfStyle.TRACKS, "albums" to ShelfStyle.SQUARE,
    "playlists" to ShelfStyle.SQUARE, "artists" to ShelfStyle.CIRCLE,
)

suspend fun BrowseClient.search(term: String, options: SearchOptions = SearchOptions(), storefront: String = client.storefront): BrowseSearchResult {
    val result = client.search(term, options.copy(mapped = true), storefrontCode(storefront))
    val order = result.raw.obj("meta").obj("results").strings("order").ifEmpty { (groupStyles.keys + result.groups.keys).toList() }
    val marks = mutableMapOf<String, Map<String, Boolean>>()
    val groups = order.mapNotNull { key ->
        val group = result.groups[key] ?: return@mapNotNull null
        val items = group.data.items()
        if (items.isEmpty()) return@mapNotNull null
        val positives = group.data.filter { it.inLibrary }.associate { it.id to true }
        if (positives.isNotEmpty()) marks[key] = positives
        SearchGroup(key, result.raw.obj("results").obj(key).str("name"), groupStyles[key] ?: items.shelf(), items, group.next.trim(), group.nextOffset ?: 0)
    }
    return BrowseSearchResult(term, groups, groups.filter { it.nextOffset > 0 }.associate { it.key to it.nextOffset }, marks)
}

suspend fun BrowseClient.searchSuggestions(term: String, limit: Int = 10, storefront: String = client.storefront): List<String> =
    if (term.isBlank()) emptyList() else client.searchSuggestions(term, limit, storefrontCode(storefront))

suspend fun BrowseClient.searchLanding(options: SearchOptions = SearchOptions(), storefront: String = client.storefront): Page {
    val query = mapped(options.language) + mapOf(
        "name" to "search-landing", "extend" to "editorialArtwork", "art[url]" to "c,f",
        "types" to "activities,apple-curators,editorial-items", "omit[resource]" to "autos",
    )
    return Page("Search", fetch("/v1/recommendations/${storefrontCode(storefront)}", query).recommendations())
}
