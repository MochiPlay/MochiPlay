package dev.mochiplay.applemusic.account

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A local account identifier is independent of the user's email address and store region. */
@Serializable
data class StoreSession(
    @SerialName("account_id") val accountId: String,
    @SerialName("display_name") val displayName: String = "",
    val storefront: String = "",
    val profile: DeviceProfile = DeviceProfile(),
    val subscription: SubscriptionStatus = SubscriptionStatus(),
    val tokens: AMPTokens? = null,
) {
    init {
        require(accountId.isNotBlank()) { "Missing local account ID" }
    }

    val region: String get() = regionFromStorefront(storefront.ifBlank { profile.storefront })

    override fun toString(): String = "StoreSession(region=$region, authorized=${tokens != null})"
}
