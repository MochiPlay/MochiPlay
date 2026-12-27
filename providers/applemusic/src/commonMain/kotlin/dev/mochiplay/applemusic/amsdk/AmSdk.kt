package dev.mochiplay.applemusic.amsdk

import dev.mochiplay.applemusic.activity.ActivityEvent
import dev.mochiplay.applemusic.activity.ActivityForwarder
import dev.mochiplay.applemusic.amcore.AmCoreClient
import dev.mochiplay.applemusic.ampapi.AmpClient
import dev.mochiplay.applemusic.ampapi.LyricsOptions
import dev.mochiplay.applemusic.ampapi.SearchOptions
import dev.mochiplay.applemusic.ampapi.search
import dev.mochiplay.applemusic.ampapi.songLyrics
import dev.mochiplay.applemusic.playback.AudioHints
import dev.mochiplay.applemusic.playback.PlaybackScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
data class Song(
    val catalogId: String,
    val title: String,
    val artistName: String = "",
    val albumName: String = "",
    val artworkUrl: String = "",
    val durationMs: Long = 0L,
    val previewUrl: String = "",
    val explicit: Boolean = false,
    val genre: String = "",
    val releaseYear: Int? = null,
    val hasLyrics: Boolean = false,
    val hints: AudioHints = AudioHints(),
)

data class DataConfig(
    val scope: PlaybackScope = PlaybackScope(),
    val language: String = "",
)

private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

/**
 * Data-only high-level Apple Music SDK facade (`amsdk/data.go`).
 */
class AmSdkData(
    val amp: AmpClient,
    val config: DataConfig = DataConfig(),
) {
    suspend fun searchSongs(query: String, limit: Int = 25): List<Song> {
        val result = amp.search(
            term = query,
            options = SearchOptions(types = listOf("songs"), limit = limit, language = config.language),
            storefront = config.scope.storefront,
        )
        return result["songs"].map { res ->
            val attrs = res.attributes
            val artworkUrl = attrs.obj("artwork")?.str("url").orEmpty()
            val previewUrl = (attrs.arr("previews")?.firstOrNull() as? JsonObject)?.str("url").orEmpty()
            val genres = attrs.arr("genreNames")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val traits = attrs.arr("audioTraits")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val releaseDate = attrs.str("releaseDate")
            val releaseYear = releaseDate.take(4).toIntOrNull()
            Song(
                catalogId = res.id,
                title = attrs.str("name"),
                artistName = attrs.str("artistName"),
                albumName = attrs.str("albumName"),
                artworkUrl = artworkUrl,
                durationMs = attrs.long("durationInMillis") ?: 0L,
                previewUrl = previewUrl,
                explicit = attrs.str("contentRating") == "explicit",
                genre = genres.firstOrNull().orEmpty(),
                releaseYear = releaseYear,
                hasLyrics = attrs.bool("hasLyrics") ?: false,
                hints = AudioHints(
                    lossless = traits.any { it.equals("lossless", true) }.takeIf { traits.isNotEmpty() },
                    hiResLossless = traits.any { it.equals("hi-res-lossless", true) }.takeIf { traits.isNotEmpty() },
                    dolbyAtmos = traits.any { it.equals("atmos", true) }.takeIf { traits.isNotEmpty() },
                    dolbyAudio = traits.any { it.equals("surround", true) }.takeIf { traits.isNotEmpty() },
                ),
            )
        }
    }

    suspend fun lyrics(catalogId: String, language: String = config.language): String =
        amp.songLyrics(
            id = catalogId,
            options = LyricsOptions(language = language),
            storefront = config.scope.storefront,
        )
}

/**
 * Scoped session binding an account client, data facade, and activity reporter (`amsdk/session.go`).
 */
class AmSdkSession(
    val core: AmCoreClient,
    val activity: ActivityForwarder = ActivityForwarder(),
) {
    val scope: PlaybackScope = PlaybackScope(core.accountId, core.storefront, core.amp.language)
    val data: AmSdkData = AmSdkData(core.amp, DataConfig(scope, core.amp.language))

    suspend fun searchSongs(query: String, limit: Int = 25): List<Song> = data.searchSongs(query, limit)
    suspend fun lyrics(catalogId: String): String = data.lyrics(catalogId)
    suspend fun recordActivity(event: ActivityEvent) = activity.record(event)
    fun close() = core.close()
}
