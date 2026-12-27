package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.internal.plist.PlistCodec
import dev.mochiplay.applemusic.internal.plist.PlistValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Return authorization headers only; the destination is always selected by StoreClient. */
fun interface StoreAuthSigner {
    suspend fun headers(request: AmRequest, tokens: AMPTokens): Map<String, String>
}

private val musicKitSigner = StoreAuthSigner { _, tokens ->
    buildMap {
        put("Authorization", "Bearer ${tokens.apiToken}")
        if (tokens.mediaUserToken.isNotBlank()) put("Music-User-Token", tokens.mediaUserToken)
    }
}

data class StorefrontInfo(
    val id: String,
    val name: String,
    val defaultLanguageTag: String,
    val supportedLanguageTags: List<String>,
)

/** Uses application-provided authorization. Bag requests never carry account credentials. */
class StoreClient(
    private val http: AmHttpClient,
    private val tokenProvider: AmpTokenProvider,
    private val signer: StoreAuthSigner = musicKitSigner,
    val clock: StoreClock = StoreClock(),
) {
    suspend fun acquireAmpTokens(): AMPTokens {
        val tokens = tokenProvider.acquireAmpTokens()
        if (!isApiTokenFresh(tokens.apiToken, tokens.apiTokenExpiresAt, clock.serverNowMs(), skewMs = 0)) {
            throw ErrSessionExpired()
        }
        return tokens
    }

    suspend fun loadBag(): PlistValue.Dict {
        val outer = PlistCodec.decode(request(STORE_BAG_URL, null)) as? PlistValue.Dict ?: throw ErrInvalidStoreResponse()
        return when (val bag = outer["bag"]) {
            null -> outer
            is PlistValue.Dict -> bag
            is PlistValue.Data -> PlistCodec.decode(bag.value) as? PlistValue.Dict ?: throw ErrInvalidStoreResponse()
            else -> throw ErrInvalidStoreResponse()
        }
    }

    suspend fun userStorefront(): StorefrontInfo {
        val tokens = acquireAmpTokens()
        if (tokens.mediaUserToken.isBlank()) throw ErrReauthRequired()
        return readStorefront(request("$MUSIC_API_URL/me/storefront", tokens))
    }

    suspend fun storefront(region: String): StorefrontInfo {
        val id = regionFromStorefront(region)
        require(id.isNotEmpty()) { "Invalid storefront region" }
        val tokens = acquireAmpTokens().copy(mediaUserToken = "")
        return readStorefront(request("$MUSIC_API_URL/storefronts/$id", tokens))
    }

    private suspend fun request(url: String, tokens: AMPTokens?): ByteArray {
        val options = currentRequestOptions().copy(followRedirects = false, includeCookies = false, sign = false, redactLogs = true)
        var req = AmRequest(url = url, options = options)
        if (tokens != null) {
            req = req.withHeader("Accept", "application/json")
            for ((name, value) in signer.headers(req, tokens)) {
                require(name.isNotBlank() && name.none { it <= ' ' || it == ':' } && value.none { it == '\r' || it == '\n' }) {
                    "Invalid authorization header"
                }
                req = req.withHeader(name, value)
            }
        }
        val response = http.execute(req)
        try {
            if (tokens == null) clock.syncClockFromResponse(url, response.headers)
            if (!response.isSuccessful) {
                val status = response.statusCode
                if (tokens != null && status == 401) throw ErrSessionExpired()
                if (tokens != null && status == 403) throw ErrReauthRequired()
                throw AmHttpException(status, url, "Store request failed: HTTP $status", response.header("Retry-After")?.toLongOrNull())
            }
            return response.readAllBytes()
        } finally {
            response.close()
        }
    }

    private fun readStorefront(raw: ByteArray): StorefrontInfo {
        val doc = try {
            Json.parseToJsonElement(raw.decodeToString()) as? JsonObject
        } catch (_: IllegalArgumentException) {
            throw ErrInvalidStoreResponse()
        }
        val entry = (doc?.get("data") as? JsonArray)?.firstOrNull() as? JsonObject ?: throw ErrInvalidStoreResponse()
        val id = entry.text("id")
        if (id.length != 2 || regionFromStorefront(id).isEmpty()) throw ErrInvalidStoreResponse()
        val attrs = entry["attributes"] as? JsonObject ?: throw ErrInvalidStoreResponse()
        val tags = (attrs["supportedLanguageTags"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.takeIf { tag -> tag.isString }?.content
        }
        return StorefrontInfo(id.lowercase(), attrs.text("name"), attrs.text("defaultLanguageTag"), tags)
    }
}
