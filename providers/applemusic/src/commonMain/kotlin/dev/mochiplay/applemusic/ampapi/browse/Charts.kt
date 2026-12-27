package dev.mochiplay.applemusic.ampapi.browse

import dev.mochiplay.applemusic.ampapi.*
import kotlinx.serialization.json.JsonObject

data class ChartsOptions(val genre: String = "", val limit: Int = 50, val language: String = "")

private fun ChartsOptions.params() = mapped(language) + mapOf(
    "limit" to (limit.takeIf { it > 0 } ?: 50).toString(), "include[songs]" to "artists", "relate[songs]" to "albums",
    "include[albums]" to "artists", "include[music-videos]" to "artists", "extend" to "artistUrl",
    "extend[songs]" to "extendedAssetUrls", "art[url]" to "f",
)

private val chartKeys = listOf("songs", "cityCharts", "dailyGlobalTopCharts", "playlists", "albums", "music-videos")

private fun JsonObject.startPath(): String {
    val url = str("next").ifBlank { str("href") }.substringBefore('#')
    val path = url.substringBefore('?').replaceFirst(Regex("^https?://[^/]+"), "")
    return continueNextUrl(path, queryOf(url) - "offset")
}

suspend fun BrowseClient.charts(options: ChartsOptions = ChartsOptions(), storefront: String = client.storefront): Page {
    val params = options.params().toMutableMap().apply {
        put("types", "albums,songs,music-videos,playlists")
        put("with", "cityCharts,dailyGlobalTopCharts")
        if (options.genre.isNotBlank()) put("genre", options.genre.trim())
    }
    val doc = fetch("/v1/catalog/${storefrontCode(storefront)}/charts", params)
    val results = doc.raw.obj("results")
    val entries = linkedSetOf<Pair<String, JsonObject>>()
    for (value in doc.raw.obj("meta").obj("results").strings("order")) {
        val key = value.substringAfter(':', "")
        for (chart in results.arr(key).filterIsInstance<JsonObject>()) {
            if (chart.str("chart") == value.substringBefore(':')) entries.add(key to chart)
        }
    }
    for (key in chartKeys) for (chart in results.arr(key).filterIsInstance<JsonObject>()) entries.add(key to chart)
    return Page("Charts", entries.mapNotNull { (key, chart) ->
        val page = doc.page(chart)
        val items = page.data.items()
        if (items.isEmpty()) return@mapNotNull null
        val path = chart.startPath()
        Section(chart.str("chart"), chart.str("name"), if (key == "songs") ShelfStyle.TRACKS else items.shelf(), items,
            next = page.next.trim(), moreUrl = path, moreTarget = path.takeIf(String::isNotBlank)?.let { StoreTarget(StoreTargetKind.CHART, path = it) })
    })
}

suspend fun BrowseClient.chartPage(path: String, options: ChartsOptions = ChartsOptions()): Page {
    require(path.isNotBlank())
    val doc = fetch(continueNextUrl(path, options.params()))
    val results = doc.raw.obj("results")
    for (key in results.keys) for (chart in results.arr(key).filterIsInstance<JsonObject>()) {
        if (chart.arr("data").isNotEmpty()) return doc.page(chart).gridPage(chart.str("chart"), chart.str("name"))
    }
    return Page()
}
