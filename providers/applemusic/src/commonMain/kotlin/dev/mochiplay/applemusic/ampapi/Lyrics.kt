package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.serialization.json.JsonObject

const val DEFAULT_LYRICS_SCRIPT = "en-Latn"
data class LyricsOptions(val language: String = "", val script: String = "", val plainOnly: Boolean = false)
class ErrNoLyrics : NoSuchElementException("Apple Music returned no lyrics")

suspend fun AmpClient.songLyrics(id: String, options: LyricsOptions = LyricsOptions(), storefront: String = this.storefront): String {
    val token = mediaUserToken
    validateMediaUserToken(token)
    val sf = storefrontCode(storefront)
    val lang = options.language.trim().ifBlank { storefronts.get(accountKey(token))?.defaultLanguageTag.orEmpty() }
        .ifBlank { storefronts.get(sf)?.defaultLanguageTag.orEmpty() }.ifBlank { if (config.omitDefaultLanguage) "" else "en" }
    val params = buildMap {
        put("extend", "ttmlLocalizations")
        if (lang.isNotEmpty()) put("l[lyrics]", lang)
        if (options.script.isNotBlank()) put("l[script]", options.script.trim())
    }
    val endpoints = if (options.plainOnly) listOf("lyrics") else listOf("syllable-lyrics", "lyrics")
    var failure: Exception? = null
    for (endpoint in endpoints) {
        val path = "/v1/catalog/$sf/songs/${segment(id)}/$endpoint"
        val doc = try { Document(doJson(path, params, userToken = token, omitDefaultLanguage = true)) }
        catch (e: AmHttpException) {
            if (e.statusCode != 404) throw e
            if (failure == null) failure = e
            continue
        }
        val attrs = doc.data.firstOrNull()?.attributes ?: emptyObject
        for (field in listOf("ttmlLocalizations", "ttml", "text")) attrs.str(field).takeIf(String::isNotBlank)?.let { return it }
        if (failure == null) failure = ErrNoLyrics()
    }
    throw failure ?: ErrNoLyrics()
}

class PlaybackError(val failureType: String, val customerMessage: String) : IllegalStateException(
    "Apple Music playback rejected ($failureType)" + if (customerMessage.isEmpty()) "" else ": $customerMessage",
) {
    val userTokenRejected get() = failureType == "2002"
    val unavailableInRegion get() = failureType == "3076" || failureType == "3077"
}

fun checkPlaybackError(response: JsonObject) {
    val type = response.str("failureType").trim()
    if (type !in setOf("", "0", "null")) throw PlaybackError(type, response.str("customerMessage").trim())
}
