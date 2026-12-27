package dev.mochiplay.applemusic.ampapi.browse

import dev.mochiplay.applemusic.ampapi.*

/** Supply the current local UTC offset (e.g. +08:00) for time-sensitive shelves. */
data class ListenNowOptions(val timezone: String = "+00:00", val language: String = "")

private fun ListenNowOptions.params() = mapped(language) + mapOf(
    "name" to "listen-now", "timezone" to timezone.trim().ifEmpty { "+00:00" }, "include[library-playlists]" to "catalog",
    "types" to "activities,albums,apple-curators,artists,curators,editorial-items,library-albums,library-playlists,music-movies,music-videos,playlists,stations,uploaded-audios,uploaded-videos",
)

suspend fun BrowseClient.listenNow(options: ListenNowOptions = ListenNowOptions()): Page {
    val query = options.params() + mapOf(
        "extend[albums]" to "editorialVideo", "extend[playlists]" to "artistNames,editorialArtwork,editorialVideo",
        "extend[stations]" to "airTime,supportsAirTimeUpdates,editorialArtwork,editorialVideo", "meta[stations]" to "inflectionPoints",
        "include[albums]" to "artists", "include[stations]" to "radio-show", "include[personal-recommendation]" to "primary-content",
        "fields[artists]" to "name,artwork,url", "art[url]" to "f", "omit[resource]" to "autos",
        "displayFilter[kind]" to "MusicCircleCoverShelf,MusicConcertsEmptyShelf,MusicCoverShelf,MusicCoverGrid,MusicNotesHeroShelf,MusicSuperHeroShelf,MusicSocialCardShelf",
    )
    return Page("Home", fetch("/v1/me/recommendations", query, personal = true).recommendations())
}

suspend fun BrowseClient.recommendationSeeAll(recId: String, options: ListenNowOptions = ListenNowOptions()): Page {
    val query = options.params() + mapOf("action" to "refresh", "extend" to "artistUrl",
        "include[personal-recommendation]" to "contents", "limit[contents]" to "100")
    val doc = fetch("/v1/me/recommendations/${segment(recId)}/view/see-all", query, personal = true)
    val title = doc.data.lastOrNull { it.type == "personal-recommendation" }?.attributes?.display("title").orEmpty()
    val refs = doc.data.flatMap { if (it.type == "personal-recommendation") it.related("contents") else listOf(it) }
    return ResourcePage(refs, doc.next, doc.total).gridPage(recId, title)
}

internal fun Document.recommendations() = data.mapNotNull { rec ->
    val a = rec.attributes
    val style = when (a.obj("display").str("kind")) {
        "MusicSocialCardShelf", "MusicConcertsEmptyShelf", "MusicUpsellShelf" -> return@mapNotNull null
        "MusicSuperHeroShelf", "MusicNotesHeroShelf" -> ShelfStyle.PORTRAIT
        "MusicCoverShelf", "MusicCardShelf", "MusicHorizontalLockupGrid" -> ShelfStyle.SQUARE
        "MusicCoverGrid" -> ShelfStyle.GRID
        "MusicCircleCoverShelf", "MusicCircleCoverGrid" -> ShelfStyle.CIRCLE
        "MusicNamedBrickShelf" -> ShelfStyle.BRICK
        else -> null
    }
    val items = rec.related("contents").items()
    if (items.isEmpty()) return@mapNotNull null
    val inferred = items.shelf()
    val kicker = a.display("titleWithoutName")
    val seed = if (kicker.isNotBlank()) rec.related("primary-content").firstNotNullOfOrNull(Resource::browseItem) else null
    Section(rec.id, a.display("title"), if (inferred == ShelfStyle.TRACKS) inferred else style ?: inferred, items,
        kicker = if (seed == null) "" else kicker, seed = seed,
        moreTarget = if (a.str("hasSeeAll").toBoolean()) StoreTarget(StoreTargetKind.RECOMMENDATION, rec.id) else null)
}
