package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import dev.mochiplay.applemusic.schedule.Cache

internal class StorefrontCache {
    private val entries = Cache<String, StorefrontInfo>(1L shl 20)

    suspend fun get(key: String): StorefrontInfo? = entries.get(key)
    suspend fun load(key: String, block: suspend () -> StorefrontInfo): StorefrontInfo {
        val result = entries.getOrLoad(key, Long.MAX_VALUE, fetch = block)
        return result.copy(supportedLanguageTags = result.supportedLanguageTags.toList())
    }
}

typealias StorefrontInfo = dev.mochiplay.applemusic.account.StorefrontInfo
data class UserProfile(val id: String, val name: String, val handle: String, val avatarUrl: String, val subscriptionActive: Boolean) {
    val socialId get() = id
}

private fun Resource.asStorefront() = StorefrontInfo(
    storefrontCode(id), name, attributes.str("defaultLanguageTag").trim(), attributes.strings("supportedLanguageTags"),
)

suspend fun AmpClient.storefront(id: String = storefront): StorefrontInfo {
    val sf = storefrontCode(id)
    return storefronts.load(sf) {
        val path = "/v1/storefronts/$sf"
        Document(doJson(path, userToken = "", omitDefaultLanguage = true)).data.firstOrNull()?.asStorefront()
            ?: throw AmHttpException(404, path, "Unknown storefront $sf")
    }
}

suspend fun AmpClient.storefrontDefaultLanguage(id: String = storefront): String = storefront(id).defaultLanguageTag
    .also { check(it.isNotEmpty()) { "Missing default storefront language" } }

internal fun accountKey(token: String) = AmEncoding.toHex(AmCrypto.sha256(token.trim().encodeToByteArray()))

suspend fun AmpClient.accountStorefrontInfo(userToken: String = mediaUserToken): StorefrontInfo {
    validateMediaUserToken(userToken)
    return storefronts.load(accountKey(userToken)) {
        Document(doJson("/v1/me/storefront", userToken = userToken, omitDefaultLanguage = true)).data.firstOrNull()?.asStorefront()
            ?: error("Missing account storefront")
    }
}

suspend fun AmpClient.accountStorefront(userToken: String = mediaUserToken) = accountStorefrontInfo(userToken).id

fun resolveLanguage(preferred: String, info: StorefrontInfo): String {
    val pref = preferred.trim().replace('_', '-')
    if (pref.isEmpty()) return info.defaultLanguageTag
    val candidates = (listOf(info.defaultLanguageTag) + info.supportedLanguageTags).map(String::trim).filter(String::isNotBlank)
    val aliases = when (pref.lowercase()) {
        "zh", "zh-cn", "zh-sg", "zh-hans" -> listOf("zh-Hans-CN", "zh-Hans")
        "zh-tw", "zh-hk", "zh-mo", "zh-hant" -> listOf("zh-Hant-TW", "zh-Hant-HK", "zh-Hant")
        else -> emptyList()
    }
    for (tag in listOf(pref) + aliases) candidates.firstOrNull { it.equals(tag, true) }?.let { return it }
    val parents = generateSequence(pref) { it.substringBeforeLast('-', "").takeIf(String::isNotEmpty) }
    for (tag in aliases + parents) {
        candidates.firstOrNull { it.equals(tag, true) || it.startsWith("$tag-", true) }?.let { return it }
    }
    return info.defaultLanguageTag
}

suspend fun AmpClient.userProfile(userToken: String = mediaUserToken): UserProfile = coroutineScope {
    validateMediaUserToken(userToken)
    suspend fun fetch(path: String, query: Map<String, String> = emptyMap()): Result<Document> = try {
        Result.success(Document(doJson(path, query, userToken = userToken)))
    } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
    val socialRequest = async { fetch("/v1/me/social-profile") }
    val account = fetch("/v1/me/account", mapOf("meta" to "subscription"))
    val social = socialRequest.await()
    if (social.isFailure && account.isFailure) {
        val rejected = listOfNotNull(account.exceptionOrNull(), social.exceptionOrNull())
            .firstOrNull { it is AmHttpException && it.statusCode in setOf(401, 403) }
        throw rejected ?: account.exceptionOrNull()!!
    }
    val profile = social.getOrNull()?.data?.firstOrNull()
    val details = account.getOrNull()
    val avatar = profile?.artworkUrl.orEmpty().ifBlank {
        details?.data?.firstOrNull()?.attributes?.obj("avatarArtwork")?.str("url").orEmpty()
    }
    UserProfile(profile?.id.orEmpty(), profile?.name.orEmpty().trim(), profile?.attributes?.str("handle").orEmpty().trim(),
        formatArtworkUrl(avatar, size = "300x300"), details?.raw?.obj("meta")?.obj("subscription")?.str("active") == "true")
}
