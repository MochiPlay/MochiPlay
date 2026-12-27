package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.serialization.json.JsonObject

private const val BUBBLE_TYPES = "activities,albums,apple-curators,artists,curators,editorial-items,music-movies,music-videos,playlists,record-labels,songs,stations,tv-episodes,uploaded-videos"
private const val ALBUM_FIELDS = "name,artistName,artistUrl,artwork,releaseDate,genreNames,trackCount,contentRating,isMasteredForItunes,audioTraits,isSingle,isCompilation,url,copyright,recordLabel,upc"

data class SearchOptions(
    val types: List<String> = emptyList(), val limit: Int = 0, val offset: Int = 0, val language: String = "",
    val mapped: Boolean = false, val serverBubbles: Boolean = false, val groups: List<String> = emptyList(),
    val lyricHighlights: Boolean = false,
) {
    private val bubbles get() = serverBubbles || groups.isNotEmpty()
    internal val pageSize get() = if (limit > 0) limit else if (bubbles) 21 else 25
    internal fun parameters(term: String, personalized: Boolean): Map<String, String> = buildMap {
        val kinds = types.ifEmpty { (if (bubbles) BUBBLE_TYPES else "songs,albums,playlists,artists").split(',') }
        put("term", term)
        put("types", kinds.joinToString(","))
        put("limit", pageSize.toString())
        if (offset > 0) put("offset", offset.toString())
        if (language.isNotBlank()) put("l", language.trim())
        if (mapped || bubbles) {
            put("platform", "web")
            put("format[resources]", "map")
            put("extend", "artistUrl")
            put("omit[resource]", "autos")
        }
        if (bubbles) {
            put("with", "serverBubbles")
            put("art[url]", "f")
            put("art[music-videos:url]", "c")
            put("relate[albums]", "artists")
            put("relate[songs]", "albums")
            put("include[stations]", "radio-show")
            for (kind in listOf("albums", "music-videos", "songs")) put("include[$kind]", "artists")
            put("fields[artists]", "url,name,artwork")
            if (groups.isNotEmpty()) put("groups", groups.joinToString(","))
            if (personalized) put("extend[songs]", "extendedAssetUrls,inLibrary")
        } else {
            for (kind in kinds) when (kind) {
                "albums" -> put("include[albums]", "artists")
                "songs", "music-videos" -> put("include[$kind]", "albums,artists")
            }
            if (mapped) {
                put("fields[artists]", "name,url,artwork,genreNames")
                if (kinds.any { it in setOf("albums", "songs", "music-videos") }) put("fields[albums]", ALBUM_FIELDS)
            }
            if (personalized) put("extend", listOfNotNull(get("extend"), "inLibrary").joinToString(","))
        }
        if (lyricHighlights) put("with", listOfNotNull(get("with"), "lyricHighlights", "lyrics").joinToString(","))
    }
}

data class SearchResult(val groups: Map<String, ResourcePage>, val raw: JsonObject) {
    operator fun get(group: String) = groups[group]?.data.orEmpty()
}

suspend fun AmpClient.search(term: String, options: SearchOptions = SearchOptions(), storefront: String = this.storefront): SearchResult {
    val text = term.trim().replace(Regex("\\s+"), " ")
    if (text.isBlank()) return SearchResult(emptyMap(), emptyObject)
    val path = "/v1/catalog/${storefrontCode(storefront)}/search"
    val token = mediaUserToken
    val raw = try {
        doJson(path, options.parameters(text, token.isNotEmpty()), userToken = token)
    } catch (e: AmHttpException) {
        if (token.isEmpty() || e.statusCode !in setOf(401, 403) || e.urlRedacted != path) throw e
        doJson(path, options.parameters(text, false), userToken = "")
    }
    val doc = Document(raw)
    val results = raw.obj("results")
    val order = raw.obj("meta").obj("results").strings("order") + results.keys
    val groups = buildMap {
        for (name in order.distinct()) {
            val group = results[name] as? JsonObject ?: continue
            val page = doc.page(group)
            val offset = page.nextOffset ?: (options.offset.coerceAtLeast(0) + options.pageSize).takeIf { page.next.isNotBlank() }
            if (offset != null && offset <= options.offset) throw ErrRepeatedPage(page.next)
            put(name, page.copy(nextOffset = offset))
        }
    }
    return SearchResult(groups, raw)
}

suspend fun AmpClient.searchSuggestions(term: String, limit: Int = 10, storefront: String = this.storefront): List<String> {
    val text = term.trim().replace(Regex("\\s+"), " ")
    if (text.isBlank()) return emptyList()
    val raw = doJson("/v1/catalog/${storefrontCode(storefront)}/search/suggestions", mapOf(
        "term" to text, "kinds" to "terms", "limit" to (if (limit > 0) limit else 10).toString(),
    ), allowAnonymousFallback = true)
    return raw.obj("results").arr("suggestions").filterIsInstance<JsonObject>()
        .map { it.str("displayTerm").ifBlank { it.str("searchTerm") }.trim() }
        .filter(String::isNotEmpty).distinctBy { it.lowercase() }
}
